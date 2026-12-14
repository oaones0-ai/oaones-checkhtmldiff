package com.customization.oaones.checkhtmldiff;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import static com.customization.oaones.checkhtmldiff.Snapshot.value;

/** 只对节点表的原始列取摘要，不依赖数据库返回顺序或 HTML 渲染结果。 */
final class NodeRevisions {
    private NodeRevisions() {}

    private static void add(MessageDigest digest, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (bytes.length >>> shift));
        digest.update(bytes);
    }

    static Map<String, String> compute(Map<String, List<JsonObject>> tables, boolean fieldsOnly) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        Map<String, List<String>> hashes = new HashMap<>();
        for (Map.Entry<String, List<JsonObject>> table : tables.entrySet()) {
            String name = table.getKey();
            if ("workflow_base".equals(name)) continue;
            // 一个共享模板只计算一次摘要，且只影响实际继承它的节点。
            Set<String> inherited = null;
            if (name.startsWith("shared")) {
                inherited = E9Snapshot.designerNodes(tables);
                inherited.removeAll(E9Snapshot.activeLayouts(tables, tables.get("formScope").get(0),
                        "shared0".equals(name) ? "0" : "2").keySet());
            }
            for (JsonObject row : table.getValue()) {
                String id = value(row, "workflow_nodebase".equals(name) ? "id" : "nodeid");
                add(digest, name);
                for (Map.Entry<String, JsonElement> column : row.entrySet()) {
                    add(digest, column.getKey());
                    boolean missing = column.getValue().isJsonNull();
                    digest.update((byte) (missing ? 0 : 1));
                    if (!missing) add(digest, column.getValue().getAsString());
                }
                String hash = Base64.getEncoder().encodeToString(digest.digest());
                if (inherited == null) hashes.computeIfAbsent(id, unused -> new ArrayList<>()).add(hash);
                else for (String target : inherited) hashes.computeIfAbsent(target, unused -> new ArrayList<>()).add(hash);
            }
        }
        List<String> context = hashes.remove("");
        Map<String, String> result = new HashMap<>();
        hashes.forEach((id, parts) -> {
            if (context != null) parts.addAll(context);
            Collections.sort(parts);
            for (String part : parts) add(digest, part);
            result.put(id, (fieldsOnly ? "fields:" : "full:") + Base64.getEncoder().encodeToString(digest.digest()));
        });
        return result;
    }

    // 在保存事务中按版本分批核对，避免为每个单元格单独查询。
    static void verify(Connection db, boolean fieldsOnly, Map<String, String> expected,
                       Collection<? extends E9FieldSync.NodeRef> refs) throws SQLException {
        if (expected == null) throw new E9FieldSync.StaleConfiguration();
        Map<Integer, Set<Integer>> groups = new TreeMap<>();
        for (E9FieldSync.NodeRef ref : refs) {
            if (ref == null) throw new IllegalArgumentException("缺少节点信息。");
            int version = E9FieldSync.positiveId(ref.versionId);
            groups.computeIfAbsent(version, unused -> new TreeSet<>()).add(E9FieldSync.positiveId(ref.nodeId));
        }
        for (Map.Entry<Integer, Set<Integer>> group : groups.entrySet()) {
            int version = group.getKey();
            int[] ids = group.getValue().stream().mapToInt(Integer::intValue).toArray();
            for (int start = 0; start < ids.length; start += 100) {
                int[] batch = Arrays.copyOfRange(ids, start, Math.min(start + 100, ids.length));
                Map<String, String> current = compute(E9Snapshot.nodeTables(db, version, fieldsOnly, batch), fieldsOnly);
                for (int id : batch) {
                    String actual = current.get(Integer.toString(id));
                    if (actual == null || !actual.equals(expected.get(version + "/" + id))) {
                        throw new E9FieldSync.StaleConfiguration();
                    }
                }
            }
        }
    }
}
