package com.customization.oaones.checkhtmldiff;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import static com.customization.oaones.checkhtmldiff.E9LayoutFieldRemoval.unsupported;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

final class E9LayoutRowRemoval {
    private static final Pattern POSITION = Pattern.compile("(0|[1-9][0-9]*),(0|[1-9][0-9]*)");

    private E9LayoutRowRemoval() {}

    static Map<String, Set<String>> companions(JsonObject tables) {
        Map<String, Set<String>> companions = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> table : tables.entrySet()) {
            List<DesignCell> cells = readCells(table.getValue().getAsJsonObject());
            cells.removeIf(cell -> cell.field.isEmpty());
            Map<String, NavigableSet<Integer>> fieldRows = new LinkedHashMap<>();
            for (DesignCell cell : cells) {
                if (E9LayoutFieldRemoval.isFieldCell(value(cell.data, "etype"))) {
                    fieldRows.computeIfAbsent(cell.field, unused -> new TreeSet<>()).add(cell.row);
                }
            }
            fieldRows.forEach((field, rows) -> {
                Set<String> others = companions.computeIfAbsent(field, unused -> new LinkedHashSet<>());
                for (DesignCell cell : cells) {
                    if (!field.equals(cell.field) && intersects(rows, cell.row, cell.span)) {
                        others.add(cell.field);
                    }
                }
            });
        }
        return companions;
    }

    static int remove(JsonObject tables, JsonObject plugin, Set<String> selected, Set<String> labels, String dependencies) {
        int deletedRows = 0;
        for (Map.Entry<String, JsonElement> entry : tables.entrySet()) {
            String tableName = entry.getKey();
            JsonObject table = entry.getValue().getAsJsonObject();
            List<DesignCell> cells = readCells(table);
            NavigableSet<Integer> rows = new TreeSet<>();
            for (DesignCell cell : cells) {
                if (selected.contains(cell.field) && E9LayoutFieldRemoval.isFieldCell(value(cell.data, "etype"))) {
                    rows.add(cell.row);
                }
            }
            if (rows.isEmpty()) continue;
            String panelName = "emaintable".equals(tableName) ? "main" : tableName;
            if (E9LayoutFieldRemoval.referencesMovedRows(dependencies, tableName, rows.first())
                    || E9LayoutFieldRemoval.hasDynamicReference(dependencies)) {
                throw unsupported("表格 " + tableName + " 存在坐标公式或脚本引用");
            }
            Rows shift = new Rows(rows);
            removeDesignRows(table, cells, shift, labels);
            removeCanvasRows(plugin.getAsJsonObject(panelName + "_sheet"), shift);
            deletedRows += rows.size();
        }
        return deletedRows;
    }

    private static boolean intersects(NavigableSet<Integer> rows, int row, int count) {
        Integer removed = rows.ceiling(row);
        return removed != null && removed < (long) row + count;
    }

    private static List<DesignCell> readCells(JsonObject table) {
        JsonArray cells = table.getAsJsonArray("ec");
        if (cells == null) throw unsupported("布局单元格无法读取");
        List<DesignCell> result = new ArrayList<>();
        Set<String> positions = new LinkedHashSet<>();
        for (JsonElement entry : cells) {
            JsonObject data = entry.getAsJsonObject();
            String id = value(data, "id");
            if (!POSITION.matcher(id).matches() || !positions.add(id)) throw unsupported("布局单元格坐标无效");
            result.add(new DesignCell(data, id));
        }
        return result;
    }

    private static void removeDesignRows(JsonObject table, List<DesignCell> cells, Rows shift, Set<String> labels) {
        JsonObject heads = table.getAsJsonObject("rowheads");
        if (heads == null || shift.deleted.stream().anyMatch(row -> !heads.has("row_" + row))) {
            throw unsupported("布局行头无法定位");
        }
        requireEmpty(table, "floatingObjectArray");
        shift.shiftKeys(table, "rowheads", "row_");
        shift.shiftKeys(table, "rowattrs", "row_");
        for (String marker : new String[] {"edtitleinrow", "edtailinrow"}) {
            if (!table.has(marker)) continue;
            int row = integer(table, marker);
            if (shift.deleted.contains(row)) throw unsupported("待删除行包含明细标题或合计");
            table.addProperty(marker, Integer.toString(shift.index(row)));
        }
        JsonArray remaining = new JsonArray();
        for (DesignCell cell : cells) {
            if (!value(cell.data, "formula").isEmpty() && (shift.deleted.first() <= cell.row
                    || intersects(shift.deleted, cell.row, cell.span))) {
                throw unsupported("待删除或移动的布局单元格包含公式");
            }
            if (shift.deleted.contains(cell.row)) {
                String type = value(cell.data, "etype");
                if ("2".equals(type) || "18".equals(type)) {
                    String label = Jsoup.parseBodyFragment(value(cell.data, "evalue")).text().trim();
                    if (!label.isEmpty()) labels.add(label);
                }
                continue;
            }
            int row = shift.index(cell.row);
            int span = shift.length(cell.row, cell.span);
            if (row != cell.row) cell.data.addProperty("id", row + "," + cell.col);
            if (span != cell.span) cell.data.addProperty("rowspan", Integer.toString(span));
            remaining.add(cell.data);
        }
        table.add("ec", remaining);
    }

    private static void removeCanvasRows(JsonObject panel, Rows shift) {
        JsonObject sheet = LayoutVisibility.activeSheet(panel);
        if (sheet == null) throw unsupported("布局画布无法定位");
        for (String key : new String[] {"tables", "floatingObjects", "floatingObjectArray", "conditionalFormats",
                "names", "slicers", "charts", "shapes", "rowFilter"}) {
            requireEmpty(sheet, key);
        }
        requireEmpty(panel, "names");
        JsonObject group = sheet.getAsJsonObject("rowRangeGroup");
        if (group != null) {
            for (Map.Entry<String, JsonElement> entry : group.entrySet()) {
                if (!"itemsCount".equals(entry.getKey()) && !"direction".equals(entry.getKey())) {
                    requireEmpty(group, entry.getKey());
                }
            }
            shift.reduceCount(group, "itemsCount");
        }
        shift.reduceCount(sheet, "rowCount");
        for (String key : new String[] {"frozenRowCount", "frozenTrailingRowCount"}) {
            if (sheet.has(key) && integer(sheet, key) != 0) throw unsupported("布局画布包含冻结行");
        }
        shift.trimArray(sheet, "rows");
        for (String key : new String[] {"data", "rowHeaderData"}) {
            JsonObject data = sheet.getAsJsonObject(key);
            if (data == null) continue;
            JsonObject grid = data.getAsJsonObject("dataTable");
            if (grid != null) {
                for (Map.Entry<String, JsonElement> row : grid.entrySet()) {
                    for (Map.Entry<String, JsonElement> slot : row.getValue().getAsJsonObject().entrySet()) {
                        JsonObject cell = slot.getValue().getAsJsonObject();
                        if (cell.has("formula") || cell.has("bindingPath")) throw unsupported("布局画布包含公式或数据绑定");
                    }
                }
            }
            shift.reduceCount(data, "rowCount");
            shift.shiftKeys(data, "dataTable", "");
            shift.trimArray(data, "rowDataArray");
            shift.trimArray(data, "_rowDataArray");
        }
        shift.shiftRanges(sheet, "spans");
        shift.shiftRanges(sheet, "rowHeaderSpan");
        JsonArray comments = sheet.getAsJsonArray("commentManager");
        if (comments != null) {
            for (int i = comments.size() - 1; i >= 0; i--) {
                JsonObject comment = comments.get(i).getAsJsonObject();
                int row = integer(comment, "rowIndex");
                if (shift.deleted.contains(row)) comments.remove(i);
                else comment.addProperty("rowIndex", shift.index(row));
            }
        }
        // 编辑器在重新打开时会恢复默认选区。
        sheet.remove("activeRow");
        sheet.remove("selections");
    }

    static void verifyRows(String before, String after, int removed) {
        if (removed > 0 && Jsoup.parseBodyFragment(before).select("tr").size()
                - Jsoup.parseBodyFragment(after).select("tr").size() < removed) {
            throw unsupported("生成的 HTML 未移除全部目标表格行");
        }
    }

    private static void requireEmpty(JsonObject object, String key) {
        JsonElement item = object.get(key);
        if (item == null || item.isJsonNull() || (item.isJsonArray() && item.getAsJsonArray().size() == 0)
                || (item.isJsonObject() && item.getAsJsonObject().size() == 0)
                || (item.isJsonObject() && item.getAsJsonObject().size() == 1
                        && item.getAsJsonObject().has("rules") && item.getAsJsonObject().get("rules").isJsonArray()
                        && item.getAsJsonObject().getAsJsonArray("rules").size() == 0)
                || (item.isJsonPrimitive() && ("".equals(item.getAsString()) || "false".equals(item.getAsString())))) return;
        throw unsupported("布局包含 " + key + " 配置");
    }

    private static int integer(JsonObject object, String key) {
        int number = Integer.parseInt(value(object, key));
        if (number < 0) throw unsupported("布局中的 " + key + " 坐标无效");
        return number;
    }

    private static final class DesignCell {
        final JsonObject data;
        final int row, span;
        final String col, field;

        DesignCell(JsonObject data, String id) {
            this.data = data;
            int comma = id.indexOf(',');
            row = Integer.parseInt(id.substring(0, comma));
            col = id.substring(comma + 1);
            String cellSpan = value(data, "rowspan");
            span = cellSpan.isEmpty() ? 1 : Math.max(1, integer(data, "rowspan"));
            String idValue = value(data, "field").trim();
            field = idValue.matches("-?[1-9][0-9]*") ? idValue : "";
        }
    }

    private static final class Rows {
        final NavigableSet<Integer> deleted;

        Rows(NavigableSet<Integer> deleted) { this.deleted = deleted; }

        int index(int row) { return row - deleted.headSet(row, false).size(); }

        int length(int row, int size) {
            return size - deleted.subSet(row, true, Math.addExact(row, size), false).size();
        }

        void reduceCount(JsonObject object, String key) {
            if (!object.has(key)) return;
            int count = integer(object, key);
            if (count <= deleted.last()) throw unsupported("布局画布行数不一致");
            object.addProperty(key, count - deleted.size());
        }

        void shiftKeys(JsonObject owner, String key, String prefix) {
            JsonObject original = owner.getAsJsonObject(key);
            if (original == null) return;
            JsonObject shifted = new JsonObject();
            for (Map.Entry<String, JsonElement> entry : original.entrySet()) {
                if (!entry.getKey().startsWith(prefix)) throw unsupported("布局行索引格式无法识别");
                int row = Integer.parseInt(entry.getKey().substring(prefix.length()));
                if (row < 0 || !entry.getKey().equals(prefix + row)) throw unsupported("布局行索引无效");
                if (!deleted.contains(row)) shifted.add(prefix + index(row), entry.getValue());
            }
            owner.add(key, shifted);
        }

        void trimArray(JsonObject owner, String key) {
            JsonArray array = owner.getAsJsonArray(key);
            if (array == null) return;
            for (int row : deleted.descendingSet()) {
                if (row < array.size()) array.remove(row);
            }
        }

        void shiftRanges(JsonObject owner, String key) {
            JsonElement original = owner.get(key);
            if (original == null || original.isJsonNull()) return;
            if (!original.isJsonArray()) {
                requireEmpty(owner, key);
                return;
            }
            JsonArray spans = original.getAsJsonArray();
            for (int i = spans.size() - 1; i >= 0; i--) {
                JsonObject span = spans.get(i).getAsJsonObject();
                int row = integer(span, "row");
                int count = length(row, integer(span, "rowCount"));
                if (deleted.contains(row) || count == 0 || (count == 1 && integer(span, "colCount") == 1)) spans.remove(i);
                else {
                    span.addProperty("row", index(row));
                    span.addProperty("rowCount", count);
                }
            }
        }
    }
}
