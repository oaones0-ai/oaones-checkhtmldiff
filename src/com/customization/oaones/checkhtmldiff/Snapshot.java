package com.customization.oaones.checkhtmldiff;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.*;
import weaver.general.Util;

final class Snapshot {
    String flowId = "", flowName = "", version = "", versionTime = "", snapshotId = "";
    final List<Node> nodes = new ArrayList<>();
    final Map<String, Item> properties = new TreeMap<>();
    final Map<String, String> fieldLabels = new LinkedHashMap<>();
    final Map<String, String> nodeLineage = new HashMap<>();
    final Set<String> unreadableProps = new TreeSet<>();
    final List<Map<String, Object>> warnings = new ArrayList<>();

    Node node(String id, String name) {
        if (!id.isEmpty()) {
            for (Node node : nodes) {
                if (id.equals(node.id)) {
                    if (!name.isEmpty()) node.name = name;
                    return node;
                }
            }
        }
        Node node = new Node(id, name);
        nodes.add(node);
        return node;
    }

    void warn(String code, String nodeId, String subject, String message) {
        warnings.add(map("code", code, "nodeId", nodeId, "subject", subject, "message", message));
    }

    void put(Node node, String type, String id, JsonObject value) {
        Map<String, Item> items = node == null ? properties : node.properties;
        String key = type + "/" + id;
        if (items.containsKey(key)) {
            warn("PARSE_FAILED", node == null ? "" : node.id, id, "解析失败：配置标识重复，请核对来源。");
            int count = 2;
            while (items.containsKey(key + "#" + count)) count++;
            key += "#" + count;
        }
        items.put(key, new Item(type, id, value));
    }

    void failProperty(Node node, String type, String id, String message) {
        if (!id.isEmpty()) (node == null ? unreadableProps : node.unreadableProps).add(type + "/" + id);
        warn("PARSE_FAILED", node == null ? "" : node.id, id, message);
    }

    // Older Gson versions bundled with E9 do not expose deepCopy(). Only top-level keys change.
    static JsonObject copyExcept(JsonObject source, String... excludedKeys) {
        List<String> excluded = Arrays.asList(excludedKeys);
        JsonObject copy = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : source.entrySet()) {
            if (!excluded.contains(entry.getKey())) copy.add(entry.getKey(), entry.getValue());
        }
        return copy;
    }

    static String value(JsonObject object, String... keys) {
        for (String key : keys) {
            JsonElement value = object.get(key);
            if (value != null && value.isJsonPrimitive() && !value.getAsString().trim().isEmpty()) {
                return value.getAsString();
            }
        }
        return "";
    }

    static Map<String, Object> map(Object... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) map.put((String) entries[i], entries[i + 1]);
        return map;
    }

    List<Map<String, Object>> actionNodes() {
        List<Map<String, Object>> result = new ArrayList<>();
        Comparator<Action> order = Comparator
                .comparingInt((Action action) -> "before".equals(action.timing) ? 0 : "after".equals(action.timing) ? 1 : 2)
                .thenComparingInt(action -> Util.getIntValue(action.order, Integer.MAX_VALUE))
                .thenComparingInt(action -> Util.getIntValue(action.id, Integer.MAX_VALUE));
        List<Node> orderedNodes = new ArrayList<>(nodes);
        if (orderedNodes.stream().anyMatch(node -> !actionNodeValue(node, "nodeorder").isEmpty())) {
            orderedNodes.sort(Comparator
                    .comparingInt((Node node) -> Util.getIntValue(actionNodeValue(node, "nodeorder"), Integer.MAX_VALUE))
                    .thenComparingInt(node -> Util.getIntValue(actionNodeValue(node, "nodetype"), Integer.MAX_VALUE))
                    .thenComparingInt(node -> Util.getIntValue(node.id, Integer.MAX_VALUE)));
        }
        for (Node node : orderedNodes) {
            List<Action> actions = new ArrayList<>(node.actions);
            actions.sort(order);
            result.add(map("id", node.id, "name", node.name, "actions", actions));
        }
        return result;
    }

    private static String actionNodeValue(Node node, String key) {
        Item workflow = node.properties.get("node/workflow");
        return workflow == null ? "" : value(workflow.value, key);
    }

    static final class Action {
        final String id, name, interfaceId, timing, order;
        final boolean enabled;

        Action(JsonObject row) {
            id = value(row, "actionid", "id");
            name = value(row, "actionname", "name");
            interfaceId = value(row, "interfaceid", "interfaceId");
            String trigger = value(row, "ispreoperator", "timing").trim();
            timing = "1".equals(trigger) || "before".equals(trigger) ? "before"
                    : "0".equals(trigger) || "after".equals(trigger) ? "after" : "";
            String status = value(row, "isused", "enabled").trim();
            enabled = "1".equals(status) || "true".equalsIgnoreCase(status);
            order = value(row, "actionorder", "order").trim();
        }
    }

    static final class Node {
        final String id;
        String name, matchId, revision;
        PlatformLayout desktopLayout, mobileLayout;
        final List<Action> actions = new ArrayList<>();
        final Map<String, String> html = new TreeMap<>();
        final Map<String, String> layoutIds = new HashMap<>();
        final Map<String, String> inheritedLayoutKeys = new HashMap<>();
        final Set<String> layoutFields = new TreeSet<>();
        final Set<String> syncLayouts = new HashSet<>();
        final Map<String, Map<String, Integer>> designFields = new HashMap<>();
        final Map<String, Map<String, List<E9LayoutFieldSync.Cell>>> layoutFieldCells = new HashMap<>();
        final Map<String, Map<String, Set<String>>> layoutRowFieldsByPlatform = new TreeMap<>();
        final Set<String> unreadableProps = new TreeSet<>();
        final Set<String> unreadableHtml = new TreeSet<>();
        final Map<String, Item> properties = new TreeMap<>();

        Node(String id, String name) {
            this.id = id;
            this.matchId = id;
            this.name = name;
        }
    }

    static final class PlatformLayout {
        final E9ScriptBlock script;
        final Map<String, Integer> fields;
        final boolean designReadable, editable;

        PlatformLayout(Map<String, Integer> fields, boolean designReadable, boolean editable, E9ScriptBlock script) {
            this.script = script;
            this.fields = fields;
            this.designReadable = designReadable;
            this.editable = editable;
        }
    }

    static final class Item {
        final String type, id;
        final JsonObject value;

        Item(String type, String id, JsonObject value) {
            this.type = type;
            this.id = id;
            this.value = value;
        }
    }
}
