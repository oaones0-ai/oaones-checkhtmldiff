package com.customization.oaones.checkhtmldiff;

import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import static com.customization.oaones.checkhtmldiff.Snapshot.map;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

final class TemplateDiff {
    private static final Pattern COMMENT = Pattern.compile("(?ms)^[\\t ]*<!--(?:(?!-->).)*-->[\\t ]*\\R|<!--.*?-->");
    private static final Pattern FIELD = Pattern.compile("(?i)\\$field_?(-?\\d+)\\$|\\$\\{(?:field[.:])?([\\w-]+)\\}");
    private static final Pattern ATTR_FIELD = Pattern.compile("(?i)^(?:\\$?field_?)(-?\\d+)(?:_\\d+)?\\$?$");
    private static final Pattern QUALIFIED_ATTR = Pattern.compile("(?i)^(?:\\$\\[)?(?:main|detail_\\d+)\\.(-?\\d+|[a-z_]\\w*)(?:\\]\\$)?$");
    private static final Pattern DIRECT_ATTR = Pattern.compile("(?i)^(?:\\$\\[)?(-?\\d+)(?:\\]\\$)?$");
    private static final Pattern FORMULA_FIELD = Pattern.compile("(?i)\\[(?:main|detail_\\d+)\\.(-?\\d+|[a-z_][\\w]*)\\]");
    private static final Set<String> E9_FIELDS = new HashSet<>(Arrays.asList("-1", "-2", "-3", "-4", "-5"));

    private final List<Map<String, Object>> html = new ArrayList<>();
    private final List<Map<String, Object>> props = new ArrayList<>();
    private final List<Map<String, Object>> warnings = new ArrayList<>();
    private final Map<String, Integer> summary = new LinkedHashMap<>();
    private final boolean ignoreSpaces, ignoreNewlines, ignoreComments;
    private Snapshot pairBase, pairTarget;

    TemplateDiff(boolean ignoreSpaces, boolean ignoreNewlines, boolean ignoreComments) {
        this.ignoreSpaces = ignoreSpaces;
        this.ignoreNewlines = ignoreNewlines;
        this.ignoreComments = ignoreComments;
        for (String status : Arrays.asList("add", "update", "delete", "same")) summary.put(status, 0);
    }

    Map<String, Object> compare(Snapshot base, Snapshot target, String flowId, boolean cross) {
        validateVersions(base, target, flowId, cross);
        if (base.version.isEmpty()) base.warn("VERSION_MISSING", "", "", "模板未提供 E9 流程版本号。");
        copyWarnings(base, "base", "");
        if (cross) copyWarnings(target, "target", "");
        else audit(base);
        compareProps(null, null, base.properties, target.properties, base.unreadableProps, target.unreadableProps);
        Set<Snapshot.Node> available = new LinkedHashSet<>(target.nodes);
        Map<String, Snapshot.Node> byId = new HashMap<>();
        target.nodes.forEach(node -> {
            if (!node.matchId.isEmpty()) byId.put(node.matchId, node);
        });
        Map<Snapshot.Node, Snapshot.Node> matches = new LinkedHashMap<>();
        for (Snapshot.Node node : base.nodes) {
            Snapshot.Node exact = cross ? byId.get(node.matchId) : node;
            if (exact != null && available.remove(exact)) matches.put(node, exact);
        }
        if (cross) {
            Set<Snapshot.Node> unmatched = new LinkedHashSet<>(base.nodes);
            unmatched.removeAll(matches.keySet());
            for (Snapshot.Node node : unmatched) {
                Snapshot.Node guessed = closest(node, available);
                if (guessed != null && closest(guessed, unmatched) == node) {
                    matches.put(node, guessed);
                    available.remove(guessed);
                    warnings.add(map("code", "FUZZY_NODE_MATCH", "nodeId", node.id, "targetNodeId", guessed.id,
                            "message", "节点 ID 缺失，已按名称匹配「" + node.name + "」与「" + guessed.name + "」，请核对。"));
                } else if (node.id.isEmpty()) {
                    warnings.add(map("code", "UNMATCHED_NODE", "nodeId", node.id, "subject", node.name,
                            "message", "节点 ID 缺失，无法唯一确认对应节点。"));
                }
            }
        }
        for (Snapshot.Node node : base.nodes) compareNode(node, matches.get(node));
        for (Snapshot.Node node : available) {
            if (node.id.isEmpty()) warnings.add(map("code", "UNMATCHED_NODE", "nodeId", "",
                    "subject", node.name, "message", "对比版本的节点 ID 缺失，无法唯一确认对应节点。"));
            compareNode(null, node);
        }
        return report(baseInfo(base, target, cross ? "跨版本对比" : "同版本自检"), base, target);
    }

    Map<String, Object> compareNodes(Snapshot base, Snapshot target, String flowId, boolean cross,
                                     String baseNodeId, String targetNodeId) {
        validateVersions(base, target, flowId, cross);
        Snapshot.Node baseNode = selectedNode(base, baseNodeId);
        Snapshot.Node targetNode = selectedNode(target, targetNodeId);
        pairBase = base;
        pairTarget = target;
        copyWarnings(base, "base", baseNode.id);
        copyWarnings(target, "target", targetNode.id);
        for (Map<String, Object> warning : warnings) {
            boolean baseWarning = "base".equals(warning.get("side"));
            Map<String, Object> item = repairItem(warning, baseWarning ? baseNode : targetNode, baseWarning ? targetNode : baseNode);
            if (item != null) warning.put("syncItem", item);
        }
        compareNode(baseNode, targetNode);
        Map<String, Object> info = baseInfo(base, target, cross ? "跨版本对比" : "同版本节点对比");
        info.put("baseRevision", baseNode.revision);
        info.put("targetRevision", targetNode.revision);
        info.put("baseNodeId", baseNode.id);
        info.put("baseNodeName", baseNode.name);
        info.put("targetNodeId", targetNode.id);
        info.put("targetNodeName", targetNode.name);
        return report(info, base, target);
    }

    private Map<String, Object> repairItem(Map<String, Object> warning, Snapshot.Node damaged, Snapshot.Node source) {
        Object raw = warning.get("subject");
        if (!"PARSE_FAILED".equals(warning.get("code")) || !(raw instanceof String)) return null;
        String subject = (String) raw;
        if (damaged.layoutIds.containsKey(subject) && source.syncLayouts.contains(subject)) return map("type", "html", "itemId", subject);
        for (String type : Arrays.asList("formula", "sql")) {
            String key = type + "/" + subject;
            Snapshot.Item item = source.properties.get(key);
            if (damaged.unreadableProps.contains(key) && item != null && !source.unreadableProps.contains(key)) {
                Map<String, Object> repair = propertySyncItem(source, damaged, item, item);
                if (repair != null) warning.put("fieldIds", E9FieldSync.pairFields(item.type, item.id, item.value));
                return repair;
            }
        }
        return null;
    }

    private static Snapshot.Node selectedNode(Snapshot snapshot, String id) {
        return snapshot.nodes.stream().filter(node -> id.equals(node.id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("所选节点不属于对应的流程版本，或已不可用。"));
    }

    private static void validateVersions(Snapshot base, Snapshot target, String flowId, boolean cross) {
        if (cross) {
            if (flowId.isEmpty() || !flowId.equals(base.flowId) || !flowId.equals(target.flowId)) {
                throw new IllegalArgumentException("跨版本对比要求流程 ID 一致，请核对两个版本和输入的流程 ID。");
            }
            if (base.version.isEmpty() || target.version.isEmpty() || base.version.equalsIgnoreCase(target.version)) {
                throw new IllegalArgumentException("请提供同一流程的两个不同版本号。");
            }
        }
    }

    private static Map<String, Object> baseInfo(Snapshot base, Snapshot target, String mode) {
        return map("flowId", base.flowId, "flowName", base.flowName, "baseVersion", base.version,
                "targetVersion", target.version, "baseVersionTime", base.versionTime, "targetVersionTime", target.versionTime,
                "baseSnapshotId", base.snapshotId, "targetSnapshotId", target.snapshotId,
                "compareMode", mode, "comparedAt", Instant.now().toString());
    }

    private Map<String, Object> report(Map<String, Object> info, Snapshot base, Snapshot target) {
        Map<String, Object> baseNames = fieldNames(base);
        return map("baseInfo", info, "htmlDiffList", html, "propDiffList", props, "summary", summary, "warnList", warnings,
                "fieldNames", map("base", baseNames, "target", target == base ? baseNames : fieldNames(target)));
    }

    private static Map<String, Object> fieldNames(Snapshot snapshot) {
        Map<String, Map<String, String>> nodes = new LinkedHashMap<>();
        for (Snapshot.Node node : snapshot.nodes) {
            if (node.id.isEmpty()) continue;
            Map<String, String> names = fieldNames(node.properties);
            if (!names.isEmpty()) nodes.put(node.id, names);
        }
        Map<String, String> common = fieldNames(snapshot.properties);
        common.putAll(snapshot.fieldLabels);
        return map("common", common, "nodes", nodes);
    }

    private static Map<String, String> fieldNames(Map<String, Snapshot.Item> properties) {
        Map<String, String> names = new LinkedHashMap<>();
        for (Snapshot.Item item : properties.values()) {
            if (!"field".equals(item.type)) continue;
            String id = value(item.value, "fieldId", "fieldid").trim();
            if (id.isEmpty() && !item.id.contains("/")) id = item.id.trim();
            String name = value(item.value, "fieldLabel", "fieldlabel", "fieldLable", "fieldlable", "label",
                    "displayName", "name").trim();
            if (name.isEmpty() || name.matches("-?\\d+")) name = value(item.value, "fieldName", "fieldname", "description").trim();
            if (!id.isEmpty() && !name.isEmpty() && !id.equalsIgnoreCase(name)) {
                names.putIfAbsent(id.toLowerCase(Locale.ROOT), name);
            }
        }
        return names;
    }

    private void copyWarnings(Snapshot snapshot, String side, String nodeId) {
        for (Map<String, Object> warning : snapshot.warnings) {
            if (!nodeId.isEmpty() && !nodeId.equals(warning.get("nodeId"))) continue;
            Map<String, Object> row = new LinkedHashMap<>(warning);
            row.put("side", side);
            warnings.add(row);
        }
    }

    private void audit(Snapshot snapshot) {
        Set<String> common = new HashSet<>(E9_FIELDS);
        keys(snapshot.properties, common);
        for (Snapshot.Node node : snapshot.nodes) {
            Set<String> known = new HashSet<>(common);
            keys(node.properties, known);
            for (Map.Entry<String, String> layout : node.html.entrySet()) {
                Set<String> references = new LinkedHashSet<>();
                org.jsoup.nodes.Document dom = Jsoup.parse(layout.getValue());
                collect(FIELD, dom.text(), references);
                for (Element element : dom.select("[_fieldid], [fieldid], [data-field-id], [id], [name], [data-field]")) {
                    for (String name : Arrays.asList("_fieldid", "fieldid", "data-field-id", "data-field")) {
                        if (!element.hasAttr(name)) continue;
                        String attr = element.attr(name).trim();
                        if ("data-field-id".equals(name) || "data-field".equals(name)) {
                            if (attr.matches("[\\w-]+")) addRef(references, attr);
                        }
                        collect(DIRECT_ATTR, attr, references);
                        collect(QUALIFIED_ATTR, attr, references);
                        collect(ATTR_FIELD, attr, references);
                    }
                    collect(ATTR_FIELD, element.attr("id"), references);
                    collect(ATTR_FIELD, element.attr("name"), references);
                }
                checkReferences(node, "HTML_FIELD_MISSING", layout.getKey(), references, known);
            }
            auditFormulas(node, node.properties, known);
        }
        auditFormulas(null, snapshot.properties, common);
    }

    private static void keys(Map<String, Snapshot.Item> items, Set<String> names) {
        for (Snapshot.Item item : items.values()) {
            if (!item.type.equals("field")) continue;
            if (!item.id.contains("/")) addRef(names, item.id);
            addRef(names, value(item.value, "fieldname", "fieldName", "name"));
        }
    }

    private void auditFormulas(Snapshot.Node node, Map<String, Snapshot.Item> items, Set<String> known) {
        for (Snapshot.Item item : items.values()) {
            if (!item.type.equals("formula")) continue;
            Set<String> references = new LinkedHashSet<>();
            String owner = value(item.value, "fieldId", "fieldid");
            if (owner.matches("[\\w-]+")) addRef(references, owner);
            String formula = value(item.value, "expression", "formula", "formulatxt", "text");
            collect(FIELD, formula, references);
            collect(FORMULA_FIELD, formula, references);
            checkReferences(node, "FORMULA_FIELD_MISSING", item.id, references, known);
        }
    }

    private void checkReferences(Snapshot.Node node, String code, String item, Set<String> refs, Set<String> known) {
        for (String ref : refs) if (!known.contains(ref)) {
            warnings.add(map("code", code, "nodeId", node == null ? "" : node.id, "subject", item,
                    "message", ("HTML_FIELD_MISSING".equals(code) ? "HTML" : "公式") + " 引用了未定义字段「" + ref + "」。"));
        }
    }

    private static void collect(Pattern pattern, String text, Set<String> refs) {
        Matcher match = pattern.matcher(text);
        while (match.find()) {
            for (int i = 1; i <= match.groupCount(); i++) if (match.group(i) != null) addRef(refs, match.group(i));
        }
    }

    private static void addRef(Set<String> refs, String text) {
        String key = text.trim().toLowerCase(Locale.ROOT);
        if (!key.isEmpty() && !"0".equals(key)) refs.add(key);
    }

    private static Snapshot.Node closest(Snapshot.Node node, Set<Snapshot.Node> candidates) {
        String name = normalizedName(node.name);
        if (name.isEmpty() || name.length() > 100) return null;
        Snapshot.Node chosen = null;
        int best = Integer.MAX_VALUE;
        for (Snapshot.Node candidate : candidates) {
            if (!node.id.isEmpty() && !candidate.id.isEmpty()) continue;
            String other = normalizedName(candidate.name);
            if (other.isEmpty() || other.length() > 100 || Math.abs(name.length() - other.length()) > 3) continue;
            int score = name.equals(other) ? 0 : distance(name, other);
            if (score > 0 && (Math.min(name.length(), other.length()) < 3
                    || score > Math.min(3, Math.max(name.length(), other.length()) / 3))) continue;
            if (score < best) {
                chosen = candidate;
                best = score;
            } else if (score == best) chosen = null;
        }
        return chosen;
    }

    private static String normalizedName(String name) {
        return name.replaceAll("[\\p{Punct}\\p{P}\\s]+", "").toLowerCase(Locale.ROOT);
    }

    private static int distance(String a, String b) {
        int[] row = new int[b.length() + 1];
        for (int j = 0; j < row.length; j++) row[j] = j;
        for (int i = 0; i < a.length(); i++) {
            int diagonal = row[0]++;
            for (int j = 0; j < b.length(); j++) {
                int above = row[j + 1];
                row[j + 1] = Math.min(Math.min(row[j] + 1, above + 1),
                        diagonal + (a.charAt(i) == b.charAt(j) ? 0 : 1));
                diagonal = above;
            }
        }
        return row[b.length()];
    }

    private void compareNode(Snapshot.Node base, Snapshot.Node target) {
        Map<String, String> left = base == null ? Collections.emptyMap() : base.html;
        Map<String, String> right = target == null ? Collections.emptyMap() : target.html;
        for (String key : union(left.keySet(), right.keySet())) {
            if ((base != null && base.unreadableHtml.contains(key))
                    || (target != null && target.unreadableHtml.contains(key))) continue;
            String a = left.get(key), b = right.get(key);
            String[] aLines = lines(a);
            String[] bLines = lines(b);
            List<Map<String, Object>> fieldDiffs = pairBase == null ? Collections.emptyList() : layoutFieldDiffs(base, target, key);
            String status = status(a, b, Arrays.equals(aLines, bLines) && fieldDiffs.isEmpty());
            Map<String, Object> row = diffRow(base, target, "html", key, status, a, b);
            row.put("baseLayoutId", base == null ? "" : base.layoutIds.getOrDefault(key, ""));
            row.put("targetLayoutId", target == null ? "" : target.layoutIds.getOrDefault(key, ""));
            row.put("baseLayoutName", layoutName(base, key));
            row.put("targetLayoutName", layoutName(target, key));
            if (pairBase != null) {
                if (base.syncLayouts.contains(key)) row.put("baseSyncItem", map("type", "html", "itemId", key));
                if (target.syncLayouts.contains(key)) row.put("targetSyncItem", map("type", "html", "itemId", key));
                row.put("fieldDiffs", fieldDiffs);
                row.put("fieldDeleteItems", layoutFieldDeleteItems(base, target, key));
            }
            row.put("fragments", "same".equals(status) ? Collections.emptyList() : fragments(aLines, bLines));
            row.put("logicalLines", ignoreNewlines);
            html.add(row);
        }
        compareProps(base, target, comparisonProperties(base), comparisonProperties(target),
                base == null ? Collections.emptySet() : base.unreadableProps,
                target == null ? Collections.emptySet() : target.unreadableProps);
    }

    private static List<Map<String, Object>> layoutFieldDiffs(Snapshot.Node base, Snapshot.Node target, String layout) {
        Map<String, List<E9LayoutFieldSync.Cell>> left = base.layoutFieldCells.getOrDefault(layout, Collections.emptyMap());
        Map<String, List<E9LayoutFieldSync.Cell>> right = target.layoutFieldCells.getOrDefault(layout, Collections.emptyMap());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String field : left.keySet()) {
            List<E9LayoutFieldSync.CellPair> cells = E9LayoutFieldSync.match(left.get(field), right.get(field));
            if (cells.stream().noneMatch(E9LayoutFieldSync.CellPair::changed)) continue;
            Map<String, Object> item = map("type", "htmlField", "itemId", field + "/" + layout);
            rows.add(map("fieldId", field, "baseSyncItem", item, "targetSyncItem", item));
        }
        return rows;
    }

    private static List<Map<String, Object>> layoutFieldDeleteItems(Snapshot.Node base, Snapshot.Node target, String layout) {
        Map<String, List<E9LayoutFieldSync.Cell>> left = base.layoutFieldCells.getOrDefault(layout, Collections.emptyMap());
        Map<String, List<E9LayoutFieldSync.Cell>> right = target.layoutFieldCells.getOrDefault(layout, Collections.emptyMap());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String field : union(left.keySet(), right.keySet())) {
            if (!E9LayoutFieldRemoval.isFieldId(field)) continue;
            Map<String, Object> row = map("fieldId", field);
            if (left.containsKey(field)) row.put("baseDeleteItem", layoutFieldDeleteItem(base, field, layout));
            if (right.containsKey(field)) row.put("targetDeleteItem", layoutFieldDeleteItem(target, field, layout));
            rows.add(row);
        }
        return rows;
    }

    private static Map<String, Object> layoutFieldDeleteItem(Snapshot.Node node, String field, String layout) {
        return map("type", "htmlField", "itemId", field + "/" + layout, "layoutId", node.layoutIds.get(layout));
    }

    private Map<String, Snapshot.Item> comparisonProperties(Snapshot.Node node) {
        if (node == null) return Collections.emptyMap();
        if (pairBase == null) return node.properties;
        Map<String, Snapshot.Item> scoped = new TreeMap<>();
        for (Map.Entry<String, Snapshot.Item> entry : node.properties.entrySet()) {
            Snapshot.Item item = entry.getValue();
            String layout = storedFormulaLayout(node, item);
            if (layout.isEmpty()) scoped.put(entry.getKey(), item);
            else {
                String key = "formula/" + item.id + "/@layout/" + layout;
                if (scoped.putIfAbsent(key, item) != null) scoped.put(key + "/" + entry.getKey(), item);
            }
        }
        return scoped;
    }

    private static String storedFormulaLayout(Snapshot.Node node, Snapshot.Item item) {
        if (!"formula".equals(item.type) || item.id.startsWith("layout/")) return "";
        String id = value(item.value, "layoutid");
        if (id.isEmpty()) return "";
        return node.layoutIds.entrySet().stream().filter(entry -> id.equals(entry.getValue()))
                .map(Map.Entry::getKey).findFirst().orElse(node.inheritedLayoutKeys.getOrDefault(id, ""));
    }

    private static String layoutName(Snapshot.Node node, String key) {
        Snapshot.Item layout = node == null ? null : node.properties.get("node/layout/" + key);
        return layout == null ? "" : value(layout.value, "layoutname").trim();
    }

    private void compareProps(Snapshot.Node base, Snapshot.Node target, Map<String, Snapshot.Item> left,
                              Map<String, Snapshot.Item> right, Set<String> invalidBase, Set<String> invalidTarget) {
        for (String key : union(left.keySet(), right.keySet())) {
            Snapshot.Item a = left.get(key), b = right.get(key);
            Snapshot.Item item = b == null ? a : b;
            String rawKey = item.type + "/" + item.id;
            if (invalidBase.contains(key) || invalidTarget.contains(key) || invalidBase.contains(rawKey) || invalidTarget.contains(rawKey)) continue;
            boolean equal = a != null && b != null && a.value.equals(b.value);
            if (!equal && a != null && b != null && pairBase != null && !storedFormulaLayout(base, a).isEmpty()
                    && storedFormulaLayout(base, a).equals(storedFormulaLayout(target, b))) {
                equal = Snapshot.copyExcept(a.value, "layoutid").equals(Snapshot.copyExcept(b.value, "layoutid"));
            }
            Map<String, Object> row = diffRow(base, target, item.type, item.id, status(a, b, equal),
                    a == null ? null : a.value, b == null ? null : b.value);
            if ("node".equals(item.type) && item.id.startsWith("layout/")) {
                String layout = item.id.substring("layout/".length());
                String baseLayoutId = base == null ? "" : base.layoutIds.getOrDefault(layout, "");
                String targetLayoutId = target == null ? "" : target.layoutIds.getOrDefault(layout, "");
                if (!baseLayoutId.isEmpty()) row.put("baseLayoutId", baseLayoutId);
                if (!targetLayoutId.isEmpty()) row.put("targetLayoutId", targetLayoutId);
            }
            if (pairBase != null) {
                row.put("baseSyncItem", propertySyncItem(base, target, item, a));
                row.put("targetSyncItem", propertySyncItem(target, base, item, b));
                row.put("baseDeleteItem", E9FieldSync.pairDeleteItem(base, a));
                row.put("targetDeleteItem", E9FieldSync.pairDeleteItem(target, b));
            }
            props.add(row);
        }
    }

    private Map<String, Object> propertySyncItem(Snapshot.Node source, Snapshot.Node target,
            Snapshot.Item item, Snapshot.Item from) {
        String[] parts = item.id.split("/", 3);
        if ("field".equals(item.type) && parts.length == 3 && "layout_cell".equals(parts[1])) {
            Map<String, Integer> sourceFields = source.designFields.getOrDefault(parts[2], Collections.emptyMap());
            Map<String, Integer> targetFields = target.designFields.getOrDefault(parts[2], Collections.emptyMap());
            if (sourceFields.containsKey(parts[0]) && targetFields.containsKey(parts[0])) {
                return map("type", "field", "itemId", item.id);
            }
            return null;
        }
        if (from == null) return null;
        if ("node".equals(item.type) && item.id.startsWith("layout/") && !target.layoutIds.containsKey(item.id.substring(7))) return null;
        if ("node".equals(item.type) && "workflow_nodelink".equals(parts[0]) && !hasMatchingLink(source, target, from)) return null;
        if ("formula".equals(item.type)) {
            if (item.id.startsWith("layout/") && item.id.lastIndexOf('/') > 6) {
                String key = item.id.substring(7, item.id.lastIndexOf('/'));
                if (!target.syncLayouts.contains(key)) return null;
            } else {
                String layoutId = value(from.value, "layoutid");
                if (layoutId.matches("[1-9]\\d*")) {
                    String layout = storedFormulaLayout(source, from);
                    if (!target.layoutIds.containsKey(layout)) return null;
                }
            }
        }
        return E9FieldSync.pairItem(item.type, item.id, from.value);
    }

    private boolean hasMatchingLink(Snapshot.Node source, Snapshot.Node target, Snapshot.Item from) {
        String nodeId = value(from.value, "destnodeid");
        if (!nodeId.matches("[1-9]\\d*")) return false;
        Snapshot sourceVersion = pairBase.nodes.contains(source) ? pairBase : pairTarget;
        Snapshot targetVersion = sourceVersion == pairBase ? pairTarget : pairBase;
        boolean sameVersion = sourceVersion == targetVersion;
        String destination = sameVersion ? nodeId : sourceVersion.nodeLineage.getOrDefault(nodeId, nodeId);
        int matches = 0, namedMatches = 0;
        for (Snapshot.Item item : target.properties.values()) {
            if (!"node".equals(item.type) || !item.id.startsWith("workflow_nodelink/")) continue;
            String targetId = value(item.value, "destnodeid");
            String targetDestination = sameVersion ? targetId : targetVersion.nodeLineage.getOrDefault(targetId, targetId);
            if (value(from.value, "isreject").equals(value(item.value, "isreject"))
                    && destination.equals(targetDestination)) {
                matches++;
                if (value(from.value, "linkname").equals(value(item.value, "linkname"))) namedMatches++;
            }
        }
        return matches == 1 || namedMatches == 1;
    }

    private Map<String, Object> diffRow(Snapshot.Node base, Snapshot.Node target, String type, String id,
                                         String status, Object a, Object b) {
        summary.put(status, summary.get(status) + 1);
        Snapshot.Node node = target == null ? base : target;
        return map("nodeId", node == null ? "" : node.id, "nodeName", node == null ? "" : node.name,
                "baseNodeId", base == null ? "" : base.id, "targetNodeId", target == null ? "" : target.id,
                "type", type, "itemId", id, "changeType", status, "baseValue", a, "targetValue", b);
    }

    private static String status(Object a, Object b, boolean equal) {
        if (a == null) return "add";
        if (b == null) return "delete";
        return equal ? "same" : "update";
    }

    private static Set<String> union(Set<String> left, Set<String> right) {
        Set<String> keys = new TreeSet<>(left);
        keys.addAll(right);
        return keys;
    }

    private String[] lines(String html) {
        if (html == null) return new String[0];
        String text = html.replace("\r\n", "\n").replace('\r', '\n');
        if (ignoreComments) text = COMMENT.matcher(text).replaceAll("");
        if (ignoreSpaces) text = text.replaceAll("(?m)^[\\t\\p{Zs}]+(?=<)|(?<=>)[\\t\\p{Zs}]+(?=<|$)", "");
        if (ignoreNewlines) {
            text = text.replace("\n", "");
            return text.split("(?=<)", -1);
        }
        return text.split("\n", -1);
    }

    private static List<Map<String, Object>> fragments(String[] a, String[] b) {
        int i = 0;
        while (i < a.length && i < b.length && a[i].equals(b[i])) i++;
        int ae = a.length, be = b.length;
        while (ae > i && be > i && a[ae - 1].equals(b[be - 1])) { ae--; be--; }
        int m = ae - i, n = be - i;
        List<Map<String, Object>> rows = new ArrayList<>();
        if (m == 0 || n == 0) {
            appendChanges(rows, a, b, i, ae, i, be);
            return rows;
        }
        if ((long) (m + 1) * (n + 1) > 1_000_000 || m > 50000) {
            alignLarge(rows, a, b, i, ae, be);
            return rows;
        }
        int[][] lcs = new int[m + 1][n + 1];
        for (int x = m - 1; x >= 0; x--) {
            for (int y = n - 1; y >= 0; y--) {
                lcs[x][y] = a[i + x].equals(b[i + y]) ? 1 + lcs[x + 1][y + 1]
                        : Math.max(lcs[x + 1][y], lcs[x][y + 1]);
            }
        }
        int x = 0, y = 0, startX = 0, startY = 0;
        while (x < m && y < n) {
            if (a[i + x].equals(b[i + y])) {
                appendChanges(rows, a, b, i + startX, i + x, i + startY, i + y);
                startX = ++x;
                startY = ++y;
            } else if (lcs[x + 1][y] >= lcs[x][y + 1]) x++;
            else y++;
        }
        appendChanges(rows, a, b, i + startX, ae, i + startY, be);
        return rows;
    }

    // 超出 LCS 内存预算时按行寻找锚点。限制前探范围，避免重复行产生平方级扫描。
    private static void alignLarge(List<Map<String, Object>> rows, String[] a, String[] b,
                                   int start, int ae, int be) {
        int x = start, y = start;
        while (x < ae && y < be) {
            if (a[x].equals(b[y])) { x++; y++; continue; }
            int dx = 1, dy = 1;
            for (int d = 1; d <= 64; d++) {
                if (x + d < ae && a[x + d].equals(b[y])) { dx = d; dy = 0; break; }
                if (y + d < be && a[x].equals(b[y + d])) { dx = 0; dy = d; break; }
                if (x + d >= ae && y + d >= be) break;
                if (x + d < ae && y + d < be && a[x + d].equals(b[y + d])) break;
            }
            appendChanges(rows, a, b, x, x + dx, y, y + dy);
            x += dx;
            y += dy;
        }
        appendChanges(rows, a, b, x, ae, y, be);
    }

    private static void appendChanges(List<Map<String, Object>> rows, String[] a, String[] b,
                                      int ai, int ae, int bi, int be) {
        while (ai < ae || bi < be) {
            boolean left = ai < ae, right = bi < be;
            rows.add(map("changeType", left && right ? "update" : left ? "delete" : "add",
                    "baseLine", left ? ai + 1 : null, "targetLine", right ? bi + 1 : null,
                    "baseText", left ? a[ai++] : null, "targetText", right ? b[bi++] : null));
        }
    }
}
