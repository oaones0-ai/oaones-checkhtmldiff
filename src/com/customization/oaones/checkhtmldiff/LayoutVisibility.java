package com.customization.oaones.checkhtmldiff;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

final class LayoutVisibility {
    private static final int VISIBLE = 1;
    private static final int HIDDEN = 2;
    private static final String HIDE_TIP = "隐藏内容 : 是\n";
    private static final Pattern HIDE_LINE = Pattern.compile("(?m)^\\h*隐藏内容\\h*[:：]\\h*是\\h*(?:\\r?\\n|\\z)");
    private static final Pattern FIELD_CONTROL = Pattern.compile("(?i)^\\$?field_?(-?\\d+)(?:_\\d+)?\\$?$");
    private static final Pattern FIELD_PLACEHOLDER = Pattern.compile("(?i)\\$field_?(-?\\d+)\\$|\\$\\{(?:field[.:])?([\\w-]+)\\}");
    private static final Pattern DISPLAY_NONE = Pattern.compile("(?i)(?:^|;)\\s*display\\s*:\\s*none\\s*(?:!important\\s*)?(?:;|$)");
    private static final List<String> FIELD_REFERENCES = Arrays.asList("_fieldid", "fieldid", "data-field-id", "data-field");
    private static final String FIELD_ATTRIBUTES = "[_fieldid], [fieldid], [data-field-id], [data-field], [id], [name]";

    static Map<String, Integer> designFields(JsonObject design) {
        Map<String, Integer> fields = new LinkedHashMap<>();
        boolean hasTables = eachDesignCell(design, (table, cell) -> {
            JsonElement attrs = cell.get("attrs");
            boolean hidden = attrs != null && attrs.isJsonObject()
                    && "y".equalsIgnoreCase(value(attrs.getAsJsonObject(), "hide").trim());
            addField(fields, value(cell, "field").trim(), hidden);
        });
        return hasTables ? fields : null;
    }

    static boolean eachDesignCell(JsonObject design, BiConsumer<String, JsonObject> visitor) {
        JsonElement tables = design.get("etables");
        if (tables == null || !tables.isJsonObject()) return false;
        boolean hasCells = false;
        for (Map.Entry<String, JsonElement> table : tables.getAsJsonObject().entrySet()) {
            if (!table.getValue().isJsonObject()) continue;
            JsonElement cells = table.getValue().getAsJsonObject().get("ec");
            if (cells == null || !cells.isJsonArray()) continue;
            hasCells = true;
            for (JsonElement item : cells.getAsJsonArray()) {
                if (!item.isJsonObject()) continue;
                JsonObject cell = item.getAsJsonObject();
                // etype 3 is the value control. The label (etype 2) has a separate cell.
                if ("3".equals(value(cell, "etype"))) visitor.accept(table.getKey(), cell);
            }
        }
        return hasCells;
    }

    // E9 从 pluginjson 恢复画布批注，普通模板加载时不会根据 attrs.hide 补建批注。
    static boolean syncComment(JsonObject plugin, String table, JsonObject cell, boolean hidden) {
        String panel = ("emaintable".equals(table) ? "main" : table) + "_sheet";
        JsonObject sheet = activeSheet(plugin.getAsJsonObject(panel));
        JsonElement existing = sheet == null ? null : sheet.get("commentManager");
        boolean hasComments = existing != null && !existing.isJsonNull();
        if (!hidden && !hasComments) return false;
        String id = value(cell, "id");
        if (sheet == null || !id.matches("[0-9]+,[0-9]+")) {
            throw new IllegalArgumentException("无法定位目标画布 " + panel + " 的单元格 " + id);
        }
        JsonArray comments = hasComments ? existing.getAsJsonArray() : new JsonArray();
        for (int i = 0; i < comments.size(); i++) {
            JsonObject comment = comments.get(i).getAsJsonObject();
            if (!id.equals(value(comment, "rowIndex") + "," + value(comment, "colIndex"))) continue;
            String text = value(comment, "text");
            Matcher tip = HIDE_LINE.matcher(text);
            if (hidden == tip.find()) return false;
            String updated = hidden ? HIDE_TIP + text : tip.replaceAll("");
            if (updated.trim().isEmpty()) {
                comments.remove(i);
                if (comments.size() == 0) sheet.remove("commentManager");
            } else {
                comment.addProperty("text", updated);
            }
            return true;
        }
        if (!hidden) return false;
        comments.add(newComment(cell, id));
        sheet.add("commentManager", comments);
        return true;
    }

    static JsonObject activeSheet(JsonObject panel) {
        if (panel == null || !panel.has("sheets")) return null;
        JsonElement sheets = panel.get("sheets");
        int active = panel.has("activeSheetIndex") ? panel.get("activeSheetIndex").getAsInt() : 0;
        if (sheets.isJsonArray()) {
            JsonArray list = sheets.getAsJsonArray();
            return active >= 0 && active < list.size() ? list.get(active).getAsJsonObject() : null;
        }
        int position = 0;
        for (Map.Entry<String, JsonElement> entry : sheets.getAsJsonObject().entrySet()) {
            JsonObject sheet = entry.getValue().getAsJsonObject();
            String index = value(sheet, "index", "_index");
            if (active == (index.isEmpty() ? position : Integer.parseInt(index))) return sheet;
            position++;
        }
        return null;
    }

    private static JsonObject newComment(JsonObject cell, String id) {
        String[] coordinates = id.split(",");
        JsonObject comment = new JsonObject();
        comment.addProperty("rowIndex", Integer.parseInt(coordinates[0]));
        comment.addProperty("colIndex", Integer.parseInt(coordinates[1]));
        StringBuilder text = new StringBuilder(HIDE_TIP);
        int height = 30;
        JsonElement attrs = cell.get("attrs");
        if (attrs != null && attrs.isJsonObject()) {
            for (Map.Entry<String, JsonElement> attr : attrs.getAsJsonObject().entrySet()) {
                if ("hide".equals(attr.getKey()) || !attr.getValue().isJsonPrimitive()) continue;
                text.append(attr.getKey()).append(" : ").append(attr.getValue().getAsString()).append('\n');
                height += 22;
            }
        }
        comment.addProperty("text", text.toString());
        comment.addProperty("height", Math.max(50, height));
        JsonObject location = new JsonObject();
        location.addProperty("x", 50);
        location.addProperty("y", -50);
        comment.add("location", location);
        comment.addProperty("backColor", "yellow");
        comment.addProperty("showShadow", true);
        return comment;
    }

    static void readHtml(Snapshot out, Snapshot.Node node, String key, String html) {
        put(out, node, key, htmlFields(html));
    }

    static Map<String, Integer> htmlFields(String html) {
        Map<String, Integer> fields = new LinkedHashMap<>();
        for (Element cell : Jsoup.parse(html).select("td, th")) {
            // The E9 designer puts the custom style on the cell or its content wrapper.
            boolean hidden = hidden(cell) || (cell.children().size() == 1
                    && "div".equals(cell.child(0).tagName()) && hidden(cell.child(0)));
            addField(fields, fieldId(cell), hidden);
            for (Element part : cell.select(FIELD_ATTRIBUTES)) {
                if (part.equals(cell)) continue;
                boolean hiddenPart = hidden;
                Element owner = part;
                while (owner != null && !"td".equals(owner.tagName()) && !"th".equals(owner.tagName())) {
                    hiddenPart |= owner.hasClass("span_mc") && hidden(owner);
                    owner = owner.parent();
                }
                if (cell.equals(owner)) addField(fields, fieldId(part), hiddenPart);
            }
            if (cell.select("table").isEmpty()) {
                Matcher placeholders = FIELD_PLACEHOLDER.matcher(cell.text());
                while (placeholders.find()) {
                    addField(fields, placeholders.group(1) == null ? placeholders.group(2) : placeholders.group(1), hidden);
                }
            }
        }
        return fields;
    }

    private static boolean hidden(Element element) {
        return "y".equalsIgnoreCase(element.attr("hide").trim()) || element.hasAttr("hidden")
                || DISPLAY_NONE.matcher(element.attr("style")).find();
    }

    private static String fieldId(Element part) {
        for (String name : FIELD_REFERENCES) {
            String raw = part.attr(name).trim();
            Matcher control = FIELD_CONTROL.matcher(raw);
            if (control.matches()) return control.group(1);
            if (raw.matches("[\\w-]+")) return raw;
        }
        for (String name : Arrays.asList("id", "name")) {
            Matcher control = FIELD_CONTROL.matcher(part.attr(name).trim());
            if (control.matches()) return control.group(1);
        }
        return "";
    }

    private static void addField(Map<String, Integer> fields, String field, boolean hidden) {
        if (!field.isEmpty() && !"0".equals(field)) {
            fields.merge(field, hidden ? HIDDEN : VISIBLE, (previous, current) -> previous | current);
        }
    }

    static void put(Snapshot out, Snapshot.Node node, String key, Map<String, Integer> fields) {
        fields.forEach((field, state) -> {
            if ((state & HIDDEN) == 0) return;
            JsonObject config = new JsonObject();
            config.addProperty("cellhidden", state == HIDDEN ? "1" : "partial");
            out.put(node, "field", field + "/layout_cell/" + key, config);
        });
    }
}
