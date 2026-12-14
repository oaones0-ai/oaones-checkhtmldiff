package com.customization.oaones.checkhtmldiff;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.util.*;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

final class E9LayoutFieldSync {
    private static final List<String> DESIGN_KEYS = Arrays.asList("attrs", "font", "etxtindent", "backgroundColor", "eborder");
    private static final List<String> CANVAS_STYLE_KEYS = Arrays.asList("font", "textIndent", "backColor", "foreColor",
            "hAlign", "vAlign", "wordWrap", "borderTop", "borderBottom", "borderLeft", "borderRight");

    private E9LayoutFieldSync() {}

    static boolean editable(JsonObject row, JsonObject design) {
        return design != null && E9LayoutFieldRemoval.tables(design) != null
                && supported(row);
    }

    static boolean supported(JsonObject row) {
        return "2".equals(value(row, "version")) && Arrays.asList("0", "1", "2").contains(value(row, "type"))
                && value(row, "syspath", "html", "htmlcontent", "htmlstr", "wfformhtml").isEmpty();
    }

    static Map<String, List<Cell>> fields(JsonObject design) {
        Map<String, List<Cell>> fields = new TreeMap<>();
        JsonObject tables = E9LayoutFieldRemoval.tables(design);
        if (tables == null) return fields;
        for (Map.Entry<String, JsonElement> table : tables.entrySet()) {
            if (!table.getValue().isJsonObject()) return Collections.emptyMap();
            JsonElement entries = table.getValue().getAsJsonObject().get("ec");
            if (entries == null || !entries.isJsonArray()) return Collections.emptyMap();
            Set<String> positions = new HashSet<>();
            for (JsonElement entry : entries.getAsJsonArray()) {
                if (!entry.isJsonObject()) return Collections.emptyMap();
                Cell cell = new Cell(table.getKey(), entry.getAsJsonObject());
                if (!cell.position.matches("[0-9]+,[0-9]+") || !positions.add(cell.position)) return Collections.emptyMap();
                String field = value(cell.data, "field").trim();
                if (field.matches("-?[1-9][0-9]*") && E9LayoutFieldRemoval.isFieldCell(cell.type)) {
                    fields.computeIfAbsent(field, unused -> new ArrayList<>()).add(cell);
                }
            }
        }
        return fields;
    }

    static List<CellPair> match(List<Cell> source, List<Cell> target) {
        if (source == null || target == null || source.size() != target.size()) return Collections.emptyList();
        List<CellPair> pairs = new ArrayList<>();
        for (Cell from : source) {
            Cell only = null, exact = null;
            int matches = 0;
            for (Cell to : target) {
                if (!from.table.equals(to.table) || !from.type.equals(to.type)) continue;
                if (from.position.equals(to.position)) exact = to;
                only = to;
                matches++;
            }
            Cell destination = matches == 1 ? only : exact;
            if (destination == null || pairs.stream().anyMatch(pair -> pair.target == destination)) {
                return Collections.emptyList();
            }
            pairs.add(new CellPair(from, destination));
        }
        return pairs;
    }

    static void appendField(JsonObject source, JsonObject sourcePlugin, JsonObject target, JsonObject targetPlugin, String field) {
        List<Cell> incoming = fields(source).get(field);
        require(incoming != null && incoming.stream().anyMatch(cell -> "3".equals(cell.type)), "无法定位来源字段控件");
        require(!fields(target).containsKey(field), "目标布局中已有该字段的部分单元格");
        Map<String, List<Cell>> tables = new LinkedHashMap<>();
        for (Cell cell : incoming) tables.computeIfAbsent(cell.table, unused -> new ArrayList<>()).add(cell);
        tables.forEach((name, selected) -> {
            JsonObject from = object(E9LayoutFieldRemoval.tables(source), name);
            JsonObject to = object(E9LayoutFieldRemoval.tables(target), name);
            require(to != null && !to.has("edtailinrow") && !to.has("edtitleinrow"),
                    "目标布局中缺少可追加字段的表格 " + name);
            appendCells(selected, from, to, sourcePlugin, targetPlugin);
        });
    }

    private static void appendCells(List<Cell> selected, JsonObject from, JsonObject to,
            JsonObject sourcePlugin, JsonObject targetPlugin) {
        String table = selected.get(0).table;
        JsonObject sourceSheet = canvasSheet(sourcePlugin, table), targetSheet = canvasSheet(targetPlugin, table);
        JsonObject fromHeads = from.getAsJsonObject("rowheads"), toHeads = to.getAsJsonObject("rowheads");
        JsonObject columns = to.getAsJsonObject("colheads");
        require(fromHeads != null && toHeads != null && columns != null && sourceSheet != null && targetSheet != null,
                "无法读取表格 " + table + " 的行列或设计器画布");
        JsonObject data = targetSheet.getAsJsonObject("data");
        require(data != null, "无法读取目标画布数据");
        JsonObject grid = data.getAsJsonObject("dataTable");
        if (grid == null) {
            grid = new JsonObject();
            data.add("dataTable", grid);
        }
        JsonArray entries = to.getAsJsonArray("ec");
        JsonArray spans = array(targetSheet, "spans");
        JsonArray comments = array(targetSheet, "commentManager");
        JsonArray sourceComments = sourceSheet.getAsJsonArray("commentManager");
        int start = toHeads.size(), width = count(targetSheet, "columnCount");
        for (JsonElement entry : entries) {
            require(new Area(entry.getAsJsonObject(), true).bottom <= start, "目标布局的行头与单元格范围不一致");
        }
        NavigableSet<Integer> rows = new TreeSet<>();
        for (Cell cell : selected) {
            Area area = new Area(cell.data, true);
            require(area.bottom <= fromHeads.size() && area.right <= width, "来源单元格超出目标布局可用范围");
            for (int row = area.row; row < area.bottom; row++) rows.add(row);
        }
        JsonArray rowSizes = array(targetSheet, "rows");
        for (int sourceRow : rows) {
            int destinationRow = toHeads.size();
            String key = "row_" + destinationRow;
            JsonElement height = fromHeads.get("row_" + sourceRow);
            require(height != null && height.isJsonPrimitive() && !toHeads.has(key), "无法分配目标布局行 " + destinationRow);
            toHeads.add(key, height);
            JsonObject rowSize = new JsonObject();
            rowSize.addProperty("size", height.getAsNumber());
            rowSize.addProperty("dirty", true);
            while (rowSizes.size() <= destinationRow) rowSizes.add(JsonNull.INSTANCE);
            rowSizes.set(destinationRow, rowSize);
        }
        for (Cell cell : selected) {
            Area area = new Area(cell.data, true);
            for (int col = area.col; col < area.right; col++) {
                require(columns.has("col_" + col), "来源字段超出目标布局的列宽");
            }
            int row = start + rows.headSet(area.row, false).size();
            Area destination = new Area(row, area.col, area.bottom - area.row, area.right - area.col);
            for (JsonElement span : spans) {
                require(!destination.overlaps(new Area(span.getAsJsonObject(), false)), "追加位置与画布中的合并单元格重叠");
            }
            for (int r = destination.row; r < destination.bottom; r++) {
                JsonObject slots = object(grid, Integer.toString(r));
                for (int c = area.col; c < area.right; c++) {
                    JsonObject slot = object(slots, Integer.toString(c));
                    require(!occupied(slot), "追加位置已有画布内容");
                }
            }
            JsonObject sourceSlot = cell.canvas(sourcePlugin);
            require(sourceSlot != null && !sourceSlot.has("formula") && !sourceSlot.has("bindingPath")
                    && value(cell.data, "formula").isEmpty(), "字段画布无法定位，或包含坐标公式或数据绑定");
            JsonObject copy = Snapshot.copyExcept(cell.data);
            copy.addProperty("id", row + "," + area.col);
            if (copy.has("uuid")) copy.addProperty("uuid", UUID.randomUUID().toString());
            entries.add(copy);
            String rowKey = Integer.toString(row);
            JsonObject slots = object(grid, rowKey);
            if (slots == null) {
                slots = new JsonObject();
                grid.add(rowKey, slots);
            }
            slots.add(Integer.toString(area.col), sourceSlot);
            if (destination.bottom > row + 1 || destination.right > area.col + 1) {
                JsonObject span = new JsonObject();
                span.addProperty("row", row);
                span.addProperty("col", area.col);
                span.addProperty("rowCount", destination.bottom - row);
                span.addProperty("colCount", destination.right - area.col);
                spans.add(span);
            }
            for (JsonElement comment : comments) {
                JsonObject item = comment.getAsJsonObject();
                require(!destination.overlaps(new Area(count(item, "rowIndex"), count(item, "colIndex"), 1, 1)),
                        "追加位置已有画布批注");
            }
            if (sourceComments != null) {
                for (JsonElement comment : sourceComments) {
                    JsonObject item = comment.getAsJsonObject();
                    if (area.row != count(item, "rowIndex") || area.col != count(item, "colIndex")) continue;
                    JsonObject copied = Snapshot.copyExcept(item);
                    copied.addProperty("rowIndex", row);
                    comments.add(copied);
                    break;
                }
            }
            JsonObject attrs = object(copy, "attrs");
            if ("3".equals(cell.type) && attrs != null && "y".equalsIgnoreCase(value(attrs, "hide").trim())) {
                LayoutVisibility.syncComment(targetPlugin, table, copy, true);
            }
        }
        int rowCount = Math.max(toHeads.size(), count(targetSheet, "rowCount"));
        targetSheet.addProperty("rowCount", rowCount);
        data.addProperty("rowCount", rowCount);
        JsonObject rowHeaders = object(targetSheet, "rowHeaderData");
        if (rowHeaders != null) rowHeaders.addProperty("rowCount", rowCount);
        JsonObject group = object(targetSheet, "rowRangeGroup");
        if (group != null && group.has("itemsCount")) group.addProperty("itemsCount", rowCount);
        if (spans.size() == 0) targetSheet.remove("spans");
        if (comments.size() == 0) targetSheet.remove("commentManager");
    }

    private static JsonArray array(JsonObject owner, String key) {
        JsonArray result = owner.getAsJsonArray(key);
        if (result != null) return result;
        result = new JsonArray();
        owner.add(key, result);
        return result;
    }

    private static boolean occupied(JsonObject slot) {
        if (slot == null) return false;
        JsonElement content = slot.get("value");
        return slot.has("formula") || slot.has("bindingPath")
                || content != null && !content.isJsonNull() && (!content.isJsonPrimitive() || !content.getAsString().isEmpty());
    }

    private static int count(JsonObject data, String key) {
        int count = Integer.parseInt(value(data, key));
        require(count >= 0, "布局中的坐标无效");
        return count;
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalArgumentException(reason);
    }

    private static JsonObject canvasSheet(JsonObject plugin, String table) {
        String panel = ("emaintable".equals(table) ? "main" : table) + "_sheet";
        return LayoutVisibility.activeSheet(object(plugin, panel));
    }

    private static final class Area {
        final int row, col, bottom, right;

        Area(JsonObject cell, boolean design) {
            String[] position = design ? value(cell, "id").split(",", -1) : null;
            row = design ? Integer.parseInt(position[0]) : count(cell, "row");
            col = design ? Integer.parseInt(position[1]) : count(cell, "col");
            bottom = Math.addExact(row, span(cell, design ? "rowspan" : "rowCount"));
            right = Math.addExact(col, span(cell, design ? "colspan" : "colCount"));
            require(row >= 0 && col >= 0, "布局中的坐标无效");
        }

        Area(int row, int col, int height, int width) {
            this.row = row;
            this.col = col;
            bottom = Math.addExact(row, height);
            right = Math.addExact(col, width);
        }

        boolean overlaps(Area area) {
            return row < area.bottom && area.row < bottom && col < area.right && area.col < right;
        }

        private static int span(JsonObject cell, String key) {
            return value(cell, key).isEmpty() ? 1 : Math.max(1, count(cell, key));
        }
    }

    static final class Cell {
        final String table, position, type;
        final JsonObject data;

        Cell(String table, JsonObject data) {
            this.table = table;
            this.data = data;
            this.position = value(data, "id");
            this.type = value(data, "etype");
        }

        boolean label() { return "2".equals(type) || "18".equals(type); }

        JsonObject canvas(JsonObject plugin) {
            JsonObject sheet = canvasSheet(plugin, table);
            String[] coordinates = position.split(",");
            return object(object(object(object(sheet, "data"), "dataTable"), coordinates[0]), coordinates[1]);
        }
    }

    static final class CellPair {
        final Cell source, target;

        CellPair(Cell source, Cell target) {
            this.source = source;
            this.target = target;
        }

        boolean changed() {
            return DESIGN_KEYS.stream().anyMatch(key -> !Objects.equals(source.data.get(key), target.data.get(key)))
                    || source.label() && !Objects.equals(source.data.get("evalue"), target.data.get("evalue"));
        }

        void copyDesign() {
            copyKeys(source.data, target.data, DESIGN_KEYS);
            if (source.label()) copyKeys(source.data, target.data, Collections.singletonList("evalue"));
        }

        boolean copyCanvas(JsonObject sourcePlugin, JsonObject targetPlugin) {
            if (targetPlugin == null) return false;
            JsonObject from = source.canvas(sourcePlugin), to = target.canvas(targetPlugin);
            if (from == null || to == null) throw new IllegalArgumentException("画布中无法定位字段对应的单元格 " + target.position);
            if (source.label() && to.has("formula")) throw new IllegalArgumentException("目标标签单元格含有画布公式");
            boolean changed = source.label() && copyKeys(from, to, Collections.singletonList("value"));
            JsonObject fromStyle = object(from, "style"), toStyle = object(to, "style");
            if (toStyle == null && fromStyle == null) return changed;
            if (toStyle == null) {
                toStyle = new JsonObject();
                to.add("style", toStyle);
            }
            return copyKeys(fromStyle, toStyle, CANVAS_STYLE_KEYS) || changed;
        }
    }

    private static boolean copyKeys(JsonObject from, JsonObject to, List<String> keys) {
        boolean changed = false;
        for (String key : keys) {
            JsonElement value = from == null ? null : from.get(key);
            if (Objects.equals(value, to.get(key))) continue;
            if (value == null) to.remove(key);
            else to.add(key, value);
            changed = true;
        }
        return changed;
    }

    private static JsonObject object(JsonObject parent, String key) {
        JsonElement value = parent == null ? null : parent.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }
}
