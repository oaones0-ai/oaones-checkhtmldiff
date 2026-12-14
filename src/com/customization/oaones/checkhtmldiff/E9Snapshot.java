package com.customization.oaones.checkhtmldiff;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import org.apache.ibatis.session.SqlSession;
import weaver.conn.mybatis.MyBatisFactory;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.log4j.Logger;
import weaver.conn.RecordSet;
import weaver.general.Util;
import weaver.hrm.User;
import weaver.systeminfo.SystemEnv;
import weaver.workflow.exceldesign.FormTemplateManager;
import weaver.workflow.exceldesign.ParseExcelLayout;
import weaver.workflow.workflow.WFNodeFieldManager;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

final class E9Snapshot {
    private static final Logger LOG = Logger.getLogger("mylog");
    private static final int SIMPLIFIED_CHINESE = 7;
    private static final Pattern HEX = Pattern.compile("(?i)[0-9a-f]{32,}");
    private static final String FLOW_NODES = "select nodeid from workflow_flownode where workflowid=?";
    private static final String NODES = FLOW_NODES + " and nodeid not in "
            + "(select id from workflow_nodebase where isfreenode='1')";
    // workflow_formula is the global function catalog. Template expressions belong to workflow_formula_htmllayout.
    private static final String[] NODE_TABLES = {
        "workflow_flownode", "workflow_flownodehtml", "workflow_margin", "workflow_nodeform",
        "workflow_nodefieldattr", "workflow_nodehtmllayout", "workflow_formula_htmllayout",
        "workflow_nodeformgroup", "workflow_nodelink", "workflow_modeview"
    };
    private static final String[] FIELD_TABLES = {
        "workflow_flownode", "workflow_nodeform", "workflow_nodefieldattr", "workflow_modeview",
        "workflow_formula_htmllayout", "workflow_nodehtmllayout"
    };
    private static final String FIELD_LAYOUT_COLUMNS =
            "id,nodeid,formid,isbill,type,viewtype,isactive,layoutname,datajson,syspath,version,scripts,scriptstr,stylestr";
    private static final String SHARED_LAYOUT =
            " where nodeid=? and formid=? and isbill=? and isactive=1 and type=? order by id desc";
    static final String SHARED_MOBILE_FORMULAS =
            " where nodeid=? and formid=? and isbill=? and layoutid=? and layouttype=2";

    static List<Map<String, Object>> flows() {
        List<Map<String, Object>> result = new ArrayList<>();
        Set<String> groups = new HashSet<>();
        for (JsonObject row : query("select id,typename from workflow_type order by dsporder,id")) {
            String key = "type-" + value(row, "id");
            groups.add(key);
            result.add(Snapshot.map("id", key, "name", value(row, "typename"), "selectable", false));
        }
        for (JsonObject row : query("select base.id,base.workflowname,base.workflowtype from workflow_base base "
                + "left join workflow_type type on base.workflowtype=type.id "
                + "where base.activeversionid is null or base.activeversionid<=0 or base.id=base.activeversionid "
                + "order by type.dsporder,base.workflowtype,coalesce(base.dsporder,0),base.workflowname,base.id desc")) {
            String key = "type-" + value(row, "workflowtype");
            String id = value(row, "id");
            result.add(Snapshot.map("id", id, "parentId", groups.contains(key) ? key : "",
                    "name", value(row, "workflowname"), "detail", "ID " + id));
        }
        return result;
    }

    static List<Map<String, Object>> versions(int id) {
        JsonObject base = base(id);
        int active = Integer.parseInt(flowId(base));
        List<Map<String, Object>> result = new ArrayList<>();
        for (JsonObject row : query("select * from workflow_base where id=? or activeversionid=? order by version desc,id desc", active, active)) {
            result.add(Snapshot.map("id", value(row, "id"), "name", value(row, "workflowname"),
                    "version", dbVersion(row), "time", time(row), "active", value(row, "id").equals(Integer.toString(active))));
        }
        return result;
    }

    static List<Map<String, Object>> nodes(int versionId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (JsonObject row : query("select id,nodename from workflow_nodebase where id in (" + NODES + ") order by id", versionId)) {
            result.add(Snapshot.map("id", value(row, "id"), "name", value(row, "nodename")));
        }
        return result;
    }

    static List<Map<String, Object>> actions(int versionId) {
        Map<String, Map<String, Object>> nodes = new LinkedHashMap<>();
        Map<String, List<Snapshot.Action>> actionsByNode = new HashMap<>();
        for (JsonObject row : query("select n.id as nodeid,n.nodename,a.id as actionid,a.actionname,"
                + "a.interfaceid,a.ispreoperator,a.isused,a.actionorder "
                + "from workflow_flownode f join workflow_nodebase n on n.id=f.nodeid "
                + "left join workflowactionset a on a.nodeid=n.id and a.workflowid=f.workflowid "
                + "and coalesce(a.nodelinkid,0)<=0 where f.workflowid=? "
                + "order by f.nodeorder,f.nodetype,n.id,case a.ispreoperator when 1 then 0 when 0 then 1 else 2 end,"
                + "case when a.actionorder is null then 1 else 0 end,a.actionorder,a.id", versionId)) {
            String nodeId = value(row, "nodeid");
            List<Snapshot.Action> actions = actionsByNode.computeIfAbsent(nodeId, key -> {
                List<Snapshot.Action> entries = new ArrayList<>();
                nodes.put(key, Snapshot.map("id", key, "name", value(row, "nodename"), "actions", entries));
                return entries;
            });
            if (!value(row, "actionid").isEmpty()) actions.add(new Snapshot.Action(row));
        }
        return new ArrayList<>(nodes.values());
    }

    static Snapshot read(int id, User user, int... nodeIds) {
        return read(id, user, false, nodeIds);
    }

    static Snapshot readFields(int id, User user) {
        return read(id, user, true);
    }

    private static Snapshot read(int id, User user, boolean fieldsOnly, int... nodeIds) {
        JsonObject base = base(id);
        Map<String, List<JsonObject>> rows = new LinkedHashMap<>();
        rows.put("workflow_base", Collections.singletonList(base));
        try (SqlSession session = MyBatisFactory.sqlSessionFactory.openSession()) {
            rows.putAll(nodeTables(session.getConnection(), id, fieldsOnly, nodeIds));
        } catch (SQLException error) {
            throw new IllegalStateException("读取节点配置失败。", error);
        }
        JsonObject scope = rows.get("formScope").get(0);
        if (!value(scope, "formid").equals(value(base, "formid")) || !value(scope, "isbill").equals(value(base, "isbill"))) {
            throw new E9FieldSync.StaleConfiguration();
        }
        Map<String, String> revisions = NodeRevisions.compute(rows, fieldsOnly);
        // 保持原 RecordSet 对展示层的空值约定。
        for (List<JsonObject> table : rows.values()) for (JsonObject row : table) {
            for (Map.Entry<String, JsonElement> column : row.entrySet()) {
                if (column.getValue().isJsonNull()) column.setValue(new com.google.gson.JsonPrimitive(""));
            }
        }
        Set<String> selected = new HashSet<>();
        for (int nodeId : nodeIds) selected.add(Integer.toString(nodeId));
        String form = value(base, "formid");
        E9Database database = E9Database.from(new RecordSet().getDBType());
        rows.put("workflow_versionnoderelation", query("select nodeid,parentnodeid from "
                + database.table("workflow_versionnoderelation") + " where nodeid in (" + FLOW_NODES + ")", id));
        if ("1".equals(value(base, "isbill"))) {
            rows.put("workflow_billfield", query("select * from workflow_billfield where billid=? order by id", form));
            if (!fieldsOnly) rows.put("workflow_selectitem", query("select * from " + database.table("workflow_selectitem")
                    + " where fieldid in (select id from workflow_billfield where billid=?) order by id", form));
        } else {
            rows.put("workflow_formdict", query("select * from workflow_formdict where id in "
                    + "(select fieldid from workflow_formfield where formid=? and (isdetail is null or isdetail<>'1')) order by id", form));
            rows.put("workflow_formdictdetail", query("select * from workflow_formdictdetail where id in "
                    + "(select fieldid from workflow_formfield where formid=? and isdetail='1') order by id", form));
            if (!fieldsOnly) rows.put("workflow_formfield", query("select * from workflow_formfield where formid=?", form));
            rows.put("workflow_fieldlable", query("select fieldid,fieldlable,langurageid,isdefault from workflow_fieldlable "
                    + "where formid=? and (langurageid=? or isdefault='1') order by fieldid,langurageid", form, SIMPLIFIED_CHINESE));
        }
        if (!fieldsOnly) readOtherTables(rows, database, id);
        Map<String, List<JsonObject>> shared = new HashMap<>();
        for (String key : Arrays.asList("shared0", "shared2", "sharedFormulas", "formScope")) {
            if (rows.containsKey(key)) shared.put(key, rows.remove(key));
        }
        Snapshot snapshot = fromRows(rows, user, selected, fieldsOnly);
        if (fieldsOnly) readSharedLayout(snapshot, rows, shared, base, user, true, "0");
        readSharedLayout(snapshot, rows, shared, base, user, fieldsOnly, "2");
        for (Snapshot.Node node : snapshot.nodes) node.revision = revisions.get(node.id);
        snapshot.version = dbVersion(base);
        return snapshot;
    }

    static Map<String, List<JsonObject>> nodeTables(Connection db, int id, boolean fieldsOnly,
                                                     int... nodeIds) throws SQLException {
        E9Database database = E9Database.detect(db);
        String nodes = fieldsOnly ? FLOW_NODES : NODES;
        Set<String> selected = new HashSet<>();
        List<Object> params = new ArrayList<>();
        params.add(id);
        if (nodeIds.length > 0) {
            nodes += " and nodeid in (" + String.join(",", Collections.nCopies(nodeIds.length, "?")) + ")";
            for (int nodeId : nodeIds) {
                params.add(nodeId);
                selected.add(Integer.toString(nodeId));
            }
        }
        Object[] nodeParams = params.toArray();
        params.add(id);
        Object[] workflowNodeParams = params.toArray();
        Map<String, List<JsonObject>> rows = new LinkedHashMap<>();
        String nodeColumns = fieldsOnly ? "id,nodename" : "*";
        List<JsonObject> nodeRows = E9FieldSync.query(db, "select " + nodeColumns + " from workflow_nodebase where id in (" + nodes + ") order by id", nodeParams);
        if (!selected.isEmpty() && nodeRows.size() != selected.size()) {
            throw new IllegalArgumentException("所选节点不属于对应的流程版本，或已不可用。");
        }
        rows.put("workflow_nodebase", nodeRows);
        Set<String> workflowScoped = new HashSet<>(Arrays.asList("workflow_flownode", "workflow_flownodehtml",
                "workflow_nodehtmllayout", "workflow_nodelink", "workflow_formula_htmllayout"));
        for (String table : fieldsOnly ? FIELD_TABLES : NODE_TABLES) {
            String columns = "*";
            if (fieldsOnly && table.equals("workflow_nodehtmllayout")) columns = FIELD_LAYOUT_COLUMNS + ",pluginjson";
            if (fieldsOnly && table.equals("workflow_flownode")) columns = "nodeid,ismode";
            String sql = "select " + columns + " from " + database.table(table) + " where nodeid in (" + nodes + ")";
            rows.put(table, workflowScoped.contains(table) ? E9FieldSync.query(db, sql + " and workflowid=?", workflowNodeParams) : E9FieldSync.query(db, sql, nodeParams));
        }
        List<JsonObject> forms = E9FieldSync.query(db, "select formid,isbill from workflow_base where id=?", id);
        if (forms.size() != 1) throw new E9FieldSync.StaleConfiguration();
        rows.put("formScope", forms);
        JsonObject form = forms.get(0);
        Set<String> designers = designerNodes(rows);
        for (String type : fieldsOnly ? Arrays.asList("0", "2") : Collections.singletonList("2")) {
            if (activeLayouts(rows, form, type).keySet().containsAll(designers)) continue;
            List<JsonObject> layouts = sharedLayout(db, database, FIELD_LAYOUT_COLUMNS + ",pluginjson",
                    value(form, "formid"), value(form, "isbill"), type);
            if (layouts.isEmpty()) continue;
            JsonObject layout = layouts.get(0);
            rows.put("shared" + type, Collections.singletonList(layout));
            if ("2".equals(type)) rows.put("sharedFormulas", E9FieldSync.query(db,
                    "select * from workflow_formula_htmllayout" + SHARED_MOBILE_FORMULAS, value(layout, "nodeid"),
                    value(layout, "formid"), value(layout, "isbill"), value(layout, "id")));
        }
        return rows;
    }

    static List<JsonObject> sharedLayout(Connection db, E9Database database, String columns, String form, String bill,
            String type) throws SQLException {
        return E9FieldSync.query(db, database.firstRow("select " + columns + " from workflow_nodehtmllayout" + SHARED_LAYOUT),
                FormTemplateManager.getFORMVIRTUALNODEID(), form, bill, type);
    }

    private static void readOtherTables(Map<String, List<JsonObject>> rows, E9Database database, int id) {
        for (String table : Arrays.asList("workflow_browdef", "workflow_browdef_field", "workflow_bdf_dataranage", "workflow_bdf_tab")) {
            rows.put(table, query("select * from " + table + " where workflowid=?", id));
        }
        String entryTable = database.table("workflow_datainput_entry");
        String mainTable = database.table("workflow_datainput_main");
        String entries = "select id from " + entryTable + " where workflowid=?";
        String mainFilter = "entryid in (" + entries + ")";
        String detailFilter = "datainputid in (select id from " + mainTable + " where " + mainFilter + ")";
        rows.put("workflow_datainput_entry", query("select * from " + entryTable + " where workflowid=?", id));
        rows.put("workflow_datainput_main", query("select * from " + mainTable + " where " + mainFilter, id));
        for (String table : Arrays.asList("workflow_datainput_table", "workflow_datainput_field")) {
            rows.put(table, query("select * from " + database.table(table) + " where " + detailFilter, id));
        }
    }

    static Snapshot fromRows(Map<String, List<JsonObject>> rows, User user) {
        return fromRows(rows, user, Collections.emptySet());
    }

    private static Snapshot fromRows(Map<String, List<JsonObject>> rows, User user, Set<String> selected) {
        return fromRows(rows, user, selected, false);
    }

    private static Snapshot fromRows(Map<String, List<JsonObject>> rows, User user, Set<String> selected, boolean fieldsOnly) {
        List<JsonObject> basics = rows.get("workflow_base");
        if (basics == null || basics.size() != 1) throw new IllegalArgumentException("模板必须包含一个流程定义。");
        Snapshot out = new Snapshot();
        JsonObject base = basics.get(0);
        out.flowId = flowId(base);
        out.snapshotId = value(base, "id");
        out.flowName = value(base, "workflowname");
        out.version = version(base);
        out.versionTime = time(base);
        readFieldLabels(out, rows, user);
        Map<String, JsonObject> desktopLayouts = fieldsOnly ? activeLayouts(rows, base, "0") : Collections.emptyMap();
        Map<String, JsonObject> mobileLayouts = fieldsOnly ? activeLayouts(rows, base, "2") : Collections.emptyMap();

        for (JsonObject row : rows.getOrDefault("workflow_nodebase", Collections.emptyList())) {
            String id = value(row, "id");
            Snapshot.Node node = out.node(id, value(row, "nodename"));
            if (!fieldsOnly) out.put(node, "node", "base", clean(row));
        }
        for (Map.Entry<String, List<JsonObject>> table : rows.entrySet()) {
            String name = table.getKey();
            if (fieldsOnly && name.equals("workflow_flownode")) continue;
            if (Arrays.asList("workflow_base", "workflow_nodebase", "workflow_versionnoderelation",
                    "workflow_fieldlable", "htmllabelindex", "htmllabelinfo").contains(name)) continue;
            List<JsonObject> sorted = new ArrayList<>(table.getValue());
            sorted.sort(Comparator.comparing(row -> value(row, "nodeid") + "/" + value(row, "id", "fieldid", "formulakey")));
            for (JsonObject row : sorted) {
                String id = value(row, "id");
                if (name.equals("workflow_billfield") || name.startsWith("workflow_formdict")) {
                    out.put(null, "field", id.isEmpty() ? value(row, "fieldname") : id, clean(row));
                    continue;
                }
                String nodeId = value(row, "nodeid");
                if ((nodeId.isEmpty() || "0".equals(nodeId)) && (name.contains("formula") || name.contains("datainput"))) {
                    nodeId = "";
                }
                if (!selected.isEmpty() && !selected.contains(nodeId)) continue;
                Snapshot.Node node = nodeId.isEmpty() ? null : out.node(nodeId, "");
                String field = value(row, "fieldid");
                String content = value(row, "attrcontent", "fieldsql");
                if (name.equals("workflow_nodehtmllayout") && node != null) {
                    layout(out, node, row, user, fieldsOnly,
                            row == desktopLayouts.get(nodeId) || row == mobileLayouts.get(nodeId));
                    continue;
                }
                if (name.equals("workflow_nodeform") || name.equals("workflow_nodefieldattr")
                        || name.equals("workflow_formfield") || name.equals("workflow_selectitem") || name.equals("workflow_modeview")) {
                    String key = field + "/" + name;
                    if (name.equals("workflow_selectitem")) key += "/" + value(row, "selectvalue", "id");
                    if (name.equals("workflow_nodefieldattr") && (content.toLowerCase(Locale.ROOT).contains("dofieldsql")
                            || !value(row, "fieldsql").isEmpty())) {
                        addSql(out, node, key, row, value(row, "fieldsql", "attrcontent"), "联动");
                    } else if (!content.isEmpty() && name.equals("workflow_nodefieldattr")) {
                        if (opaque(content)) {
                            out.failProperty(node, "formula", key, "解析失败：字段联动配置无法读取。");
                        } else {
                            addFormula(out, node, key, row, field, content);
                        }
                    }
                    JsonObject properties = clean(row);
                    if (name.equals("workflow_nodefieldattr")) {
                        properties.remove("attrcontent");
                        properties.remove("fieldsql");
                    }
                    out.put(node, "field", key, properties);
                } else if (name.contains("formula")) {
                    String expression = value(row, "formula", "formulatxt", "expression", "colformula", "rowformula");
                    addFormula(out, node, value(row, "formulakey", "id", "destfield", "name"), row,
                            value(row, "fieldid", "destfield", "destcell"), expression);
                } else if (name.contains("datainput") || name.startsWith("workflow_bdf_") || name.startsWith("workflow_browdef")) {
                    String key = name + "/" + (id.isEmpty() ? field : id);
                    String type = name.contains("datainput") ? "数据来源" : "查询";
                    addSql(out, node, key, row, value(row, "sql", "sqlstr", "sqlcontent", "whereclause", "conditions"), type);
                } else {
                    String key = name.equals("workflow_flownode") ? "workflow" : name + "/" + id;
                    out.put(node, "node", key, clean(row));
                    row.entrySet().stream().filter(e -> e.getKey().toLowerCase(Locale.ROOT).contains("sql")
                            && e.getValue().isJsonPrimitive() && !e.getValue().getAsString().trim().isEmpty())
                        .forEach(e -> addSql(out, node, key + "/" + e.getKey(), new JsonObject(), e.getValue().getAsString(), "查询"));
                }
            }
        }
        for (JsonObject row : rows.getOrDefault("workflow_versionnoderelation", Collections.emptyList())) {
            String parent = value(row, "parentnodeid");
            if (!parent.isEmpty() && !"0".equals(parent) && !"-1".equals(parent)) out.nodeLineage.put(value(row, "nodeid"), parent);
        }
        for (Snapshot.Node node : out.nodes) node.matchId = out.nodeLineage.getOrDefault(node.id, node.id);
        return out;
    }

    static Set<String> designerNodes(Map<String, List<JsonObject>> rows) {
        Set<String> nodes = new HashSet<>();
        for (JsonObject row : rows.getOrDefault("workflow_flownode", Collections.emptyList())) {
            if ("2".equals(value(row, "ismode"))) nodes.add(value(row, "nodeid"));
        }
        return nodes;
    }

    static Map<String, JsonObject> activeLayouts(Map<String, List<JsonObject>> rows, JsonObject base, String type) {
        Set<String> designerNodes = designerNodes(rows);
        Map<String, JsonObject> layouts = new HashMap<>();
        for (JsonObject row : rows.getOrDefault("workflow_nodehtmllayout", Collections.emptyList())) {
            String nodeId = value(row, "nodeid");
            if (!designerNodes.contains(nodeId) || !type.equals(value(row, "type")) || !"1".equals(value(row, "isactive"))
                    || !value(base, "formid").equals(value(row, "formid"))
                    || !value(base, "isbill").equals(value(row, "isbill"))) continue;
            layouts.merge(nodeId, row, (previous, current) -> Util.getIntValue(value(current, "id"))
                    > Util.getIntValue(value(previous, "id")) ? current : previous);
        }
        return layouts;
    }

    private static void readSharedLayout(Snapshot out, Map<String, List<JsonObject>> tables,
                                         Map<String, List<JsonObject>> shared, JsonObject base, User user, boolean fieldsOnly, String type) {
        boolean desktop = "0".equals(type);
        Set<String> designerNodes = designerNodes(tables);
        Map<String, JsonObject> active = fieldsOnly ? Collections.emptyMap() : activeLayouts(tables, base, type);
        List<Snapshot.Node> targets = new ArrayList<>();
        for (Snapshot.Node node : out.nodes) {
            Snapshot.PlatformLayout layout = desktop ? node.desktopLayout : node.mobileLayout;
            if (designerNodes.contains(node.id) && layout == null && !active.containsKey(node.id)) targets.add(node);
        }
        if (targets.isEmpty()) return;
        List<JsonObject> rows = shared.getOrDefault("shared" + type, Collections.emptyList());
        if (rows.isEmpty()) return;
        JsonObject row = rows.get(0);
        String key = type + "/" + value(row, "viewtype") + "/active";
        String data = readDesign(out, targets.get(0), key, row, user);
        Map<String, Integer> fields = null;
        JsonObject document = null;
        if (!data.isEmpty()) {
            try {
                document = designDocument(TemplateReader.designJson(data));
                if (fieldsOnly) fields = LayoutVisibility.designFields(document);
            } catch (IOException invalid) {
                out.warn("PARSE_FAILED", targets.get(0).id, key,
                        desktop ? "解析失败：继承的 PC 端布局无法读取。" : "解析失败：继承的 EM端布局无法读取。");
            }
        }
        Snapshot.PlatformLayout layout = fieldsOnly ? platformLayout(row, fields, true) : null;
        if (desktop) {
            for (Snapshot.Node node : targets) node.desktopLayout = layout;
            return;
        }
        String id = value(row, "id");
        List<JsonObject> formulas = shared.getOrDefault("sharedFormulas", Collections.emptyList());
        for (Snapshot.Node node : targets) {
            node.mobileLayout = layout;
            if (!fieldsOnly) node.inheritedLayoutKeys.put(id, key);
            if (document != null) addDesignFormulas(out, node, key, document, id);
            Set<String> nodeFormulaKeys = new HashSet<>();
            for (Snapshot.Item item : node.properties.values()) {
                if ("formula".equals(item.type) && id.equals(value(item.value, "layoutid"))) nodeFormulaKeys.add(item.id);
            }
            for (JsonObject formula : formulas) {
                String formulaKey = value(formula, "formulakey", "id", "destfield", "name");
                if (nodeFormulaKeys.contains(formulaKey)) continue;
                addFormula(out, node, formulaKey, inheritedFormula(formula, id),
                        value(formula, "fieldid", "destfield", "destcell"),
                        value(formula, "formula", "formulatxt", "expression", "colformula", "rowformula"));
            }
        }
    }

    private static void readFieldLabels(Snapshot out, Map<String, List<JsonObject>> tables, User user) {
        String chinese = Integer.toString(SIMPLIFIED_CHINESE);
        Map<String, String> labels = new HashMap<>();
        if (user == null) {
            for (JsonObject row : tables.getOrDefault("htmllabelindex", Collections.emptyList())) {
                addFieldLabel(labels, value(row, "id"), value(row, "indexdesc"), false);
            }
            for (JsonObject row : tables.getOrDefault("htmllabelinfo", Collections.emptyList())) {
                addFieldLabel(labels, value(row, "indexid"), value(row, "labelname"), chinese.equals(value(row, "languageid")));
            }
        }
        for (JsonObject row : tables.getOrDefault("workflow_billfield", Collections.emptyList())) {
            String labelId = value(row, "fieldlabel").trim();
            String name = labelId;
            if (labelId.matches("-?\\d+")) {
                name = user == null ? labels.getOrDefault(labelId, "")
                        : SystemEnv.getHtmlLabelName(Util.getIntValue(labelId), SIMPLIFIED_CHINESE);
                if (labelId.equals(name)) name = "";
            }
            addFieldLabel(out.fieldLabels, value(row, "id"), name, false);
            addFieldLabel(out.fieldLabels, value(row, "fieldname"), name, false);
        }
        List<JsonObject> formLabels = new ArrayList<>(tables.getOrDefault("workflow_fieldlable", Collections.emptyList()));
        formLabels.sort(Comparator.comparing(row -> !"1".equals(value(row, "isdefault"))));
        for (JsonObject row : formLabels) {
            addFieldLabel(out.fieldLabels, value(row, "fieldid"), value(row, "fieldlable"), chinese.equals(value(row, "langurageid")));
        }
        for (String table : Arrays.asList("workflow_formdict", "workflow_formdictdetail")) {
            for (JsonObject row : tables.getOrDefault(table, Collections.emptyList())) {
                String name = out.fieldLabels.get(value(row, "id"));
                addFieldLabel(out.fieldLabels, value(row, "fieldname"), name, false);
            }
        }
    }

    private static void addFieldLabel(Map<String, String> labels, String id, String name, boolean preferred) {
        String key = id.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty() || name == null || name.trim().isEmpty()) return;
        if (preferred) labels.put(key, name.trim());
        else labels.putIfAbsent(key, name.trim());
    }

    private static void addFormula(Snapshot out, Snapshot.Node node, String key, JsonObject row, String field, String expression) {
        if (key.isEmpty()) key = field;
        if (opaque(expression)) {
            out.failProperty(node, "formula", key, "解析失败：公式为不可读内容。");
            return;
        }
        JsonObject item = clean(row);
        item.addProperty("fieldId", field);
        item.addProperty("expression", expression);
        String type = value(row, "formulatype", "type");
        item.addProperty("formulaType", type.isEmpty()
                ? (value(row, "name", "formuladesc").contains("校验") ? "校验" : "计算") : type);
        out.put(node, "formula", key, item);
    }

    private static void addSql(Snapshot out, Snapshot.Node node, String key, JsonObject row, String expression, String type) {
        if (opaque(expression)) {
            out.failProperty(node, "sql", key, "解析失败：SQL 为不可读内容。");
            return;
        }
        JsonObject item = clean(row);
        item.addProperty("sqlType", type);
        item.addProperty("sql", expression);
        out.put(node, "sql", key, item);
    }

    private static void layout(Snapshot out, Snapshot.Node node, JsonObject row, User user,
                               boolean fieldsOnly, boolean activePlatform) {
        String id = value(row, "id");
        String name = value(row, "layoutname");
        String type = value(row, "type");
        String view = value(row, "viewtype");
        String key = type + "/" + view + "/" + name;
        if ("1".equals(value(row, "isactive"))) key = type + "/" + view + "/active";
        if (node.layoutIds.containsKey(key)) key += "/" + id;
        // 公式表按布局 ID 关联。单独保留它，避免跨版本的 ID 变化计入属性差异。
        node.layoutIds.put(key, id);

        String design = readDesign(out, node, key, row, user);
        JsonObject props = fieldsOnly ? null : Snapshot.copyExcept(clean(row), "datajson", "pluginjson", "scripts",
                "scriptstr", "stylestr", "initscripts", "html", "htmlcontent", "htmlstr", "wfformhtml", "opertime",
                "operuser", "syspath");
        boolean keepDesign = user == null && !opaque(value(row, "datajson"));
        Map<String, Integer> fields = designProperties(out, node, key, design, keepDesign ? props : null, fieldsOnly,
                !fieldsOnly && E9LayoutFieldSync.supported(row));
        if (!fieldsOnly && fields != null) {
            node.syncLayouts.add(key);
            node.designFields.put(key, fields);
        }
        if (fields != null) LayoutVisibility.put(out, node, key, fields);
        // 一览表直接读取设计器配置，跳过整份 HTML 的转换和传输。
        if (fieldsOnly) {
            if (activePlatform) {
                Snapshot.PlatformLayout active = platformLayout(row, fields, false);
                if ("0".equals(type)) node.desktopLayout = active;
                else node.mobileLayout = active;
            }
            return;
        }
        out.put(node, "node", "layout/" + key, props);
        String html = value(row, "html", "htmlcontent", "htmlstr", "wfformhtml");
        if ((html.isEmpty() || opaque(html)) && user != null) {
            try {
                html = render(out, node, row, user, design);
            } catch (RuntimeException error) {
                LOG.error("checkhtmldiff: layout " + id, error);
            }
        }
        if (html != null && !html.trim().isEmpty() && !opaque(html)) {
            node.html.put(key, html);
            if (fields == null) LayoutVisibility.readHtml(out, node, key, html);
            return;
        }
        node.unreadableHtml.add(key);
        out.warn("PARSE_FAILED", node.id, key,
                user == null ? "解析失败：导出文件未提供可读 HTML，设计器布局需要在 E9 中转换。"
                        : "解析失败：E9 未能将此布局转换为 HTML。");
    }

    private static Snapshot.PlatformLayout platformLayout(JsonObject row, Map<String, Integer> fields, boolean inherited) {
        boolean designReadable = fields != null;
        String path = value(row, "syspath");
        if (fields == null && !"2".equals(value(row, "version")) && !path.isEmpty()) {
            String html = new WFNodeFieldManager().readHtmlFile(path);
            if (html != null && !html.trim().isEmpty()) fields = LayoutVisibility.htmlFields(html);
        }
        return new Snapshot.PlatformLayout(fields, designReadable, !inherited && designReadable && E9LayoutFieldSync.supported(row),
                E9ScriptBlock.read(row, inherited));
    }

    private static ParseExcelLayout converter(Snapshot out, Snapshot.Node node, JsonObject row, User user) {
        HashMap<String, String> args = new HashMap<>();
        args.put("wfid", out.snapshotId);
        args.put("nodeid", node.id);
        args.put("formid", value(row, "formid"));
        args.put("isbill", value(row, "isbill"));
        args.put("modeid", value(row, "id"));
        args.put("type", value(row, "type"));
        args.put("languageid", Integer.toString(user == null ? SIMPLIFIED_CHINESE : user.getLanguage()));
        args.put("requestid", "0");
        return new ParseExcelLayout(args);
    }

    private static String readDesign(Snapshot out, Snapshot.Node node, String key, JsonObject row, User user) {
        String data = value(row, "datajson");
        if (!opaque(data)) return data;
        try {
            data = converter(out, node, row, user).decodeStr(data.trim());
            if (data != null && !data.trim().isEmpty()) return data;
        } catch (RuntimeException invalid) {
            // 继续处理独立保存的 HTML。
        }
        out.warn("PARSE_FAILED", node.id, key, "解析失败：设计器布局无法解码。");
        return "";
    }

    private static String render(Snapshot out, Snapshot.Node node, JsonObject row, User user, String data) {
        String path = value(row, "syspath");
        if (data.trim().isEmpty()) {
            if (path.isEmpty()) return "";
            return new WFNodeFieldManager().readHtmlFile(path);
        }
        ParseExcelLayout converter = converter(out, node, row, user);
        String styles = value(row, "stylestr");
        if (opaque(styles)) {
            styles = converter.decodeStr(styles.trim());
            if (styles.isEmpty()) {
                String id = value(row, "id");
                String key = node.layoutIds.entrySet().stream().filter(entry -> id.equals(entry.getValue()))
                        .map(Map.Entry::getKey).findFirst().orElse(id);
                out.warn("PARSE_FAILED", node.id, key, "解析失败：布局样式无法解码。");
            }
        }
        converter.setFullparse(true);
        converter.analyzeLayout(data, value(row, "scripts"));
        if (converter.getTempHtml().length() == 0) return "";
        StringBuilder html = new StringBuilder();
        if (converter.getTempCss().length() > 0) html.append("<style>\n").append(converter.getTempCss()).append("\n</style>\n");
        if (!styles.isEmpty()) html.append("<style>\n").append(styles).append("\n</style>\n");
        html.append(converter.getTempHtml());
        if (converter.getTempScript().length() > 0) html.append("\n<script>\n").append(converter.getTempScript()).append("\n</script>");
        return html.toString();
    }

    private static JsonObject designDocument(JsonObject root) throws IOException {
        JsonElement design = root.get("eformdesign");
        if (design == null || !design.isJsonObject()) throw new IOException("unknown design format");
        return design.getAsJsonObject();
    }

    private static Map<String, Integer> designProperties(Snapshot out, Snapshot.Node node, String key, String data,
                                                         JsonObject properties, boolean fieldsOnly, boolean syncFields) {
        if (data.isEmpty()) return null;
        try {
            JsonObject root = TemplateReader.designJson(data);
            JsonObject document = designDocument(root);
            addDesignFormulas(out, node, key, document, "");
            if (properties != null) properties.add("design", root);
            JsonObject tables = E9LayoutFieldRemoval.tables(root);
            Set<String> layoutFields = E9LayoutFieldRemoval.fields(tables);
            node.layoutFields.addAll(layoutFields);
            if (syncFields) node.layoutFieldCells.put(key, E9LayoutFieldSync.fields(root));
            if (fieldsOnly && tables != null && (key.startsWith("0/") || key.startsWith("2/"))) {
                Map<String, Set<String>> platformRows = node.layoutRowFieldsByPlatform
                        .computeIfAbsent(key.substring(0, 1), unused -> new TreeMap<>());
                try {
                    Map<String, Set<String>> companions = E9LayoutRowRemoval.companions(tables);
                    for (String field : layoutFields) {
                        if (!platformRows.containsKey(field)) platformRows.put(field, new TreeSet<>());
                        Set<String> others = platformRows.get(field);
                        if (others != null) others.addAll(companions.get(field));
                    }
                } catch (RuntimeException invalid) {
                    // 能定位字段但无法确定同行字段时，只允许删除字段。
                    for (String field : layoutFields) platformRows.put(field, null);
                    out.warn("PARSE_FAILED", node.id, key, "解析失败：无法定位布局中的字段行。");
                }
            }
            return LayoutVisibility.designFields(document);
        } catch (IOException invalid) {
            out.warn("PARSE_FAILED", node.id, key, "解析失败：设计器布局中的配置无法读取。");
            return null;
        }
    }

    private static void addDesignFormulas(Snapshot out, Snapshot.Node node, String key, JsonObject document, String inheritedId) {
        JsonElement formulas = document.get("formula");
        if (formulas == null || !formulas.isJsonObject()) return;
        for (Map.Entry<String, JsonElement> entry : formulas.getAsJsonObject().entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject formula = entry.getValue().getAsJsonObject();
            addFormula(out, node, "layout/" + key + "/" + entry.getKey(),
                    inheritedId.isEmpty() ? formula : inheritedFormula(formula, inheritedId),
                    value(formula, "destfield"), value(formula, "srcformulatxt", "formulatxt"));
        }
    }

    private static JsonObject inheritedFormula(JsonObject row, String layoutId) {
        JsonObject formula = Snapshot.copyExcept(row);
        formula.addProperty("layoutid", layoutId);
        formula.addProperty("layouttype", "2");
        formula.addProperty("inheritedLayout", true);
        return formula;
    }

    static boolean opaque(String text) {
        String trimmed = text.trim();
        return (trimmed.length() % 32 == 0 && HEX.matcher(trimmed).matches())
                || trimmed.regionMatches(true, 0, "encrypted:", 0, 10);
    }

    private static JsonObject clean(JsonObject row) {
        return Snapshot.copyExcept(row, "id", "uuid", "nodeid", "workflowid", "formid", "billid");
    }

    private static String flowId(JsonObject row) {
        String active = value(row, "activeversionid");
        return active.isEmpty() || "0".equals(active) || "-1".equals(active) ? value(row, "id") : active;
    }
    private static String dbVersion(JsonObject row) {
        String number = version(row);
        return number.isEmpty() || "0".equals(number) ? "1" : number;
    }
    private static String version(JsonObject row) { return value(row, "version", "versionid"); }
    private static String time(JsonObject row) { return (value(row, "editdate") + " " + value(row, "edittime")).trim(); }

    private static JsonObject base(int id) {
        List<JsonObject> rows = query("select * from workflow_base where id=?", id);
        if (rows.isEmpty()) throw new IllegalArgumentException("E9 中找不到该流程或版本 ID。");
        return rows.get(0);
    }

    private static List<JsonObject> query(String sql, Object... params) {
        RecordSet rs = new RecordSet();
        if (!rs.executeQuery(sql, params)) throw new IllegalStateException("读取 E9 模板配置失败。");
        String[] columns = rs.getColumnName();
        List<JsonObject> rows = new ArrayList<>();
        while (rs.next()) {
            JsonObject row = new JsonObject();
            for (int i = 0; i < columns.length; i++) {
                String text = rs.getStringNoTrim(i + 1);
                row.addProperty(columns[i].toLowerCase(Locale.ROOT), text == null ? "" : text);
            }
            rows.add(row);
        }
        return rows;
    }
}
