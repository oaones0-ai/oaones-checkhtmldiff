package com.customization.oaones.checkhtmldiff;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

final class E9LayoutFieldRemoval {
    private static final Pattern FIELD_ID = Pattern.compile("[1-9][0-9]*");
    private static final Pattern FIELD_ID_IN_TEXT = Pattern.compile("(?<![0-9])[1-9][0-9]*(?![0-9])");
    private static final Pattern POSITION = Pattern.compile("(0|[1-9][0-9]*),(0|[1-9][0-9]*)");
    private static final Pattern FIELD_TOKEN = Pattern.compile(
            "(?i)(?:\\bfield(?:label|name)?_?|\\$\\{(?:field[.:])?|\\b(?:main|sys|detail_\\d+)\\.|\\$)([1-9][0-9]*)(?![0-9])");
    private static final String[] FIELD_ATTRIBUTES = { "_fieldlabel", "_fieldid", "fieldid", "data-field-id", "data-field" };
    private static final Pattern DYNAMIC_REFERENCE = Pattern.compile("(?i)\\b(?:INDIRECT|OFFSET)\\s*\\(");
    private static final String COORDINATE = "\\$?([a-z]{1,4})\\$?([1-9][0-9]{0,6})(?![a-z0-9])";
    private static final String[] CELL_STYLE = {
        "id", "colspan", "rowspan", "font", "backgroundColor", "eborder"
    };

    private E9LayoutFieldRemoval() {}

    static boolean isFieldId(String id) {
        return FIELD_ID.matcher(id).matches();
    }

    static Set<String> fields(JsonObject tables) {
        Set<String> ids = new LinkedHashSet<>();
        if (tables == null) return ids;
        for (Map.Entry<String, JsonElement> table : tables.entrySet()) {
            JsonArray cells = array(object(table.getValue()), "ec");
            if (cells == null) continue;
            for (JsonElement entry : cells) {
                JsonObject cell = object(entry);
                if (cell == null) continue;
                String id = value(cell, "field").trim();
                if (isFieldId(id) && isFieldCell(value(cell, "etype"))) ids.add(id);
            }
        }
        return ids;
    }

    static JsonObject tables(JsonObject design) {
        return object(object(design, "eformdesign"), "etables");
    }

    static boolean isFieldCell(String type) {
        return "2".equals(type) || "3".equals(type) || "18".equals(type) || "19".equals(type);
    }

    static Set<String> remove(JsonObject design, JsonObject plugin, Set<String> fields, Set<String> labels,
                              String nodeFormulas) {
        JsonObject tables = tables(design);
        if (tables == null || !tables.has("emaintable")) throw unsupported("设计器表格结构无法识别");
        JsonElement formulas = design.getAsJsonObject("eformdesign").get("formula");
        if (formulas != null && !formulas.isJsonNull()) {
            if (!formulas.isJsonObject()) throw unsupported("模板公式格式无法识别");
            for (Map.Entry<String, JsonElement> formula : formulas.getAsJsonObject().entrySet()) {
                JsonObject item = object(formula.getValue());
                if (item == null || referencesField(item.toString(), fields)
                        || mentionsId(item.get("destfield"), fields) || hasDynamicReference(item.toString())) {
                    throw unsupported("模板含有依赖待删除字段或无法确认依赖的公式");
                }
            }
        }
        String formulaText = nodeFormulas + (formulas == null ? "" : formulas.toString());
        Set<String> removed = new LinkedHashSet<>();
        for (Map.Entry<String, JsonElement> table : tables.entrySet()) {
            JsonArray cells = array(object(table.getValue()), "ec");
            if (cells == null) throw unsupported("表格 " + table.getKey() + " 的单元格无法读取");
            Set<String> positions = new LinkedHashSet<>();
            for (int index = 0; index < cells.size(); index++) {
                JsonObject cell = object(cells.get(index));
                if (cell == null || !positions.add(value(cell, "id"))
                        || !POSITION.matcher(value(cell, "id")).matches()) {
                    throw unsupported("表格 " + table.getKey() + " 存在重复或无法定位的单元格");
                }
                String field = value(cell, "field").trim();
                if (!fields.contains(field)) continue;
                String type = value(cell, "etype");
                if (!isFieldCell(type) || !value(cell, "formula").isEmpty()
                        || referencesCell(formulaText, table.getKey(), cell)) {
                    throw unsupported("字段 " + field + " 使用特殊单元格或关联坐标公式");
                }
                if ("2".equals(type) || "18".equals(type)) {
                    String label = Jsoup.parseBodyFragment(value(cell, "evalue")).text().trim();
                    if (!label.isEmpty()) labels.add(label);
                }
                clearCanvas(plugin, table.getKey(), cell);
                JsonObject blank = new JsonObject();
                for (String key : CELL_STYLE) {
                    if (cell.has(key)) blank.add(key, cell.get(key));
                }
                blank.addProperty("etype", "0");
                blank.addProperty("evalue", "");
                cells.set(index, blank);
                removed.add(field);
            }
        }
        return removed;
    }

    private static void clearCanvas(JsonObject plugin, String table, JsonObject cell) {
        String panel = ("emaintable".equals(table) ? "main" : table) + "_sheet";
        JsonObject sheet = LayoutVisibility.activeSheet(object(plugin, panel));
        if (sheet == null) throw unsupported("画布 " + panel + " 无法定位");
        String[] position = value(cell, "id").split(",");
        JsonObject data = object(sheet, "data");
        JsonObject grid = object(data, "dataTable");
        JsonObject row = object(grid, position[0]);
        JsonObject slot = object(row, position[1]);
        if (slot == null || slot.has("formula") || slot.has("bindingPath")) {
            throw unsupported("画布 " + panel + " 的单元格 " + value(cell, "id") + " 无法安全清除");
        }
        slot.remove("value");
        JsonObject style = object(slot, "style");
        if (style != null) {
            style.remove("backgroundImage");
            style.remove("backgroundImageLayout");
            style.remove("textIndent");
        }
        JsonElement comments = sheet.get("commentManager");
        if (comments == null || comments.isJsonNull()) return;
        if (!comments.isJsonArray()) throw unsupported("画布 " + panel + " 的批注格式无法识别");
        JsonArray entries = comments.getAsJsonArray();
        for (int index = entries.size() - 1; index >= 0; index--) {
            JsonObject comment = object(entries.get(index));
            if (comment == null) throw unsupported("画布 " + panel + " 的批注无法读取");
            if (position[0].equals(value(comment, "rowIndex")) && position[1].equals(value(comment, "colIndex"))) {
                entries.remove(index);
            }
        }
        if (entries.size() == 0) sheet.remove("commentManager");
    }

    static void verifyHtml(String html, Set<String> fields, Set<String> labels) {
        if (html.trim().isEmpty()) throw unsupported("E9 未能生成 HTML");
        Document page = Jsoup.parseBodyFragment(html);
        Set<String> remaining = fieldMarkers(page);
        remaining.retainAll(fields);
        if (!remaining.isEmpty() || referencesField(html, fields)) {
            throw unsupported("HTML 仍包含待删除字段的标签、控件或引用");
        }
        for (String label : labels) {
            if (page.body().getAllElements().stream().anyMatch(element -> label.equals(element.ownText())
                    && !insideField(element))) {
                throw unsupported("HTML 仍包含无法关联字段的标签「" + label + "」");
            }
        }
    }

    static void verifyOtherFields(String before, String after, Set<String> fields) {
        if (before.trim().isEmpty()) throw unsupported("E9 未能生成原始 HTML");
        Set<String> original = fieldMarkers(Jsoup.parseBodyFragment(before));
        original.removeAll(fields);
        if (!original.equals(fieldMarkers(Jsoup.parseBodyFragment(after)))) {
            throw unsupported("HTML 中其他字段的布局发生变化");
        }
    }

    private static boolean insideField(Element element) {
        for (Element parent = element; parent != null; parent = parent.parent()) {
            if (parent.hasAttr("_fieldlabel") || parent.hasAttr("_fieldid")) return true;
        }
        return false;
    }

    private static Set<String> fieldMarkers(Document page) {
        Set<String> fields = new LinkedHashSet<>();
        for (Element element : page.select("[_fieldlabel], [_fieldid], [fieldid], [data-field-id], [data-field]")) {
            for (String key : FIELD_ATTRIBUTES) {
                String id = element.attr(key).trim().replaceFirst("^\\$\\[([0-9]+)]\\$$", "$1");
                if (isFieldId(id)) fields.add(id);
            }
        }
        return fields;
    }

    private static boolean referencesCell(String formulas, String table, JsonObject cell) {
        String[] position = value(cell, "id").split(",");
        int row = Integer.parseInt(position[0]) + 1;
        int col = Integer.parseInt(position[1]) + 1;
        int lastRow = row + span(cell, "rowspan") - 1;
        int lastCol = col + span(cell, "colspan") - 1;
        return referencesCoordinates(formulas, table, row, lastRow, col, lastCol);
    }

    static boolean referencesMovedRows(String formulas, String table, int firstRow) {
        return referencesCoordinates(formulas, table, firstRow + 1, Integer.MAX_VALUE, 1, Integer.MAX_VALUE);
    }

    private static boolean referencesCoordinates(String formulas, String table, int row, int lastRow, int col, int lastCol) {
        if (formulas.isEmpty()) return false;
        String scope = Pattern.quote("emaintable".equals(table) ? "main" : table);
        Matcher prefix = Pattern.compile("(?i)\\b" + scope + "[.!](?:formula)?(?=[a-z$])").matcher(formulas);
        Pattern coordinate = Pattern.compile("(?i)" + COORDINATE
                + "(?:\\s*:\\s*(?:" + scope + "[.!])?" + COORDINATE + ")?(?!\\s*:)");
        while (prefix.find()) {
            Matcher location = coordinate.matcher(formulas).region(prefix.end(), formulas.length());
            if (!location.lookingAt()) return true;
            int startCol = column(location.group(1));
            int startRow = Integer.parseInt(location.group(2));
            int endCol = location.group(3) == null ? startCol : column(location.group(3));
            int endRow = location.group(4) == null ? startRow : Integer.parseInt(location.group(4));
            if (col <= Math.max(startCol, endCol) && lastCol >= Math.min(startCol, endCol)
                    && row <= Math.max(startRow, endRow) && lastRow >= Math.min(startRow, endRow)) return true;
        }
        return false;
    }

    private static int column(String name) {
        int col = 0;
        for (int index = 0; index < name.length(); index++) {
            col = col * 26 + Character.toUpperCase(name.charAt(index)) - 'A' + 1;
        }
        return col;
    }

    private static int span(JsonObject cell, String key) {
        String span = value(cell, key);
        return span.isEmpty() ? 1 : Math.max(1, Integer.parseInt(span));
    }

    static boolean hasDynamicReference(String formula) {
        return DYNAMIC_REFERENCE.matcher(formula).find();
    }

    private static boolean mentionsId(JsonElement target, Set<String> fields) {
        if (target == null || target.isJsonNull()) return false;
        Matcher ids = FIELD_ID_IN_TEXT.matcher(target.toString());
        while (ids.find()) {
            if (fields.contains(ids.group())) return true;
        }
        return false;
    }

    static boolean referencesField(String text, Set<String> fields) {
        Matcher matcher = FIELD_TOKEN.matcher(text);
        while (matcher.find()) {
            if (fields.contains(matcher.group(1))) return true;
        }
        return false;
    }

    private static JsonObject object(JsonElement element) {
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent == null ? null : object(parent.get(key));
    }

    private static JsonArray array(JsonObject parent, String key) {
        JsonElement element = parent == null ? null : parent.get(key);
        return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
    }

    static IllegalArgumentException unsupported(String reason) {
        return new IllegalArgumentException(reason + "，无法安全删除字段。");
    }
}
