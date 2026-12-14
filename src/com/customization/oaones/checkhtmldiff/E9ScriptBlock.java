package com.customization.oaones.checkhtmldiff;

import com.api.workflow.service.ScriptManagerService;
import com.google.gson.JsonObject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.regex.Pattern;
import weaver.workflow.exceldesign.ParseExcelLayout;
import static com.customization.oaones.checkhtmldiff.E9FieldSync.positiveId;
import static com.customization.oaones.checkhtmldiff.E9FieldSync.query;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

/** E9 当前生效布局的代码块。读取时不调用会回写数据库的 managerScriptSplit。 */
final class E9ScriptBlock {
    private static final Pattern EMPTY = Pattern.compile("(?i)\\s*<script(?:\\s+type\\s*=\\s*['\"]text/javascript['\"])?\\s*>\\s*</script>\\s*");
    private static final List<String> PLATFORMS = Arrays.asList("0", "2");
    private static final String COLUMNS = "id,formid,isbill,version,scripts,scriptstr,stylestr";
    final String layoutId, formKey, text, error;
    final boolean inherited;
    private final transient String style;
    private final transient boolean combined;

    private E9ScriptBlock(JsonObject row, boolean inherited, String text, String style, boolean combined, String error) {
        this.layoutId = value(row, "id");
        this.formKey = value(row, "formid") + "/" + value(row, "isbill");
        this.inherited = inherited;
        this.text = text.trim().isEmpty() || EMPTY.matcher(text).matches() ? "" : text;
        this.style = style;
        this.combined = combined;
        this.error = error;
    }

    static E9ScriptBlock read(JsonObject row, boolean inherited) {
        if (!"2".equals(value(row, "version"))) {
            return new E9ScriptBlock(row, inherited, "", "", false, "非 E9 设计器布局");
        }
        try {
            String script = value(row, "scriptstr"), style = value(row, "stylestr");
            boolean combined = script.isEmpty() && style.isEmpty() && !value(row, "scripts").isEmpty();
            if (combined) {
                Map<String, String> parts = new ScriptManagerService().splitScript(decode(value(row, "scripts")));
                script = parts.get("scriptstr");
                style = parts.get("stylestr");
            } else {
                script = decode(script);
                style = decode(style);
            }
            return new E9ScriptBlock(row, inherited, script, style, combined, "");
        } catch (RuntimeException invalid) {
            return new E9ScriptBlock(row, inherited, "", "", false, "代码块无法解码");
        }
    }

    private static String decode(String raw) {
        if (!E9Snapshot.opaque(raw)) return raw;
        ParseExcelLayout parser = new ParseExcelLayout(new HashMap<>());
        String text = parser.decodeStr(raw.trim());
        if (text == null || !raw.trim().equalsIgnoreCase(parser.encodeStr(text))) {
            throw new IllegalArgumentException("代码块解码校验失败。");
        }
        return text;
    }

    private static String encode(ParseExcelLayout parser, String text) {
        String raw = parser.encodeStr(text);
        if (raw == null || !E9Snapshot.opaque(raw) || !text.equals(parser.decodeStr(raw))) {
            throw new IllegalArgumentException("代码块编码校验失败。");
        }
        return raw;
    }

    JsonObject changes(String source) {
        ParseExcelLayout parser = new ParseExcelLayout(new HashMap<>());
        JsonObject changes = new JsonObject();
        changes.addProperty("scriptstr", encode(parser, source));
        changes.addProperty("scripts", encode(parser, source + "\n" + style));
        // 旧布局只存合并内容，首次拆分时将目标自身的 CSS 留在目标上。
        if (combined && !style.isEmpty()) changes.addProperty("stylestr", encode(parser, style));
        return changes;
    }

    private static E9ScriptBlock load(Connection db, int flow, E9FieldSync.NodeRef ref, String type,
                                      E9ScriptBlock source) throws SQLException {
        int version = positiveId(ref.versionId), node = positiveId(ref.nodeId);
        List<JsonObject> forms = query(db, "select b.formid,b.isbill from workflow_base b join workflow_flownode n"
                + " on n.workflowid=b.id where b.id=? and (b.id=? or b.activeversionid=?) and n.nodeid=? and n.ismode=2",
                version, flow, flow, node);
        if (forms.size() != 1 || (source == null && ref.layoutId != null)) {
            throw new IllegalArgumentException("请选择流程中的设计器节点。");
        }
        JsonObject form = forms.get(0);
        String formId = value(form, "formid"), bill = value(form, "isbill");
        if (formId.isEmpty() || bill.isEmpty() || (source != null && !source.formKey.equals(formId + "/" + bill))) {
            throw new IllegalArgumentException("代码块同步要求来源和目标使用同一表单。");
        }
        E9Database database = E9Database.detect(db);
        List<JsonObject> layouts = query(db, database.firstRow("select " + COLUMNS + " from workflow_nodehtmllayout"
                + " where workflowid=? and nodeid=? and formid=? and isbill=? and type=? and isactive=1 order by id desc"),
                version, node, formId, bill, type);
        boolean inherited = layouts.isEmpty();
        if (inherited && source == null) layouts = E9Snapshot.sharedLayout(db, database, COLUMNS, formId, bill, type);
        if (layouts.isEmpty()) throw new IllegalArgumentException("节点 " + node + " 没有可用的对应端布局，不能写入共享模板。");
        E9ScriptBlock block = read(layouts.get(0), inherited);
        if (!block.error.isEmpty()) throw new IllegalArgumentException("节点 " + node + " 的" + block.error + "。");
        return block;
    }

    static Map<String, Object> sync(Connection db, int flow, E9FieldSync.Selection selection) throws SQLException {
        String type = selection.sourceLayoutType;
        if (selection.sources.size() != 1 || !PLATFORMS.contains(type)
                || selection.targetLayoutType != null || !"overwrite".equals(selection.mode)) {
            throw new IllegalArgumentException("请选择一个 PC 或 EM 来源布局，并在各目标中指定端别。");
        }
        E9FieldSync.Cell source = selection.sources.get(0);
        E9ScriptBlock from = load(db, flow, source, type, null);
        if (from.text.isEmpty()) throw new IllegalArgumentException("来源节点未配置 JS 代码块。");
        Set<String> seen = new HashSet<>();
        seen.add(positiveId(source.versionId) + "/" + positiveId(source.nodeId) + "/" + type);
        int updated = 0;
        for (E9FieldSync.NodeRef target : selection.targets) {
            int version = positiveId(target.versionId), node = positiveId(target.nodeId);
            String targetType = target.layoutType == null ? type : target.layoutType;
            if (!PLATFORMS.contains(targetType) || (target.layoutType == null) != (target.layoutId == null)) {
                throw new IllegalArgumentException("请同时指定有效的目标模板和 PC 或 EM 端别。");
            }
            if (!seen.add(version + "/" + node + "/" + targetType)) {
                throw new IllegalArgumentException("目标布局重复或与来源布局相同。");
            }
            E9ScriptBlock to = load(db, flow, target, targetType, from);
            if (target.layoutId != null && positiveId(target.layoutId) != positiveId(to.layoutId)) {
                throw new E9FieldSync.StaleConfiguration();
            }
            if (from.text.equals(to.text)) continue;
            JsonObject changes = to.changes(from.text);
            E9FieldSync.update(db, "workflow_nodehtmllayout", changes,
                    "workflowid=? and nodeid=? and id=? and type=? and isactive=1 and version=2",
                    version, node, positiveId(to.layoutId), targetType);
            List<JsonObject> saved = query(db, "select " + COLUMNS + " from workflow_nodehtmllayout where id=?", positiveId(to.layoutId));
            if (saved.size() != 1 || !changes.entrySet().stream().allMatch(e -> e.getValue().equals(saved.get(0).get(e.getKey())))) {
                throw new IllegalStateException("代码块写入校验失败。");
            }
            updated++;
        }
        return Snapshot.map("updated", updated, "skipped", selection.targets.size() - updated);
    }
}
