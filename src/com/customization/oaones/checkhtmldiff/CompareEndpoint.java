package com.customization.oaones.checkhtmldiff;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.commons.fileupload.*;
import org.apache.commons.fileupload.servlet.ServletFileUpload;
import org.apache.log4j.Logger;
import weaver.file.Prop;
import weaver.hrm.HrmUserVarify;
import weaver.hrm.User;
import static com.customization.oaones.checkhtmldiff.Snapshot.map;

public final class CompareEndpoint {
    private static final Logger LOG = Logger.getLogger("mylog");
    private static final String CONFIG = "oaones.checkhtmldiff";
    private static final String RIGHT = "WorkflowManage:All";
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();

    private CompareEndpoint() {}

    public static boolean allowed(User user) {
        return user != null && HrmUserVarify.checkUserRight(RIGHT, user);
    }

    public static int uploadLimit() {
        return setting("maxUploadMiB", 8, 32) * 1024 * 1024;
    }

    private static int setting(String key, int fallback, int maximum) {
        try {
            int value = Integer.parseInt(Prop.getPropValue(CONFIG, key).trim());
            return value > 0 && value <= maximum ? value : fallback;
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }

    public static String handle(HttpServletRequest request, HttpServletResponse response, User user) {
        if (user == null) return error(response, 401, "OA 会话已失效，请重新登录。");
        if (!allowed(user)) return error(response, 403, "当前账号没有流程管理权限。");
        String action = parameter(request, "action");
        try {
            if ("GET".equals(request.getMethod())) {
                if ("flows".equals(action)) return ok(E9Snapshot.flows());
                if ("versions".equals(action)) return ok(E9Snapshot.versions(id(parameter(request, "flowId"))));
                if ("nodes".equals(action) || "actions".equals(action)) {
                    int flowId = id(parameter(request, "flowId"));
                    List<Map<String, Object>> versions = E9Snapshot.versions(flowId);
                    String selected = parameter(request, "versionId");
                    int versionId = member(versions, selected.isEmpty() ? activeVersion(versions, flowId) : selected);
                    return ok("actions".equals(action) ? E9Snapshot.actions(versionId) : E9Snapshot.nodes(versionId));
                }
            } else if ("POST".equals(request.getMethod())
                    && Arrays.asList("compare", "parse", "sync", "syncPair", "delete", "deletePair").contains(action)) {
                if (!"XMLHttpRequest".equals(request.getHeader("X-Requested-With"))) {
                    return error(response, 403, "请求来源校验失败。");
                }
                if ("sync".equals(action)) {
                    return ok(E9FieldSync.sync(id(parameter(request, "flowId")), parameter(request, "selection"), user));
                }
                if ("syncPair".equals(action)) {
                    return ok(E9FieldSync.syncPair(id(parameter(request, "flowId")), parameter(request, "selection"), user));
                }
                if ("delete".equals(action)) {
                    return ok(E9FieldSync.delete(id(parameter(request, "flowId")), parameter(request, "selection"), user));
                }
                if ("deletePair".equals(action)) {
                    return ok(E9FieldSync.deletePair(id(parameter(request, "flowId")), parameter(request, "selection"), user));
                }
                Upload upload = ServletFileUpload.isMultipartContent(request) ? new Upload(request) : null;
                boolean files = upload != null;
                String mode = fields(request, upload, "mode");
                if (!mode.isEmpty() && !"self".equals(mode) && !"cross".equals(mode)) {
                    throw new IllegalArgumentException("对比模式无效。");
                }
                boolean cross = "cross".equals(mode) && !"parse".equals(action);
                String flow = fields(request, upload, "flowId");
                String baseNodeId = fields(request, upload, "baseNodeId");
                String targetNodeId = fields(request, upload, "targetNodeId");
                boolean compareNodes = !files && "compare".equals(action) && (!baseNodeId.isEmpty() || !targetNodeId.isEmpty());
                Snapshot base;
                Snapshot target;
                if (files) {
                    String baseVersion = upload.field("baseVersion");
                    String targetVersion = upload.field("targetVersion");
                    if ("compare".equals(action)) {
                        if (baseVersion.isEmpty()) throw new IllegalArgumentException("请输入基准版本号。");
                        if (cross && targetVersion.isEmpty()) throw new IllegalArgumentException("请输入对比版本号。");
                    }
                    base = upload.read("base", baseVersion);
                    if (cross && flow.isEmpty()) flow = base.flowId;
                    target = cross ? upload.read("target", targetVersion) : base;
                } else {
                    int flowId = id(flow);
                    List<Map<String, Object>> versions = E9Snapshot.versions(flowId);
                    String selectedBase = fields(request, null, "baseId");
                    String selectedTarget = fields(request, null, "targetId");
                    String active = activeVersion(versions, flowId);
                    int baseId = member(versions, selectedBase.isEmpty() ? active : selectedBase);
                    int targetId = cross ? member(versions, selectedTarget) : baseId;
                    if (cross && baseId == targetId) throw new IllegalArgumentException("请选择两个不同的 E9 版本。");
                    if ("parse".equals(action) && "fields".equals(parameter(request, "view"))) {
                        return ok(E9Snapshot.readFields(baseId, user));
                    }
                    if (compareNodes) {
                        int baseNode = id(baseNodeId, "请选择有效的基准节点。");
                        int targetNode = id(targetNodeId, "请选择有效的对比节点。");
                        if (!cross && baseNode == targetNode) throw new IllegalArgumentException("请选择两个不同的节点。");
                        base = cross ? E9Snapshot.read(baseId, user, baseNode)
                                : E9Snapshot.read(baseId, user, baseNode, targetNode);
                        target = cross ? E9Snapshot.read(targetId, user, targetNode) : base;
                        baseNodeId = Integer.toString(baseNode);
                        targetNodeId = Integer.toString(targetNode);
                    } else {
                        base = E9Snapshot.read(baseId, user);
                        target = cross ? E9Snapshot.read(targetId, user) : base;
                    }
                    flow = active;
                }
                if ("parse".equals(action)) return ok(base);
                TemplateDiff diff = new TemplateDiff(flag(request, upload, "ignoreSpaces"),
                        flag(request, upload, "ignoreNewlines"), flag(request, upload, "ignoreComments"));
                Map<String, Object> report = compareNodes ? diff.compareNodes(base, target, flow, cross, baseNodeId, targetNodeId)
                        : diff.compare(base, target, flow, cross);
                if (files) {
                    List<Map<String, Object>> actionVersions = new ArrayList<>();
                    actionVersions.add(map("side", "base", "version", base.version, "nodes", base.actionNodes()));
                    if (cross) actionVersions.add(map("side", "target", "version", target.version, "nodes", target.actionNodes()));
                    report.put("fileActions", actionVersions);
                }
                return ok(report);
            }
            response.setHeader("Allow", "GET, POST");
            return error(response, 405, "接口不支持此请求方法或操作。");
        } catch (E9FieldSync.StaleConfiguration error) {
            return error(response, 409, error.getMessage());
        } catch (IllegalArgumentException error) {
            return error(response, 400, error.getMessage());
        } catch (FileUploadBase.SizeLimitExceededException | FileUploadBase.FileSizeLimitExceededException error) {
            return error(response, 413, "模板文件超过上传限制。");
        } catch (FileUploadException | IOException error) {
            return error(response, 400, "无法读取模板上传内容。");
        } catch (RuntimeException error) {
            LOG.error("checkhtmldiff: request failed", error);
            if ("delete".equals(action) || "deletePair".equals(action)) {
                return error(response, 500, "删除 E9 节点配置失败，请查看服务器日志。");
            }
            return error(response, 500, ("sync".equals(action) || "syncPair".equals(action)) ? "同步 E9 节点配置失败，请查看服务器日志。"
                    : "读取 E9 模板配置失败，请查看服务器日志。");
        }
    }

    private static boolean flag(HttpServletRequest request, Upload upload, String name) {
        return "true".equals(fields(request, upload, name));
    }

    private static String fields(HttpServletRequest request, Upload upload, String key) {
        return upload == null ? parameter(request, key) : upload.field(key);
    }

    private static String parameter(HttpServletRequest request, String key) {
        String value = request.getParameter(key);
        return value == null ? "" : value.trim();
    }

    private static int id(String value) {
        return id(value, "请输入有效的 E9 流程或版本 ID。");
    }

    private static int id(String value, String message) {
        try {
            int number = Integer.parseInt(value);
            if (number > 0) return number;
        } catch (NumberFormatException ignored) {
            // The input is reported below with the same message as a nonpositive ID.
        }
        throw new IllegalArgumentException(message);
    }

    private static String activeVersion(List<Map<String, Object>> versions, int flowId) {
        return versions.stream().filter(row -> Boolean.TRUE.equals(row.get("active")))
                .map(row -> row.get("id").toString()).findFirst().orElse(Integer.toString(flowId));
    }

    private static int member(List<Map<String, Object>> versions, String value) {
        int id = id(value);
        if (versions.stream().noneMatch(row -> Integer.toString(id).equals(row.get("id")))) {
            throw new IllegalArgumentException("所选版本不属于该流程。");
        }
        return id;
    }

    private static String error(HttpServletResponse response, int code, String msg) {
        response.setStatus(code);
        return JSON.toJson(map("code", code, "msg", msg));
    }

    private static String ok(Object payload) {
        return JSON.toJson(map("code", 0, "data", payload));
    }

    private static final class Upload {
        private final Map<String, String> fields = new HashMap<>();
        private final Map<String, byte[]> files = new HashMap<>();

        Upload(HttpServletRequest request) throws FileUploadException, IOException {
            int limit = uploadLimit();
            ServletFileUpload parser = new ServletFileUpload();
            parser.setSizeMax(2L * limit + 65536);
            parser.setFileSizeMax(limit);
            parser.setHeaderEncoding("UTF-8");
            FileItemIterator parts = parser.getItemIterator(request);
            int count = 0;
            while (parts.hasNext()) {
                if (++count > 16) throw new IllegalArgumentException("上传参数过多。");
                FileItemStream part = parts.next();
                String name = part.getFieldName();
                try (InputStream stream = part.openStream()) {
                    if (part.isFormField()) {
                        if (fields.containsKey(name)) throw new IllegalArgumentException("上传参数重复。");
                        fields.put(name, new String(readBytes(stream, 4096), StandardCharsets.UTF_8).trim());
                    } else if (Arrays.asList("base", "target").contains(name)) {
                        if (files.containsKey(name)) throw new IllegalArgumentException("上传文件字段重复。");
                        files.put(name, readBytes(stream, limit));
                    }
                }
            }
        }

        String field(String name) { return fields.getOrDefault(name, ""); }

        Snapshot read(String key, String version) {
            if (!files.containsKey(key)) throw new IllegalArgumentException("请选择"
                    + ("base".equals(key) ? "基准" : "对比") + "模板文件。");
            Snapshot snapshot = TemplateReader.read(files.get(key), setting("maxExpandedMiB", 24, 96) * 1024 * 1024);
            if (snapshot.version.isEmpty() && !version.isEmpty()) snapshot.version = version;
            return snapshot;
        }

        private static byte[] readBytes(InputStream input, int limit) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1;) {
                if ((long) out.size() + count > limit) throw new IllegalArgumentException("上传内容超过大小限制。");
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        }
    }
}
