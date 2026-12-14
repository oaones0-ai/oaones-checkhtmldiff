package com.customization.oaones.checkhtmldiff;

import com.google.gson.*;
import java.io.IOException;
import java.sql.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.TransactionIsolationLevel;
import weaver.conn.mybatis.MyBatisFactory;
import weaver.hrm.User;
import weaver.workflow.exceldesign.FormTemplateManager;
import weaver.workflow.exceldesign.ParseExcelLayout;
import static com.customization.oaones.checkhtmldiff.Snapshot.map;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

final class E9FieldSync {
    private static final String NODE_FORM = "workflow_nodeform";
    private static final String MODE_VIEW = "workflow_modeview";
    private static final String LINKAGE = "workflow_nodefieldattr";
    private static final String FORMULA = "workflow_formula_htmllayout";
    private static final String FORMULA_QUOTE = "workflow_formula_quote";
    private static final Pattern FUNCTION = Pattern.compile("([_a-zA-Z]+[_a-zA-Z0-9]*)\\(");
    private static final String LAYOUT = "workflow_nodehtmllayout";
    private static final String VISIBILITY = "layout_cell";
    private static final String PAIR = "pair";
    private static final Set<String> PAIR_FIELD_TABLES = new HashSet<>(Arrays.asList(NODE_FORM, MODE_VIEW, LINKAGE, VISIBILITY));
    private static final Map<String, List<String>> PAIR_NODE_COLUMNS = new LinkedHashMap<>();
    private static final String[] LAYOUT_CONTENT = {"datajson", "pluginjson", "scripts", "scriptstr", "stylestr",
            "initscripts", "html", "htmlcontent", "htmlstr", "wfformhtml", "cssfile", "htmlparsescheme", "version", "flowsignset"};
    static {
        PAIR_NODE_COLUMNS.put("base", Arrays.asList("nodename", "ecology_pinyin_search", "isreject", "isreopen", "passnum", "signtype"));
        PAIR_NODE_COLUMNS.put("workflow", Arrays.asList("nodetitle", "showdes", "printdes", "isformsignature",
                "formsignaturewidth", "formsignatureheight", "viewtypeall", "viewdescall", "showtype",
                "vtapprove", "vtrealize", "vtforward", "vtpostil", "vtrecipient", "vtreject", "vtsuperintend", "vtover",
                "vdcomments", "vddeptname", "vdoperator", "vddate", "vdtime", "drawbackflag", "rejectbackflag",
                "issignmustinput", "toexcel", "vsignupload", "vsigndoc", "vsignworkflow", "isfeedback", "isnullnotfeedback",
                "ishideinput", "ishidearea", "vmobilesource", "pdfprint"));
        PAIR_NODE_COLUMNS.put("workflow_flownodehtml", Collections.singletonList("colsperrow"));
        PAIR_NODE_COLUMNS.put("workflow_margin", Arrays.asList("top", "left", "bottom", "right"));
        PAIR_NODE_COLUMNS.put("workflow_nodeformgroup", Arrays.asList("isadd", "isedit", "isdelete", "ishidenull",
                "isdefault", "isneed", "isopensapmul", "defaultrows", "isprintserial", "allowscroll", "isopenpaging",
                "isorder", "ordertype", "orderindex", "mergefields", "mobileallowscroll", "mobilecardedit"));
        PAIR_NODE_COLUMNS.put("workflow_nodelink", Arrays.asList("linkname", "nodepasstime", "nodepasshour",
                "nodepassminute", "ismustpass", "tipsinfo", "processoropinion", "condition", "conditioncn", "rulerelationship"));
        PAIR_NODE_COLUMNS.put("layout", Arrays.asList("layoutname", "viewdesc", "flowsignset"));
    }
    private static final List<String> TYPES = Arrays.asList("field", "formula", "sql", "script");
    private static final Set<String> SCOPE_COLUMNS = new HashSet<>(Arrays.asList("id", "uuid", "nodeid", "formid", "isbill", "workflowid"));
    private static final Pattern CELL = Pattern.compile("(?i)(main|tab_\\d+|detail_\\d+)[.!](?:formula)?([a-z]+\\d+)(?:_\\d+)?");
    private static final Pattern CELL_REFERENCE = Pattern.compile("(?i)\\b(?:main|tab_\\d+|detail_\\d+)[.!](?:formula)?[a-z]+\\d+\\b");
    private static final List<String> FORMULA_LAYOUT_TYPES = Arrays.asList("0", "1", "2");
    private static final List<String> FORMULA_DELETE_PLATFORMS = Arrays.asList("0", "2", "other");
    private static final List<String> FORMULA_SCOPE_COLUMNS = Arrays.asList("layoutid", "layouttype");
    private static final Pattern FIELD = Pattern.compile("(?i)\\$?field_?(-?\\d+)(?:_\\d+)?\\$?");
    private static final Pattern QUALIFIED_FIELD = Pattern.compile("(?i)(?:\\$?\\[)?(?:main|detail_\\d+|sys)\\.([\\w-]+)(?:\\]\\$?)?");
    private static final Pattern PLACEHOLDER = Pattern.compile("(?i)\\$\\{(?:field[.:])?([\\w-]+)\\}");
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    private E9FieldSync() {}

    static Map<String, Object> sync(int flow, String body, User user) {
        Selection selection = readSelection(body, Selection.class);
        if (selection == null || !TYPES.contains(selection.type)
                || !Arrays.asList("add", "overwrite").contains(selection.mode)
                || selection.sources == null || selection.sources.isEmpty() || selection.targets == null || selection.targets.isEmpty()) {
            throw invalid("请选择有效的来源配置、目标节点和同步方式。");
        }
        if ((long) selection.sources.size() * selection.targets.size() > 20000) {
            throw invalid("本次同步的配置和节点组合超过 20000 项，请分批提交。");
        }
        return inTransaction(db -> {
            List<NodeRef> refs = new ArrayList<>(selection.sources);
            refs.addAll(selection.targets);
            NodeRevisions.verify(db, true, selection.revisions, refs);
            return apply(db, flow, selection, user);
        });
    }

    static Map<String, Object> syncPair(int flow, String body, User user) {
        PairSelection selection = readSelection(body, PairSelection.class);
        if (selection == null || selection.source == null || selection.target == null
                || selection.items == null || selection.items.isEmpty() || selection.items.size() > 20000) {
            throw invalid("请选择两个不同的节点及 1 至 20000 项同步配置。");
        }
        return inTransaction(db -> {
            NodeRevisions.verify(db, false, selection.revisions, Arrays.asList(selection.source, selection.target));
            return applyPair(db, flow, selection, user);
        });
    }

    static Map<String, Object> pairItem(String type, String id, JsonObject row) {
        String[] parts = id.split("/", 3);
        switch (type) {
            case "field":
                if (parts.length < 2 || !parts[0].matches("-?[1-9]\\d*") || !PAIR_FIELD_TABLES.contains(parts[1])) return null;
                break;
            case "sql":
                if (!id.endsWith("/" + LINKAGE)) return null;
                break;
            case "formula":
                break;
            case "node":
                List<String> columns = PAIR_NODE_COLUMNS.get(parts[0]);
                if (columns == null || columns.stream().noneMatch(row::has)) return null;
                break;
            default:
                return null;
        }
        if (id.isEmpty()) return null;
        String layoutId = value(row, "layoutid");
        if ("formula".equals(type) && !id.startsWith("layout/") && !id.endsWith("/" + LINKAGE) && !layoutId.isEmpty()) {
            return map("type", type, "itemId", id, "layoutId", layoutId);
        }
        return map("type", type, "itemId", id);
    }

    static List<String> pairFields(String type, String id, JsonObject row) {
        String field = value(row, "fieldid", "destfield", "destcell");
        if (id.endsWith("/" + LINKAGE)) field = id.substring(0, id.indexOf('/'));
        Collection<String> fields = "formula".equals(type) ? formulaOwners(row, id, field) : Collections.singleton(field);
        return fields.stream().filter(owner -> owner.matches("-?[1-9][0-9]*")).collect(Collectors.toList());
    }

    static Map<String, Object> pairDeleteItem(Snapshot.Node node, Snapshot.Item item) {
        if (node == null || item == null || item.id.isEmpty()) return null;
        String id = item.id;
        String[] parts = id.split("/", 3);
        String layoutId = null;
        switch (item.type) {
            case "field":
                if (parts.length == 3 && VISIBILITY.equals(parts[1]) && node.layoutFieldCells.containsKey(parts[2])) {
                    layoutId = node.layoutIds.get(parts[2]);
                    if (layoutId == null) return null;
                } else if (parts.length != 2 || (!NODE_FORM.equals(parts[1]) && !MODE_VIEW.equals(parts[1]))) {
                    return null;
                }
                break;
            case "sql":
                if (parts.length != 2 || !LINKAGE.equals(parts[1])) return null;
                break;
            case "formula":
                if ("true".equals(value(item.value, "inheritedLayout"))) return null;
                if (id.startsWith("layout/")) {
                    int last = id.lastIndexOf('/');
                    if (last < 7) return null;
                    String layout = id.substring(7, last);
                    if (!node.layoutFieldCells.containsKey(layout)) return null;
                    layoutId = node.layoutIds.get(layout);
                    if (layoutId == null) return null;
                } else if (!id.endsWith("/" + LINKAGE)) {
                    layoutId = nullable(item.value, "layoutid");
                    if (layoutId != null && !Arrays.asList("", "0", "-1").contains(layoutId)
                            && !node.layoutIds.containsValue(layoutId)) return null;
                }
                break;
            default:
                return null;
        }
        return layoutId == null ? map("type", item.type, "itemId", id)
                : map("type", item.type, "itemId", id, "layoutId", layoutId);
    }

    static Map<String, Object> applyPair(Connection db, int flow, PairSelection selection, User user) throws SQLException {
        Map<String, NodeConfig> nodes = new HashMap<>();
        NodeConfig source = loadNode(db, flow, PAIR, selection.source, nodes, user, false, true);
        NodeConfig target = loadNode(db, flow, PAIR, selection.target, nodes, user);
        if (source.id == target.id) throw invalid("请选择两个不同的节点。");
        if (source.form.isEmpty() || !source.form.equals(target.form) || !source.bill.equals(target.bill)) {
            throw invalid("两个节点使用不同表单，无法同步配置。");
        }
        return new PairPlan(db, source, target).save(selection.items);
    }

    static Map<String, Object> delete(int flow, String body, User user) {
        Deletion selection = readSelection(body, Deletion.class);
        if (selection == null || selection.cells == null || selection.cells.isEmpty()) {
            throw invalid("请勾选要删除的节点配置。");
        }
        if ("field".equals(selection.type) || "formula".equals(selection.type)) {
            boolean row = "field".equals(selection.type) && "platformRow".equals(selection.mode);
            if (!row && !"platform".equals(selection.mode)) {
                throw invalid("请刷新页面，按端勾选要删除的配置。");
            }
        } else if (!"sql".equals(selection.type) || selection.mode != null) {
            throw invalid("删除类型或方式无效。");
        }
        if (selection.cells.size() > 20000) throw invalid("本次删除超过 20000 项，请分批提交。");
        return inTransaction(db -> {
            NodeRevisions.verify(db, true, selection.revisions, selection.cells);
            return applyDeletion(db, flow, selection, user);
        });
    }

    static Map<String, Object> deletePair(int flow, String body, User user) {
        PairDeletion selection = readSelection(body, PairDeletion.class);
        if (selection == null || selection.target == null || selection.items == null
                || selection.items.isEmpty() || selection.items.size() > 20000) {
            throw invalid("请选择一个有效节点及 1 至 20000 项待删除配置。");
        }
        return inTransaction(db -> {
            NodeRevisions.verify(db, false, selection.revisions, Collections.singletonList(selection.target));
            NodeConfig node = loadNode(db, flow, PAIR, selection.target, new HashMap<>(), user);
            return applyPairDeletion(db, node, selection.items, user);
        });
    }

    private static Map<String, Object> applyPairDeletion(Connection db, NodeConfig node, List<PairItem> items, User user) throws SQLException {
        Plan plan = new Plan(node);
        Map<Layout, Set<String>> layoutFields = new LinkedHashMap<>();
        Map<String, List<Config>> formulas = node.configs().stream()
                .filter(config -> FORMULA.equals(config.table) || LAYOUT.equals(config.table))
                .collect(Collectors.groupingBy(config -> config.key));
        Set<List<String>> unique = new HashSet<>();
        boolean nodeScoped = false;
        for (PairItem item : items) {
            if (item == null || item.type == null || item.itemId == null || item.itemId.isEmpty()
                    || !unique.add(Arrays.asList(item.type, item.itemId, item.layoutId))) {
                throw invalid("待删除配置标识无效或重复，请刷新对比结果。");
            }
            String id = item.itemId;
            String[] parts = id.split("/", 3);
            if ("htmlField".equals(item.type) || ("field".equals(item.type) && parts.length == 3 && VISIBILITY.equals(parts[1]))) {
                boolean html = "htmlField".equals(item.type);
                int separator = id.indexOf('/');
                Layout layout = node.layouts.get(item.layoutId);
                if (separator < 1 || layout == null || !layout.editableDesign()
                        || !layout.displayKey.equals(html ? id.substring(separator + 1) : parts[2])) {
                    throw deletionUnavailable(id);
                }
                String field = parts[0];
                if (html) {
                    if (!FORMULA_LAYOUT_TYPES.contains(layout.type) || !E9LayoutFieldRemoval.isFieldId(field)
                            || !layout.cells.containsKey(field)) throw deletionUnavailable(id);
                    layoutFields.computeIfAbsent(layout, unused -> new LinkedHashSet<>()).add(field);
                } else {
                    plan.clearVisibility(layout, field);
                }
            } else if (("formula".equals(item.type) || "sql".equals(item.type))
                    && parts.length == 2 && LINKAGE.equals(parts[1]) && item.layoutId == null) {
                Config config = deletionConfig(id, node.row(parts[0]), entry -> LINKAGE.equals(entry.table) && item.type.equals(entry.key));
                if (plan.attributes.containsKey(config)) throw deletionUnavailable(id);
                plan.clearLinkage(config);
                nodeScoped = true;
            } else if ("formula".equals(item.type) && !id.endsWith("/" + LINKAGE)) {
                Config config;
                if (id.startsWith("layout/")) {
                    Layout layout = node.layouts.get(item.layoutId);
                    String prefix = layout == null ? "" : "layout/" + layout.displayKey + "/";
                    if (layout == null || !layout.editableDesign() || !id.startsWith(prefix)) throw deletionUnavailable(id);
                    config = deletionConfig(id, formulas.getOrDefault(id.substring(prefix.length()), Collections.emptyList()),
                            entry -> LAYOUT.equals(entry.table) && entry.layout == layout);
                } else {
                    config = deletionConfig(id, formulas.getOrDefault(id, Collections.emptyList()), entry -> FORMULA.equals(entry.table)
                            && Objects.equals(item.layoutId, nullable(entry.row, "layoutid"))
                            && node.form.equals(value(entry.row, "formid")) && node.bill.equals(value(entry.row, "isbill")));
                }
                plan.remove.add(config);
            } else if ("field".equals(item.type) && parts.length == 2 && item.layoutId == null
                    && (NODE_FORM.equals(parts[1]) || MODE_VIEW.equals(parts[1]))) {
                plan.remove.add(deletionConfig(id, node.row(parts[0]), entry -> parts[1].equals(entry.table)));
                nodeScoped = true;
            } else {
                throw deletionUnavailable(id);
            }
        }
        if (nodeScoped) requireExclusiveNode(db, node);
        plan.save(db);
        for (Map.Entry<Layout, Set<String>> entry : layoutFields.entrySet()) {
            Layout layout = entry.getKey();
            removeLayoutFields(db, node, layout.type, entry.getValue(), null, false, user, layout.id);
        }
        return map("deleted", items.size(), "skipped", 0);
    }

    private static Config deletionConfig(String id, Collection<Config> configs, java.util.function.Predicate<Config> matches) {
        List<Config> found = configs.stream().filter(matches).limit(2).collect(Collectors.toList());
        if (found.size() != 1 || found.get(0).unreadable) throw deletionUnavailable(id);
        return found.get(0);
    }

    private static IllegalArgumentException deletionUnavailable(String id) {
        return invalid("无法唯一定位可删除的配置「" + id + "」，请刷新对比结果或在 E9 中核对配置。");
    }

    private static <T> T readSelection(String body, Class<T> type) {
        try {
            return body.length() > 1000000 ? null : JSON.fromJson(body, type);
        } catch (JsonParseException malformed) {
            return null;
        }
    }

    @FunctionalInterface
    private interface ConfigurationChange {
        Map<String, Object> apply(Connection db) throws SQLException;
    }

    private static Map<String, Object> inTransaction(ConfigurationChange change) {
        try (SqlSession session = MyBatisFactory.sqlSessionFactory.openSession(TransactionIsolationLevel.SERIALIZABLE)) {
            try {
                Map<String, Object> result = change.apply(session.getConnection());
                session.commit(true);
                return result;
            } catch (RuntimeException | SQLException | Error error) {
                session.rollback(true);
                throw error;
            }
        } catch (SQLException error) {
            throw new IllegalStateException("保存 E9 节点字段配置失败。", error);
        }
    }

    static Map<String, Object> apply(Connection db, int flow, Selection selection, User user) throws SQLException {
        if ("script".equals(selection.type)) return E9ScriptBlock.sync(db, flow, selection);
        if (selection.targetLayoutType != null) return syncFieldPlatforms(db, flow, selection, user);
        boolean layoutTargets = selection.targets.stream().anyMatch(ref -> ref != null && ref.layoutId != null);
        if ((layoutTargets && (!"formula".equals(selection.type)
                || selection.targets.stream().anyMatch(ref -> ref == null || ref.layoutId == null)))
                || (selection.sourceLayoutType != null && (!layoutTargets
                || !Arrays.asList("0", "2").contains(selection.sourceLayoutType)))) {
            throw invalid("请选择有效的公式来源端和目标模板。");
        }
        Map<String, NodeConfig> nodes = new HashMap<>();
        Set<String> rowIds = new HashSet<>();
        Map<String, List<Config>> sources = new LinkedHashMap<>();
        Map<String, NodeConfig> sourceNodes = new HashMap<>();
        Map<String, List<Layout>> sourceFieldLayouts = new HashMap<>();
        Map<String, Optional<Layout>> sharedLayouts = new HashMap<>();
        for (Cell source : selection.sources) {
            if (source == null || source.rowId == null || source.rowId.trim().isEmpty() || !rowIds.add(source.rowId)) {
                throw invalid("每一行配置只能选择一个来源。");
            }
            NodeConfig node = loadNode(db, flow, selection.type, source, nodes, user, false,
                    layoutTargets && !"0".equals(selection.sourceLayoutType));
            sourceNodes.put(source.rowId, node);
            if (source.platforms != null) {
                if (!"field".equals(selection.type) || source.platforms.isEmpty()
                        || !Arrays.asList("0", "2").containsAll(source.platforms)) {
                    throw invalid("请选择有效的字段来源端。");
                }
                List<Layout> layouts = new ArrayList<>();
                for (String platform : Arrays.asList("0", "2")) {
                    if (!source.platforms.contains(platform)) continue;
                    Layout layout = activeFieldLayout(node, platform);
                    if (layout == null) {
                        String key = node.key + "/" + platform;
                        Optional<Layout> shared = sharedLayouts.get(key);
                        if (shared == null) {
                            shared = Optional.ofNullable(loadInheritedLayout(db, node, user, platform, true));
                            sharedLayouts.put(key, shared);
                        }
                        layout = shared.orElse(null);
                    }
                    if (layout == null || !layout.cells.containsKey(source.rowId)) {
                        throw invalid("来源节点 " + node.id + " 的" + platformName(platform) + "布局中无法定位字段 "
                                + source.rowId + "，请刷新后重试。");
                    }
                    layouts.add(layout);
                }
                sourceFieldLayouts.put(source.rowId, layouts);
            }
            List<Config> configs = node.row(source.rowId).stream().filter(config -> !LINKAGE.equals(config.table)
                    || "field".equals(selection.type) || selection.type.equals(config.key))
                    .filter(config -> source.platforms == null || !VISIBILITY.equals(config.table))
                    .collect(Collectors.toList());
            if ((configs.isEmpty() && source.platforms == null)
                    || (!layoutTargets && configs.stream().anyMatch(config -> config.unreadable))) {
                throw invalid("来源节点 " + node.id + " 的配置已变化或无法读取，请刷新后重试。");
            }
            sources.put(source.rowId, configs);
        }
        Set<String> targetKeys = new HashSet<>();
        int updated = 0, skipped = 0;
        boolean overwrite = "overwrite".equals(selection.mode);
        List<Plan> plans = new ArrayList<>();
        for (NodeRef ref : selection.targets) {
            NodeConfig target = loadNode(db, flow, selection.type, ref, nodes, user);
            Layout destination = null;
            if (layoutTargets && !"0".equals(ref.layoutId)) {
                destination = target.layouts.get(ref.layoutId);
                if (destination == null || destination.inherited || !FORMULA_LAYOUT_TYPES.contains(destination.type)) {
                    throw invalid("目标模板不属于所选节点，或模板已不可用。");
                }
            }
            String targetKey = layoutTargets ? target.key + "/" + ref.layoutId : target.key;
            if (!targetKeys.add(targetKey)) throw invalid(layoutTargets ? "目标模板重复。" : "目标节点重复。");
            Map<String, List<Config>> incoming = new LinkedHashMap<>();
            for (Map.Entry<String, List<Config>> entry : sources.entrySet()) {
                List<Config> configs = entry.getValue();
                NodeConfig source = sourceNodes.get(entry.getKey());
                if (layoutTargets) configs = selectFormulaSources(configs, destination, selection.sourceLayoutType);
                if ((configs.isEmpty() && !sourceFieldLayouts.containsKey(entry.getKey())) || (destination == null && source.id == target.id)
                        || (destination != null && configs.get(0).layout == destination)) {
                    skipped++;
                    continue;
                }
                if (configs.stream().anyMatch(config -> config.unreadable)) {
                    throw invalid("来源节点 " + source.id + " 的公式已变化或无法读取，请刷新后重试。");
                }
                if (!source.form.equals(target.form) || !source.bill.equals(target.bill)) {
                    throw invalid("节点 " + source.id + " 和节点 " + target.id + " 使用不同表单，无法对应字段配置。");
                }
                incoming.put(entry.getKey(), configs);
            }
            Plan plan = new Plan(target, incoming, selection.type, overwrite, layoutTargets, destination);
            for (String field : incoming.keySet()) {
                for (Layout from : sourceFieldLayouts.getOrDefault(field, Collections.emptyList())) {
                    plan.copyFieldLayout(from, activeFieldLayout(target, from.type), field, overwrite);
                }
            }
            plans.add(plan);
            updated += plan.changed.size();
            skipped += incoming.size() - plan.changed.size();
        }
        for (Plan plan : plans) plan.save(db);
        return map("updated", updated, "skipped", skipped);
    }

    private static Map<String, Object> syncFieldPlatforms(Connection db, int flow, Selection selection, User user) throws SQLException {
        String fromType = selection.sourceLayoutType, toType = selection.targetLayoutType;
        if (!"field".equals(selection.type) || !"overwrite".equals(selection.mode)
                || !Arrays.asList("0", "2").contains(fromType) || !Arrays.asList("0", "2").contains(toType)
                || fromType.equals(toType) || selection.targets.size() != 1) {
            throw invalid("请选择不同的 PC 端和 EM端布局。");
        }
        NodeRef ref = selection.targets.get(0);
        if (ref == null || ref.layoutId != null) throw invalid("请选择有效的目标节点。");
        NodeConfig node = loadNode(db, flow, "field", ref, new HashMap<>(), user);
        if (query(db, "select nodeid from workflow_flownode where workflowid=? and nodeid=? and ismode=2",
                node.version, node.id).isEmpty()) throw invalid("所选节点未使用 Excel 设计器布局。");
        Layout source = activeFieldLayout(node, fromType), target = activeFieldLayout(node, toType);
        if (source == null) source = loadInheritedLayout(db, node, user, fromType);
        if (source == null || target == null || !target.editableDesign()) {
            throw invalid("来源布局不可读取，或目标端缺少节点自有的 Excel 设计器布局。");
        }
        Plan plan = new Plan(node);
        Set<String> fields = new HashSet<>();
        int updated = 0;
        for (Cell cell : selection.sources) {
            if (cell == null || cell.layoutId != null || positiveId(cell.versionId) != node.version
                    || positiveId(cell.nodeId) != node.id || cell.rowId == null || !fields.add(cell.rowId)) {
                throw invalid("请在同一节点内勾选不同字段进行端间同步。");
            }
            if (!source.cells.containsKey(cell.rowId) || !target.cells.containsKey(cell.rowId)) {
                throw invalid("字段「" + cell.rowId + "」在两端布局中无法定位，请刷新后重试。");
            }
            List<JsonObject> fromCells = source.cells.get(cell.rowId), toCells = target.cells.get(cell.rowId);
            if (fromCells.stream().map(fieldCell -> "y".equalsIgnoreCase(hide(fieldCell))).distinct().count() > 1
                    && !source.cellPositions(fromCells).equals(target.cellPositions(toCells))) {
                throw invalid("字段「" + cell.rowId + "」包含部分隐藏单元格，两端位置无法一一对应。");
            }
            if (plan.copyVisibility(source, target, cell.rowId, true)) updated++;
        }
        plan.save(db);
        return map("updated", updated, "skipped", fields.size() - updated);
    }

    private static Layout activeFieldLayout(NodeConfig node, String type) {
        return node.layouts.values().stream().filter(layout -> layout.active && type.equals(layout.type)
                && node.form.equals(value(layout.row, "formid")) && node.bill.equals(value(layout.row, "isbill")))
                .max(Comparator.comparingInt(layout -> positiveId(layout.id))).orElse(null);
    }

    private static String platformName(String type) {
        return "0".equals(type) ? " PC 端" : " EM 端";
    }

    private static List<Config> selectFormulaSources(List<Config> configs, Layout destination, String sourceType) {
        if (destination == null) {
            return configs.stream().filter(config -> config.layout == null).collect(Collectors.toList());
        }
        List<Config> candidates = configs.stream().filter(config -> config.layout != null
                && FORMULA_LAYOUT_TYPES.contains(config.layout.type)
                && ("1".equals(destination.type) == "1".equals(config.layout.type))
                && (sourceType == null || sourceType.equals(config.layout.type))).collect(Collectors.toList());
        List<Config> exact = candidates.stream().filter(config -> destination.key.equals(config.layout.key)).collect(Collectors.toList());
        if (!exact.isEmpty()) return uniqueFormulaLayout(exact, destination);
        List<Config> platform = candidates.stream().filter(config -> destination.type.equals(config.layout.type)).collect(Collectors.toList());
        if (!platform.isEmpty()) candidates = platform;
        List<Config> view = candidates.stream().filter(config -> destination.view.equals(config.layout.view)).collect(Collectors.toList());
        return uniqueFormulaLayout(view.isEmpty() ? candidates : view, destination);
    }

    private static List<Config> uniqueFormulaLayout(List<Config> configs, Layout destination) {
        if (configs.stream().map(config -> config.layout).distinct().limit(2).count() > 1) {
            throw invalid("目标模板 " + destination.id + " 对应多个来源布局，请核对所选节点和来源端的公式。");
        }
        return configs;
    }

    private static Map<String, Object> applyDeletion(Connection db, int flow, Deletion selection, User user) throws SQLException {
        Map<String, NodeConfig> nodes = new HashMap<>();
        Map<NodeConfig, Map<String, Set<String>>> selections = new LinkedHashMap<>();
        Map<String, Map<String, Set<String>>> expectedRows = new LinkedHashMap<>();
        boolean wholeRow = "platformRow".equals(selection.mode);
        boolean fieldDeletion = "field".equals(selection.type);
        boolean formulaDeletion = "formula".equals(selection.type);
        for (Cell cell : selection.cells) {
            if (cell == null || cell.rowId == null || cell.rowId.trim().isEmpty()) {
                throw invalid("请勾选有效的节点配置。");
            }
            String platform = fieldDeletion || formulaDeletion ? cell.platform : "";
            if (fieldDeletion && !"0".equals(platform) && !"2".equals(platform)) {
                throw invalid("请选择要删除字段的 PC 端或 EM端。");
            }
            if (formulaDeletion && !FORMULA_DELETE_PLATFORMS.contains(platform)) {
                throw invalid("请选择有效的公式端别。");
            }
            NodeConfig node = loadNode(db, flow, selection.type, cell, nodes, user, fieldDeletion);
            Set<String> rows = selections.computeIfAbsent(node, unused -> new LinkedHashMap<>())
                    .computeIfAbsent(platform, unused -> new LinkedHashSet<>());
            if (!rows.add(cell.rowId)) throw invalid("待删除的节点配置重复。");
            if (wholeRow) {
                if (cell.rowFields == null) throw invalid("请刷新后重新选择要删除的布局行。");
                expectedRows.computeIfAbsent(node.key + "/" + platform, unused -> new LinkedHashMap<>())
                        .put(cell.rowId, cell.rowFields);
            }
        }
        if (fieldDeletion) {
            int fields = 0, rows = 0;
            for (Map.Entry<NodeConfig, Map<String, Set<String>>> entry : selections.entrySet()) {
                NodeConfig node = entry.getKey();
                for (Map.Entry<String, Set<String>> platform : entry.getValue().entrySet()) {
                    LayoutDeletion count = removeLayoutFields(db, node, platform.getKey(), platform.getValue(),
                            expectedRows.get(node.key + "/" + platform.getKey()), selection.sharedRowConfirmed, user, null);
                    fields += count.fields;
                    rows += count.rows;
                }
            }
            return wholeRow ? map("deleted", fields, "deletedRows", rows, "skipped", 0)
                    : map("deleted", fields, "skipped", 0);
        }
        List<Plan> plans = new ArrayList<>();
        int deleted = 0;
        for (Map.Entry<NodeConfig, Map<String, Set<String>>> entry : selections.entrySet()) {
            Plan plan = new Plan(entry.getKey());
            for (Map.Entry<String, Set<String>> rows : entry.getValue().entrySet()) {
                deleted += plan.deleteRows(rows.getValue(), selection.type, rows.getKey());
            }
            plans.add(plan);
        }
        for (Plan plan : plans) plan.save(db);
        return map("deleted", deleted, "skipped", selection.cells.size() - deleted);
    }

    private static LayoutDeletion removeLayoutFields(Connection db, NodeConfig node, String platform, Set<String> selected,
            Map<String, Set<String>> expectedRows, boolean sharedRowConfirmed, User user, String layoutId) throws SQLException {
        if (selected.stream().anyMatch(field -> !E9LayoutFieldRemoval.isFieldId(field))) {
            throw invalid("节点 " + node.id + " 仅支持从布局删除普通表单字段。");
        }
        requireExclusiveNode(db, node);
        List<JsonObject> flowNodes = query(db, "select ismode from workflow_flownode where workflowid=? and nodeid=?",
                node.version, node.id);
        if (flowNodes.size() != 1 || !"2".equals(value(flowNodes.get(0), "ismode"))) {
            throw invalid("节点 " + node.id + " 未使用可编辑的 E9 Excel 表单布局。");
        }
        List<JsonObject> layouts = query(db, "select * from " + LAYOUT + " where workflowid=? and nodeid=? and type=?",
                node.version, node.id, platform);
        boolean activeLayout = false;
        Set<String> removed = new LinkedHashSet<>();
        Set<String> labels = new LinkedHashSet<>();
        List<RemovalLayout> prepared = new ArrayList<>();
        for (JsonObject row : layouts) {
            if (!node.form.equals(value(row, "formid")) || !node.bill.equals(value(row, "isbill"))) {
                throw invalid("节点 " + node.id + " 的布局归属和流程表单不一致，无法安全删除。");
            }
            String view = value(row, "viewtype");
            if ("1".equals(value(row, "isactive")) && (view.isEmpty() || "all".equals(view))) activeLayout = true;
            if (layoutId != null && !layoutId.equals(value(row, "id"))) continue;
            RemovalLayout layout = new RemovalLayout(node, row, user);
            layout.readDesign();
            prepared.add(layout);
        }
        Set<String> fields = new LinkedHashSet<>(selected);
        if (expectedRows != null) {
            Map<String, Set<String>> actualRows = new LinkedHashMap<>();
            for (RemovalLayout layout : prepared) layout.collectRowFields(selected, actualRows);
            if (!actualRows.equals(expectedRows)) throw invalid("节点 " + node.id + " 的布局行已变化，请刷新后重试。");
            if (!sharedRowConfirmed && actualRows.values().stream().anyMatch(others -> !others.isEmpty())) {
                throw invalid("行数据还有其他字段，确认删除整行数据？");
            }
            actualRows.values().forEach(fields::addAll);
            if (fields.stream().anyMatch(field -> !E9LayoutFieldRemoval.isFieldId(field))) {
                throw invalid("待删除行包含系统字段，无法安全删除。");
            }
        }
        String nodeFormulas = checkRemovalDependencies(db, node, platform, fields);
        for (RemovalLayout layout : prepared) {
            removed.addAll(layout.prepare(fields, labels, false, nodeFormulas, expectedRows == null ? null : selected));
        }
        if (!removed.containsAll(fields)) {
            Set<String> missing = new LinkedHashSet<>(fields);
            missing.removeAll(removed);
            throw invalid("节点 " + node.id + " 的自有布局中找不到字段 " + String.join("、", missing) + "，无法安全删除。");
        }
        // 平台找不到对应端的节点模板时可能改用整个表单共享的活动模板。
        if (!activeLayout && !"1".equals(platform)) {
            for (JsonObject shared : query(db, "select * from " + LAYOUT
                    + " where nodeid=? and formid=? and isbill=? and isactive=1 and type=?",
                    FormTemplateManager.getFORMVIRTUALNODEID(), node.form, node.bill, platform)) {
                RemovalLayout layout = new RemovalLayout(node, shared, user);
                layout.readDesign();
                layout.prepare(fields, labels, true, "", null);
                prepared.add(layout);
            }
        }
        for (RemovalLayout layout : prepared) layout.verify(fields, labels);
        // 节点字段权限由所有端共用，按端删除仅保存指定端的布局。
        for (RemovalLayout layout : prepared) layout.save(db);
        return new LayoutDeletion(fields.size(), prepared.stream().mapToInt(layout -> layout.deletedRows).sum());
    }

    private static void requireExclusiveNode(Connection db, NodeConfig node) throws SQLException {
        if (!query(db, "select nodeid from workflow_flownode where nodeid=? and workflowid<>?", node.id, node.version).isEmpty()) {
            throw invalid("节点 " + node.id + " 被其他流程版本共用，无法安全删除配置。");
        }
    }

    private static final class LayoutDeletion {
        final int fields, rows;

        LayoutDeletion(int fields, int rows) {
            this.fields = fields;
            this.rows = rows;
        }
    }

    private static String checkRemovalDependencies(Connection db, NodeConfig node, String platform, Set<String> fields) throws SQLException {
        for (Config config : node.configs()) {
            if (!LINKAGE.equals(config.table) || "field".equals(config.key)) continue;
            String expression = value(config.row, "attrcontent", "fieldsql");
            if (!Collections.disjoint(config.owners, fields) || E9Snapshot.opaque(expression)
                    || E9LayoutFieldRemoval.referencesField(expression, fields)) {
                throw invalid("节点 " + node.id + " 的字段联动依赖待删除字段或无法读取，请先核对公式和 SQL。");
            }
        }
        StringBuilder formulas = new StringBuilder();
        for (JsonObject row : query(db, "select f.*,l.type as ownerlayouttype from " + FORMULA + " f left join " + LAYOUT
                + " l on l.id=f.layoutid and l.workflowid=f.workflowid and l.nodeid=f.nodeid"
                + " where f.nodeid=? and f.workflowid=?", node.id, node.version)) {
            String type = value(row, "ownerlayouttype", "layouttype");
            if (FORMULA_LAYOUT_TYPES.contains(type) && !platform.equals(type)) continue;
            String key = value(row, "formulakey", "id");
            if (!Collections.disjoint(formulaOwners(row, key, value(row, "fieldid", "destfield", "destcell")), fields)
                    || E9LayoutFieldRemoval.referencesField(row.toString(), fields)
                    || E9LayoutFieldRemoval.hasDynamicReference(row.toString())
                    || E9Snapshot.opaque(value(row, "formula", "formulatxt", "expression", "colformula", "rowformula"))) {
                throw invalid("节点 " + node.id + " 有依赖待删除字段或无法确认依赖的模板公式。");
            }
            formulas.append(row).append(' ');
        }
        return formulas.toString();
    }

    private static final class RemovalLayout {
        private final NodeConfig node;
        private final JsonObject row;
        private final HashMap<String, String> parserArgs;
        private final ParseExcelLayout parser;
        private final String id;
        private final String scripts;
        private JsonObject design;
        private String originalHtml;
        private JsonObject plugin;
        private int deletedRows;

        RemovalLayout(NodeConfig node, JsonObject row, User user) {
            this.node = node;
            this.row = row;
            this.id = value(row, "id");
            HashMap<String, String> args = new HashMap<>();
            for (String key : Arrays.asList("nodeid", "formid", "isbill", "type")) args.put(key, value(row, key));
            args.put("wfid", value(row, "workflowid"));
            args.put("modeid", id);
            args.put("languageid", Integer.toString(user.getLanguage()));
            args.put("requestid", "0");
            parserArgs = args;
            parser = new ParseExcelLayout(args);
            scripts = value(row, "scripts");
        }

        void readDesign() {
            try {
                if (!"2".equals(value(row, "version")) || !Arrays.asList("0", "1", "2").contains(value(row, "type"))
                        || !value(row, "syspath", "html", "htmlcontent", "htmlstr", "wfformhtml").trim().isEmpty()) {
                    throw E9LayoutFieldRemoval.unsupported("使用旧版、独立 HTML 或无法识别的模板");
                }
                design = read("datajson");
                JsonObject tables = E9LayoutFieldRemoval.tables(design);
                if (tables == null || !tables.has("emaintable")) {
                    throw E9LayoutFieldRemoval.unsupported("设计器布局无法识别");
                }
            } catch (IOException | RuntimeException invalid) {
                throw layoutError(invalid);
            }
        }

        void collectRowFields(Set<String> selected, Map<String, Set<String>> companions) {
            try {
                Map<String, Set<String>> layoutRows = E9LayoutRowRemoval.companions(E9LayoutFieldRemoval.tables(design));
                for (String field : selected) {
                    Set<String> others = layoutRows.get(field);
                    if (others != null) companions.computeIfAbsent(field, unused -> new LinkedHashSet<>()).addAll(others);
                }
            } catch (RuntimeException invalid) {
                throw layoutError(invalid);
            }
        }

        Set<String> prepare(Set<String> fields, Set<String> labels, boolean shared, String nodeFormulas,
                Set<String> selectedRows) {
            try {
                StringBuilder dependencies = new StringBuilder(nodeFormulas);
                for (String key : Arrays.asList("scripts", "scriptstr", "initscripts")) {
                    String script = decoded(value(row, key));
                    if (E9LayoutFieldRemoval.referencesField(script, fields)) {
                        throw E9LayoutFieldRemoval.unsupported("模板脚本引用了待删除字段");
                    }
                    if (selectedRows != null) dependencies.append(' ').append(script);
                }
                JsonObject tables = E9LayoutFieldRemoval.tables(design);
                Set<String> candidates = E9LayoutFieldRemoval.fields(tables);
                if (Collections.disjoint(candidates, fields)) return Collections.emptySet();
                if (shared) throw E9LayoutFieldRemoval.unsupported("继承的表单模板仍包含待删除字段");
                plugin = read("pluginjson");
                originalHtml = render(design);
                if (selectedRows != null) {
                    JsonElement formulas = design.getAsJsonObject("eformdesign").get("formula");
                    dependencies.append(' ').append(formulas);
                    deletedRows = E9LayoutRowRemoval.remove(tables, plugin, selectedRows, labels, dependencies.toString());
                }
                E9LayoutFieldRemoval.remove(design, plugin, fields, labels, nodeFormulas);
                Set<String> removed = new LinkedHashSet<>(candidates);
                removed.retainAll(fields);
                return removed;
            } catch (IOException | RuntimeException invalid) {
                throw layoutError(invalid);
            }
        }

        void verify(Set<String> fields, Set<String> labels) {
            try {
                String html = render(design);
                E9LayoutFieldRemoval.verifyHtml(html, fields, labels);
                if (originalHtml != null) {
                    E9LayoutFieldRemoval.verifyOtherFields(originalHtml, html, fields);
                    E9LayoutRowRemoval.verifyRows(originalHtml, html, deletedRows);
                }
            } catch (RuntimeException | LinkageError invalid) {
                throw layoutError(invalid);
            }
        }

        private String render(JsonObject document) {
            ParseExcelLayout renderer = new ParseExcelLayout(new HashMap<>(parserArgs));
            renderer.setFullparse(false);
            renderer.analyzeLayout(JSON.toJson(document), scripts);
            return renderer.getTempHtml().toString();
        }

        void save(Connection db) throws SQLException {
            if (plugin == null) return;
            JsonObject changes = new JsonObject();
            changes.addProperty("datajson", encoded("datajson", design));
            changes.addProperty("pluginjson", encoded("pluginjson", plugin));
            update(db, LAYOUT, changes, "workflowid=? and nodeid=? and id=? and type=?",
                    node.version, node.id, id, value(row, "type"));
            List<JsonObject> saved = query(db, "select datajson,pluginjson from " + LAYOUT
                    + " where workflowid=? and nodeid=? and id=?", node.version, node.id, id);
            if (saved.size() != 1 || !changes.equals(saved.get(0))) {
                throw layoutError(E9LayoutFieldRemoval.unsupported("保存后的设计器或画布数据核验失败"));
            }
        }

        private JsonObject read(String column) throws IOException {
            return TemplateReader.designJson(decoded(value(row, column)));
        }

        private String decoded(String value) {
            if (!E9Snapshot.opaque(value)) return value;
            String decoded = parser.decodeStr(value.trim());
            if (decoded == null || !value.trim().equalsIgnoreCase(parser.encodeStr(decoded))) {
                throw E9LayoutFieldRemoval.unsupported("模板数据无法解码");
            }
            return decoded;
        }

        private String encoded(String column, JsonObject document) {
            String json = JSON.toJson(document);
            if (!E9Snapshot.opaque(value(row, column))) return json;
            String encoded = parser.encodeStr(json);
            if (encoded == null || !E9Snapshot.opaque(encoded) || !json.equals(parser.decodeStr(encoded))) {
                throw layoutError(E9LayoutFieldRemoval.unsupported("模板编码后无法核验"));
            }
            return encoded;
        }

        private IllegalArgumentException layoutError(Throwable cause) {
            String reason = cause instanceof IllegalArgumentException ? cause.getMessage() : "模板数据无法读取或渲染";
            return new IllegalArgumentException("节点 " + node.id + " 的布局 " + id + "：" + reason, cause);
        }
    }

    private static NodeConfig loadNode(Connection db, int flow, String type, NodeRef ref, Map<String, NodeConfig> nodes, User user) throws SQLException {
        return loadNode(db, flow, type, ref, nodes, user, false);
    }

    private static NodeConfig loadNode(Connection db, int flow, String type, NodeRef ref,
            Map<String, NodeConfig> nodes, User user, boolean fieldDeletion) throws SQLException {
        return loadNode(db, flow, type, ref, nodes, user, fieldDeletion, false);
    }

    private static NodeConfig loadNode(Connection db, int flow, String type, NodeRef ref,
            Map<String, NodeConfig> nodes, User user, boolean fieldDeletion, boolean inheritedFormulaSource) throws SQLException {
        if (ref == null) throw invalid("请选择有效的 E9 节点。");
        int version = positiveId(ref.versionId), id = positiveId(ref.nodeId);
        String key = version + "/" + id;
        NodeConfig existing = nodes.get(key);
        if (existing != null) return existing;
        List<JsonObject> forms = query(db, "select formid,isbill,version from workflow_base where id=? and (id=? or activeversionid=?)"
                + " and exists (select 1 from workflow_flownode fn join workflow_nodebase nb on nb.id=fn.nodeid"
                + " where fn.workflowid=? and fn.nodeid=?)", version, flow, flow, version, id);
        if (forms.size() != 1) throw invalid("所选节点不属于对应流程版本，或节点已不可用。");
        NodeConfig node = new NodeConfig(id, version, forms.get(0));
        nodes.put(key, node);
        boolean pair = PAIR.equals(type);
        if (("field".equals(type) && !fieldDeletion) || pair) {
            loadTable(db, node, NODE_FORM, type);
            loadTable(db, node, MODE_VIEW, type);
        }
        loadTable(db, node, LINKAGE, type);
        if (!"sql".equals(type) && !fieldDeletion) {
            String columns = "id,nodeid,layoutname,type,viewtype,isactive,datajson";
            if ("field".equals(type) || pair) columns = "*";
            List<JsonObject> layouts = query(db, "select " + columns + " from " + LAYOUT
                    + " where workflowid=? and nodeid=?", version, id);
            layouts.sort(Comparator.comparing(row -> value(row, "id")));
            Set<String> layoutKeys = new HashSet<>();
            for (JsonObject row : layouts) {
                Layout layout = new Layout(node, row, user);
                layout.displayKey = layoutKeys.add(layout.key) ? layout.key : layout.key + "/" + layout.id;
                node.layouts.put(layout.id, layout);
            }
        }
        if ("field".equals(type) || pair) {
            for (Layout layout : node.layouts.values()) {
                layout.cells.forEach((field, cells) -> node.add(new Config(node, VISIBILITY, layout, field, null,
                        Collections.singleton(field), false)));
            }
        }
        if ("formula".equals(type) || pair) {
            Layout inherited = inheritedFormulaSource ? loadInheritedMobileLayout(db, node, user) : null;
            if (inherited != null) node.layouts.put(inherited.id, inherited);
            loadTable(db, node, FORMULA, type);
            if (inherited != null) {
                Set<String> overrides = node.configs().stream().filter(config -> config.layout == inherited)
                        .map(config -> config.key).collect(Collectors.toSet());
                for (JsonObject row : query(db, "select * from " + FORMULA + E9Snapshot.SHARED_MOBILE_FORMULAS,
                        FormTemplateManager.getFORMVIRTUALNODEID(), node.form, node.bill, inherited.id)) {
                    if (!overrides.contains(value(row, "formulakey", "id", "destfield", "name"))) addStoredFormula(node, row);
                }
            }
            for (Layout layout : node.layouts.values()) {
                if (layout.formulas == null) continue;
                for (Map.Entry<String, JsonElement> entry : layout.formulas.entrySet()) {
                    if (!entry.getValue().isJsonObject()) continue;
                    JsonObject row = entry.getValue().getAsJsonObject();
                    String formulaId = "layout/" + layout.displayKey + "/" + entry.getKey();
                    node.add(new Config(node, LAYOUT, layout, entry.getKey(), row,
                            formulaOwners(row, formulaId, value(row, "destfield")), E9Snapshot.opaque(value(row, "srcformulatxt", "formulatxt"))));
                }
            }
        }
        return node;
    }

    private static Layout loadInheritedMobileLayout(Connection db, NodeConfig node, User user) throws SQLException {
        if (node.layouts.values().stream().anyMatch(layout -> "2".equals(layout.type) && layout.active)) return null;
        if (query(db, "select nodeid from workflow_flownode where workflowid=? and nodeid=? and ismode=2",
                node.version, node.id).isEmpty()) return null;
        return loadInheritedLayout(db, node, user, "2");
    }

    private static Layout loadInheritedLayout(Connection db, NodeConfig node, User user, String type) throws SQLException {
        return loadInheritedLayout(db, node, user, type, false);
    }

    private static Layout loadInheritedLayout(Connection db, NodeConfig node, User user, String type,
            boolean includeCanvas) throws SQLException {
        String columns = "id,nodeid,layoutname,type,viewtype,isactive,datajson" + (includeCanvas ? ",pluginjson" : "");
        List<JsonObject> rows = E9Snapshot.sharedLayout(db, E9Database.detect(db), columns, node.form, node.bill, type);
        if (rows.isEmpty()) return null;
        Layout inherited = new Layout(node, rows.get(0), user);
        inherited.displayKey = inherited.key;
        return inherited;
    }

    private static void addStoredFormula(NodeConfig node, JsonObject row) {
        String key = value(row, "formulakey", "id", "destfield", "name");
        String field = value(row, "fieldid", "destfield", "destcell");
        if (key.isEmpty()) key = field;
        String layoutId = value(row, "layoutid").trim();
        Layout layout = node.layouts.get(layoutId);
        boolean missingLayout = !layoutId.isEmpty() && !"0".equals(layoutId) && !"-1".equals(layoutId) && layout == null;
        node.add(new Config(node, FORMULA, layout, key, row, formulaOwners(row, key, field), missingLayout
                || E9Snapshot.opaque(value(row, "formula", "formulatxt", "expression", "colformula", "rowformula"))));
    }

    private static void loadTable(Connection db, NodeConfig node, String table, String type) throws SQLException {
        List<Object> parameters = new ArrayList<>();
        parameters.add(node.id);
        String where = " where nodeid=?";
        if (FORMULA.equals(table)) {
            where += " and workflowid=?";
            parameters.add(node.version);
        } else if (!NODE_FORM.equals(table)) {
            where += " and formid=? and isbill=?";
            parameters.add(node.form);
            parameters.add(node.bill);
        }
        if (LINKAGE.equals(table)) where += " order by id";
        for (JsonObject row : query(db, "select * from " + table + where, parameters.toArray())) {
            String field = value(row, "fieldid").trim();
            if (FORMULA.equals(table)) {
                addStoredFormula(node, row);
            } else if (!field.isEmpty() && !"0".equals(field)) {
                String kind = LINKAGE.equals(table) ? linkageKind(row) : "field";
                node.add(new Config(node, table, null, kind, row, Collections.singleton(field), !"field".equals(type)
                        && E9Snapshot.opaque(value(row, "fieldsql", "attrcontent"))));
            }
        }
    }

    private static String linkageKind(JsonObject row) {
        String content = value(row, "attrcontent", "fieldsql");
        if (!value(row, "fieldsql").isEmpty() || content.toLowerCase(Locale.ROOT).contains("dofieldsql")) return "sql";
        return content.isEmpty() ? "field" : "formula";
    }

    private static Set<String> formulaOwners(JsonObject row, String id, String fieldArg) {
        Set<String> owners = new LinkedHashSet<>();
        for (String target : targetList(row.get("destfield"))) {
            String cell = cellAddress(target);
            owners.add(cell.isEmpty() ? fieldId(target) : cell);
        }
        if (!owners.isEmpty()) return owners;
        for (JsonElement raw : Arrays.asList(row.get("destcell"), new JsonPrimitive(fieldArg), row.get("fieldid"))) {
            for (String target : targetList(raw)) {
                String cell = cellAddress(target);
                owners.add(cell.isEmpty() ? fieldId(target) : cell);
            }
        }
        if (owners.isEmpty()) {
            String key = value(row, "formulakey");
            if (key.isEmpty()) key = id.substring(id.lastIndexOf('/') + 1);
            String cell = cellAddress(key);
            owners.add(cell.isEmpty() ? "formula/" + id : cell);
        }
        return owners;
    }

    private static List<String> targetList(JsonElement raw) {
        if (raw != null && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString() && raw.getAsString().trim().startsWith("[")) {
            try { raw = JsonParser.parseString(raw.getAsString()); }
            catch (JsonParseException ignored) { /* E9 单字段引用也可能使用方括号。 */ }
        }
        List<String> values = new ArrayList<>();
        flattenTargets(raw, values, 2);
        return values;
    }

    private static void flattenTargets(JsonElement raw, List<String> values, int depth) {
        if (raw == null || raw.isJsonNull()) return;
        if (raw.isJsonArray() && depth > 0) {
            for (JsonElement element : raw.getAsJsonArray()) flattenTargets(element, values, depth - 1);
        } else if (raw.isJsonPrimitive()) {
            String value = raw.getAsString().trim();
            if (!value.isEmpty() && !"0".equals(value)) values.add(value);
        }
    }

    private static String fieldId(String value) {
        for (Pattern pattern : Arrays.asList(FIELD, QUALIFIED_FIELD, PLACEHOLDER)) {
            Matcher match = pattern.matcher(value);
            if (match.matches()) return match.group(1);
        }
        return value;
    }

    private static String cellAddress(String value) {
        Matcher match = CELL.matcher(value);
        return match.matches() ? (match.group(1) + "." + match.group(2)).toUpperCase(Locale.ROOT) : "";
    }

    private static final class PairPlan {
        final Connection db;
        final NodeConfig source, target;
        final Plan plan;
        final Map<String, List<JsonObject>> nodeRows = new HashMap<>();
        final Map<String, List<Config>> sourceFormulas, targetFormulas;
        final Set<Config> formulas = new HashSet<>();
        final Set<String> linkageContent = new HashSet<>();
        final Map<Layout, Map<String, List<E9LayoutFieldSync.Cell>>> fieldCells = new HashMap<>();

        PairPlan(Connection db, NodeConfig source, NodeConfig target) {
            this.db = db;
            this.source = source;
            this.target = target;
            this.plan = new Plan(target);
            this.sourceFormulas = indexFormulas(source);
            this.targetFormulas = indexFormulas(target);
        }

        private static Map<String, List<Config>> indexFormulas(NodeConfig node) {
            return node.configs().stream().filter(config -> FORMULA.equals(config.table) || LAYOUT.equals(config.table))
                    .collect(Collectors.groupingBy(config -> config.key));
        }

        Map<String, Object> save(List<PairItem> items) throws SQLException {
            Set<List<String>> unique = new HashSet<>();
            for (PairItem item : items) {
                if (item == null || item.type == null || item.itemId == null || item.itemId.isEmpty()
                        || !unique.add(Arrays.asList(item.type, item.itemId, item.layoutId))) {
                    throw invalid("同步配置标识无效或重复，请刷新对比结果。");
                }
                if (("formula".equals(item.type) || "sql".equals(item.type)) && item.itemId.endsWith("/" + LINKAGE)) {
                    linkageContent.add(item.itemId);
                }
            }
            Set<String> layouts = items.stream().filter(item -> "html".equals(item.type))
                    .map(item -> item.itemId).collect(Collectors.toCollection(LinkedHashSet::new));
            if (items.stream().anyMatch(item -> "htmlField".equals(item.type)
                    && layouts.contains(item.itemId.substring(item.itemId.indexOf('/') + 1)))) {
                throw invalid("同一布局的整份同步和字段同步需要分别提交。");
            }
            int updated = 0;
            for (PairItem item : items) {
                if ("html".equals(item.type)) continue;
                if ("node".equals(item.type) ? saveNodeProperty(item.itemId) : stage(item)) {
                    updated++;
                }
            }
            plan.save(db);
            for (String key : layouts) if (saveLayout(key)) updated++;
            return map("updated", updated, "skipped", items.size() - updated);
        }

        private boolean stage(PairItem item) throws SQLException {
            String id = item.itemId;
            String[] parts = id.split("/", 3);
            if ("htmlField".equals(item.type)) return stageLayoutField(id);
            if ("field".equals(item.type) && parts.length >= 2 && PAIR_FIELD_TABLES.contains(parts[1])) {
                if (VISIBILITY.equals(parts[1])) {
                    if (parts.length != 3) throw invalid("所选字段缺少布局标识。");
                    Layout layout = layout(source, parts[2]);
                    Config config = unique(source.row(parts[0]), entry -> VISIBILITY.equals(entry.table) && entry.layout == layout);
                    if (layout == null || config == null) throw unavailable(id);
                    return plan.copyVisibility(config, true);
                }
                if (LINKAGE.equals(parts[1])) {
                    return !linkageContent.contains(id) && stageLinkage(parts[0], "field");
                }
                return saveField(parts[0], parts[1]);
            }
            if ("formula".equals(item.type) || "sql".equals(item.type)) {
                if (parts.length == 2 && LINKAGE.equals(parts[1])) return stageLinkage(parts[0], item.type);
                if ("formula".equals(item.type)) return stageFormula(item);
            }
            throw unavailable(id);
        }

        private boolean stageLayoutField(String id) {
            String[] parts = id.split("/", 2);
            if (parts.length != 2 || !parts[0].matches("-?[1-9][0-9]*")) throw unavailable(id);
            Layout from = layout(source, parts[1]), to = layout(target, parts[1]);
            if (from == null || to == null || !from.editableDesign() || !to.editableDesign()) throw unavailable(id);
            List<E9LayoutFieldSync.CellPair> pairs = E9LayoutFieldSync.match(
                    fieldCells.computeIfAbsent(from, layout -> E9LayoutFieldSync.fields(layout.design)).get(parts[0]),
                    fieldCells.computeIfAbsent(to, layout -> E9LayoutFieldSync.fields(layout.design)).get(parts[0]));
            if (pairs.isEmpty()) throw unavailable(id);
            boolean updated = false;
            for (E9LayoutFieldSync.CellPair pair : pairs) {
                if (!pair.changed()) continue;
                try {
                    pair.copyDesign();
                    plan.editedLayouts.add(to);
                    boolean updatedCanvas = pair.copyCanvas(from.readPlugin(), to.readPlugin());
                    to.pluginChanged |= updatedCanvas;
                    if ("3".equals(pair.target.type)) {
                        to.syncComment(pair.target.data, "y".equalsIgnoreCase(hide(pair.target.data)));
                    }
                    updated = true;
                } catch (IOException | RuntimeException invalid) {
                    throw new IllegalArgumentException("无法同步字段「" + parts[0] + "」的布局单元格：" + invalid.getMessage(), invalid);
                }
            }
            return updated;
        }

        private boolean saveField(String field, String table) throws SQLException {
            Config from = unique(source.row(field), config -> table.equals(config.table));
            if (from == null) throw unavailable(field);
            Config current = unique(target.row(field), config -> table.equals(config.table));
            if (current == null) {
                plan.insert.add(from.forTarget(target, null));
                return true;
            }
            JsonObject changes = Snapshot.copyExcept(from.payload(), "fieldid");
            if (changes.equals(Snapshot.copyExcept(current.payload(), "fieldid"))) return false;
            if (MODE_VIEW.equals(table)) {
                update(db, table, changes, "nodeid=? and fieldid=? and formid=? and isbill=?", target.id, field, target.form, target.bill);
            } else {
                update(db, table, changes, "nodeid=? and fieldid=?", target.id, field);
            }
            return true;
        }

        private boolean stageLinkage(String field, String type) {
            Config from = unique(source.row(field), config -> LINKAGE.equals(config.table));
            if (from == null || (!"field".equals(type) && (!type.equals(from.key) || from.unreadable))) throw unavailable(field);
            Config current = unique(target.row(field), config -> LINKAGE.equals(config.table));
            if ("field".equals(type)) {
                JsonObject settings = Snapshot.copyExcept(plan.linkageValues(from, true), "caltype");
                if (current != null) {
                    if (settings.equals(Snapshot.copyExcept(plan.linkageValues(current, true), "caltype"))) return false;
                    plan.attributes.put(current, settings);
                    return true;
                }
                settings.addProperty("fieldid", field);
                addScope(settings, from.row, target);
                plan.insert.add(new Config(target, LINKAGE, null, "field", settings, from.owners, false));
                return true;
            }
            int pending = plan.attributes.size() + plan.insert.size();
            plan.copyLinkage(Collections.singletonList(from), target.row(field), type, true);
            return pending != plan.attributes.size() + plan.insert.size();
        }

        private boolean stageFormula(PairItem item) {
            String id = item.itemId;
            Config from;
            if (id.startsWith("layout/") && id.lastIndexOf('/') > 6) {
                int sep = id.lastIndexOf('/');
                String layoutKey = id.substring(7, sep);
                Layout layout = unique(source.layouts.values(), candidate -> layoutKey.equals(candidate.displayKey));
                String key = id.substring(sep + 1);
                from = unique(sourceFormulas.getOrDefault(key, Collections.emptyList()), config -> LAYOUT.equals(config.table) && config.layout == layout);
            } else {
                from = unique(sourceFormulas.getOrDefault(id, Collections.emptyList()), config -> FORMULA.equals(config.table)
                        && Objects.equals(item.layoutId, nullable(config.row, "layoutid")));
            }
            if (from == null || from.unreadable) throw unavailable(id);
            if (!formulas.add(from)) return false;
            Layout destination = from.layout == null ? null : layout(target, from.layout.displayKey);
            if (from.layout != null && destination == null) throw unavailable("目标布局 " + from.layout.displayKey);
            Config copy = from.forTarget(target, destination);
            Config current = unique(targetFormulas.getOrDefault(copy.key, Collections.emptyList()), copy::sameLocation);
            if (current != null) {
                if (copy.payload().equals(current.payload())) return false;
                if (current.owners.stream().anyMatch(owner -> owner.matches("-?[1-9][0-9]*") && !copy.owners.contains(owner))) {
                    throw invalid("目标公式「" + id + "」还关联其他字段，请在 E9 中核对后再同步。");
                }
                plan.remove.add(current);
            }
            plan.insert.add(copy);
            return true;
        }

        private boolean saveLayout(String key) throws SQLException {
            Layout from = layout(source, key), destination = layout(target, key);
            if (from == null || from.design == null || from.formulas == null) throw unavailable(key);
            JsonObject data = columns(from.row, Arrays.asList(LAYOUT_CONTENT));
            String where = " where workflowid=? and nodeid=? and layoutid=?";
            List<JsonObject> incoming = query(db, "select * from " + FORMULA + where, source.version, source.id, from.id);
            if (incoming.stream().anyMatch(row -> E9Snapshot.opaque(value(row, "formula", "formulatxt")))) {
                throw unavailable(key + " 的布局公式");
            }
            String destinationId;
            if (destination == null) {
                if (target.layouts.values().stream().anyMatch(layout -> from.key.equals(layout.key))) {
                    throw unavailable("目标布局 " + from.key);
                }
                for (String column : Arrays.asList("type", "viewtype", "layoutname", "viewdesc", "isactive")) {
                    if (from.row.has(column)) data.add(column, from.row.get(column));
                }
                addScope(data, from.row, target);
                destinationId = insertRow(db, LAYOUT, data, true);
            } else {
                destinationId = destination.id;
                JsonObject current = query(db, "select * from " + LAYOUT + " where workflowid=? and nodeid=? and id=?",
                        target.version, target.id, destinationId).get(0);
                if (!data.equals(columns(current, Arrays.asList(LAYOUT_CONTENT)))) {
                    update(db, LAYOUT, data, "workflowid=? and nodeid=? and id=?", target.version, target.id, destinationId);
                } else if (formulaContents(incoming).equals(formulaContents(query(db, "select * from " + FORMULA + where,
                        target.version, target.id, destinationId)))) {
                    return false;
                }
            }
            // Excel 布局的生成结果和公式记录按各自的模板 ID 保存。
            List<JsonObject> existing = query(db, "select * from " + FORMULA + where, target.version, target.id, destinationId);
            Set<List<String>> scopes = new LinkedHashSet<>();
            if (!formulaContents(incoming).equals(formulaContents(existing))) {
                for (JsonObject row : existing) scopes.add(formulaScope(row));
                requireCount(existing.size(), execute(db, "delete from " + FORMULA + where, target.version, target.id, destinationId));
                for (JsonObject original : incoming) {
                    JsonObject row = Snapshot.copyExcept(original, "id", "uuid");
                    addScope(row, original, target);
                    row.addProperty("layoutid", destinationId);
                    scopes.add(formulaScope(row));
                    insertRow(db, FORMULA, row, false);
                }
            }
            if (!scopes.isEmpty()) rebuildFormulaQuotes(db, target, scopes);
            return true;
        }

        private static Map<JsonObject, Long> formulaContents(List<JsonObject> rows) {
            return rows.stream().map(row -> Snapshot.copyExcept(row, "id", "uuid", "nodeid", "workflowid", "layoutid"))
                    .collect(Collectors.groupingBy(row -> row, Collectors.counting()));
        }

        private boolean saveNodeProperty(String id) throws SQLException {
            String[] parts = id.split("/", 2);
            String kind = parts[0];
            List<String> allowed = PAIR_NODE_COLUMNS.get(kind);
            if (allowed == null) throw unavailable(id);
            if ("layout".equals(kind)) {
                if (parts.length != 2) throw unavailable(id);
                Layout from = layout(source, parts[1]), to = layout(target, parts[1]);
                if (from == null || to == null) throw unavailable(id);
                JsonObject settings = columns(from.row, allowed);
                if (settings.equals(columns(to.row, allowed))) return false;
                update(db, LAYOUT, settings, "workflowid=? and nodeid=? and id=?", target.version, target.id, to.id);
                return true;
            }
            String table = "base".equals(kind) ? "workflow_nodebase" : "workflow".equals(kind) ? "workflow_flownode" : kind;
            List<JsonObject> fromRows = nodeRows(table, source), toRows = nodeRows(table, target);
            JsonObject from = unique(fromRows, row -> parts.length == 1 || parts[1].equals(value(row, "id")));
            if (from == null) throw unavailable(id);
            String key = "workflow_nodeformgroup".equals(kind) ? "groupid" : "workflow_margin".equals(kind) ? "type" : "";
            JsonObject to;
            if ("workflow_nodelink".equals(kind)) {
                // 出口必须已经连接对应节点，保持目标流程图的连线及关联 ID。
                String dest = nodeLineage(value(from, "destnodeid"));
                if (dest.isEmpty()) throw unavailable(id);
                List<JsonObject> candidates = new ArrayList<>();
                for (JsonObject row : toRows) {
                    if (value(row, "isreject").equals(value(from, "isreject"))
                            && dest.equals(nodeLineage(value(row, "destnodeid")))) candidates.add(row);
                }
                to = unique(candidates, row -> candidates.size() == 1 || value(from, "linkname").equals(value(row, "linkname")));
                if (to == null) throw unavailable(id);
            } else {
                to = unique(toRows, row -> key.isEmpty() || Objects.equals(row.get(key), from.get(key)));
            }
            JsonObject settings = columns(from, allowed);
            if (settings.size() == 0 || settings.equals(columns(to, allowed))) return false;
            if (to == null) {
                if ("base".equals(kind) || "workflow".equals(kind)) throw unavailable(id);
                if (!key.isEmpty() && from.has(key)) settings.add(key, from.get(key));
                addScope(settings, from, target);
                insertRow(db, table, settings, false);
            } else if (key.equals("groupid")) {
                update(db, table, settings, "nodeid=? and groupid=?", target.id, value(to, "groupid"));
            } else if ("base".equals(kind)) {
                update(db, table, settings, "id=?", target.id);
            } else if (!value(to, "id").isEmpty()) {
                update(db, table, settings, "nodeid=? and id=?", target.id, value(to, "id"));
            } else {
                update(db, table, settings, "nodeid=? and workflowid=?", target.id, target.version);
            }
            return true;
        }

        private List<JsonObject> nodeRows(String table, NodeConfig node) throws SQLException {
            String key = table + "/" + node.key;
            if (nodeRows.containsKey(key)) return nodeRows.get(key);
            List<JsonObject> rows;
            if ("workflow_nodebase".equals(table)) {
                rows = query(db, "select * from workflow_nodebase where id=?", node.id);
            } else if ("workflow_nodeformgroup".equals(table) || "workflow_margin".equals(table)) {
                rows = query(db, "select * from " + E9Database.detect(db).table(table) + " where nodeid=?", node.id);
            } else {
                rows = query(db, "select * from " + table + " where workflowid=? and nodeid=?", node.version, node.id);
            }
            nodeRows.put(key, rows);
            return rows;
        }

        private String nodeLineage(String id) throws SQLException {
            if (!id.matches("[1-9]\\d*")) return "";
            if (source.version == target.version) return id;
            String table = E9Database.detect(db).table("workflow_versionnoderelation");
            JsonObject relation = unique(query(db, "select distinct parentnodeid from " + table + " where nodeid=?", id), row -> true);
            String parent = relation == null ? "" : value(relation, "parentnodeid");
            return parent.matches("[1-9]\\d*") ? parent : id;
        }

        private static Layout layout(NodeConfig node, String key) {
            return unique(node.layouts.values(), layout -> !layout.inherited && key.equals(layout.displayKey));
        }

        private static <T> T unique(Collection<T> items, java.util.function.Predicate<T> matches) {
            List<T> values = items.stream().filter(matches).limit(2).collect(Collectors.toList());
            if (values.size() > 1) throw invalid("存在多条同类配置，无法唯一定位同步项，请先在 E9 中核对。");
            return values.isEmpty() ? null : values.get(0);
        }

        private static IllegalArgumentException unavailable(String id) {
            return invalid("无法定位可同步的配置「" + id + "」，请刷新对比结果并检查目标布局或对应设置。");
        }
    }

    private static final class Plan {
        final NodeConfig target;
        final List<Config> remove = new ArrayList<>(), insert = new ArrayList<>();
        final Map<Config, JsonObject> attributes = new LinkedHashMap<>();
        final Map<Layout, Map<JsonObject, Boolean>> visibility = new LinkedHashMap<>();
        final Set<Layout> editedLayouts = new LinkedHashSet<>();
        final Set<String> changed = new HashSet<>();

        Plan(NodeConfig target) {
            this.target = target;
        }

        Plan(NodeConfig target, Map<String, List<Config>> incoming, String type, boolean overwrite,
             boolean layoutTargeted, Layout destination) {
            this(target);
            List<Config> desired = new ArrayList<>();
            Set<Config> replaceable = new LinkedHashSet<>();
            Set<Config> staged = new HashSet<>();
            for (Map.Entry<String, List<Config>> entry : incoming.entrySet()) {
                String row = entry.getKey();
                List<Config> current = target.row(row);
                if (layoutTargeted) {
                    current = current.stream().filter(config -> config.layout == destination).collect(Collectors.toList());
                }
                List<Config> sourceLinkages = new ArrayList<>();
                Set<String> sourceTables = new HashSet<>();
                for (Config source : entry.getValue()) {
                    if (LINKAGE.equals(source.table)) {
                        sourceLinkages.add(source);
                    } else if (VISIBILITY.equals(source.table)) {
                        Layout to = source.layout.destination(target);
                        if (to != null && to.editableDesign() && Arrays.asList("0", "2").contains(to.type)
                                && activeFieldLayout(source.node, to.type) == source.layout && activeFieldLayout(target, to.type) == to) {
                            copyFieldLayout(source.layout, to, row, overwrite);
                        } else {
                            copyVisibility(source.layout, to, row, overwrite);
                        }
                    } else {
                        sourceTables.add(source.table);
                        if (!staged.add(source)) continue;
                        Config copy = source.forTarget(target, destination);
                        if (copy.matching(desired)) continue;
                        if (copy.conflict(desired)) throw invalid("所选来源包含同一布局中的冲突公式，请调整勾选。");
                        desired.add(copy);
                    }
                }
                if (!sourceLinkages.isEmpty()) copyLinkage(sourceLinkages, current, type, overwrite);
                if (overwrite) {
                    for (Config config : current) if (sourceTables.contains(config.table)) replaceable.add(config);
                }
            }
            for (Config config : replaceable) {
                if (config.matching(desired)) continue;
                if (config.unreadable || !incoming.keySet().containsAll(config.owners)) {
                    throw invalid("目标节点 " + target.id + " 有无法读取或关联其他行的配置，无法单独覆盖。请核对公式并一并选择其关联行。");
                }
                remove.add(config);
                mark(config, incoming.keySet());
            }
            List<Config> remaining = new ArrayList<>(target.configs());
            remaining.removeAll(remove);
            for (Config copy : desired) {
                if (copy.matching(remaining)) continue;
                if (copy.conflict(remaining)) {
                    if (overwrite) throw invalid("目标节点 " + target.id + " 有同名配置占用其他行，无法覆盖。");
                    continue;
                }
                insert.add(copy);
                mark(copy, incoming.keySet());
            }
        }

        int deleteRows(Set<String> rows, String type, String platform) {
            Set<Config> selected = new LinkedHashSet<>();
            Set<String> deleted = new HashSet<>();
            for (String row : rows) selected.addAll(target.row(row));
            for (Config config : selected) {
                if (LINKAGE.equals(config.table) && !type.equals(config.key)) continue;
                if ("formula".equals(type) && !platform.equals(config.formulaPlatform())) continue;
                if (config.unreadable) {
                    throw invalid("节点 " + target.id + " 存在无法读取的配置，请在 E9 中核对后再删除。");
                }
                if (!rows.containsAll(config.owners)) {
                    throw invalid("节点 " + target.id + " 的公式关联多行，请一并勾选 "
                            + String.join("、", config.owners) + " 后再删除。");
                }
                if (LINKAGE.equals(config.table)) {
                    clearLinkage(config);
                } else {
                    remove.add(config);
                }
                deleted.addAll(config.owners);
            }
            return deleted.size();
        }

        private void clearLinkage(Config config) {
            JsonObject changes = new JsonObject();
            for (String column : Arrays.asList("attrcontent", "fieldsql")) {
                if (config.row.has(column)) changes.add(column, JsonNull.INSTANCE);
            }
            // E9 设计器按 caltype 判断“字段属性”按钮是否高亮。
            if (config.row.has("caltype")) changes.addProperty("caltype", 0);
            attributes.put(config, changes);
        }

        private void clearVisibility(Layout layout, String field) {
            List<JsonObject> cells = layout.cells.getOrDefault(field, Collections.emptyList());
            boolean changed = false;
            for (JsonObject cell : cells) {
                if (!"y".equalsIgnoreCase(hide(cell))) continue;
                layout.syncComment(cell, false);
                visibility.computeIfAbsent(layout, unused -> new IdentityHashMap<>()).put(cell, false);
                changed = true;
            }
            if (!changed) throw deletionUnavailable(field);
        }

        private boolean copyVisibility(Config source, boolean overwrite) {
            return copyVisibility(source.layout, source.layout.destination(target), source.key, overwrite);
        }

        private void copyFieldLayout(Layout source, Layout destination, String field, boolean overwrite) {
            String label = "目标节点 " + target.id + " 的" + platformName(source.type) + "布局";
            if (destination == null || destination.design == null) {
                throw invalid(label + "缺少可用的节点自有模板，无法同步字段 " + field + "。");
            }
            if (destination.cells.containsKey(field)) {
                copyVisibility(source, destination, field, overwrite);
                return;
            }
            if (!destination.editableDesign()) throw invalid(label + "无法编辑，无法添加字段 " + field + "。");
            try {
                E9LayoutFieldSync.appendField(source.design, source.readPlugin(), destination.design, destination.readPlugin(), field);
                editedLayouts.add(destination);
                destination.pluginChanged = true;
                changed.add(field);
            } catch (IOException | RuntimeException error) {
                throw new IllegalArgumentException(label + "无法添加字段 " + field + "：" + error.getMessage(), error);
            }
        }

        private boolean copyVisibility(Layout source, Layout destination, String field, boolean overwrite) {
            List<JsonObject> from = source.cells.get(field);
            boolean hasHidden = from.stream().anyMatch(cell -> "y".equalsIgnoreCase(hide(cell)));
            if (!overwrite && !hasHidden) return false;
            List<JsonObject> to = destination == null ? Collections.emptyList()
                    : destination.cells.getOrDefault(field, Collections.emptyList());
            if (to.isEmpty()) {
                if (!hasHidden) return false;
                throw invalid("目标节点 " + target.id + " 的对应布局中找不到字段 " + field + "，无法同步单元格隐藏状态。");
            }
            boolean hasVisible = from.stream().anyMatch(cell -> !"y".equalsIgnoreCase(hide(cell)));
            if (hasHidden && hasVisible && from.size() != to.size()) {
                throw invalid("目标节点 " + target.id + " 的布局中，字段 " + field + " 的单元格数量与来源不一致。");
            }
            boolean updated = false;
            for (int i = 0; i < to.size(); i++) {
                JsonObject cell = to.get(i);
                String current = hide(cell);
                boolean hidden = hasHidden && (!hasVisible || "y".equalsIgnoreCase(hide(from.get(i))));
                boolean wasHidden = "y".equalsIgnoreCase(current);
                if (!overwrite && (!hidden || (!current.isEmpty() && !wasHidden))) continue;
                // 已同步过的单元格也可能缺少画布批注。仅修改批注时保留原始 datajson。
                boolean commentChanged = destination.syncComment(cell, hidden);
                if (hidden != wasHidden) {
                    visibility.computeIfAbsent(destination, unused -> new IdentityHashMap<>()).put(cell, hidden);
                } else if (!commentChanged) {
                    continue;
                }
                changed.add(field);
                updated = true;
            }
            return updated;
        }

        private void copyLinkage(List<Config> sources, List<Config> current, String type, boolean overwrite) {
            List<Config> matches = current.stream().filter(config -> LINKAGE.equals(config.table)).collect(Collectors.toList());
            if (sources.size() != 1 || matches.size() > 1) {
                throw invalid("节点字段存在多条联动记录，请在 E9 中核对后再同步。");
            }
            Config source = sources.get(0);
            boolean metadata = "field".equals(type);
            if (matches.isEmpty()) {
                JsonObject data = metadata ? Snapshot.copyExcept(source.row, "attrcontent", "fieldsql") : source.row;
                insert.add(new Config(target, LINKAGE, null, source.key, data, source.owners, false));
            } else {
                Config old = matches.get(0);
                // E9 每个字段只读取一条联动配置。同一个字段槽位也用于联动公式和 SQL。
                if (!overwrite && (metadata || !"field".equals(old.key))) return;
                JsonObject settings = linkageValues(source, metadata);
                if (settings.equals(linkageValues(old, metadata))) return;
                attributes.put(old, settings);
            }
            changed.addAll(source.owners);
        }

        private JsonObject linkageValues(Config config, boolean metadata) {
            JsonObject settings = Snapshot.copyExcept(config.payload(), "fieldid");
            return metadata ? Snapshot.copyExcept(settings, "attrcontent", "fieldsql") : settings;
        }

        private void mark(Config config, Set<String> rows) {
            for (String row : config.owners) if (rows.contains(row)) changed.add(row);
        }

        void save(Connection db) throws SQLException {
            Set<Layout> edited = new LinkedHashSet<>(editedLayouts);
            Set<List<String>> formulaScopes = new LinkedHashSet<>();
            for (Config config : remove) {
                if (LAYOUT.equals(config.table)) {
                    config.layout.formulas.remove(config.key);
                    edited.add(config.layout);
                } else {
                    delete(db, config);
                    if (FORMULA.equals(config.table)) formulaScopes.add(formulaScope(config.row));
                }
            }
            for (Config config : insert) {
                if (LAYOUT.equals(config.table)) {
                    config.layout.formulas.add(config.key, config.row);
                    edited.add(config.layout);
                } else {
                    insert(db, config);
                    if (FORMULA.equals(config.table)) formulaScopes.add(formulaScope(config.row));
                }
            }
            for (Map.Entry<Config, JsonObject> entry : attributes.entrySet()) {
                update(db, LINKAGE, entry.getValue(), "nodeid=? and id=?", target.id, value(entry.getKey().row, "id"));
            }
            visibility.forEach((layout, cells) -> {
                cells.forEach(E9FieldSync::setHidden);
                edited.add(layout);
            });
            for (Layout layout : target.layouts.values()) {
                boolean designChanged = edited.contains(layout);
                if (designChanged || layout.pluginChanged) layout.save(db, designChanged);
            }
            if (!formulaScopes.isEmpty()) rebuildFormulaQuotes(db, target, formulaScopes);
        }
    }

    private static final class Config {
        final NodeConfig node;
        final String table, key;
        final Layout layout;
        final JsonObject row;
        final Set<String> owners;
        final boolean unreadable;

        Config(NodeConfig node, String table, Layout layout, String key, JsonObject row, Set<String> owners, boolean unreadable) {
            this.node = node;
            this.table = table;
            this.layout = layout;
            this.key = key;
            this.row = row;
            this.owners = owners;
            this.unreadable = unreadable;
        }

        String formulaPlatform() {
            if (LINKAGE.equals(table)) return "other";
            String type = layout == null ? value(row, "layouttype") : layout.type;
            return "0".equals(type) || "2".equals(type) ? type : "other";
        }

        JsonObject payload() {
            if (LAYOUT.equals(table)) return row;
            return Snapshot.copyExcept(row, SCOPE_COLUMNS.toArray(new String[0]));
        }

        boolean matching(Collection<Config> values) {
            return values.stream().anyMatch(other -> sameLocation(other) && payload().equals(other.payload()));
        }

        boolean conflict(Collection<Config> values) {
            return values.stream().anyMatch(this::sameLocation);
        }

        private boolean sameLocation(Config other) {
            if (!table.equals(other.table) || layout != other.layout || !key.equals(other.key)) return false;
            if (FORMULA.equals(table)) return formulaScope(row).equals(formulaScope(other.row));
            return LAYOUT.equals(table) || owners.equals(other.owners);
        }

        Config forTarget(NodeConfig target, Layout destination) {
            boolean explicitLayout = destination != null;
            if (layout != null) {
                if (!explicitLayout) destination = layout.destination(target);
                if (destination == null || (LAYOUT.equals(table) && destination.formulas == null)) {
                    throw invalid("目标节点 " + target.id + " 缺少唯一且可用的对应表单布局（" + layout.key + "）。");
                }
                if (!layout.type.equals(destination.type) && usesCoordinates()) {
                    throw invalid("来源节点 " + node.id + " 的公式引用单元格坐标，无法同步到另一端的模板 " + destination.id + "。");
                }
            }
            JsonObject data = LAYOUT.equals(table) ? row : Snapshot.copyExcept(row, "id", "uuid");
            if (destination != null && FORMULA.equals(table)) {
                data.addProperty("layoutid", destination.id);
                if (explicitLayout) data.addProperty("layouttype", destination.type);
            }
            return new Config(target, table, destination, key, data, owners, false);
        }

        private boolean usesCoordinates() {
            if (!key.endsWith("#new#") && CELL_REFERENCE.matcher(key).find()) return true;
            for (String name : Arrays.asList("formula", "srcformulatxt", "formulatxt", "destcell", "cellrange")) {
                JsonElement value = row.get(name);
                if (value != null && CELL_REFERENCE.matcher(value.toString()).find()) return true;
            }
            return false;
        }
    }

    private static final class NodeConfig {
        final int id, version;
        final String key, form, bill, versionNumber;
        final Map<String, Layout> layouts = new LinkedHashMap<>();
        final Map<String, List<Config>> rows = new HashMap<>();

        void add(Config config) {
            for (String row : config.owners) rows.computeIfAbsent(row, unused -> new ArrayList<>()).add(config);
        }

        List<Config> row(String key) { return rows.getOrDefault(key, Collections.emptyList()); }

        Set<Config> configs() {
            Set<Config> unique = new LinkedHashSet<>();
            rows.values().forEach(unique::addAll);
            return unique;
        }

        NodeConfig(int id, int version, JsonObject row) {
            this.id = id;
            this.version = version;
            this.key = version + "/" + id;
            this.form = value(row, "formid").trim();
            this.bill = value(row, "isbill").trim();
            this.versionNumber = value(row, "version").trim();
        }
    }

    private static final class Layout {
        final NodeConfig node;
        final String id, key, type, view;
        final boolean active, inherited;
        String displayKey;
        final ParseExcelLayout codec;
        final JsonObject row;
        final JsonObject design, formulas;
        final Map<String, List<JsonObject>> cells = new LinkedHashMap<>();
        final Map<JsonObject, String> cellTables = new IdentityHashMap<>();
        final String pluginData;
        final boolean pluginEncrypted;
        JsonObject plugin;
        boolean pluginChanged;
        final boolean encrypted;

        Layout(NodeConfig node, JsonObject row, User user) {
            this.node = node;
            this.row = row;
            this.id = value(row, "id").trim();
            this.type = value(row, "type");
            this.view = value(row, "viewtype");
            this.active = "1".equals(value(row, "isactive"));
            this.inherited = !Integer.toString(node.id).equals(value(row, "nodeid"));
            String name = active ? "active" : value(row, "layoutname");
            this.key = type + "/" + view + "/" + name;
            String data = value(row, "datajson");
            encrypted = E9Snapshot.opaque(data);
            pluginData = value(row, "pluginjson");
            pluginEncrypted = E9Snapshot.opaque(pluginData);
            ParseExcelLayout parser = null;
            JsonObject root = null, formula = null;
            try {
                if (encrypted || pluginEncrypted) parser = new ParseExcelLayout(layoutArgs(row, user));
                if (encrypted) data = parser.decodeStr(data.trim());
                if (data != null && !data.trim().isEmpty()) {
                    root = TemplateReader.designJson(data);
                    JsonElement form = root.get("eformdesign");
                    if (form != null && form.isJsonObject()) {
                        JsonElement current = form.getAsJsonObject().get("formula");
                        if (current != null && current.isJsonObject()) formula = current.getAsJsonObject();
                        else if (current == null || current.isJsonNull()) {
                            formula = new JsonObject();
                        }
                    }
                }
            } catch (IOException | RuntimeException unreadable) {
                root = null;
                formula = null;
            }
            this.codec = parser;
            this.design = root;
            this.formulas = formula;
            if (root != null && root.get("eformdesign") != null && root.get("eformdesign").isJsonObject()) {
                collectCells(root.getAsJsonObject("eformdesign"));
            }
        }

        private void collectCells(JsonObject design) {
            LayoutVisibility.eachDesignCell(design, (table, cell) -> {
                String field = value(cell, "field").trim();
                if (!field.isEmpty() && !"0".equals(field)) {
                    cells.computeIfAbsent(fieldId(field), unused -> new ArrayList<>()).add(cell);
                    cellTables.put(cell, table);
                }
            });
        }

        List<List<String>> cellPositions(List<JsonObject> entries) {
            return entries.stream().map(cell -> Arrays.asList(cellTables.get(cell), value(cell, "id"))).collect(Collectors.toList());
        }

        JsonObject readPlugin() throws IOException {
            if (plugin == null && !pluginData.isEmpty()) {
                String data = pluginEncrypted ? codec.decodeStr(pluginData.trim()) : pluginData;
                plugin = TemplateReader.designJson(data);
            }
            return plugin;
        }

        boolean syncComment(JsonObject cell, boolean hidden) {
            if (pluginData.isEmpty() || !cellTables.containsKey(cell)) return false;
            try {
                boolean updated = LayoutVisibility.syncComment(readPlugin(), cellTables.get(cell), cell, hidden);
                pluginChanged |= updated;
                return updated;
            } catch (IOException | RuntimeException error) {
                throw new IllegalArgumentException("目标节点 " + node.id + " 的布局 " + id
                        + " 无法同步单元格 " + value(cell, "id") + " 的画布批注，请核对模板。", error);
            }
        }

        boolean editableDesign() {
            return !inherited && E9LayoutFieldSync.editable(row, design);
        }

        Layout destination(NodeConfig target) {
            Layout match = null;
            for (Layout candidate : target.layouts.values()) {
                if (!key.equals(candidate.key)) continue;
                if (match != null) return null;
                match = candidate;
            }
            return match;
        }

        private HashMap<String, String> layoutArgs(JsonObject row, User user) {
            HashMap<String, String> args = new HashMap<>();
            args.put("wfid", Integer.toString(node.version));
            args.put("nodeid", value(row, "nodeid"));
            args.put("formid", node.form);
            args.put("isbill", node.bill);
            args.put("modeid", id);
            args.put("type", value(row, "type"));
            args.put("languageid", Integer.toString(user.getLanguage()));
            args.put("requestid", "0");
            return args;
        }

        void save(Connection db, boolean designChanged) throws SQLException {
            JsonObject change = new JsonObject();
            if (designChanged) {
                if (formulas != null && formulas.size() > 0) design.getAsJsonObject("eformdesign").add("formula", formulas);
                change.addProperty("datajson", serialize(design, encrypted));
            }
            if (pluginChanged) change.addProperty("pluginjson", serialize(plugin, pluginEncrypted));
            update(db, LAYOUT, change, "workflowid=? and nodeid=? and id=?", node.version, node.id, id);
        }

        private String serialize(JsonObject document, boolean encode) {
            String data = JSON.toJson(document);
            if (!encode) return data;
            String encoded = codec.encodeStr(data);
            if (encoded == null || encoded.trim().isEmpty()) throw new IllegalStateException("E9 未能编码设计器布局。");
            return encoded;
        }
    }

    private static String hide(JsonObject cell) {
        JsonElement attrs = cell.get("attrs");
        return attrs != null && attrs.isJsonObject() ? value(attrs.getAsJsonObject(), "hide").trim() : "";
    }

    private static void setHidden(JsonObject cell, boolean hidden) {
        JsonElement attrs = cell.get("attrs");
        if (hidden && (attrs == null || !attrs.isJsonObject())) {
            attrs = new JsonObject();
            cell.add("attrs", attrs);
        }
        if (hidden) attrs.getAsJsonObject().addProperty("hide", "y");
        else attrs.getAsJsonObject().remove("hide");
    }

    private static List<String> formulaScope(JsonObject row) {
        return Arrays.asList(nullable(row, "layoutid"), nullable(row, "layouttype"));
    }

    private static String nullable(JsonObject row, String column) {
        JsonElement entry = row.get(column);
        return entry == null || entry.isJsonNull() ? null : entry.getAsString();
    }

    private static void rebuildFormulaQuotes(Connection db, NodeConfig target, Set<List<String>> scopes) throws SQLException {
        Map<String, Set<String>> functionIds = new HashMap<>();
        for (JsonObject function : query(db, "select id,name from workflow_formula union all select 1000+id,name from workflow_formula_db")) {
            functionIds.computeIfAbsent(value(function, "name").toUpperCase(Locale.ROOT), unused -> new LinkedHashSet<>())
                    .add(value(function, "id"));
        }
        for (List<String> scope : scopes) {
            String where = " where workflowid=? and nodeid=? and formid=? and isbill=?";
            List<Object> params = new ArrayList<>(Arrays.asList(target.version, target.id, target.form, target.bill));
            for (int i = 0; i < FORMULA_SCOPE_COLUMNS.size(); i++) {
                String value = scope.get(i);
                where += " and " + FORMULA_SCOPE_COLUMNS.get(i) + (value == null ? " is null" : "=?");
                if (value != null) params.add(value);
            }
            Map<String, Set<String>> formulaKeys = new LinkedHashMap<>();
            for (JsonObject row : query(db, "select formula,formulakey from " + FORMULA + where, params.toArray())) {
                String key = value(row, "formulakey");
                Matcher functions = FUNCTION.matcher(value(row, "formula"));
                while (functions.find()) {
                    Set<String> ids = functionIds.getOrDefault(functions.group(1).toUpperCase(Locale.ROOT), Collections.emptySet());
                    for (String id : ids) formulaKeys.computeIfAbsent(id, unused -> new LinkedHashSet<>()).add(key);
                }
            }
            execute(db, "delete from " + FORMULA_QUOTE + where, params.toArray());
            for (Map.Entry<String, Set<String>> entry : formulaKeys.entrySet()) {
                execute(db, "insert into " + FORMULA_QUOTE + " (formulaid,workflowid,formid,isbill,nodeid,version,layoutid,layouttype,formulakeys)"
                        + " values (?,?,?,?,?,?,?,?,?)", entry.getKey(), target.version, target.form, target.bill, target.id,
                        target.versionNumber.isEmpty() ? "0" : target.versionNumber, scope.get(0), scope.get(1), String.join(",", entry.getValue()));
            }
        }
    }

    static int positiveId(String value) {
        try {
            int id = Integer.parseInt(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) { }
        throw invalid("请选择有效的 E9 节点或版本。");
    }

    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }

    private static final Pattern COLUMN_NAME = Pattern.compile("[a-z_][a-z0-9_]*");

    static List<JsonObject> query(Connection db, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement(sql)) {
            bind(statement, values);
            try (ResultSet rs = statement.executeQuery()) {
                ResultSetMetaData columns = rs.getMetaData();
                String[] names = new String[columns.getColumnCount()];
                for (int index = 0; index < names.length; index++) {
                    String name = columns.getColumnLabel(index + 1).toLowerCase(Locale.ROOT);
                    if (!COLUMN_NAME.matcher(name).matches()) throw new SQLException("Unsupported E9 configuration column: " + name);
                    names[index] = name;
                }
                List<JsonObject> rows = new ArrayList<>();
                while (rs.next()) {
                    JsonObject row = new JsonObject();
                    for (int index = 0; index < names.length; index++) {
                        row.addProperty(names[index], rs.getString(index + 1));
                    }
                    rows.add(row);
                }
                return rows;
            }
        }
    }

    private static void delete(Connection db, Config config) throws SQLException {
        NodeConfig node = config.node;
        String where = "nodeid=?";
        List<Object> params = new ArrayList<>();
        params.add(node.id);
        Set<String> scoped = new HashSet<>(Arrays.asList("nodeid", "uuid"));
        if (FORMULA.equals(config.table)) {
            where += " and workflowid=?";
            params.add(node.version);
            scoped.add("workflowid");
            for (String column : FORMULA_SCOPE_COLUMNS) {
                String value = nullable(config.row, column);
                where += " and " + column + (value == null ? " is null" : "=?");
                if (value != null) params.add(value);
                scoped.add(column);
            }
        } else if (MODE_VIEW.equals(config.table)) {
            where += " and formid=? and isbill=?";
            params.add(node.form);
            params.add(node.bill);
            scoped.addAll(Arrays.asList("formid", "isbill"));
        }
        if (LINKAGE.equals(config.table)) {
            where += " and id=?";
            params.add(value(config.row, "id"));
        } else if (!value(config.row, "uuid").isEmpty()) {
            where += " and uuid=?";
            params.add(value(config.row, "uuid"));
        } else {
            // 历史配置可能没有 UUID，用原值定位，保留同一个字段或布局内的其他记录。
            for (Map.Entry<String, JsonElement> entry : config.row.entrySet()) {
                String column = entry.getKey();
                if (scoped.contains(column)) continue;
                JsonElement part = entry.getValue();
                where += " and " + column + (part.isJsonNull() ? " is null" : "=?");
                if (!part.isJsonNull()) params.add(part.getAsString());
            }
        }
        requireCount(1, execute(db, "delete from " + config.table + " where " + where, params.toArray()));
    }

    private static void insert(Connection db, Config config) throws SQLException {
        JsonObject row = Snapshot.copyExcept(config.row, "id", "uuid");
        addScope(row, row, config.node);
        insertRow(db, config.table, row, false);
    }

    private static void addScope(JsonObject data, JsonObject original, NodeConfig node) {
        data.addProperty("nodeid", node.id);
        if (original.has("workflowid")) data.addProperty("workflowid", node.version);
        if (original.has("formid")) data.addProperty("formid", node.form);
        if (original.has("isbill")) data.addProperty("isbill", node.bill);
    }

    private static JsonObject columns(JsonObject original, Collection<String> columns) {
        JsonObject selected = new JsonObject();
        if (original != null) {
            for (String column : columns) if (original.has(column)) selected.add(column, original.get(column));
        }
        return selected;
    }

    private static String writableColumn(E9Database database, String column) {
        return Arrays.asList("top", "left", "right").contains(column) ? database.quoteMarginColumn(column) : column;
    }

    private static String insertRow(Connection db, String table, JsonObject row, boolean returnId) throws SQLException {
        E9Database database = E9Database.detect(db);
        List<String> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : row.entrySet()) {
            columns.add(writableColumn(database, entry.getKey()));
            values.add(entry.getValue().isJsonNull() ? null : entry.getValue().getAsString());
        }
        String sql = "insert into " + database.table(table) + " (" + String.join(",", columns) + ") values ("
                + String.join(",", Collections.nCopies(columns.size(), "?")) + ")";
        if (!returnId) {
            requireCount(1, execute(db, sql, values.toArray()));
            return "";
        }
        // Oracle 的布局 ID 由 E9 触发器生成，需要显式请求 ID 列。
        try (PreparedStatement statement = database == E9Database.ORACLE
                ? db.prepareStatement(sql, new String[]{"ID"})
                : db.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bind(statement, values.toArray());
            requireCount(1, statement.executeUpdate());
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (keys.next()) return Integer.toString(positiveId(keys.getString(1)));
            }
        }
        throw new SQLException("E9 did not return a layout ID");
    }

    static void update(Connection db, String table, JsonObject changes, String where, Object... parameters) throws SQLException {
        if (changes.size() == 0) return;
        E9Database database = E9Database.detect(db);
        List<String> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : changes.entrySet()) {
            columns.add(writableColumn(database, entry.getKey()) + "=?");
            values.add(entry.getValue().isJsonNull() ? null : entry.getValue().getAsString());
        }
        Collections.addAll(values, parameters);
        requireCount(1, execute(db, "update " + database.table(table) + " set "
                + String.join(",", columns) + " where " + where, values.toArray()));
    }

    static final class StaleConfiguration extends RuntimeException {
        StaleConfiguration() { super("节点配置已变化或页面版本过旧，请重新读取并核对后再操作。"); }
    }

    static void requireCount(int expected, int actual) {
        if (actual != expected) throw new StaleConfiguration();
    }

    private static int execute(Connection db, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = db.prepareStatement(sql)) {
            bind(statement, values);
            return statement.executeUpdate();
        }
    }

    private static void bind(PreparedStatement statement, Object[] values) throws SQLException {
        for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
    }

    static final class Selection {
        Map<String, String> revisions;
        String type, mode, sourceLayoutType, targetLayoutType;
        List<Cell> sources;
        List<NodeRef> targets;
    }

    static final class PairSelection {
        Map<String, String> revisions;
        NodeRef source, target;
        List<PairItem> items;
    }

    static final class PairItem {
        String type, itemId, layoutId;
    }

    private static final class PairDeletion {
        Map<String, String> revisions;
        NodeRef target;
        List<PairItem> items;
    }

    private static final class Deletion {
        Map<String, String> revisions;
        String type, mode;
        boolean sharedRowConfirmed;
        List<Cell> cells;
    }

    static class NodeRef { String versionId, nodeId, layoutId, layoutType; }
    static final class Cell extends NodeRef {
        String rowId, platform;
        Set<String> rowFields, platforms;
    }
}
