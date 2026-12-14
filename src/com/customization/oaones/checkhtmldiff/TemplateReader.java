package com.customization.oaones.checkhtmldiff;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import weaver.general.Util;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

final class TemplateReader {

    static Snapshot read(byte[] bytes, int limit) {
        try {
            if (bytes.length >= 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4) {
                return xml(unzip(bytes, limit));
            }
            int start = bytes.length >= 3 && (bytes[0] & 255) == 239 && (bytes[1] & 255) == 187
                    && (bytes[2] & 255) == 191 ? 3 : 0;
            while (start < bytes.length && bytes[start] >= 0 && Character.isWhitespace(bytes[start])) start++;
            if (start == bytes.length) throw new IllegalArgumentException("模板为空。");
            if (bytes[start] == '{') {
                try (JsonReader reader = new JsonReader(new InputStreamReader(
                        new ByteArrayInputStream(bytes, start, bytes.length - start), StandardCharsets.UTF_8))) {
                    JsonElement data = readJson(reader, 0);
                    if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("JSON trailing data");
                    return normalized(data.getAsJsonObject());
                }
            }
            return xml(bytes);
        } catch (IOException | SAXException | IllegalStateException error) {
            throw new IllegalArgumentException("模板内容无效，请提供 E9 .wewf 导出包或有效的 JSON/XML。");
        }
    }

    private static Snapshot xml(byte[] bytes) throws IOException, SAXException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler());
            Element root = parser.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
            if (root.getElementsByTagName("TABLE").getLength() > 0) {
                Map<String, List<JsonObject>> rows = new LinkedHashMap<>();
                NodeList tables = root.getElementsByTagName("TABLE");
                for (int i = 0; i < tables.getLength(); i++) {
                    Element table = (Element) tables.item(i);
                    String name = table.getAttribute("TABLENAME").toLowerCase(Locale.ROOT);
                    if (!nativeTable(name)) continue;
                    JsonObject row = new JsonObject();
                    for (Element column : children(table)) {
                        if (!"FIELD".equals(column.getTagName()) || !column.hasAttribute("FIELDTYPE")) continue;
                        String field = column.getAttribute("FIELDNAME").toLowerCase(Locale.ROOT);
                        row.addProperty(field, column.hasAttribute("FIELDVALUE") ? column.getAttribute("FIELDVALUE")
                                : column.getTextContent());
                    }
                    if (row.size() == 0) continue;
                    if (!row.has("id") && !table.getAttribute("PRIMARYKEYVALUE").isEmpty()) {
                        row.addProperty("id", table.getAttribute("PRIMARYKEYVALUE"));
                    }
                    rows.computeIfAbsent(name, key -> new ArrayList<>()).add(row);
                }
                List<JsonObject> actions = rows.remove("workflowactionset");
                Snapshot snapshot = E9Snapshot.fromRows(rows, null);
                if (actions != null) readNativeActions(snapshot, actions);
                return snapshot;
            }
            JsonElement data = toJson(root, 0);
            if (!data.isJsonObject()) throw new IllegalArgumentException("XML 模板缺少流程定义。");
            return normalized(data.getAsJsonObject());
        } catch (ParserConfigurationException error) {
            throw new IllegalArgumentException("当前 E9 环境无法安全读取 XML 模板。");
        }
    }

    private static void readNativeActions(Snapshot snapshot, List<JsonObject> actions) {
        Map<String, Snapshot.Node> nodes = new HashMap<>();
        for (Snapshot.Node node : snapshot.nodes) {
            if (!node.id.isEmpty()) nodes.put(node.id, node);
        }
        for (JsonObject row : actions) {
            Snapshot.Node node = nodes.get(value(row, "nodeid").trim());
            if (node != null && Util.getIntValue(value(row, "nodelinkid"), 0) <= 0) {
                node.actions.add(new Snapshot.Action(row));
            }
        }
    }

    private static boolean nativeTable(String name) {
        return "htmllabelindex".equals(name) || "htmllabelinfo".equals(name)
                || "workflowactionset".equals(name) || name.matches("workflow_(base|versionnoderelation|browdef(_field)?|billfield|formdict(detail)?|formfield|fieldlable|selectitem|nodebase|flownode(html)?|"
                + "modeview|margin|nodelink|nodeform(group)?|nodefieldattr|nodehtmllayout|formula(_htmllayout)?|"
                + "datainput_(entry|main|table|field)|bdf_.+)");
    }

    private static JsonElement toJson(Element element, int depth) {
        if (depth > 80) throw new IllegalArgumentException("模板嵌套层级过深。");
        List<Element> children = children(element);
        NamedNodeMap attrs = element.getAttributes();
        String tag = element.getTagName();
        if (Arrays.asList("nodes", "fields", "formulas", "sqls", "layouts", "actions").contains(tag)) {
            JsonArray list = new JsonArray();
            for (Element child : children) list.add(toJson(child, depth + 1));
            return list;
        }
        if (children.isEmpty() && attrs.getLength() == 0) return new JsonPrimitive(element.getTextContent());
        JsonObject object = new JsonObject();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node attr = attrs.item(i);
            object.addProperty(attr.getNodeName(), attr.getNodeValue());
        }
        for (Element child : children) {
            String key = child.getTagName();
            if ("property".equals(key) && child.hasAttribute("name")) {
                object.addProperty(child.getAttribute("name"), child.hasAttribute("value")
                        ? child.getAttribute("value") : child.getTextContent());
                continue;
            }
            JsonElement value = toJson(child, depth + 1);
            if (object.has(key)) {
                JsonElement previous = object.get(key);
                JsonArray list = previous.isJsonArray() ? previous.getAsJsonArray() : new JsonArray();
                if (!previous.isJsonArray()) list.add(previous);
                list.add(value);
                object.add(key, list);
            } else {
                object.add(key, value);
            }
        }
        if (children.isEmpty() && !element.getTextContent().trim().isEmpty()) {
            object.addProperty("text", element.getTextContent());
        }
        return object;
    }

    private static List<Element> children(Element parent) {
        List<Element> result = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element) result.add((Element) node);
        }
        return result;
    }

    private static Snapshot normalized(JsonObject input) {
        if (input.has("data") && input.get("data").isJsonObject() && !input.has("nodes")) {
            input = input.getAsJsonObject("data");
        }
        JsonObject info = input.has("baseInfo") && input.get("baseInfo").isJsonObject()
                ? input.getAsJsonObject("baseInfo") : input;
        Snapshot out = new Snapshot();
        out.flowId = value(info, "flowId", "workflowId").trim();
        out.flowName = value(info, "flowName", "workflowName", "name").trim();
        out.version = value(info, "version", "versionId", "versionNumber").trim();
        out.versionTime = value(info, "versionTime", "updatedAt").trim();
        out.snapshotId = value(info, "snapshotId").trim();
        if (!input.has("nodes") && out.flowId.isEmpty()) throw new IllegalArgumentException("模板缺少流程 ID 和节点列表。");
        for (JsonElement data : array(out, null, input, "nodes")) {
            if (!data.isJsonObject()) {
                out.warn("PARSE_FAILED", "", "nodes", "解析失败：节点记录格式无效。");
                continue;
            }
            JsonObject row = data.getAsJsonObject();
            String id = value(row, "nodeId", "id").trim();
            if (!id.isEmpty() && out.nodes.stream().anyMatch(node -> id.equals(node.id))) {
                out.warn("PARSE_FAILED", id, "nodes", "解析失败：节点 ID 重复，已保留第一条。");
                continue;
            }
            Snapshot.Node node = out.node(id, value(row, "nodeName", "name"));
            JsonObject properties = Snapshot.copyExcept(row, "id", "nodeId", "html", "layoutHtml",
                    "encryptedHtml", "layouts", "fields", "formulas", "sqls", "actions");
            out.put(node, "node", "base", properties);
            addHtml(out, node, "default", row);
            int layout = 0;
            for (JsonElement item : array(out, node, row, "layouts")) {
                layout++;
                if (item.isJsonObject()) {
                    JsonObject obj = item.getAsJsonObject();
                    String key = value(obj, "id", "type", "name");
                    addHtml(out, node, key.isEmpty() ? "layout-" + layout : key, obj);
                } else out.warn("PARSE_FAILED", node.id, "layouts", "解析失败：布局记录格式无效。");
            }
            for (JsonElement action : array(out, node, row, "actions")) {
                if (action.isJsonObject()) node.actions.add(new Snapshot.Action(action.getAsJsonObject()));
                else out.warn("PARSE_FAILED", node.id, "actions", "解析失败：Action 记录格式无效。");
            }
            properties(out, node, row);
        }
        properties(out, null, input);
        return out;
    }

    private static void addHtml(Snapshot out, Snapshot.Node node, String key, JsonObject row) {
        JsonElement html = row.has("html") ? row.get("html") : row.get("layoutHtml");
        boolean encrypted = row.has("encryptedHtml") && !row.get("encryptedHtml").isJsonNull()
                && !(row.get("encryptedHtml").isJsonPrimitive() && "false".equalsIgnoreCase(row.get("encryptedHtml").getAsString()));
        if ((html == null || html.isJsonNull()) && !encrypted) return;
        if (node.html.containsKey(key) || node.unreadableHtml.contains(key)) {
            out.warn("PARSE_FAILED", node.id, key, "解析失败：布局标识重复，已保留第一条。");
            return;
        }
        if (html != null && html.isJsonPrimitive() && !E9Snapshot.opaque(html.getAsString()) && !encrypted) {
            String source = html.getAsString();
            node.html.put(key, source);
            LayoutVisibility.readHtml(out, node, key, source);
        } else {
            node.unreadableHtml.add(key);
            out.warn("PARSE_FAILED", node.id, key, "解析失败：节点 HTML 为密文或格式无效。");
        }
    }

    private static JsonArray array(Snapshot out, Snapshot.Node node, JsonObject data, String key) {
        if (data.has(key)) {
            if (data.get(key).isJsonArray()) return data.getAsJsonArray(key);
            out.warn("PARSE_FAILED", node == null ? "" : node.id, key, "解析失败：清单格式无效。");
        }
        return new JsonArray();
    }

    private static void properties(Snapshot out, Snapshot.Node node, JsonObject data) {
        readItems(out, node, data, "fields", "field");
        readItems(out, node, data, "formulas", "formula");
        readItems(out, node, data, "sqls", "sql");
    }

    private static void readItems(Snapshot out, Snapshot.Node node, JsonObject data, String list, String type) {
        for (JsonElement item : array(out, node, data, list)) {
            Snapshot.Node owner = node;
            if (!item.isJsonObject()) {
                out.warn("PARSE_FAILED", node == null ? "" : node.id, list, "解析失败：配置记录格式无效。");
                continue;
            }
            JsonObject row = item.getAsJsonObject();
            String nodeId = value(row, "nodeId");
            if (owner == null && !nodeId.isEmpty()) owner = out.node(nodeId, "");
            String id = value(row, "id", type.equals("field") ? "fieldId" : type + "Id", "key", "name", "fieldId");
            String expression = value(row, "expression", "formula", "sql", "text");
            if (id.isEmpty() || E9Snapshot.opaque(expression)
                    || "true".equalsIgnoreCase(value(row, "encrypted", "parseFailed"))) {
                out.failProperty(owner, type, id, "解析失败：配置缺少标识或内容无法读取。");
                continue;
            }
            out.put(owner, type, id, Snapshot.copyExcept(row, "nodeId"));
        }
    }

    static JsonObject designJson(String text) throws IOException {
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            JsonElement tree = readJson(reader, 0);
            if (!tree.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("invalid design JSON");
            return tree.getAsJsonObject();
        } catch (IllegalStateException invalid) {
            throw new IOException("invalid design JSON", invalid);
        }
    }

    private static JsonElement readJson(JsonReader reader, int depth) throws IOException {
        if (depth > 80) throw new IOException("JSON depth");
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                JsonObject obj = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if (obj.has(key)) throw new IOException("duplicate key");
                    obj.add(key, readJson(reader, depth + 1));
                }
                reader.endObject();
                return obj;
            case BEGIN_ARRAY:
                JsonArray list = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) list.add(readJson(reader, depth + 1));
                reader.endArray();
                return list;
            case STRING: return new JsonPrimitive(reader.nextString());
            case NUMBER: return new JsonPrimitive(new com.google.gson.internal.LazilyParsedNumber(reader.nextString()));
            case BOOLEAN: return new JsonPrimitive(reader.nextBoolean());
            case NULL:
                reader.nextNull();
                return JsonNull.INSTANCE;
            default: throw new IOException("invalid JSON");
        }
    }

    private static byte[] unzip(byte[] bytes, int limit) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            int entries = 0;
            int total = 0;
            byte[] found = null;
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                if (++entries > 256) throw new IllegalArgumentException("模板包包含过多条目。");
                boolean workflow = entry.getName().equalsIgnoreCase("workflow.xml");
                if (workflow && found != null) throw new IllegalArgumentException("模板包包含多个 workflow.xml。");
                ByteArrayOutputStream content = workflow ? new ByteArrayOutputStream() : null;
                byte[] buffer = new byte[8192];
                for (int count; (count = zip.read(buffer)) != -1;) {
                    total += count;
                    if (total > limit) throw new IllegalArgumentException("模板解压后超过大小限制。");
                    if (content != null) content.write(buffer, 0, count);
                }
                if (content != null) found = content.toByteArray();
            }
            if (found == null) throw new IllegalArgumentException("模板包缺少 workflow.xml。");
            return found;
        }
    }
}
