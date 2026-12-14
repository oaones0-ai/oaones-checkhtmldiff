(function () {
    "use strict";

    const byId = (id) => document.getElementById(id);
    const app = byId("check-diff");
    const form = byId("diff-form");
    const queryTitle = document.title;
    const overviewTitle = "流程字段一览表 · 泛微 E9";
    const field = (name) => form.elements.namedItem(name);
    const labels = { add: "新增", update: "修改", delete: "删除", same: "一致" };
    const types = { field: "字段", formula: "公式", sql: "SQL", node: "节点参数", html: "HTML" };
    const resultTabs = ["html", "props", "formulas", "sql", "warnings"];
    const resultUnits = { html: "个布局", props: "组配置", formulas: "组公式", sql: "项 SQL 配置", warnings: "条告警" };
    const exportPreviewViews = { props: "field", formulas: "formula", sql: "sql" };
    const exportPreviews = new Map();
    const openExportFields = new Set();
    const nodeFields = ["baseNodeId", "targetNodeId"];
    const overviewTarget = field("overviewTargetId");
    const filter = byId("change-filter");
    const layoutFilter = byId("layout-filter");
    const resultSearch = byId("result-search");
    const resultFilterReset = byId("result-filter-reset");
    const fullJson = byId("props-full");
    const previewChanged = byId("props-changed");
    const resultSyncTools = byId("result-sync-tools");
    const resultSyncDirection = byId("result-sync-direction");
    const resultSyncAll = byId("result-sync-all");
    const resultSyncButton = byId("result-sync");
    const resultDeleteButton = byId("result-delete");
    const resultDeleteSide = byId("result-delete-side");
    const resultDeleteAll = byId("result-delete-all");
    const resultDeleteCancel = byId("result-delete-cancel");
    const pagers = {};
    let report;
    let propertyGroups;
    let formulaRows;
    let sqlRows;
    let resultLayoutTypesById;
    const resultFilters = new Map();
    const resultEntryCounts = {};
    const resultSearchIndex = new WeakMap();
    let preview = false;
    let htmlCellView = false;
    let reportCellPreview;
    let htmlOptions;
    let reportRequest;
    let resultSyncSaving = false;
    let filteredSyncItems = [];
    const resultSelections = new Map(resultTabs.map((key) => [key, new Map()]));
    let resultDeleteMode = false;
    let resultDeleteScope = "base";
    let filteredDeleteItems = [];
    const resultDeleteSelections = new Map(resultTabs.map((key) => [key, new Map()]));
    const removedReportRows = new Set();
    const reportRowKeys = new WeakMap();
    const openPropertyGroups = new Set();
    let reportNumber = 0;
    let flowList;
    let requestedFlow = 0;
    let requestedNodes = 0;
    let overviewData;
    let versionsFor = "";
    let loadingNodes = false;
    let busy = false;

    function node(tag, value, className) {
        const element = document.createElement(tag);
        if (value !== undefined) element.textContent = value;
        if (className) element.className = className;
        return element;
    }

    const syncHighlightDuration = 500;
    const syncHighlights = new WeakMap();

    function highlightSync(element, remove = false) {
        clearTimeout(syncHighlights.get(element));
        element.classList.add("diff-sync-highlight");
        if (remove) element.inert = true;
        syncHighlights.set(element, setTimeout(() => {
            element.classList.remove("diff-sync-highlight");
            if (remove && element.inert) element.remove();
            syncHighlights.delete(element);
        }, syncHighlightDuration));
    }

    function patchRows(container, rows, update, inserted, departing) {
        const existing = new Set(container.children);
        const byKey = new Map();
        for (const row of existing) {
            const key = row.dataset.rowKey;
            if (!byKey.has(key)) byKey.set(key, []);
            byKey.get(key).push(row);
        }
        const keys = new Set(rows.map((row) => row.dataset.rowKey));
        let next = container.firstElementChild;
        for (const draft of rows) {
            while (next && !keys.has(next.dataset.rowKey)) next = next.nextElementSibling;
            const key = draft.dataset.rowKey;
            const current = byKey.get(key)?.shift();
            const row = current ? update(current, draft) : draft;
            if (current?.inert) current.inert = false;
            if (next === current) {
                next = current.nextElementSibling;
                if (row !== current) current.replaceWith(row);
            } else {
                if (row !== current) current?.remove();
                container.insertBefore(row, next);
            }
            if (!current) inserted?.(row);
            existing.delete(current);
        }
        for (const row of existing) {
            if (!departing?.(row)) row.remove();
        }
    }

    function notifyMutation(message, error = false) {
        if (error) OaonesToast.error(message);
        else OaonesToast.info(message);
    }

    const gridCellMarkup = new WeakMap();
    const gridCellValue = new WeakMap();
    const gridValue = (cell) => gridCellValue.get(cell) ?? cell.textContent;

    function patchGrid(container, table, { flash, inserted, departing } = {}) {
        function rememberMarkup(row) {
            for (const cell of row.cells) gridCellMarkup.set(cell, cell.outerHTML);
        }
        for (const row of table.rows) rememberMarkup(row);
        const current = container.firstElementChild;
        if (!current || current.tagName !== "TABLE" || current.dataset.gridKey !== table.dataset.gridKey) {
            container.replaceChildren(table);
            return;
        }
        current.setAttribute("aria-label", table.getAttribute("aria-label"));
        function update(row, draft) {
            const cells = Array.from(row.cells);
            const next = Array.from(draft.cells);
            for (const [index, cell] of next.entries()) {
                const previous = cells[index];
                if (!previous) {
                    row.append(cell);
                    if (flash && cell.tagName === "TD") highlightSync(cell);
                    continue;
                }
                const changed = flash && cell.tagName === "TD" && gridValue(previous) !== gridValue(cell);
                if (gridCellMarkup.get(previous) !== gridCellMarkup.get(cell)) {
                    previous.replaceWith(cell);
                } else {
                    if (gridCellValue.has(cell)) gridCellValue.set(previous, gridCellValue.get(cell));
                    const headers = cell.querySelectorAll(".overview-sync-node-choice");
                    previous.querySelectorAll(".overview-sync-node-choice").forEach((header, index) => {
                        overviewHeaders.set(header, overviewHeaders.get(headers[index]));
                    });
                }
                if (changed) highlightSync(cell.parentElement === row ? cell : previous);
            }
            for (const cell of cells.slice(next.length)) cell.remove();
            return row;
        }
        patchRows(current.tHead, Array.from(table.tHead.rows), update);
        patchRows(current.tBodies[0], Array.from(table.tBodies[0].rows), update, inserted, (row) => {
            const draft = departing?.(row);
            if (draft === undefined) return false;
            if (draft) {
                rememberMarkup(draft);
                update(row, draft);
            }
            highlightSync(row, true);
            return true;
        });
    }

    async function api(action, query, body) {
        const url = new URL(app.dataset.api, window.location.href);
        url.searchParams.set("action", action);
        Object.entries(query || {}).forEach(([key, value]) => url.searchParams.set(key, value));
        const options = body ? {
            method: "POST", body, headers: { "X-Requested-With": "XMLHttpRequest" }
        } : {};
        const response = await fetch(url, options);
        const data = await response.json().catch(() => null);
        if (!data || data.code !== 0 || !response.ok) {
            const error = new Error(data?.msg || "E9 未返回有效结果，请检查会话或服务器。");
            error.status = data?.code || response.status;
            throw error;
        }
        return data.data;
    }

    const isCrossVersion = () => field("baseId").value !== field("targetId").value;
    const usesFiles = () => field("source").value === "files";
    const usesOverview = () => field("source").value === "overview";
    const flowIdValue = () => field("e9FlowId").value;
    const hasVersions = () => Boolean(versionsFor) && versionsFor === flowIdValue();

    function hasNodePair() {
        const [base, target] = nodeFields.map(field);
        return hasVersions() && !loadingNodes && base.value && target.value
            && (isCrossVersion() || base.value !== target.value);
    }

    function setStatus(message, error) {
        const status = byId("diff-status");
        status.hidden = !message;
        status.textContent = message;
        status.classList.toggle("is-error", Boolean(error));
    }

    const resultStale = byId("result-stale");
    const overviewStale = byId("overview-stale");
    const resultLocked = () => resultSyncSaving || !resultStale.hidden;
    const overviewLocked = () => busy || !overviewStale.hidden;

    function markStale(banner, saved, error) {
        if (!saved && [400, 401, 403, 413].includes(error.status)) return;
        banner.querySelector("span").textContent = (saved ? "更改已保存，页面未能更新。"
            : error.status === 409 ? "配置已变化。" : "无法确认写入结果。") + "已暂停写入，请重新读取后核对。";
        banner.hidden = false;
    }

    function pairRevisions(info, sides) {
        return Object.fromEntries(sides.map((side) =>
            [info[side + "SnapshotId"] + "/" + info[side + "NodeId"], info[side + "Revision"]]));
    }

    function writeConfiguration(action, flowId, selection) {
        const versions = Object.values(selection.revisions);
        if (!versions.length || versions.some((value) => !value)) {
            throw Object.assign(new Error("缺少配置指纹，请确认前后端均已升级并重新读取。"), { status: 409 });
        }
        return api(action, null, new URLSearchParams({ flowId, selection: JSON.stringify(selection) }));
    }

    function bindSearch(input, renderSearch) {
        let timer;
        input.addEventListener("input", (event) => {
            clearTimeout(timer);
            if (!event.isComposing) timer = setTimeout(renderSearch, 180);
        });
    }

    const removalHistory = [];
    let fullReport;
    function resetRemovals(data) {
        fullReport = data;
        removalHistory.length = 0;
        removedReportRows.clear();
        byId("undo-removal").hidden = byId("restore-report").hidden = true;
    }

    function clearReport() {
        resultStale.hidden = true;
        resetRemovals(null);
        report = null;
        propertyGroups = null;
        formulaRows = null;
        sqlRows = null;
        reportRequest = null;
        reportCellPreview = null;
        byId("html-cell-preview").replaceChildren();
        byId("file-action-tables").replaceChildren();
        byId("file-action-enabled").value = "";
        openPropertyGroups.clear();
        for (const selection of resultSelections.values()) selection.clear();
        for (const selection of resultDeleteSelections.values()) selection.clear();
        resultDeleteMode = false;
        resultDeleteScope = "base";
        for (const key of resultTabs) byId(key + "-rows").replaceChildren();
        exportPreviews.clear();
        openExportFields.clear();
        for (const key of Object.keys(exportPreviewViews)) byId(key + "-overview").replaceChildren();
        setStatus("");
    }

    function showPage() {
        // 报告只保存在当前页面内存中，刷新或直接打开结果地址时回到查询页。
        if (location.hash === "#result" && !report) {
            history.replaceState(null, "", location.pathname + location.search);
        }
        const result = location.hash === "#result";
        byId("diff-query").hidden = result;
        byId("diff-results").hidden = !result;
        document.title = result ? "对比结果 · " + queryTitle : usesOverview() ? overviewTitle : queryTitle;
        byId(result ? "result-heading" : "query-heading").focus({ preventScroll: true });
        window.scrollTo(0, 0);
    }

    window.addEventListener("popstate", showPage);
    byId("back-query").addEventListener("click", () => history.back());
    if (location.hash === "#result") showPage();

    const queryTabList = byId("query-tabs");
    const queryTabs = OaonesTabs.bind({ container: queryTabList, buttons: "#query-tabs button",
        panels: "[data-query-panel]", panelAttribute: "data-query-panel", initial: "config",
        onChange: () => {
            updateForm();
            loadActions();
        } });
    const showingActions = () => !usesFiles() && queryTabs.active() === "actions";
    const queryActionEnabled = byId("query-action-enabled");
    const fileActionEnabled = byId("file-action-enabled");
    let requestedActions = 0;
    let queryActionResults = [];

    queryTabList.addEventListener("keydown", (event) => {
        if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key)) return;
        if (event.altKey || event.ctrlKey || event.metaKey) return;
        event.preventDefault();
        const key = event.key === "Home" ? "config" : event.key === "End" ? "actions"
            : showingActions() ? "config" : "actions";
        queryTabs.switchTo(key);
        byId("query-" + key + "-tab").focus();
    });
    byId("retry-actions").addEventListener("click", loadActions);
    queryActionEnabled.addEventListener("change", renderQueryActions);
    fileActionEnabled.addEventListener("change", () => render("file-actions"));

    function renderQueryActions() {
        byId("action-tables").replaceChildren(...queryActionResults.map(({ label, nodes }) =>
            actionTable(label, nodes, queryActionEnabled.value)));
    }

    async function loadActions() {
        const sequence = ++requestedActions;
        if (!showingActions()) return;
        const status = byId("action-status");
        const retry = byId("retry-actions");
        queryActionResults = [];
        queryActionEnabled.disabled = true;
        renderQueryActions();
        retry.hidden = true;
        status.hidden = false;
        status.classList.remove("is-error");
        if (!hasVersions()) {
            status.textContent = flowIdValue() ? "请选择可用的流程版本。" : "请选择流程。";
            return;
        }
        status.textContent = "正在读取节点 Action…";
        const flowId = flowIdValue();
        const versions = [field("baseId"), usesOverview() ? overviewTarget : field("targetId")];
        const selected = new Map(versions.filter((select) => select.value)
            .map((select) => [select.value, select.selectedOptions[0].textContent]));
        try {
            const results = await Promise.all(Array.from(selected, async ([versionId, label]) => ({
                label, nodes: await api("actions", { flowId, versionId })
            })));
            if (sequence !== requestedActions) return;
            queryActionResults = results;
            queryActionEnabled.disabled = false;
            renderQueryActions();
            status.hidden = true;
        } catch (error) {
            if (sequence !== requestedActions) return;
            status.textContent = error.message;
            status.classList.add("is-error");
            retry.hidden = false;
        }
    }

    function actionTable(label, nodes, enabledFilter) {
        const section = node("section", undefined, "diff-action-version");
        section.append(node("h2", label));
        if (!nodes.length) {
            section.append(node("p", "该版本没有节点。", "diff-help"));
            return section;
        }
        const table = node("table", undefined, "grid");
        table.setAttribute("aria-label", label + " 节点 Action");
        const header = table.createTHead().insertRow();
        for (const title of ["节点", "Action", "触发时机", "是否启用", "顺序"]) {
            const cell = node("th", title);
            cell.scope = "col";
            header.append(cell);
        }
        for (const { id, name, actions } of nodes) {
            const visibleActions = enabledFilter
                ? actions.filter((action) => Boolean(action.enabled) === (enabledFilter === "true"))
                : actions;
            if (enabledFilter && !visibleActions.length) continue;
            const body = table.createTBody();
            const scope = body.insertRow();
            const title = node("th", (name || "未命名节点") + (id ? " · ID " + id : ""));
            title.scope = "rowgroup";
            title.rowSpan = Math.max(1, visibleActions.length);
            scope.append(title);
            if (!visibleActions.length) {
                const empty = scope.insertCell();
                empty.colSpan = 4;
                empty.textContent = "--";
                continue;
            }
            visibleActions.forEach((action, index) => {
                const row = index ? body.insertRow() : scope;
                const identity = (action.name || action.interfaceId || "未命名 Action") + (action.id ? " · ID " + action.id : "");
                for (const value of [identity,
                    action.timing === "before" ? "节点前" : action.timing === "after" ? "节点后" : "未标注",
                    action.enabled ? "已启用" : "未启用", action.order === "" ? "—" : action.order]) {
                    row.insertCell().textContent = value;
                }
            });
        }
        section.append(table.tBodies.length ? table : node("p", "没有符合筛选条件的 Action。", "diff-help"));
        return section;
    }

    function updateForm() {
        const files = usesFiles();
        const overview = usesOverview();
        const actions = showingActions();
        const cross = isCrossVersion();
        byId("query-heading").textContent = overview ? "流程字段一览表" : "流程模板对比";
        byId("query-description").textContent = overview ? "按字段横向对比所选节点的配置，可选择不同版本的节点。"
            : files ? "导入流程模板进行自检或跨版本对比。" : "选择同一流程中的两个节点进行对比。";
        if (location.hash !== "#result") document.title = overview ? overviewTitle : queryTitle;
        byId("flow-picker").hidden = files;
        queryTabList.hidden = files;
        byId("query-config-tab").textContent = overview ? "字段配置" : "节点对比";
        for (const button of queryTabs.buttons) button.tabIndex = button.dataset.tab === queryTabs.active() ? 0 : -1;
        byId("query-config").hidden = byId("overview-config").hidden = actions;
        byId("query-actions").hidden = !actions;
        byId("base-version").hidden = byId("flow-status").hidden = files;
        byId("base-version").querySelector("span").textContent = overview ? "流程版本" : "基准版本";
        byId("target-version").hidden = files || overview;
        byId("overview-version").hidden = !overview;
        byId("overview-node-controls").hidden = !overview || actions;
        byId("browse-overview-nodes").disabled = busy || !overviewData;
        byId("reset-overview-nodes").disabled = busy;
        byId("compare-actions").hidden = overview;
        const e9Inputs = byId("e9-inputs");
        e9Inputs.hidden = files || overview;
        e9Inputs.disabled = files || overview || actions || busy;
        const fileInputs = byId("file-inputs");
        fileInputs.hidden = !files;
        fileInputs.disabled = !files || busy;
        field("source").disabled = busy;
        field("baseId").disabled = files || busy || !hasVersions();
        field("targetId").disabled = overview || field("baseId").disabled;
        overviewTarget.disabled = !overview || field("baseId").disabled || overviewTarget.options.length < 3;
        for (const option of overviewTarget.options) {
            option.disabled = Boolean(option.value) && option.value === field("baseId").value;
        }
        nodeFields.forEach((key, index) => {
            const select = field(key);
            const other = field(nodeFields[1 - index]).value;
            select.disabled = !hasVersions() || loadingNodes || select.options.length === 1;
            for (const option of select.options) {
                option.disabled = !cross && Boolean(option.value) && option.value === other;
            }
        });
        const hasTargetFile = field("target").files.length > 0;
        field("targetVersion").disabled = !hasTargetFile;
        form.querySelector(".diff-options").disabled = busy;
        byId("run-diff").disabled = busy || overview || actions || (!files && !hasNodePair());
        byId("browse-flow").disabled = busy;
    }

    function setVersions(select, versions, activeId = "", emptyLabel = "") {
        const options = versions.map((version) => {
            const label = "V" + version.version + (version.active ? "（当前）" : "")
                + (version.time ? " · " + version.time : "");
            return new Option(label, version.id);
        });
        if (emptyLabel) options.unshift(new Option(emptyLabel, ""));
        select.replaceChildren(...(options.length ? options : [new Option("当前版本", "")]));
        select.value = activeId;
    }

    async function loadVersions() {
        clearReport();
        const sequence = ++requestedFlow;
        const flowId = flowIdValue();
        const status = byId("flow-status");
        versionsFor = "";
        setVersions(field("baseId"), []);
        setVersions(field("targetId"), []);
        setVersions(overviewTarget, [], "", "不跨版本");
        status.textContent = "";
        loadNodes();
        if (!flowId) return;
        status.textContent = "正在读取流程版本…";
        try {
            const versions = await api("versions", { flowId });
            if (sequence !== requestedFlow) return;
            const active = versions.find((version) => version.active);
            if (active) {
                setVersions(field("baseId"), versions, active.id);
                setVersions(field("targetId"), versions, active.id);
                setVersions(overviewTarget, versions, "", "不跨版本");
                versionsFor = flowId;
            }
            status.textContent = active ? versions.length + " 个版本" : "未读取到当前版本";
        } catch (error) {
            if (sequence === requestedFlow) status.textContent = error.message;
        } finally {
            if (sequence === requestedFlow) loadNodes();
        }
    }

    function readOverviewSnapshots(flowId, versionIds) {
        return Promise.all(versionIds.map(async (versionId) => ({
            versionId,
            snapshot: await api("parse", null, new URLSearchParams({ flowId, baseId: versionId, view: "fields" }))
        })));
    }

    async function loadNodes() {
        const sequence = ++requestedNodes;
        closeScriptMatches();
        overviewStale.hidden = true;
        overviewData = null;
        byId("field-overview").hidden = true;
        byId("overview-cell-preview").replaceChildren();
        byId("overview-grid").replaceChildren();
        byId("overview-node-count").textContent = "";
        byId("reset-overview-nodes").hidden = true;
        setStatus("");
        const status = byId("node-status");
        const [base, target] = nodeFields.map(field);
        for (const select of [base, target]) select.replaceChildren(new Option("请选择", ""));
        status.textContent = "";
        const baseVersion = field("baseId").value;
        const targetVersion = field("targetId").value;
        const cross = baseVersion !== targetVersion;
        loadingNodes = !usesFiles() && hasVersions();
        updateForm();
        loadActions();
        if (!loadingNodes) return;
        const flowId = versionsFor;
        try {
            if (usesOverview()) {
                const versionIds = [baseVersion, overviewTarget.value].filter(Boolean);
                setStatus("正在读取节点字段配置…");
                const snapshots = await readOverviewSnapshots(flowId, versionIds);
                if (sequence !== requestedNodes) return;
                if (snapshots.every(({ snapshot }) => !snapshot.nodes.length)) {
                    setStatus("所选版本没有可查看的节点。");
                    return;
                }
                showOverview(snapshots);
                setStatus(snapshots.some(({ snapshot }) => !snapshot.nodes.length) ? "所选版本中有版本没有可查看的节点。" : "");
                return;
            }
            status.textContent = "正在读取流程节点…";
            const baseRequest = api("nodes", { flowId, versionId: baseVersion });
            const [baseNodes, targetNodes] = await Promise.all([baseRequest,
                cross ? api("nodes", { flowId, versionId: targetVersion }) : baseRequest]);
            if (sequence !== requestedNodes || flowId !== flowIdValue()) return;
            for (const [select, nodes] of [[base, baseNodes], [target, targetNodes]]) {
                nodes.forEach(({ id, name }) => select.add(new Option((name || "未命名节点") + " · ID " + id, id)));
            }
            status.textContent = cross
                ? (!baseNodes.length || !targetNodes.length ? "所选版本中没有可比对的节点。" : "")
                : (baseNodes.length < 2 ? "所选版本至少需要两个不同的节点。" : "");
        } catch (error) {
            if (sequence === requestedNodes && flowId === flowIdValue()) {
                if (usesOverview()) setStatus(error.message, true);
                else status.textContent = error.message;
            }
        } finally {
            if (sequence === requestedNodes) {
                loadingNodes = false;
                updateForm();
            }
        }
    }

    byId("browse-flow").addEventListener("click", () => {
        OaonesPicker.open({
            key: "check-diff-flows", title: "选择流程", multiple: false, tree: true, mode: "tree",
            initialSelected: flowIdValue() ? [flowIdValue()] : [],
            labels: { search: "搜索流程名称" },
            textOf: (row) => row.name || "未命名流程",
            detailOf: () => "",
            loadRows: () => {
                if (!flowList) flowList = api("flows").catch((error) => { flowList = null; throw error; });
                return flowList;
            },
            onConfirm: (selection) => {
                const [flow] = selection.items;
                field("e9FlowId").value = flow ? flow.id : "";
                byId("flow-name").textContent = flow ? flow.name : "未选择流程";
                loadVersions();
            }
        });
    });
    for (const key of ["source", "baseId", "targetId", "overviewTargetId"]) field(key).addEventListener("change", () => {
        if (overviewTarget.value === field("baseId").value) overviewTarget.value = "";
        if (usesFiles()) queryTabs.switchTo("config", true);
        clearReport();
        loadNodes();
    });
    [...nodeFields, "base", "target", "baseVersion", "targetVersion"].forEach((key) => field(key).addEventListener("change", () => {
        clearReport();
        updateForm();
    }));
    form.querySelector(".diff-options").addEventListener("change", clearReport);
    updateForm();

    form.addEventListener("submit", async (event) => {
        event.preventDefault();
        if (busy || usesOverview() || showingActions() || (!usesFiles() && !hasNodePair())) return;
        const files = usesFiles();
        const cross = files ? field("target").files.length > 0 : isCrossVersion();
        const body = files ? new FormData() : new URLSearchParams();
        try {
            body.set("mode", cross ? "cross" : "self");
            htmlOptions = {};
            for (const key of ["ignoreSpaces", "ignoreNewlines", "ignoreComments"]) {
                htmlOptions[key] = field(key).checked;
                body.set(key, String(htmlOptions[key]));
            }
            if (files) {
                for (const key of cross ? ["base", "target"] : ["base"]) {
                    const file = field(key).files[0];
                    const result = OaonesUpload.validate(file, {
                        extensions: /\.(wewf|zip|xml|json)$/i, maxBytes: Number(app.dataset.maxBytes), minBytes: 1
                    });
                    if (!result.ok) throw new Error((key === "base" ? "基准模板：" : "对比模板：") + result.message);
                    body.set(key, file);
                    body.set(key + "Version", field(key + "Version").value.trim());
                }
            } else {
                body.set("flowId", flowIdValue());
                body.set("baseId", field("baseId").value);
                body.set("targetId", field("targetId").value);
                nodeFields.forEach((key) => body.set(key, field(key).value));
            }
            clearReport();
            busy = true;
            updateForm();
            setStatus(files ? "正在解析模板并生成报告…" : "正在比对所选节点…");
            report = await api("compare", null, body);
            resetRemovals(report);
            reportRequest = files ? null : body;
            showReport();
            setStatus("");
            history.pushState(null, "", "#result");
            showPage();
        } catch (error) {
            setStatus(error.message, true);
        } finally {
            busy = false;
            updateForm();
        }
    });

    const tabList = byId("result-tabs");
    const tabs = OaonesTabs.bind({ container: tabList, buttons: "#result-tabs button",
        panels: "[data-tab-panel]", initial: "html", onChange: (key) => {
            for (const button of tabs.buttons) button.tabIndex = button.dataset.tab === key ? 0 : -1;
            render(key);
        } });
    tabList.addEventListener("keydown", (event) => {
        const button = event.target.closest("button[data-tab]");
        if (!button || event.altKey || event.ctrlKey || event.metaKey) return;
        const visibleTabs = Array.from(tabs.buttons).filter((tab) => !tab.hidden);
        const index = visibleTabs.indexOf(button);
        const last = visibleTabs.length - 1;
        const next = { ArrowLeft: index === 0 ? last : index - 1, ArrowRight: index === last ? 0 : index + 1,
            Home: 0, End: last }[event.key];
        if (next === undefined) return;
        event.preventDefault();
        tabs.switchTo(visibleTabs[next].dataset.tab);
        visibleTabs[next].focus();
    });
    resultTabs.forEach((key) => {
        pagers[key] = OaonesTable.pager({ key: "checkdiff-" + key, el: key + "-pager", onChange: () => render(key) });
    });
    filter.addEventListener("change", () => {
        const key = tabs.active();
        resultFilters.get(key).change = filter.value;
        render(key);
    });
    layoutFilter.addEventListener("change", () => {
        const key = tabs.active();
        resultFilters.get(key).layout = layoutFilter.value;
        render(key);
    });
    bindSearch(resultSearch, () => { if (report) render(tabs.active()); });
    for (const [id, showCells] of [["html-diff-view", false], ["html-cell-view", true]]) {
        byId(id).addEventListener("click", () => {
            htmlCellView = showCells;
            render("html");
        });
    }
    byId("props-tree").addEventListener("click", () => setPropertyView(false));
    byId("props-preview").addEventListener("click", () => setPropertyView(true));
    fullJson.addEventListener("change", () => render("props"));
    previewChanged.addEventListener("change", () => {
        const key = tabs.active();
        resultFilters.get(key).onlyDifferences = previewChanged.checked;
        render(key);
    });
    resultFilterReset.addEventListener("click", () => {
        const key = tabs.active();
        const state = resultFilters.get(key);
        resultSearch.value = "";
        if (previewChanged.parentElement.hidden) {
            state.change = "";
            state.layout = "";
        } else {
            state.onlyDifferences = false;
        }
        render(key);
        resultSearch.focus();
    });

    function setPropertyView(showPreview) {
        if (preview === showPreview) return;
        preview = showPreview;
        render("props");
    }

    function updatePropertyTools() {
        byId("props-tree").setAttribute("aria-pressed", String(!preview));
        byId("props-preview").setAttribute("aria-pressed", String(preview));
        fullJson.parentElement.hidden = preview;
        byId("props-pager").hidden = preview && Boolean(reportRequest);
    }

    function nodeDescription(info, side) {
        const id = info[side + "NodeId"];
        return id ? (info[side + "NodeName"] || "未命名节点") + "（ID " + id + "）" : "";
    }

    function renderReportContext(info, selfCheck) {
        byId("result-flow").textContent = info.flowName || "未命名流程";
        byId("result-meta").textContent = [
            reportRequest ? "E9 双节点对比" : "导出文件对比",
            info.compareMode,
            info.flowId && "流程 ID " + info.flowId
        ].filter(Boolean).join(" · ");
        const timestamp = byId("result-time");
        const comparedAt = new Date(info.comparedAt ?? NaN);
        timestamp.hidden = Number.isNaN(comparedAt.getTime());
        timestamp.dateTime = timestamp.hidden ? "" : comparedAt.toISOString();
        timestamp.textContent = timestamp.hidden ? "" : "报告生成于 " + comparedAt.toLocaleString("zh-CN", { hour12: false });
        const sides = byId("result-sides");
        sides.replaceChildren();
        for (const side of selfCheck ? ["base"] : ["base", "target"]) {
            const entry = node("div");
            const details = node("dd");
            const heading = nodeDescription(info, side);
            details.append(node("strong", heading || "版本 " + (info[side + "Version"] || "未记录")));
            const context = [heading && "版本 " + (info[side + "Version"] || "未记录"), info[side + "VersionTime"]]
                .filter(Boolean).join(" · ");
            if (context) details.append(node("small", context));
            entry.append(node("dt", side === "base" ? "基准" : "对比"), details);
            sides.append(entry);
        }
    }

    function showReport(refresh) {
        const info = report.baseInfo;
        byId("tab-file-actions").hidden = !Array.isArray(report.fileActions);
        const selfCheck = info.compareMode === "同版本自检";
        const changedHtml = report.htmlDiffList.some((row) => row.changeType !== "same");
        const changedProps = report.propDiffList.some((row) => row.changeType !== "same");
        renderReportContext(info, selfCheck);
        const metrics = byId("diff-metrics");
        Object.keys(labels).forEach((key, index) => {
            const item = metrics.children[index];
            if (item) item.lastElementChild.textContent = report.summary[key];
            else {
                const entry = node("div", undefined, "diff-metric-" + key);
                entry.append(node("dt", labels[key]), node("dd", report.summary[key]));
                metrics.append(entry);
            }
        });
        byId("tab-warnings").textContent = "告警（" + report.warnList.length + "）";
        byId("props-preview").textContent = reportRequest ? "权限预览" : "表格预览";
        if (!refresh) {
            indexReportRows(report);
            for (const selection of resultSelections.values()) selection.clear();
            for (const key of resultTabs) {
                const changed = key === "html" ? changedHtml : key === "props" && changedProps;
                resultFilters.set(key, { change: !selfCheck && changed ? "changed" : "", layout: "", onlyDifferences: false });
            }
            resultSearch.value = "";
            fullJson.checked = false;
            previewChanged.checked = false;
            preview = false;
            htmlCellView = false;
            const name = (side) => (side === "base" ? "基准" : "对比") + " " + nodeDescription(info, side);
            resultSyncDirection.replaceChildren(new Option(name("base") + " → " + name("target"), "base"),
                new Option(name("target") + " → " + name("base"), "target"));
            resultDeleteSide.replaceChildren(
                new Option(resultDeleteTargetLabel(info, "base"), "base"),
                new Option(resultDeleteTargetLabel(info, "target"), "target"),
                new Option("当前报告", "report")
            );
        }
        resultLayoutTypesById = { base: new Map(), target: new Map() };
        for (const row of report.htmlDiffList) {
            const type = layoutTypeOf(row.itemId);
            if (!type) continue;
            for (const side of ["base", "target"]) {
                const id = row[side + "LayoutId"];
                if (id) resultLayoutTypesById[side].set(String(id), type);
            }
        }
        formulaRows = report.propDiffList.filter((row) => row.type === "formula")
            .map((row) => {
                const view = { ...row, base: formulaSide(row, "base"), target: formulaSide(row, "target") };
                reportRowKeys.set(view, reportRowKey(row));
                return view;
            });
        const formulaFields = formulaRows.flatMap(({ base, target }) => [...(base?.fields || []), ...(target?.fields || [])]);
        const sqlFields = [];
        sqlRows = report.propDiffList.filter(({ type, itemId, baseValue, targetValue }) => {
            if (type !== "sql") return false;
            const fields = [fieldAttributeSqlField(itemId, baseValue), fieldAttributeSqlField(itemId, targetValue)].filter(Boolean);
            sqlFields.push(...fields);
            return fields.length > 0;
        });
        byId("tab-formulas").textContent = "公式对比（" + countConfigFields(formulaFields) + "）";
        byId("tab-sql").textContent = "字段属性 SQL（" + countConfigFields(sqlFields) + "）";
        propertyGroups = groupProperties(report.propDiffList);
        for (const key of resultTabs) resultEntryCounts[key] = resultEntries(key).length;
        if (refresh) {
            exportPreviews.clear();
            const rows = { html: report.htmlDiffList.flatMap((row) => row.fieldDiffs || []),
                props: report.propDiffList, formulas: formulaRows, sql: sqlRows, warnings: report.warnList };
            for (const [key, selection] of resultSelections) {
                const available = new Map(uniqueResultSyncItems(rows[key]).map((item) => [syncItemKey(item), item]));
                for (const id of selection.keys()) {
                    if (available.has(id)) selection.set(id, available.get(id));
                    else selection.delete(id);
                }
            }
            for (const [key, selection] of resultDeleteSelections) {
                const available = new Set(uniqueResultDeleteItems(resultRowsForDeletion(key), key).map(({ id }) => id));
                for (const id of selection.keys()) {
                    if (!available.has(id)) selection.delete(id);
                }
            }
            render(tabs.active(), refresh);
            return;
        }
        reportNumber++;
        tabs.switchTo((selfCheck || (!changedHtml && !changedProps)) && report.warnList.length ? "warnings"
            : !changedHtml && (changedProps || (!report.htmlDiffList.length && report.propDiffList.length)) ? "props" : "html");
    }

    function resultSyncItem(row) {
        if (!reportRequest || row.changeType === "same") return null;
        const side = resultSyncDirection.value;
        const item = row.code ? row.side !== side && row.syncItem : row[side + "SyncItem"];
        return item?.type === "html" ? null : item;
    }

    const syncItemKey = ({ type, itemId, layoutId }) => JSON.stringify([type, itemId, layoutId]);

    function updateResultSyncControls() {
        byId("undo-removal").disabled = byId("restore-report").disabled = resultLocked();
        updateResultDeleteControls();
        if (!reportRequest) return;
        const selection = resultSelections.get(tabs.active());
        const selected = filteredSyncItems.filter((item) => selection.has(syncItemKey(item))).length;
        resultSyncAll.checked = selected > 0 && selected === filteredSyncItems.length;
        resultSyncAll.indeterminate = selected > 0 && selected < filteredSyncItems.length;
        resultSyncAll.disabled = resultLocked() || !filteredSyncItems.length;
        resultSyncDirection.disabled = resultLocked();
        resultSyncButton.disabled = resultLocked() || !selection.size;
        byId("back-query").disabled = resultSyncSaving;
        byId("result-sync-count").textContent = selection.size ? "已勾选 " + selection.size + " 项"
            + (selected < selection.size ? " · " + (selection.size - selected) + " 项位于当前筛选之外" : "")
            : filteredSyncItems.length ? "可同步 " + filteredSyncItems.length + " 项" : "当前方向没有可同步项";
        const panel = byId("panel-" + tabs.active());
        for (const button of panel.querySelectorAll(".diff-full-layout-sync")) button.disabled = resultLocked();
        for (const choice of panel.querySelectorAll(".diff-sync-choice")) {
            const keys = JSON.parse(choice.dataset.syncKeys);
            const count = keys.filter((key) => selection.has(key)).length;
            choice.checked = count === keys.length;
            choice.indeterminate = count > 0 && !choice.checked;
            choice.disabled = resultLocked();
        }
    }

    function uniqueResultSyncItems(rows) {
        return [...new Map(rows.map(resultSyncItem).filter(Boolean).map((item) => [syncItemKey(item), item])).values()];
    }

    function resultSyncChoice(rows, title) {
        if (deletingResult()) return "";
        const items = uniqueResultSyncItems(rows);
        if (!items.length) return "";
        const input = node("input", undefined, "diff-sync-choice");
        input.type = "checkbox";
        input.setAttribute("aria-label", "勾选同步 " + title);
        input.title = "勾选同步 " + title;
        input.dataset.syncKeys = JSON.stringify(items.map(syncItemKey));
        input.addEventListener("click", (event) => event.stopPropagation());
        input.addEventListener("change", () => {
            changeResultSelection(items, input.checked);
            updateResultSyncControls();
        });
        return input;
    }

    function changeResultSelection(items, checked) {
        const selection = resultSelections.get(tabs.active());
        for (const item of items) {
            const key = syncItemKey(item);
            if (checked) selection.set(key, item);
            else selection.delete(key);
        }
    }

    resultSyncDirection.addEventListener("change", () => {
        for (const selection of resultSelections.values()) selection.clear();
        render(tabs.active());
    });
    resultSyncAll.addEventListener("change", () => {
        changeResultSelection(filteredSyncItems, resultSyncAll.checked);
        updateResultSyncControls();
    });
    resultSyncButton.addEventListener("click", () => {
        if (resultSyncButton.disabled) return;
        saveResultItems([...resultSelections.get(tabs.active()).values()]);
    });

    function deletingResult() {
        return !reportRequest || resultDeleteMode;
    }

    function deleteScope(key) {
        return !reportRequest || key === "warnings" ? "report" : resultDeleteScope;
    }

    function resultDeleteTargetLabel(info, side) {
        const version = info[side + "Version"];
        return [side === "base" ? "E9 基准侧" : "E9 对比侧", version && "版本 " + version, nodeDescription(info, side)]
            .filter(Boolean).join(" · ");
    }

    function reportRowKey(row) {
        return reportRowKeys.get(row);
    }

    function indexReportRows(data) {
        const counts = new Map();
        for (const row of [...data.htmlDiffList, ...data.propDiffList, ...data.warnList]) {
            if (reportRowKeys.has(row)) continue;
            const key = row.code ? JSON.stringify([row.code, row.side, row.nodeId, row.subject, row.fieldIds, row.message])
                : JSON.stringify([...resultDataKey(row), row.nodeName, row.baseNodeId, row.targetNodeId,
                    row.baseValue?.layoutid, row.targetValue?.layoutid]);
            const count = (counts.get(key) || 0) + 1;
            counts.set(key, count);
            reportRowKeys.set(row, key + "/" + count);
        }
    }

    function resultRowsForDeletion(key, rows) {
        if (key === "html") {
            const layouts = rows || report.htmlDiffList;
            const query = rows && !htmlCellView ? resultSearch.value.trim().toLowerCase() : "";
            return deleteScope(key) === "report" ? layouts : layouts.flatMap((row) => layoutFieldsForDeletion(row, query));
        }
        return rows || { props: report.propDiffList, formulas: formulaRows, sql: sqlRows, warnings: report.warnList }[key];
    }

    function uniqueResultDeleteItems(rows, key = tabs.active()) {
        const scope = deleteScope(key);
        const items = new Map();
        for (const row of rows) {
            const item = scope === "report" ? null : row[scope + "DeleteItem"];
            if (scope !== "report" && !item) continue;
            const id = scope === "report" ? reportRowKey(row) : syncItemKey(item);
            if (id !== undefined) items.set(id, { id, item });
        }
        return [...items.values()];
    }

    function resultDeleteChoice(rows, title) {
        if (!deletingResult()) return "";
        const items = uniqueResultDeleteItems(rows);
        if (!items.length) return "";
        const key = tabs.active();
        const input = node("input", undefined, "diff-delete-choice");
        input.type = "checkbox";
        const action = deleteScope(key) === "report" ? "从报告移除 " : "删除 ";
        input.title = "勾选" + action + title;
        input.setAttribute("aria-label", input.title);
        input.dataset.deleteKeys = JSON.stringify(items.map(({ id }) => id));
        input.addEventListener("click", (event) => event.stopPropagation());
        input.addEventListener("change", () => changeResultDeleteSelection(key, items, input.checked));
        return input;
    }

    function changeResultDeleteSelection(key, items, checked) {
        const selection = resultDeleteSelections.get(key);
        for (const entry of items) {
            if (checked) selection.set(entry.id, entry);
            else selection.delete(entry.id);
        }
        updateResultDeleteControls();
    }

    function updateResultDeleteControls() {
        if (!report) return;
        const key = tabs.active();
        const deleting = deletingResult();
        const scope = deleteScope(key);
        const selection = resultDeleteSelections.get(key);
        const selected = filteredDeleteItems.filter(({ id }) => selection.has(id)).length;
        byId("result-sync-options").hidden = deleting || htmlCellView && key === "html";
        byId("result-delete-options").hidden = !deleting;
        resultDeleteCancel.hidden = !reportRequest || !deleting;
        resultDeleteCancel.disabled = resultLocked();
        resultDeleteSide.value = scope;
        resultDeleteSide.disabled = resultLocked() || !reportRequest || key === "warnings";
        resultDeleteAll.checked = selected > 0 && selected === filteredDeleteItems.length;
        resultDeleteAll.indeterminate = selected > 0 && !resultDeleteAll.checked;
        resultDeleteAll.disabled = resultLocked() || !filteredDeleteItems.length;
        resultDeleteButton.textContent = deleting && scope === "report" ? "从报告移除" : "批量删除";
        resultDeleteButton.disabled = resultLocked() || deleting && !selection.size;
        byId("back-query").disabled = resultSyncSaving;
        byId("result-delete-count").textContent = selection.size ? "已勾选 " + selection.size + " 项"
            + (selected < selection.size ? " · " + (selection.size - selected) + " 项位于当前筛选之外" : "")
            : filteredDeleteItems.length ? "可勾选 " + filteredDeleteItems.length + " 项" : "当前范围没有可删除项";
        for (const choice of byId("panel-" + key).querySelectorAll(".diff-delete-choice")) {
            const ids = JSON.parse(choice.dataset.deleteKeys);
            const count = ids.filter((id) => selection.has(id)).length;
            choice.checked = count === ids.length;
            choice.indeterminate = count > 0 && !choice.checked;
            choice.disabled = resultLocked();
        }
    }

    resultDeleteButton.addEventListener("click", () => {
        if (resultDeleteButton.disabled) return;
        if (!deletingResult()) {
            resultDeleteMode = true;
            render(tabs.active());
            (resultDeleteSide.disabled ? resultDeleteAll : resultDeleteSide).focus();
        } else saveResultDeletion();
    });
    resultDeleteCancel.addEventListener("click", () => {
        resultDeleteMode = false;
        render(tabs.active());
        resultDeleteButton.focus();
    });
    resultDeleteSide.addEventListener("change", () => {
        resultDeleteScope = resultDeleteSide.value;
        for (const [key, selection] of resultDeleteSelections) {
            if (key !== "warnings") selection.clear();
        }
        render(tabs.active());
    });
    resultDeleteAll.addEventListener("change", () => {
        changeResultDeleteSelection(tabs.active(), filteredDeleteItems, resultDeleteAll.checked);
    });

    function applyRemovedReportRows(data) {
        if (!removedReportRows.size) return data;
        const include = (row) => !removedReportRows.has(reportRowKey(row));
        const htmlDiffList = data.htmlDiffList.filter(include);
        const propDiffList = data.propDiffList.filter(include);
        const warnList = data.warnList.filter(include);
        const summary = Object.fromEntries(Object.keys(labels).map((type) => [type, 0]));
        for (const { changeType } of [...htmlDiffList, ...propDiffList]) summary[changeType]++;
        return { ...data, htmlDiffList, propDiffList, warnList, summary };
    }

    function restoreReport(all) {
        if (resultLocked() || !removalHistory.length) return;
        do {
            for (const id of removalHistory.pop()) removedReportRows.delete(id);
        } while (all && removalHistory.length);
        refreshResult(fullReport);
    }

    byId("undo-removal").onclick = () => restoreReport(false);
    byId("restore-report").onclick = () => restoreReport(true);
    byId("overview-stale").querySelector("button").onclick = () => {
        if (!busy) loadNodes();
    };
    resultStale.querySelector("button").onclick = async (event) => {
        if (!reportRequest || resultSyncSaving) return;
        const current = report;
        const retry = event.currentTarget;
        retry.disabled = resultSyncSaving = true;
        updateResultSyncControls();
        try {
            const refreshed = await api("compare", null, reportRequest);
            if (report !== current) return;
            for (const selection of [...resultSelections.values(), ...resultDeleteSelections.values()]) selection.clear();
            resultStale.hidden = true;
            refreshResult(refreshed);
        } catch (error) {
            resultStale.hidden = false;
            notifyMutation("重新读取失败：" + error.message, true);
        } finally {
            retry.disabled = resultSyncSaving = false;
            if (report) updateResultSyncControls();
        }
    };

    function refreshResult(data) {
        indexReportRows(data);
        if (data !== fullReport && removedReportRows.size) {
            // 只沿用内容未变的移除项，防止新差异被旧的筛选记录遮住。
            const hidden = (source) => [...source.htmlDiffList, ...source.propDiffList, ...source.warnList]
                .filter((row) => removedReportRows.has(reportRowKey(row)));
            const prior = new Map(hidden(fullReport).map((row) => [reportRowKey(row), row]));
            removedReportRows.clear();
            for (const rows of [data.htmlDiffList, data.propDiffList, data.warnList]) {
                for (const row of rows) {
                    const id = reportRowKey(row);
                    if (prior.has(id) && JSON.stringify(row) === JSON.stringify(prior.get(id))) removedReportRows.add(id);
                }
            }
            for (let i = removalHistory.length - 1; i >= 0; i--) {
                removalHistory[i] = removalHistory[i].filter((id) => removedReportRows.has(id));
                if (!removalHistory[i].length) removalHistory.splice(i, 1);
            }
        }
        fullReport = data;
        byId("undo-removal").hidden = byId("restore-report").hidden = !removalHistory.length;
        const key = tabs.active();
        const previous = key === "props" && preview && reportRequest
            ? permissionTable(true).table : resultEntries(key);
        report = applyRemovedReportRows(data);
        showReport({ previous });
    }

    function saveResultDeletion() {
        const current = report;
        const request = reportRequest;
        const key = tabs.active();
        const scope = deleteScope(key);
        const selection = resultDeleteSelections.get(key);
        const entries = [...selection.values()];
        if (!entries.length) return;
        const local = scope === "report";
        const info = current.baseInfo;
        const target = local ? null : { versionId: info[scope + "SnapshotId"], nodeId: info[scope + "NodeId"] };
        const title = local ? "从报告移除" : "批量删除节点配置";
        const prompt = local ? "从当前报告移除 " + entries.length + " 项？后续下载的报告也会省略这些条目。"
            : "确定删除「" + resultDeleteTargetLabel(info, scope) + "」中的 " + entries.length + " 项配置？";
        OaonesToast.confirm(prompt, async () => {
            if (report !== current || resultLocked() || key !== tabs.active() || !deletingResult()
                || scope !== deleteScope(key)) return;
            if (local) {
                removalHistory.push(entries.map(({ id }) => id));
                for (const { id } of entries) {
                    removedReportRows.add(id);
                    selection.delete(id);
                }
                refreshResult(fullReport);
                notifyMutation("已从报告移除 " + entries.length + " 项。");
                return;
            }
            resultSyncSaving = true;
            updateResultSyncControls();
            let saved;
            try {
                saved = await writeConfiguration("deletePair", info.flowId, {
                    revisions: pairRevisions(info, [scope]), target, items: entries.map(({ item }) => item)
                });
                if (report === current) {
                    for (const { id } of entries) selection.delete(id);
                    if (saved.deleted) {
                        const refreshed = await api("compare", null, request);
                        if (report === current) refreshResult(refreshed);
                    }
                }
                notifyMutation("删除完成，已删除 " + saved.deleted + " 项，跳过 " + saved.skipped + " 项。");
            } catch (error) {
                if (request === reportRequest) markStale(resultStale, saved, error);
                notifyMutation(saved ? "已删除 " + saved.deleted + " 项，页面数据更新失败：" + error.message
                    : "删除失败：" + error.message, true);
            } finally {
                resultSyncSaving = false;
                updateResultSyncControls();
            }
        }, { title, okText: local ? "确认移除" : "确认删除", danger: true });
    }

    function saveResultItems(items, wholeLayout = false) {
        const current = report;
        const request = reportRequest;
        if (!request || resultLocked() || !items.length) return;
        const tab = tabs.active();
        const side = resultSyncDirection.value;
        const destination = side === "base" ? "target" : "base";
        const info = current.baseInfo;
        const ref = (key) => ({ versionId: info[key + "SnapshotId"], nodeId: info[key + "NodeId"] });
        const subject = wholeLayout ? "整份 Excel 布局及其布局公式" : items.length + " 项已勾选配置";
        OaonesToast.confirm("将 " + subject + "从「" + nodeDescription(info, side)
            + "」同步到「" + nodeDescription(info, destination) + "」。目标节点的对应配置会被覆盖。", async () => {
            if (report !== current || resultLocked() || resultSyncDirection.value !== side) return;
            resultSyncSaving = true;
            updateResultSyncControls();
            let saved;
            try {
                saved = await writeConfiguration("syncPair", info.flowId, {
                    revisions: pairRevisions(info, [side, destination]), source: ref(side), target: ref(destination), items
                });
                if (report === current) {
                    for (const item of items) resultSelections.get(tab).delete(syncItemKey(item));
                }
                if (saved.updated && report === current) {
                    const refreshed = await api("compare", null, request);
                    if (report === current) refreshResult(refreshed);
                }
                notifyMutation("同步完成，已更新 " + saved.updated + " 项，跳过 " + saved.skipped + " 项。");
            } catch (error) {
                if (request === reportRequest) markStale(resultStale, saved, error);
                notifyMutation(saved ? "已保存 " + saved.updated + " 项，页面数据更新失败：" + error.message
                    : "同步失败：" + error.message, true);
            } finally {
                resultSyncSaving = false;
                updateResultSyncControls();
            }
        }, { title: wholeLayout ? "同步整份布局" : "批量同步节点配置", okText: "确认同步" });
    }

    function fullLayoutSync(item, label) {
        const button = node("button", label, "link diff-full-layout-sync");
        button.type = "button";
        button.disabled = resultLocked();
        button.addEventListener("click", () => saveResultItems([item], true));
        return button;
    }

    function layoutTypeOf(key) {
        return /^(\d+)\/[^/]*\//.exec(key ?? "")?.[1];
    }

    function matchesResultLayout(row, selected) {
        const id = String(row.itemId ?? row.subject ?? "");
        const key = id.startsWith("layout/") ? id.slice(7)
            : row.type === "html" || row.code ? id : fieldConfig(id).layout;
        const type = layoutTypeOf(key);
        if (type) return type === selected;
        return ["base", "target"].some((side) => {
            const config = row[side + "Value"];
            const layoutId = config?.layoutid ?? config?.layoutId;
            const layoutType = resultLayoutTypesById[side].get(String(layoutId)) ?? config?.layouttype ?? config?.layoutType;
            return String(layoutType) === selected;
        });
    }

    function matchesResultSearch(row, query, group) {
        if (!query || (group && [group.title, group.id].join(" ").toLowerCase().includes(query))) return true;
        if (!resultSearchIndex.has(row)) {
            const text = [row.itemId, row.nodeName, row.nodeId, row.baseNodeId, row.targetNodeId];
            if (row.code) {
                const side = row.side || "base";
                text.push(row.code, row.subject, warningSubject(row), row.message);
                for (const id of row.fieldIds || []) text.push(id, fieldTitle(id, side, row.nodeId));
            } else {
                text.push(propertyCaption(row));
                for (const side of ["base", "target"]) {
                    const config = row[side + "Value"];
                    const nodeId = row[side + "NodeId"];
                    text.push(typeof config === "string" ? config : JSON.stringify(config));
                    if (row.type === "html") {
                        const ids = new Set([...(row.fieldDiffs || []), ...(row.fieldDeleteItems || [])].map(({ fieldId }) => fieldId));
                        for (const token of (config || "").matchAll(/\bfield_?(-?\d+)(?:_\d+)?\b|\$\{(?:field[.:])?([\w-]+)\}/gi)) {
                            ids.add(token[1] || token[2]);
                        }
                        text.push(row[side + "LayoutId"]);
                        for (const id of ids) text.push(id, fieldTitle(id, side, nodeId));
                    } else if (config && row.type === "formula") {
                        const formula = row[side] || formulaSide(row, side);
                        for (const id of formula.targets) text.push(id, fieldTitle(id, side, nodeId));
                        const fieldLinkage = String(row.itemId).endsWith("/workflow_nodefieldattr");
                        text.push(formula.text, formula.description, formulaDisplayText(formula.description || formula.text,
                            (id) => lookupFieldName(id, side, nodeId) || formSystemFieldNames.get(id), fieldLinkage));
                    } else if (config && row.type === "sql") {
                        const id = fieldAttributeSqlField(row.itemId, config);
                        text.push(id, fieldTitle(id, side, nodeId), fieldAttributeSqlText(config));
                    }
                }
            }
            resultSearchIndex.set(row, text.join("\n").toLowerCase());
        }
        return resultSearchIndex.get(row).includes(query);
    }

    const resultDataKey = (row) => [row.type, row.itemId, row.nodeId,
        row.type === "formula" ? row.baseValue?.layoutid || row.targetValue?.layoutid : undefined];

    function resultEntries(key, matches = () => true) {
        if (key === "props") {
            return propertyGroups.map((group) => ({ group, entries: group.rows.filter((row) => matches(row, group)) }))
                .filter(({ entries }) => entries.length);
        }
        const list = { formulas: formulaRows, sql: sqlRows, warnings: report.warnList, html: report.htmlDiffList }[key];
        const rows = list.filter((row) => matches(row));
        return key === "formulas" ? groupResultFormulas(rows) : rows;
    }

    function resultEntryKey(key, entry) {
        if (key === "props") return entry.group.id ? JSON.stringify(["field", entry.group.id]) : reportRowKey(entry.entries[0]);
        if (key === "formulas") return entry.fields?.length ? JSON.stringify(["fields", ...entry.fields]) : reportRowKey(entry.rows[0]);
        return reportRowKey(entry);
    }

    const resultRowSignatures = new WeakMap();
    const resultEntrySignature = (entry) => JSON.stringify(entry.group ? [entry.group.title, entry.entries] : entry);

    function patchResultList(key, container, entries, emptyMessage, previous) {
        const draw = { html: htmlDetail, props: ({ group, entries }) => propertyBranch(group, entries),
            formulas: formulaBranch, sql: sqlDetail, warnings: warning }[key];
        const build = (entry) => {
            const row = draw(entry);
            row.dataset.rowKey = resultEntryKey(key, entry);
            resultRowSignatures.set(row, resultEntrySignature(entry));
            return row;
        };
        const rows = entries.map(build);
        if (!rows.length) {
            const empty = node(key === "warnings" ? "li" : "p", emptyMessage, "diff-list-empty");
            empty.dataset.rowKey = "empty";
            rows.push(empty);
        }
        if (!previous) {
            container.replaceChildren(...rows);
            return;
        }
        const index = (values) => new Map(values.map((entry) => [resultEntryKey(key, entry), entry]));
        const before = index(previous);
        const after = index(resultEntries(key));
        const changed = (id) => resultEntrySignature(before.get(id) || {}) !== resultEntrySignature(after.get(id) || {});
        const update = (row, draft) => {
            if (resultRowSignatures.get(row) === resultRowSignatures.get(draft)) return row;
            restoreResultDetails(row, draft);
            if (changed(draft.dataset.rowKey)) highlightSync(draft);
            return draft;
        };
        patchRows(container, rows, update, (row) => {
            if (changed(row.dataset.rowKey)) highlightSync(row);
        }, (row) => {
            const id = row.dataset.rowKey;
            if (!changed(id)) return false;
            const entry = after.get(id);
            if (entry) {
                const updated = build(entry);
                restoreResultDetails(row, updated);
                row.replaceWith(updated);
                row = updated;
            }
            highlightSync(row, true);
            return true;
        });
    }

    function render(key, refresh) {
        if (!report) return;
        const showingFileActions = key === "file-actions";
        byId("result-review-controls").hidden = resultSyncTools.hidden = showingFileActions;
        if (showingFileActions) {
            byId("result-filter-status").hidden = true;
            byId("file-action-tables").replaceChildren(...report.fileActions.map(({ side, version, nodes }) => {
                const label = (side === "base" ? "基准模板" : "对比模板") + (version ? " · V" + version : "");
                return actionTable(label, nodes, fileActionEnabled.value);
            }));
            return;
        }
        const showCells = key === "html" && htmlCellView;
        byId("html-tools").hidden = key !== "html";
        byId("html-diff-view").setAttribute("aria-pressed", String(!htmlCellView));
        byId("html-cell-view").setAttribute("aria-pressed", String(htmlCellView));
        byId("html-rows").hidden = byId("html-pager").hidden = htmlCellView;
        byId("html-cell-preview").hidden = !showCells;
        byId("html-cell-delete-options").hidden = !showCells || !deletingResult();
        byId("result-filter-status").hidden = resultSearch.hidden = showCells;
        if (showCells) {
            byId("result-filters").hidden = byId("props-tools").hidden = true;
            previewChanged.parentElement.hidden = resultFilterReset.hidden = true;
            filteredSyncItems = [];
            showReportCellPreview();
            return;
        }
        const state = resultFilters.get(key);
        const tableView = ownValue(exportPreviewViews, key);
        const showTable = Boolean(tableView) && (key === "props" ? preview : !reportRequest);
        const exportView = showTable && !reportRequest;
        const showChangeFilter = !showTable && key !== "warnings";
        const showLayoutFilter = showChangeFilter && key !== "sql";
        const showPreviewFilter = showTable && (exportView || report.baseInfo.compareMode !== "同版本自检");
        byId("props-tools").hidden = key !== "props";
        byId("result-filters").hidden = !showChangeFilter;
        const previewFilter = previewChanged.parentElement;
        previewFilter.hidden = !showPreviewFilter;
        previewFilter.lastElementChild.textContent = exportView ? "仅显示差异" : "仅显示差异字段";
        previewChanged.checked = showPreviewFilter && state.onlyDifferences;
        layoutFilter.parentElement.hidden = !showLayoutFilter;
        if (key === "props") updatePropertyTools();
        if (tableView) {
            byId(key + "-rows").hidden = showTable;
            byId(key + "-overview").hidden = !showTable;
        }
        filter.value = showChangeFilter ? state.change : "";
        layoutFilter.value = showLayoutFilter ? state.layout : "";
        const value = filter.value;
        const layout = layoutFilter.value;
        const query = resultSearch.value.trim().toLowerCase();
        const searchLabel = key === "warnings" ? "搜索告警内容、字段或 ID"
            : key === "html" ? "搜索布局、字段或源码" : "搜索字段名、ID 或配置";
        resultSearch.setAttribute("aria-label", searchLabel);
        resultSearch.placeholder = searchLabel;
        const filtered = Boolean(query || value || layout || previewChanged.checked);
        resultFilterReset.hidden = !filtered;
        let syncRows = [];
        let deleteRows;
        let counts;
        if (exportView) {
            counts = renderExportPreview(key, tableView);
            deleteRows = counts.sourceRows;
        } else if (showTable) {
            counts = renderPermissionPreview(syncRows, refresh?.previous, query);
        } else {
            const matches = (row, group) => (!value || (value === "changed"
                ? row.changeType !== "same" : row.changeType === value))
                && (!layout || matchesResultLayout(row, layout)) && matchesResultSearch(row, query, group);
            const rows = resultEntries(key, matches);
            const pager = pagers[key];
            pager.resetIfChanged(JSON.stringify([reportNumber, value, layout, query]));
            const total = pager.total();
            const visible = pager.apply(rows);
            const container = byId(key + "-rows");
            counts = { total: resultEntryCounts[key], matched: rows.length };
            const emptyMessage = !counts.total
                ? { html: "未提取到 HTML 布局。", props: "未提取到属性配置。", formulas: "模板中未提取到公式配置。",
                    sql: "模板中未提取到字段属性 SQL。", warnings: "没有告警。" }[key]
                : value === "changed" && !layout && !query ? "当前分类没有变更。" : "没有符合筛选条件的记录。";
            patchResultList(key, container, visible, emptyMessage, refresh?.previous);
            if (!refresh || total !== pager.total()) pager.render();
            syncRows = key === "html" ? rows.flatMap((row) => row.fieldDiffs || [])
                : key === "props" ? rows.flatMap(({ entries }) => entries)
                    : key === "formulas" ? rows.flatMap((group) => group.rows) : rows;
            if (key === "html") deleteRows = resultRowsForDeletion(key, rows);
        }
        const unit = showTable && key === "props" ? "个字段" : resultUnits[key];
        byId("result-filter-status").textContent = filtered
            ? "匹配 " + counts.matched + " / " + counts.total + " " + unit
            : "共 " + counts.total + " " + unit;
        filteredSyncItems = uniqueResultSyncItems(syncRows);
        filteredDeleteItems = uniqueResultDeleteItems(deleteRows || syncRows, key);
        updateResultSyncControls();
    }

    const detailContents = new WeakMap();
    const cellPreviews = new WeakMap();

    function lazyResultDetails(details, populate) {
        const open = () => {
            if (details.open && details.childElementCount === 1) populate();
        };
        detailContents.set(details, open);
        details.addEventListener("toggle", open);
    }

    function restoreResultDetails(previous, next) {
        const expanded = new Set(Array.from(previous.querySelectorAll("details[open][data-detail-key]"),
            (details) => details.dataset.detailKey));
        if (previous.tagName === "DETAILS" && next.tagName === "DETAILS") {
            next.open = previous.open;
            detailContents.get(next)?.();
        }
        for (const details of next.querySelectorAll("details[data-detail-key]")) {
            if (!expanded.has(details.dataset.detailKey)) continue;
            details.open = true;
            detailContents.get(details)?.();
        }
        const before = previous.querySelector(".diff-cell-comparison");
        const after = next.querySelector(".diff-cell-comparison");
        const regions = ".diff-cell-grid, .diff-values, .diff-hunks, pre";
        const positions = Array.from(previous.querySelectorAll(regions), ({ scrollTop, scrollLeft }) => [scrollTop, scrollLeft]);
        queueMicrotask(() => {
            if (before && after) cellPreviews.get(after)?.(before.dataset.position);
            const newRegions = next.querySelectorAll(regions);
            if (positions.length !== newRegions.length) return;
            for (const [index, region] of Array.from(newRegions).entries()) {
                [region.scrollTop, region.scrollLeft] = positions[index];
            }
        });
    }

    const layoutTypes = { 0: "电脑端显示布局", 1: "打印布局", 2: "EM端布局" };
    const layoutViews = { all: "通用视图", view: "查看视图", edit: "编辑视图" };
    const fieldConfigs = {
        workflow_nodeform: "节点字段权限", workflow_nodefieldattr: "节点字段属性",
        workflow_formfield: "表单字段设置", workflow_selectitem: "字段选项", workflow_modeview: "字段显示设置",
        layout_cell: "隐藏单元格"
    };
    const nodeConfigs = {
        base: "节点基本信息", workflow: "流程节点设置", workflow_base: "流程基本信息",
        workflow_flownodehtml: "节点表单设置", workflow_margin: "节点超时设置",
        workflow_nodeformgroup: "明细表设置", workflow_nodelink: "节点出口设置"
    };
    // E9 表单的系统字段编号与规则提示中的占位符编号各自独立。
    const formSystemFieldNames = new Map([
        ["-1", "流程标题"], ["-2", "紧急程度"], ["-3", "短信提醒"],
        ["-4", "签字意见"], ["-5", "微信提醒"], ["-9", "打印次数"], ["-10", "密级"]
    ]);
    const formSystemControls = {
        requestname: "-1", requestlevel: "-2", messagetype: "-3", remark: "-4", chatstype: "-5", dycs: "-9", seclevel: "-10"
    };

    function ownValue(object, key) {
        return object && Object.prototype.hasOwnProperty.call(object, key) ? object[key] : undefined;
    }

    function nameChange(base, target) {
        return base && target && base !== target ? base + " → " + target : target || base;
    }

    function isFormSystemField(id) {
        return /^-[1-9]\d*$/.test(id);
    }

    function namedField(name, id) {
        if (isFormSystemField(id)) {
            const caption = String(name ?? "").trim();
            if (caption && !/^-?\d+$/.test(caption) && fieldId(caption) !== id
                && ownValue(formSystemControls, caption.toLowerCase()) !== id) return caption;
            return formSystemFieldNames.get(id) || "";
        }
        return (name || "未命名字段") + "(" + id + ")";
    }

    function layoutTitle(key, name, activeLabel = "已启用") {
        const parts = /^(\d+)\/([^/]*)\/(.*)$/.exec(key);
        if (!parts) {
            if (key === "default") return "默认表单布局";
            const index = /^layout-(\d+)$/.exec(key);
            return index ? "表单布局 " + index[1] : ["表单布局", name || key].filter(Boolean).join(" · ");
        }
        const [, type, view, tail] = parts;
        const active = /^active(?:\/(\d+))?$/.exec(tail);
        return [layoutTypes[type] || "布局类型(" + type + ")", name || (!active && tail),
            ownValue(layoutViews, view) || (view && "视图(" + view + ")"),
            active && activeLabel, active && active[1] && "布局编号 " + active[1]].filter(Boolean).join(" · ");
    }

    function fieldId(value) {
        const text = String(value ?? "").trim();
        const control = /^\$?field_?(-?\d+)(?:_\d+)?\$?$/i.exec(text);
        const qualified = /^(?:\$?\[)?(?:main|detail_\d+|sys)\.([\w-]+)(?:\]\$?)?$/i.exec(text);
        const placeholder = /^\$\{(?:field[.:])?([\w-]+)\}$/i.exec(text);
        return control?.[1] || qualified?.[1] || placeholder?.[1] || text;
    }

    function lookupFieldName(id, side, nodeId) {
        const names = report?.fieldNames?.[side];
        const key = id.toLowerCase();
        return ownValue(ownValue(names?.nodes, nodeId), key) || ownValue(names?.common, key);
    }

    function fieldName(id, side, nodeId, config) {
        const caption = String(config?.fieldLabel || config?.fieldlabel || config?.fieldLable || config?.fieldlable
            || config?.label || config?.displayName || config?.name || "").trim();
        return (caption && !/^-?\d+$/.test(caption) && caption) || lookupFieldName(id, side, nodeId)
            || config?.fieldName || config?.fieldname;
    }

    function fieldTitle(value, side, nodeId, config) {
        const id = fieldId(value);
        if (!id || id === "0") return "";
        return namedField(fieldName(id, side, nodeId, config), id);
    }

    function fieldConfig(id) {
        const [field, table, option] = id.split("/", 3);
        if (table === "layout_cell") {
            const layout = id.slice(field.length + table.length + 2);
            return { field, table, layout, option: layoutTitle(layout) };
        }
        return ownValue(fieldConfigs, table) ? { field, table, option } : { field: id };
    }

    function fieldAttributeSqlField(itemId, value) {
        if (!value) return "";
        const { field, table } = fieldConfig(String(itemId ?? ""));
        const fromFieldAttributes = table === "workflow_nodefieldattr";
        if (!fromFieldAttributes && (value.sqlType || value.sqltype) !== "联动") return "";
        const owner = fieldId(value.fieldid || value.fieldId || (fromFieldAttributes ? field : ""));
        return owner === "0" ? "" : owner;
    }

    function fieldAttributeSqlText(value) {
        return value.sql || value.fieldsql || value.attrcontent || value.expression || value.text || "";
    }

    function propertyField(row) {
        if (row.type === "node") return "";
        const { field, table } = fieldConfig(String(row.itemId ?? ""));
        const owner = (value) => fieldId(value?.fieldId || value?.fieldid || value?.destfield);
        const base = owner(row.baseValue);
        const target = owner(row.targetValue);
        // 关联字段本身有变化时，单独展示这条配置，避免把变化归到其中一方。
        if (base && target && base !== target) return "";
        const id = target || base || (row.type === "field" || table ? fieldId(field) : "");
        return id === "0" ? "" : id;
    }

    function groupProperties(rows) {
        const fields = new Map();
        const others = [];
        for (const row of rows) {
            const id = propertyField(row);
            if (!id) {
                others.push({ title: [row.nodeName || row.nodeId || "流程级", itemTitle(row)].join(" · "), rows: [row] });
                continue;
            }
            if (!fields.has(id)) fields.set(id, { id, rows: [] });
            const group = fields.get(id);
            group.rows.push(row);
            for (const side of ["base", "target"]) {
                const value = row[side + "Value"];
                if (!value || group[side]) continue;
                group[side] = fieldName(id, side, row[side + "NodeId"], row.type === "field" ? value : null);
            }
        }
        for (const group of fields.values()) {
            group.title = nameChange(group.base && namedField(group.base, group.id), group.target && namedField(group.target, group.id))
                || namedField("", group.id);
        }
        return [...Array.from(fields.values()).filter((group) => group.title), ...others];
    }

    function propertyCaption(row) {
        if (row.type !== "field") return itemTitle(row);
        const { table, option } = fieldConfig(String(row.itemId));
        const config = row.targetValue || row.baseValue;
        return [fieldConfigs[table] || "字段属性", config?.selectname || option].filter(Boolean).join(" · ");
    }

    function propertyBranch(group, rows) {
        const item = node("details", undefined, "diff-row diff-branch");
        const summary = node("summary");
        summary.append(node("strong", group.title));
        const changed = rows.filter((row) => row.changeType !== "same");
        summary.prepend(resultSyncChoice(changed, group.title), resultDeleteChoice(rows, group.title));
        const states = new Set((changed.length ? changed : rows).map((row) => row.changeType));
        for (const state of states) summary.append(node("span", labels[state], "diff-label diff-" + state));
        item.append(summary);
        const key = resultEntryKey("props", { group, entries: rows });
        item.open = openPropertyGroups.has(key);
        item.addEventListener("toggle", () => {
            if (!item.isConnected) return;
            if (item.open) openPropertyGroups.add(key);
            else openPropertyGroups.delete(key);
        });
        lazyResultDetails(item, () => {
            const visible = fullJson.checked || deletingResult() ? rows : changed;
            if (!visible.length) item.append(node("p", "没有差异，勾选“显示完整 JSON”可查看全部属性。", "diff-help"));
            for (const row of visible) {
                const branch = node("div", undefined, "diff-config");
                if (group.id) {
                    const scope = report.baseInfo.baseNodeId ? "" : row.nodeName || row.nodeId || "流程级";
                    const title = node("div", [scope, propertyCaption(row)].filter(Boolean).join(" · "), "diff-config-title");
                    if (rows.length > 1) title.append(node("span", labels[row.changeType], "diff-label diff-" + row.changeType));
                    branch.append(title);
                }
                const title = group.title + " · " + propertyCaption(row);
                branch.append(resultSyncChoice([row], title), resultDeleteChoice([row], title), alignedValues(row));
                if (row.changeType !== "same") {
                    const explanation = node("details");
                    explanation.dataset.detailKey = JSON.stringify(resultDataKey(row));
                    explanation.append(node("summary", "查看变化说明与可能影响"));
                    lazyResultDetails(explanation, () => explanation.append(propertyTable(row)));
                    branch.append(explanation);
                }
                item.append(branch);
            }
            updateResultSyncControls();
        });
        return item;
    }

    function itemTitle(row) {
        const id = String(row.itemId ?? "");
        const base = row.baseValue;
        const target = row.targetValue;
        const config = target || base;
        if (row.type === "html") return layoutTitle(id, nameChange(row.baseLayoutName, row.targetLayoutName));
        if (row.type === "node" && id.startsWith("layout/")) {
            return layoutTitle(id.slice(7), nameChange(base?.layoutname, target?.layoutname));
        }
        if (row.type === "field") {
            const { field, table, option } = fieldConfig(id);
            const display = (value, side) => value && fieldTitle(value.fieldId || value.fieldid || field,
                side, row[side + "NodeId"], value);
            const name = nameChange(display(base, "base"), display(target, "target"));
            return [name, ownValue(fieldConfigs, table), config?.selectname || option].filter(Boolean).join(" · ");
        }
        if (row.type === "formula" || row.type === "sql") {
            const type = row.type === "formula" ? config?.formulaType || config?.formulatype : config?.sqlType || config?.sqltype;
            const category = ownValue({ 计算: "计算公式", 校验: "校验公式", 联动: "字段联动查询",
                数据来源: "数据来源", 查询: "查询配置" }, type) || types[row.type];
            const { field, table } = fieldConfig(id);
            const display = (value, side) => value && fieldTitle(value.fieldId || value.fieldid || value.destfield
                || (table && field), side, row[side + "NodeId"]);
            const name = config?.formulaname || config?.name;
            const fieldName = nameChange(display(base, "base"), display(target, "target"));
            const serial = id.slice(id.lastIndexOf("/") + 1);
            return [category, name, fieldName || (!name && serial && "编号 " + serial)]
                .filter(Boolean).join(" · ");
        }
        const [key, serial] = id.split("/", 2);
        const name = ownValue(nodeConfigs, key);
        return name ? [name, serial && "编号 " + serial].filter(Boolean).join(" · ") : (id || types[row.type]);
    }

    function warningSubject(row) {
        const subject = String(row.subject ?? "");
        if (row.code === "HTML_FIELD_MISSING" || /^\d+\/[^/]*\//.test(subject) || subject === "default") {
            return layoutTitle(subject);
        }
        const { field, table } = fieldConfig(subject);
        return table ? [fieldTitle(field, row.side || "base", row.nodeId), fieldConfigs[table]].filter(Boolean).join(" · ") : subject;
    }

    function warning(row) {
        const side = { base: "基准", target: "对比" }[row.side];
        const warningFields = (row.fieldIds || []).map((id) => fieldTitle(id, row.side || "base", row.nodeId)).filter(Boolean);
        const title = [warningSubject(row), ...warningFields].filter(Boolean).join(" · ");
        const item = node("li");
        item.append(resultSyncChoice([row], title), resultDeleteChoice([row], title), document.createTextNode(
            [side, row.nodeId && ("节点 " + row.nodeId), title, row.message].filter(Boolean).join(" · ")));
        if (reportRequest && !deletingResult() && !resultSyncItem(row)) {
            const wholeLayout = row.syncItem?.type === "html";
            const hint = wholeLayout ? "此告警涉及整份布局"
                : row.syncItem ? "可切换同步方向以修复此项" : "未找到可用于同步的对应配置";
            item.append(node("small", " · " + hint, "diff-help"));
            if (wholeLayout && row.side !== resultSyncDirection.value) {
                item.append(fullLayoutSync(row.syncItem, "修复整份布局"));
            }
        }
        return item;
    }

    // E9 新版公式的目标可能是数组，数据库导出的同一列则是 JSON 字符串。
    function targetList(value) {
        if (typeof value === "string" && value.trim().startsWith("[")) {
            try { value = JSON.parse(value); } catch (_) { /* [main.123] 也是合法的单个字段引用。 */ }
        }
        return [value].flat(2).map((part) => String(part ?? "").trim()).filter((part) => part && part !== "0");
    }

    function cellAddress(value) {
        const match = /^(main|tab_\d+|detail_\d+)[.!](?:formula)?([a-z]+\d+)(?:_\d+)?$/i.exec(value);
        return match ? (match[1] + "." + match[2]).toUpperCase() : "";
    }

    function countConfigFields(ids) {
        const fields = new Set();
        for (const reference of ids) {
            const id = fieldId(reference);
            if (/^[\w-]+$/.test(id) && id !== "0") fields.add(id.toLowerCase());
        }
        return fields.size;
    }

    function formulaSide(row, side) {
        const config = row[side + "Value"];
        if (!config) return null;
        const id = String(row.itemId || "");
        const layout = id.startsWith("layout/") ? id.slice(7, id.lastIndexOf("/")) : "";
        const cells = targetList(config.destcell);
        const destFields = targetList(config.destfield);
        const references = [config.fieldId, config.fieldid].flatMap(targetList);
        const targets = new Set([...cells, ...destFields, ...references].map((value) => cellAddress(value) || fieldId(value)));
        // E9 会把同一个字段引用同时写入 destfield 和 destcell，优先按 destfield 识别。
        const explicitFields = destFields.filter((value) => !cellAddress(value));
        const fieldTargets = explicitFields.length ? explicitFields : [
            ...references.filter((value) => !cells.includes(value)),
            ...cells.filter((value) => /^-?\d+$/.test(value) || fieldId(value) !== value)
        ].filter((value) => !cellAddress(value));
        const fields = fieldTargets.map(fieldId);
        if (!fields.length) {
            const { field, table } = fieldConfig(id);
            const owner = table === "workflow_nodefieldattr" ? fieldId(field) : "";
            if (owner && owner !== "0") {
                fields.push(owner);
                targets.add(owner);
            }
        }
        const key = config.formulakey || id.slice(id.lastIndexOf("/") + 1);
        if (!targets.size && cellAddress(key)) targets.add(cellAddress(key));
        // 优先保留设计器原文。formulatxt 可能仅含赋值号右侧的内部计算表达式。
        const source = [config.srcformulatxt, config.expression, config.formula, config.formulatxt,
            config.colformula, config.rowformula, config.text, config.attrcontent]
            .find((value) => value != null && String(value).trim());
        const text = Array.isArray(source) ? source.join("\n") : String(source ?? "");
        const description = String(config.formuladesc ?? config.formulaDesc ?? "").trim();
        return { layout, targets, fields, text, description };
    }

    function groupResultFormulas(rows) {
        if (!reportRequest) return rows.map((row) => ({ rows: [row] }));
        const groups = new Map();
        for (const row of rows) {
            const fields = [...new Set([...(row.base?.targets || []), ...(row.target?.targets || [])])]
                .filter((id) => /^-?[1-9][0-9]*$/.test(id)).sort();
            const key = fields.length ? fields.join("/") : row;
            if (!groups.has(key)) groups.set(key, { fields, rows: [] });
            groups.get(key).rows.push(row);
        }
        return [...groups.values()];
    }

    function formulaBranch({ fields, rows }) {
        if (rows.length === 1) return formulaDetail(rows[0]);
        const title = fields.map((id) => fieldTitle(id, "base", report.baseInfo.baseNodeId)
            || fieldTitle(id, "target", report.baseInfo.targetNodeId) || "字段 " + id).join("、");
        const group = node("details", undefined, "diff-row diff-branch");
        const summary = node("summary");
        summary.append(resultSyncChoice(rows, title), resultDeleteChoice(rows, title),
            node("strong", title + "（" + rows.length + " 条公式）"));
        group.append(summary);
        lazyResultDetails(group, () => {
            group.append(...rows.map(formulaDetail));
            updateResultSyncControls();
        });
        return group;
    }

    function formulaDetail(row) {
        const item = node("article", undefined, "diff-row diff-formula");
        const config = row.targetValue || row.baseValue;
        const layout = (row.target || row.base).layout;
        const id = String(row.itemId ?? "");
        const type = config.formulaType || config.formulatype;
        const category = id.endsWith("/workflow_nodefieldattr") ? "字段联动"
            : ownValue({ 计算: "计算公式", 校验: "校验公式" }, type) || "公式";
        const scope = nameChange(report.baseInfo.baseNodeName, report.baseInfo.targetNodeName);
        const title = [scope || row.nodeName || row.nodeId || "流程级",
            layout ? layoutTitle(layout) : ownValue(layoutTypes, config.layouttype),
            config.inheritedLayout && "继承的表单模板",
            config.formulaname || config.name || category];
        if (!row.base?.targets.size && !row.target?.targets.size && !config.formulaname && !config.name) {
            title.push("编号 " + id.split("/").pop().replace(/#new#$/, ""));
        }
        const heading = node("div");
        heading.title = id;
        const caption = title.filter(Boolean).join(" · ");
        heading.append(resultSyncChoice([row], caption), resultDeleteChoice([row], caption),
            node("span", labels[row.changeType], "diff-label diff-" + row.changeType),
            node("strong", caption));
        const columns = node("div", undefined, "diff-formula-columns");
        for (const side of ["base", "target"]) {
            const formula = row[side];
            const nodeId = row[side + "NodeId"];
            const lookup = (id) => lookupFieldName(id, side, nodeId) || formSystemFieldNames.get(id);
            const targets = formula ? Array.from(formula.targets, (id) =>
                cellAddress(id) || lookup(id) || fieldTitle(id, side, nodeId)) : [];
            const column = node("div");
            const layoutId = row[side + "Value"]?.layoutid;
            column.append(node("strong", [side === "base" ? "基准" : "对比", ...targets,
                layoutId > 0 && "布局 ID " + layoutId].filter(Boolean).join(" · ")));
            const changed = formula && (row.base?.text !== row.target?.text || row.base?.description !== row.target?.description);
            const display = formula?.description || formula?.text;
            const value = display ? formulaDisplayText(display, lookup, id.endsWith("/workflow_nodefieldattr"))
                : formula ? "（未提供公式原文）" : "（未配置）";
            column.append(node("pre", value, changed ? (side === "base" ? "diff-delete" : "diff-add") : ""));
            if (formula?.text && value !== formula.text) {
                const original = formulaOriginal(formula.text);
                original.dataset.detailKey = JSON.stringify([...resultDataKey(row), side]);
                column.append(original);
            }
            columns.append(column);
        }
        item.append(heading, columns);
        if (row.changeType === "update" && row.base?.text === row.target?.text && row.base?.description === row.target?.description) {
            item.append(node("p", "公式原文一致，其他配置有变化，可在“属性差异”中查看。", "diff-help"));
        }
        return item;
    }

    function sqlDetail(row) {
        const item = node("article", undefined, "diff-row");
        const title = itemTitle(row);
        const heading = node("div");
        heading.append(resultSyncChoice([row], title), resultDeleteChoice([row], title),
            node("span", labels[row.changeType], "diff-label diff-" + row.changeType),
            node("strong", [row.nodeName || row.nodeId, title].filter(Boolean).join(" · ")));
        const columns = node("div", undefined, "diff-sql-columns");
        const texts = [row.baseValue, row.targetValue].map((value) => value ? fieldAttributeSqlText(value) : null);
        for (const [index, side] of ["base", "target"].entries()) {
            const column = node("div");
            const text = texts[index];
            const highlight = text != null && texts[0] !== texts[1] ? (side === "base" ? "diff-delete" : "diff-add") : "";
            column.append(node("strong", propertyHeading(row, side)), node("pre", text == null ? "（未配置）"
                : text || "（未提供 SQL 原文）", highlight));
            columns.append(column);
        }
        item.append(heading, columns);
        return item;
    }

    function layoutFormulas(row, side) {
        const index = new Map();
        const layoutId = row[side + "LayoutId"] || row.itemId;
        for (const entry of formulaRows) {
            const formula = entry[side];
            if (!formula || !formula.text || entry[side + "NodeId"] !== row[side + "NodeId"]) continue;
            const config = entry[side + "Value"];
            if (formula.layout && formula.layout !== row.itemId) continue;
            if (config.layoutid > 0 && String(config.layoutid) !== String(layoutId)) continue;
            if (config.layouttype != null && config.layouttype !== "" && /^\d+\//.test(row.itemId)
                && String(config.layouttype) !== row.itemId.split("/")[0]) continue;
            for (const target of formula.targets) {
                const key = target.toLowerCase();
                if (!index.has(key)) index.set(key, new Set());
                index.get(key).add(formula.text);
            }
        }
        return index;
    }

    function reference(part) {
        return part.getAttribute("_fieldid") || part.getAttribute("fieldid") || part.dataset.fieldId || part.dataset.field;
    }

    function cellFormulas(cell, index) {
        const formulas = new Set();
        const add = (id) => {
            if (!id) return;
            for (const text of index.get(id.toLowerCase()) || []) formulas.add(text);
        };
        const selector = "[_fieldid], [fieldid], [data-field-id], [data-field], [_cellattr], [data-cellmark], "
            + "[id], [name], [data-formula], [formula], [_formula]";
        for (const part of [cell, ...cell.querySelectorAll(selector)]) {
            // _formula 也可能只记录触发目标，不能将这些标识当成表达式。
            const legacy = part.getAttribute("_formula");
            const inline = part.getAttribute("data-formula") || part.getAttribute("formula")
                || (legacy?.trim().startsWith("=") ? legacy : "");
            if (inline?.trim() && !/^(y|n|true|false)$/i.test(inline.trim())) formulas.add(inline);
            if (!index.size) continue;
            add(fieldId(reference(part)));
            add(cellAddress(part.getAttribute("_cellattr") || part.dataset.cellmark));
            for (const name of [part.id, part.getAttribute("name")]) {
                if (name && fieldId(name) !== name) add(fieldId(name));
            }
            // E9 将 main!B8 写成 mainTd_7_1，行列下标从 0 开始。
            for (const token of [...part.classList, part.dataset.cellmark]) {
                const pos = /^(main(?:Td)?|tab_\d+|detail_\d+)_(\d{1,8})_(\d{1,8})$/i.exec(token);
                if (!pos) continue;
                let letters = "";
                for (let col = Number(pos[3]) + 1; col > 0; col = Math.floor((col - 1) / 26)) {
                    letters = String.fromCharCode(65 + (col - 1) % 26) + letters;
                }
                add(pos[1].replace(/Td$/i, "") + "." + letters + (Number(pos[2]) + 1));
            }
        }
        if (index.size) {
            const tokens = cell.textContent.match(/\$field_?-?\d+\$|\$\{(?:field[.:])?[\w-]+\}/gi) || [];
            for (const token of tokens) add(fieldId(token));
        }
        return Array.from(formulas);
    }

    function cellLabel(cell, side, nodeId) {
        return previewCellLabel(cell, (id) => fieldTitle(id, side, nodeId));
    }

    function previewCellLabel(cell, titleOf) {
        const copy = cell.cloneNode(true);
        copy.querySelectorAll("script, style, noscript, template").forEach((part) => part.remove());
        copy.querySelectorAll("br").forEach((br) => br.replaceWith("\n"));
        copy.querySelectorAll("input, select, textarea, img").forEach((control) => {
            const attribute = control.id || control.getAttribute("name") || "";
            const id = reference(control) || reference(cell) || ownValue(formSystemControls, attribute.toLowerCase())
                || ((fieldId(attribute) !== attribute || isFormSystemField(attribute)) && attribute);
            const title = titleOf(id || "");
            if (!title && isFormSystemField(fieldId(id))) {
                control.remove();
                return;
            }
            const label = title || control.getAttribute("placeholder") || control.getAttribute("alt")
                || attribute
                || (control.tagName === "IMG" ? "图片" : "控件");
            control.replaceWith("〔" + label + "〕");
        });
        const fieldSelector = "[_fieldid], [fieldid], [data-field-id], [data-field], [_fieldlabel]";
        const ref = cell.matches(fieldSelector) ? cell : cell.querySelector(fieldSelector);
        const id = ref ? fieldId(reference(ref) || ref.getAttribute("_fieldlabel")) : "";
        const text = copy.textContent.trim();
        if (!text) {
            const label = titleOf(id);
            return label || (isFormSystemField(id) ? "" : cell.dataset.cellmark
                || cell.querySelector("[data-cellmark]")?.dataset.cellmark || "");
        }
        if ((isFormSystemField(id) && fieldId(text) === id) || /^field_?-[1-9]\d*$/i.test(text)) {
            return titleOf(text);
        }
        return text.replace(/\$label_?(-[1-9]\d*)\$|\$field_?-?\d+(?:_\d+)?\$|\$\{(?:field[.:])?[\w-]+\}/gi,
            (token, labelId) => {
                const field = fieldId(labelId || token);
                const label = titleOf(field);
                return label || (isFormSystemField(field) ? "" : token);
            }).trim();
    }

    const htmlComments = /^[\t ]*<!--(?:(?!-->)[\s\S])*-->[\t ]*\n|<!--[\s\S]*?-->/gm;

    function cellKey(source) {
        if (htmlOptions.ignoreComments) source = source.replace(htmlComments, "");
        if (htmlOptions.ignoreSpaces) source = source.replace(/^[\t\p{Zs}]+(?=<)|>[\t\p{Zs}]+(?=<|$)/gmu, (match) => match.startsWith(">") ? ">" : "");
        if (htmlOptions.ignoreNewlines) source = source.replace(/[\r\n]/g, "");
        return source;
    }

    function hasHiddenMarkup(element) {
        return element.getAttribute("hide")?.trim().toLowerCase() === "y" || element.hasAttribute("hidden")
            || /(?:^|;)\s*display\s*:\s*none\s*(?:!important\s*)?(?:;|$)/i.test(element.getAttribute("style") || "");
    }

    function cellVisibilityLabel(cell) {
        const wrapper = cell.firstElementChild;
        if (hasHiddenMarkup(cell) || (cell.childElementCount === 1 && wrapper.localName === "div" && hasHiddenMarkup(wrapper))) {
            return "单元格隐藏";
        }
        return Array.from(cell.querySelectorAll(".span_mc")).some(hasHiddenMarkup) ? "含隐藏单元格" : "";
    }

    function buildCellGrid(layout, side, pairs, select) {
        const html = layout[side + "Value"];
        const nodeId = layout[side + "NodeId"];
        const formulas = layoutFormulas(layout, side);
        return renderCellGrid(previewTables(html), (cell, td, position) => {
            if (!pairs.has(position)) pairs.set(position, { position });
            const pair = pairs.get(position);
            const expressions = cellFormulas(cell, formulas);
            const button = previewCellButton(cell, position, cellLabel(cell, side, nodeId), expressions);
            button.addEventListener("click", () => select(pair));
            pair[side] = { td, button, expressions, source: cell.outerHTML };
            return button;
        }, html ? "未找到表格单元格" : "无此布局");
    }

    function previewTables(html) {
        // 只在惰性模板中解析原文。预览仅使用新建元素、纯文本和数值跨行列属性。
        const template = node("template");
        template.innerHTML = html || "";
        let tables = Array.from(template.content.querySelectorAll("table"));
        if (!tables.length && /<t[dh](?:\s|>)/i.test(html || "")) {
            template.innerHTML = "<table>" + html + "</table>";
            tables = Array.from(template.content.querySelectorAll("table"));
        }
        // 内嵌表格单独展示，避免将其所有内容重复计入外层单元格。
        tables.forEach((table, index) => {
            if (table.parentElement && table.parentElement.closest("table")) table.replaceWith("〔表 " + (index + 1) + "〕");
        });
        return tables;
    }

    function previewCellButton(cell, position, label, expressions) {
        const button = node("button", label, "diff-cell");
        const visibility = cellVisibilityLabel(cell);
        button.type = "button";
        button.title = [position, visibility, expressions.length && "点击查看完整公式"].filter(Boolean).join(" · ");
        button.setAttribute("aria-label", button.title + " " + (button.textContent || "空白"));
        if (expressions.length) button.prepend(node("span", "fx", "diff-fx"));
        if (visibility) button.prepend(node("span", visibility, "diff-label diff-update"));
        return button;
    }

    function renderCellGrid(tables, renderCell, emptyMessage) {
        const grid = node("div", undefined, "diff-cell-grid");
        tables.forEach((table, index) => {
            const preview = node("table");
            if (tables.length > 1) preview.append(node("caption", "表 " + (index + 1)));
            const occupied = [];
            Array.from(table.rows).forEach((row, r) => {
                const tr = preview.insertRow();
                let col = 0;
                for (const cell of row.cells) {
                    while (occupied[col] > r) col++;
                    const position = "表 " + (index + 1) + " · 第 " + (r + 1) + " 行 · 第 " + (col + 1) + " 列";
                    const td = node(cell.localName);
                    td.colSpan = cell.colSpan;
                    const remaining = row.parentElement.rows.length - row.sectionRowIndex;
                    td.rowSpan = Math.min(cell.rowSpan || remaining, remaining);
                    for (let i = 0; i < td.colSpan; i++) occupied[col++] = r + td.rowSpan;
                    td.append(renderCell(cell, td, position));
                    tr.append(td);
                }
            });
            if (preview.rows.length) grid.append(preview);
        });
        if (!grid.childElementCount) grid.append(node("p", emptyMessage, "diff-help"));
        return grid;
    }

    function cellComparison(item, row) {
        const pairs = new Map();
        const toolbar = node("div", undefined, "diff-actions diff-cell-toolbar");
        const location = node("strong");
        location.setAttribute("aria-live", "polite");
        const count = node("span");
        const previous = node("button", "上一处", "link");
        const next = node("button", "下一处", "link");
        previous.type = next.type = "button";
        const nav = node("div", undefined, "diff-exports");
        nav.append(previous, count, next);
        toolbar.append(location, nav);
        const comparison = node("div", undefined, "diff-cell-comparison");
        const sides = ["base", "target"].map((side) => {
            const title = side === "base" ? "基准" : "对比";
            const source = node("pre");
            source.tabIndex = 0;
            source.setAttribute("aria-label", title + "单元格源码");
            const grid = buildCellGrid(row, side, pairs, select);
            const codePane = node("div");
            const formulaTitle = node("strong", title + " · 完整公式");
            const formula = node("pre", undefined, "diff-cell-formula");
            formula.tabIndex = 0;
            formula.setAttribute("aria-label", formulaTitle.textContent);
            codePane.append(formulaTitle, formula, node("strong", title + " · 单元格源码"), source);
            const previewPane = node("div");
            previewPane.append(node("strong", title + " · 单元格预览"), grid);
            comparison.append(codePane, previewPane);
            return { side, source, grid, formulaTitle, formula };
        });
        if (!pairs.size) return false;
        const changes = [];
        for (const pair of pairs.values()) {
            const { base, target } = pair;
            if (row.changeType === "same" || (base && target && cellKey(base.source) === cellKey(target.source))) continue;
            if (base) base.td.classList.add("diff-delete");
            if (target) target.td.classList.add("diff-add");
            pair.changeIndex = changes.length;
            changes.push(pair);
        }
        let selected;
        function select(pair) {
            comparison.dataset.position = pair.position;
            location.textContent = pair.position;
            count.textContent = pair.changeIndex == null ? "共 " + changes.length + " 处差异"
                : (pair.changeIndex + 1) + " / " + changes.length + " 处差异";
            const hasFormula = pair.base?.expressions.length || pair.target?.expressions.length;
            for (const { side, source, grid, formulaTitle, formula } of sides) {
                if (selected && selected[side]) selected[side].button.setAttribute("aria-pressed", "false");
                const cell = pair[side];
                formulaTitle.hidden = formula.hidden = !hasFormula;
                formula.textContent = cell ? cell.expressions.join("\n\n") || "（未配置公式）" : "（此位置无单元格）";
                formula.scrollTop = 0;
                source.textContent = cell ? cell.source : "（此位置无单元格）";
                source.scrollTop = 0;
                if (!cell) continue;
                cell.button.setAttribute("aria-pressed", "true");
                const rect = cell.td.getBoundingClientRect();
                const bounds = grid.getBoundingClientRect();
                if (rect.top < bounds.top || rect.bottom > bounds.bottom) grid.scrollTop += rect.top - bounds.top - 24;
                if (rect.left < bounds.left || rect.right > bounds.right) grid.scrollLeft += rect.left - bounds.left - 12;
            }
            selected = pair;
        }
        nav.hidden = !changes.length;
        function move(step) {
            const index = selected.changeIndex ?? (step === 1 ? -1 : 0);
            select(changes[(index + step + changes.length) % changes.length]);
        }
        previous.addEventListener("click", () => move(-1));
        next.addEventListener("click", () => move(1));
        item.append(toolbar, comparison);
        cellPreviews.set(comparison, (position) => {
            if (pairs.has(position)) select(pairs.get(position));
        });
        select(changes[0] || pairs.values().next().value);
        return changes.length > 0;
    }

    const previewFieldTokens = /\$(?:field_?|label_?)-?\d+(?:_\d+)?\$|\$\{(?:field[.:])?[\w-]+\}|\$\[(?:main\.|detail_\d+\.|sys\.)?[\w-]+\]\$/gi;

    function previewFieldId(value) {
        return fieldId(String(value ?? "").replace(/^\$\[([\w-]+)\]\$$|^\$label_?(-?\d+)(?:_\d+)?\$$/i, "$1$2"))
            .toLowerCase();
    }

    function previewCellFields(cell, fieldTokens = previewFieldTokens) {
        const ids = new Set();
        const add = (value) => {
            const id = previewFieldId(value);
            if (/^[\w-]+$/.test(id) && id !== "0") ids.add(id);
        };
        const selector = "[_fieldid], [fieldid], [data-field-id], [data-field], [_fieldlabel], [id], [name]";
        for (const part of [cell, ...cell.querySelectorAll(selector)]) {
            add(reference(part));
            const label = part.getAttribute("_fieldlabel");
            if (label && (/^-?\d+$/.test(label) || fieldId(label) !== label)) add(label);
            for (const name of [part.id, part.getAttribute("name")]) {
                if (!name) continue;
                const system = ownValue(formSystemControls, name.toLowerCase());
                if (system || fieldId(name) !== name) add(system || name);
            }
        }
        for (const token of cell.textContent.match(fieldTokens) || []) add(token);
        return [...ids];
    }

    function previewLayouts(scope) {
        const layouts = new Map();
        for (const [key, html] of Object.entries(scope?.html || {})) layouts.set(key, { html });
        for (const { type, id, value } of Object.values(scope?.properties || {})) {
            if (type !== "node" || !id.startsWith("layout/")) continue;
            const key = id.slice(7);
            layouts.set(key, { ...layouts.get(key), design: value?.design?.eformdesign?.etables,
                name: value?.layoutname || value?.layoutName, id: value?.id || value?.layoutid });
        }
        return layouts;
    }

    function previewDesignTables(design) {
        return Object.entries(design || {}).flatMap(([sheet, tableConfig]) => {
            const ec = tableConfig?.ec;
            if (!Array.isArray(ec)) return [];
            const addressPrefix = /^(main|detail_\d+|tab_\d+)$/i.test(sheet) ? sheet : "main";
            const positions = ec.flatMap((cell) => {
                const position = /^(\d{1,5}),(\d{1,5})$/.exec(cell?.id);
                return position ? [{ r: Number(position[1]), c: Number(position[2]), cell }] : [];
            }).sort((a, b) => a.r - b.r || a.c - b.c);
            if (!positions.length) return [];
            const table = node("table");
            const rows = new Map();
            const occupied = new Map();
            for (const { r, c, cell } of positions) {
                if (!rows.has(r)) rows.set(r, { row: table.insertRow(), column: 0 });
                const entry = rows.get(r);
                if (c < entry.column || occupied.get(c) > r) continue;
                while (entry.column < c) {
                    if (!(occupied.get(entry.column) > r)) {
                        const start = entry.column++;
                        while (entry.column < c && !(occupied.get(entry.column) > r)) entry.column++;
                        entry.row.insertCell().colSpan = entry.column - start;
                    } else entry.column++;
                }
                const element = entry.row.insertCell();
                element.colSpan = Math.max(1, Number(cell.colspan) || 1);
                element.rowSpan = Math.max(1, Number(cell.rowspan) || 1);
                for (let col = c; col < c + element.colSpan; col++) occupied.set(col, r + element.rowSpan);
                entry.column += element.colSpan;
                element.className = addressPrefix + "_" + r + "_" + c;
                const id = previewFieldId(cell.field);
                if (id && id !== "0") element.dataset.fieldId = id;
                const label = cell.text ?? cell.attrs?.text ?? cell.attrs?.value ?? "";
                if (typeof label === "string") element.textContent = label;
                if (!label && typeof cell.evalue === "string") {
                    const content = node("template");
                    content.innerHTML = cell.evalue;
                    content.content.querySelectorAll("script, style, noscript, template").forEach((part) => part.remove());
                    element.textContent = content.content.textContent.trim();
                }
                if (String(cell.attrs?.hide).toLowerCase() === "y") element.setAttribute("hide", "y");
                const formula = cell.formula ?? cell.attrs?.formula;
                if (typeof formula === "string") element.dataset.formula = formula;
            }
            return [table];
        });
    }

    function findPreviewNode(snapshot, anchors, used) {
        const unique = (predicate) => {
            const matches = snapshot.nodes.filter(predicate);
            return matches.length === 1 && !used.has(matches[0]) ? matches[0] : null;
        };
        for (const anchor of anchors) {
            const lineage = anchor.lineage || anchor.id;
            const match = (anchor.id && unique((scope) => scope.id === anchor.id))
                || (lineage && unique((scope) => scope.matchId === lineage))
                || (anchor.name && unique((scope) => scope.name === anchor.name));
            if (match) return match;
        }
        return null;
    }

    function previewLayoutChoices(initial, added, nodeGroups, includeNewNodes) {
        const versions = [...initial, ...added];
        const groups = nodeGroups.map((scopes) => ({ id: scopes[0].key, scopes: [...scopes] }));
        for (const { versionId, snapshot } of added) {
            const used = new Set();
            const scopeOf = (scope) => ({ ...scope, versionId, lineage: scope.matchId });
            for (const { scopes } of groups) {
                const peer = findPreviewNode(snapshot, scopes, used);
                if (peer) {
                    scopes.push(scopeOf(peer));
                    used.add(peer);
                }
            }
            if (includeNewNodes) {
                for (const [i, scope] of snapshot.nodes.entries()) {
                    if (!used.has(scope)) groups.push({ id: versionId + "/" + i, scopes: [scopeOf(scope)] });
                }
            }
        }
        return groups.flatMap(({ id, scopes: anchors }) => {
            const scopes = versions.map(({ versionId }) => anchors.find((scope) => scope.versionId === versionId));
            const layouts = scopes.map(previewLayouts);
            return [...new Set(layouts.flatMap((items) => [...items.keys()]))].map((key) => {
                const title = layoutTitle(key, layouts.find((items) => items.get(key)?.name)?.get(key).name);
                const label = [anchors[0]?.name, title].filter(Boolean).join(" · ");
                const columns = versions.map((version, i) => ({ ...version, added: i >= initial.length,
                    scope: scopes[i], layout: layouts[i].get(key) }));
                return { id: JSON.stringify([id, key]), key, label, columns };
            });
        });
    }

    function previewVersionTitle({ snapshot, label }) {
        return label || (snapshot.version ? "版本 " + snapshot.version : "版本未记录");
    }

    function indexPreviewConfiguration({ snapshot, scope, layout }, key) {
        const field = new Map();
        const formula = new Map();
        const sql = new Map();
        const names = new Map(Object.entries(snapshot.fieldLabels || {}));
        const add = (map, target, value) => {
            if (!target || target === "0") return;
            if (!map.has(target)) map.set(target, new Set());
            map.get(target).add(value);
        };
        const layoutId = ownValue(scope?.layoutIds, key) || layout?.id;
        const inheritedLayouts = scope?.inheritedLayoutKeys;
        const layoutType = layoutTypeOf(key);
        for (const { type, id, value } of [...Object.values(snapshot.properties || {}), ...Object.values(scope?.properties || {})]) {
            if (!value) continue;
            const owner = previewFieldId(value.fieldId || value.fieldid);
            if (type === "field") {
                const config = fieldConfig(id);
                if (config.layout && config.layout !== key) continue;
                const target = owner || previewFieldId(config.field);
                const label = fieldName(target, "", "", value);
                if (label) names.set(target, label);
                const attributes = overviewAttribute(config, value);
                add(field, target, [attributes.label, attributes.text].filter(Boolean).join("\n"));
            } else if (type === "formula") {
                const entry = formulaSide({ itemId: id, baseValue: value }, "base");
                const configLayoutId = String(value.layoutid ?? value.layoutId ?? "");
                const configLayoutType = String(value.layouttype ?? value.layoutType ?? "");
                if (entry.layout && entry.layout !== key) continue;
                if (!entry.layout && Number(configLayoutId) > 0 && configLayoutId !== String(layoutId)
                    && ownValue(inheritedLayouts, configLayoutId) !== key) continue;
                if (layoutType && configLayoutType && layoutType !== configLayoutType) continue;
                const source = entry.text || entry.description || "未提供公式原文";
                for (const target of entry.targets) add(formula, cellAddress(target)?.toLowerCase() || previewFieldId(target), source);
            } else if (type === "sql") {
                const target = owner || previewFieldId(fieldAttributeSqlField(id, value) || fieldConfig(id).field);
                const source = fieldAttributeSqlText(value) || value.sqlstr || value.sqlcontent || "未提供 SQL 原文";
                add(sql, target, formatted(source));
            }
        }
        const title = (id) => id && id !== "0" ? namedField(ownValue(scope?.fieldLabels, id) || names.get(id), id) : "";
        return { field, formula, sql, title };
    }

    function drawCellPreview(container, state, choice) {
        const { key, columns } = choice;
        const scroll = node("div", undefined, "diff-cell-preview-scroll");
        scroll.style.setProperty("--diff-preview-columns", columns.length);
        scroll.tabIndex = 0;
        scroll.setAttribute("role", "region");
        scroll.setAttribute("aria-label", "各版本单元格及配置");
        const previews = node("div", undefined, "diff-cell-preview-columns");
        const details = node("div", undefined, "diff-cell-preview-columns");
        const status = node("p", "点击任一版本的单元格查看字段配置。", "diff-cell-preview-status");
        status.setAttribute("aria-live", "polite");
        let active = [];
        const panes = columns.map((column) => {
            const { scope, layout } = column;
            const configs = indexPreviewConfiguration(column, key);
            const heading = previewVersionTitle(column);
            const section = node("section", undefined, "diff-cell-preview-version");
            const header = node("header");
            header.append(node("strong", heading), node("small", scope ? [scope.name, scope.id && "节点 ID " + scope.id]
                .filter(Boolean).join(" · ") : "无对应节点"));
            if (column.added) {
                const remove = node("button", "移除", "link");
                remove.type = "button";
                remove.setAttribute("aria-label", "移除 " + heading);
                remove.onclick = () => {
                    state.added = state.added.filter(({ versionId }) => versionId !== column.versionId);
                    state.render();
                };
                header.append(remove);
            }
            const cells = new Map();
            const tables = previewTables(layout?.html);
            const grid = renderCellGrid(tables.length ? tables : previewDesignTables(layout?.design), (cell, td, position) => {
                const ids = previewCellFields(cell);
                const expressions = new Set(cellFormulas(cell, configs.formula));
                for (const id of ids) for (const expression of configs.formula.get(id) || []) expressions.add(expression);
                const label = previewCellLabel(cell, configs.title) || ids.map(configs.title).filter(Boolean).join("、");
                const button = previewCellButton(cell, position, label, [...expressions]);
                button.setAttribute("aria-pressed", "false");
                const entry = { ids, cell, td, button, expressions, position, heading };
                for (const id of ids) {
                    if (!cells.has(id)) cells.set(id, []);
                    cells.get(id).push(entry);
                }
                button.addEventListener("click", () => select(entry, detail));
                return button;
            }, layout?.html ? "未找到表格单元格" : "无可预览布局");
            const detail = node("section", undefined, "diff-cell-preview-detail");
            detail.setAttribute("aria-label", heading + "字段配置");
            const missing = node("p", undefined, "diff-cell-preview-missing");
            missing.hidden = true;
            section.append(header, grid, missing);
            previews.append(section);
            details.append(detail);
            return { column, cells, detail, configs, grid, missing };
        });

        function select(entry, origin, scrollToMatch = true) {
            const { ids, position, heading } = entry;
            state.selection = { ids, position, heading };
            for (const item of active) item.button.setAttribute("aria-pressed", "false");
            active = [];
            status.textContent = (ids.length ? "字段 " + ids.join("、") + " · " : "") + heading + " · " + position;
            for (const { column, cells, detail, configs, grid, missing } of panes) {
                const sameVersion = detail === origin;
                const matches = new Set(ids.flatMap((id) => cells.get(id) || []));
                if (sameVersion) matches.add(entry);
                for (const item of matches) {
                    item.button.setAttribute("aria-pressed", "true");
                    active.push(item);
                }
                const absent = ids.filter((id) => !cells.has(id));
                missing.hidden = !absent.length && (ids.length > 0 || sameVersion);
                missing.textContent = absent.length ? "无 · 字段 " + absent.join("、") : "无 · 选中单元格没有字段";
                detail.replaceChildren();
                if (sameVersion && state.overview) {
                    const action = overviewPreviewDelete(state, column, key, entry, configs.title);
                    if (action) detail.append(action);
                }
                const show = matches.size > 0;
                const expressions = new Set([...matches].flatMap((item) => [...item.expressions]));
                const fieldEntries = (index) => ids.filter((id) => cells.has(id)).flatMap((id) => [...(index.get(id) || [])]);
                for (const [label, values] of [["字段属性", fieldEntries(configs.field)], ["公式", [...expressions]],
                    ["SQL", fieldEntries(configs.sql)]]) {
                    const section = node("section");
                    section.append(node("h4", label));
                    if (values.length) section.append(node("pre", [...new Set(values)].join("\n\n")));
                    else section.append(node("p", show ? "无配置" : "无", "diff-help"));
                    detail.append(section);
                }
                if (!sameVersion && scrollToMatch && matches.size) {
                    const rect = matches.values().next().value.td.getBoundingClientRect();
                    const bounds = grid.getBoundingClientRect();
                    if (rect.top < bounds.top || rect.bottom > bounds.bottom) grid.scrollTop += rect.top - bounds.top - 24;
                    if (rect.left < bounds.left || rect.right > bounds.right) grid.scrollLeft += rect.left - bounds.left - 12;
                }
            }
        }

        scroll.append(previews, status, details);
        container.append(scroll);
        if (state.selection?.ids.length) {
            const { ids, heading, position } = state.selection;
            const candidates = panes.flatMap((pane) => (pane.cells.get(ids[0]) || []).map((entry) => ({ entry, pane })));
            const match = candidates.find(({ entry }) => entry.heading === heading && entry.position === position) || candidates[0];
            if (match) select(match.entry, match.pane.detail, false);
        }
    }

    function readCellPreviewSnapshot(flowId, versionId) {
        return api("parse", null, new URLSearchParams({ flowId, baseId: versionId }));
    }

    function overviewPreviewDelete(state, column, layoutKey, entry, titleOf) {
        const data = state.overview;
        const { versionId, scope } = column;
        const platform = layoutTypeOf(layoutKey);
        const layoutId = ownValue(scope?.layoutIds, layoutKey);
        if (!layoutId || !["0", "1", "2"].includes(platform)) return null;
        const fields = ownValue(scope.layoutFieldCells, layoutKey);
        const ids = previewCellFields(entry.cell, /\$(?:field_?|label_?)[1-9]\d*(?:_\d+)?\$/gi)
            .filter((id) => /^[1-9]\d*$/.test(id) && ownValue(fields, id)?.length);
        if (!ids.length) return null;

        const button = node("button", "删除选中字段", "btn danger overview-preview-delete");
        button.type = "button";
        button.disabled = overviewLocked() || Boolean(state.refreshNeeded);
        button.addEventListener("click", () => {
            const isCurrent = () => !overviewLocked() && data === overviewData && state === data.cellPreview
                && !state.refreshNeeded && overviewView === "cells" && button.isConnected;
            if (!isCurrent()) return;
            const names = ids.map((id) => titleOf(id) || "字段 " + id).join("、");
            const destination = previewVersionTitle(column) + " · " + (scope.name || "节点") + "（ID " + scope.id + "） · "
                + layoutTitle(layoutKey, column.layout?.name) + "（ID " + layoutId + "）";
            OaonesToast.confirm("确定从「" + destination + "」中删除「" + names
                + "」的标签和控件吗？", async () => {
                if (!isCurrent()) return;
                button.disabled = true;
                const items = ids.map((id) => ({ type: "htmlField", itemId: id + "/" + layoutKey, layoutId }));
                await saveOverview("deletePair", { revisions: { [versionId + "/" + scope.id]: scope.revision }, target: { versionId, nodeId: scope.id }, items }, data);
                if (isCurrent()) button.disabled = false;
            }, { title: "删除布局字段", okText: "确认删除", danger: true });
        });
        return button;
    }

    function createCellPreview(host, flowId, excludedVersions, files) {
        const toolbar = node("div", undefined, "diff-cell-preview-controls");
        const layout = node("select");
        const layoutLabel = node("label", "布局");
        layoutLabel.append(layout);
        const input = node(files ? "input" : "select");
        input.setAttribute("aria-label", files ? "附加模板" : "追加版本");
        if (files) {
            input.type = "file";
            input.accept = ".wewf,.zip,.xml,.json";
        }
        const add = node("button", "添加版本", "btn secondary");
        add.type = "button";
        const feedback = node("p", "", "diff-help");
        feedback.setAttribute("role", "status");
        const content = node("div");
        toolbar.append(layoutLabel, input, add);
        host.replaceChildren(toolbar, feedback, content);
        const state = { added: [], initial: [], groups: [], layout: "", selection: null };
        let adding = false;
        let fileNumber = 0;
        function render() {
            const choices = previewLayoutChoices(state.initial, state.added, state.groups, files);
            const choice = choices.find(({ id }) => id === state.layout) || choices[0];
            if (state.layout !== choice?.id) state.selection = null;
            state.layout = choice?.id;
            state.currentChoice = choice;
            layout.replaceChildren(...choices.map(({ id, label }) => new Option(label, id)));
            layout.value = state.layout ?? "";
            layoutLabel.hidden = !choice;
            const left = content.firstElementChild?.scrollLeft || 0;
            content.replaceChildren();
            if (choice) {
                drawCellPreview(content, state, choice);
                content.firstElementChild.scrollLeft = left;
            } else {
                content.append(node("p", "所选节点无可预览布局。", "diff-help"));
            }
            updateAddControls();
            state.onLayoutRender?.(choice);
        }
        function updateAddControls() {
            if (!files) {
                const chosen = input.value;
                const excluded = new Set([...excludedVersions, ...state.added.map(({ versionId }) => versionId)]);
                const available = Array.from(field("baseId").options).filter(({ value }) => value && !excluded.has(value));
                input.replaceChildren(new Option("选择追加版本", ""), ...available.map((option) => option.cloneNode(true)));
                if (available.some(({ value }) => value === chosen)) input.value = chosen;
                input.hidden = add.hidden = !available.length;
            }
            input.disabled = adding;
            add.disabled = adding || (files ? !input.files.length : !input.value);
        }
        state.render = render;
        layout.addEventListener("change", () => {
            state.layout = layout.value;
            state.selection = null;
            render();
        });
        input.addEventListener("change", updateAddControls);
        add.addEventListener("click", async () => {
            if (adding) return;
            const versionId = files ? "file-" + ++fileNumber : input.value;
            const file = files ? input.files[0] : null;
            if (files ? !file : !versionId) return;
            adding = true;
            feedback.textContent = "正在读取布局与字段配置…";
            updateAddControls();
            try {
                let snapshot;
                if (files) {
                    const result = OaonesUpload.validate(file, {
                        extensions: /\.(wewf|zip|xml|json)$/i, maxBytes: Number(app.dataset.maxBytes), minBytes: 1
                    });
                    if (!result.ok) throw new Error(result.message);
                    const body = new FormData();
                    body.set("base", file);
                    snapshot = await api("parse", null, body);
                    if (!snapshot.flowId || snapshot.flowId !== flowId) throw new Error("请选择同一流程的模板。");
                    if (snapshot.version && [...state.initial, ...state.added].some(({ snapshot: other }) =>
                        String(other.version).toLowerCase() === String(snapshot.version).toLowerCase())) {
                        throw new Error("已添加该版本。");
                    }
                    input.value = "";
                } else {
                    snapshot = await readCellPreviewSnapshot(flowId, versionId);
                }
                state.added.push({ versionId, snapshot, label: !snapshot.version && file ? file.name : "" });
                feedback.textContent = "";
                render();
            } catch (error) {
                feedback.textContent = error.message;
            } finally {
                adding = false;
                updateAddControls();
            }
        });
        return state;
    }

    function showReportCellPreview() {
        if (reportCellPreview?.report === report) {
            renderCellPreviewDeletion(reportCellPreview.currentChoice);
            return;
        }
        const host = byId("html-cell-preview");
        const { baseInfo: info } = report;
        const versionIds = reportRequest ? ["baseId", "targetId"].map((id) => reportRequest.get(id)) : [];
        const state = reportCellPreview ||= createCellPreview(host, info.flowId, versionIds, !reportRequest);
        state.onLayoutRender = renderCellPreviewDeletion;
        state.report = report;
        state.initial = reportSnapshots().snapshots;
        const groups = new Map();
        for (const { snapshot, versionId } of state.initial) {
            for (const scope of snapshot.nodes) {
                scope.name = info[versionId + "NodeName"] || scope.name;
                if (!groups.has(scope.matchId)) groups.set(scope.matchId, []);
                groups.get(scope.matchId).push(scope);
            }
        }
        state.groups = [...groups.values()];
        state.render();
    }

    function renderCellPreviewDeletion(choice) {
        if (tabs.active() !== "html" || !htmlCellView) return;
        const host = byId("html-cell-delete-options");
        host.replaceChildren();
        const scopes = new Set((choice?.columns || []).filter(({ versionId }) => versionId === "base" || versionId === "target")
            .map(({ scope }) => scope?.matchId));
        const rows = report.htmlDiffList.filter((row) => row.itemId === choice?.key && scopes.has(reportMatchId(row)));
        filteredDeleteItems = uniqueResultDeleteItems(resultRowsForDeletion("html", rows), "html");
        if (deletingResult() && filteredDeleteItems.length) host.append(layoutDeleteChoices(rows));
        updateResultSyncControls();
    }

    function layoutDeleteChoices(rows) {
        const choices = node("div", undefined, "diff-layout-fields");
        const local = deleteScope("html") === "report";
        if (local) {
            for (const row of rows) {
                const title = itemTitle(row);
                const label = node("label");
                label.append(resultDeleteChoice([row], title), document.createTextNode(title));
                choices.append(label);
            }
            return choices;
        }
        const side = deleteScope("html");
        for (const row of rows) {
            const query = htmlCellView ? "" : resultSearch.value.trim().toLowerCase();
            for (const entry of layoutFieldsForDeletion(row, query)) {
                if (!entry[side + "DeleteItem"]) continue;
                const title = fieldTitle(entry.fieldId, side, row[side + "NodeId"]) || "字段 " + entry.fieldId;
                const label = node("label");
                label.append(resultDeleteChoice([entry], title), document.createTextNode(title));
                choices.append(label);
            }
        }
        if (choices.childElementCount) choices.prepend(node("strong", "可删除的布局字段"));
        return choices;
    }

    function layoutFieldsForDeletion(row, query) {
        const fields = row.fieldDeleteItems || [];
        if (!query || [row.itemId, itemTitle(row), row.nodeName, row.baseNodeId, row.targetNodeId,
            row.baseLayoutId, row.targetLayoutId].join("\n").toLowerCase().includes(query)) return fields;
        const side = deleteScope("html");
        return fields.filter(({ fieldId }) => [fieldId, fieldTitle(fieldId, side, row[side + "NodeId"])]
            .join("\n").toLowerCase().includes(query));
    }

    async function showOverviewCellPreview(data) {
        const host = byId("overview-cell-preview");
        const previous = data.cellPreview;
        if (previous && !previous.refreshNeeded) {
            const state = previous;
            if (state.selected === data.selected) return;
            state.selected = data.selected;
            state.groups = overviewFieldGroups(data).map(({ scopes }) => scopes.map((scope) => {
                const entry = state.initial.find(({ versionId }) => versionId === scope.versionId);
                const full = entry?.snapshot.nodes.find(({ id }) => id === scope.id);
                return { ...scope, ...full, lineage: scope.matchId };
            }));
            state.render();
            return;
        }
        if (data.loadingCellPreview) return;
        data.loadingCellPreview = true;
        if (!data.cellPreview) host.replaceChildren(node("p", "正在读取布局与字段配置…", "diff-help"));
        const flowId = flowIdValue();
        const versions = data.snapshots.map(({ versionId }) => versionId);
        const staleAdded = previous?.added.filter(({ versionId }) => previous.staleVersions?.has(versionId)) || [];
        try {
            const snapshots = await Promise.all([...versions, ...staleAdded.map(({ versionId }) => versionId)].map(async (versionId) =>
                ({ versionId, snapshot: await readCellPreviewSnapshot(flowId, versionId) })));
            if (overviewData !== data) return;
            if (!data.cellPreview || !host.querySelector(".diff-cell-preview-controls")) {
                data.cellPreview = createCellPreview(host, flowId, versions, false);
                if (previous) {
                    data.cellPreview.layout = previous.layout;
                    data.cellPreview.added = previous.added;
                }
            }
            const state = data.cellPreview;
            const refreshed = new Map(snapshots.slice(versions.length).map(({ versionId, snapshot }) => [versionId, snapshot]));
            state.overview = data;
            state.initial = snapshots.slice(0, versions.length);
            state.added = state.added.map((entry) => ({
                ...entry, snapshot: refreshed.get(entry.versionId) || entry.snapshot
            }));
            state.refreshNeeded = false;
            state.staleVersions = null;
            state.selected = null;
            showOverviewCellPreview(data);
        } catch (error) {
            if (overviewData !== data) return;
            const retry = node("button", "重试", "link");
            retry.type = "button";
            retry.onclick = () => showOverviewCellPreview(data);
            host.replaceChildren(node("p", error.message, "diff-help"), retry);
        } finally {
            data.loadingCellPreview = false;
        }
    }

    const cellVisibilityStates = { 1: "单元格隐藏", partial: "部分单元格隐藏" };
    const fieldRules = {
        isview: ["可见性", "影响办理人能否看到该字段。", ["隐藏", "显示"],
            ["办理人在该节点看不到此字段。", "办理人可在该节点查看此字段。"]],
        isedit: ["编辑权限", "影响办理人能否直接修改字段值。", ["只读", "可编辑"],
            ["字段可见时，办理人只能查看，不能直接修改。", "字段可见时，办理人可以直接修改并保存。"]],
        ismandatory: ["必填校验", "影响提交时的空值校验。", ["选填", "必填"],
            ["此项允许留空，提交时仍需满足其他校验规则。", "此项留空时可能无法提交，需先补填。"]],
        readonly: ["只读限制", "只读时，办理人无法直接修改该字段。", ["非只读", "只读"]],
        hidden: ["隐藏设置", "隐藏时，办理人在表单中看不到该字段。", ["不隐藏", "隐藏"]],
        cellhidden: ["单元格显示", "影响该布局中字段所在位置的可见性。", cellVisibilityStates],
        disabled: ["禁用设置", "控件禁用时，办理人无法通过它录入或选择内容。", ["启用", "禁用"]],
        fieldhtmltype: ["控件类型", "录入方式和可选内容可能改变。", {
            1: "单行文本", 2: "多行文本", 3: "浏览选择", 4: "复选框", 5: "选择框", 6: "附件上传"
        }],
        fieldname: ["字段名", "依赖字段名的公式、联动或接口可能找不到原字段。"],
        name: ["字段名称", "表单或字段列表中用于识别该字段的名称可能改变。"],
        type: ["字段类型", "输入格式、可选值或校验方式可能改变。"],
        maxlength: ["长度上限", "超出上限的内容可能无法录入或保存。"],
        placeholder: ["输入提示", "字段为空时显示的提示文字可能改变。"],
        fieldlabel: ["字段标签", "表单上的字段标题可能改变。"],
        fielddbtype: ["存储类型", "可保存的值、长度或数值精度可能改变。"],
        defaultvalue: ["默认值", "新建表单时预填的内容可能改变。"],
        selectname: ["选项名称", "下拉或单选列表中显示的文字可能改变。"],
        selectvalue: ["选项值", "依赖选项值的判断可能匹配到不同的分支。"],
        isdefault: ["默认选项", "打开表单时默认选中的值可能改变。", ["不预选", "预选"]],
        dsporder: ["显示顺序", "字段或选项在列表中的位置可能改变。"],
        isalonerow: ["字段排版", "字段占用的行数和相邻字段的位置可能改变。", ["可同行", "独占一行"]],
        isdetail: ["所属区域", "决定字段在主表填写一次，还是在明细中逐行填写。", ["主表", "明细表"]]
    };
    const fieldAliases = {
        visible: "isview", isvisible: "isview", editable: "isedit", iseditable: "isedit",
        required: "ismandatory", isrequired: "ismandatory", mandatory: "ismandatory",
        label: "fieldlabel", fieldlable: "fieldlabel", isreadonly: "readonly",
        orderid: "dsporder", fieldorder: "dsporder", fieldtype: "type"
    };

    function propertyHeading(row, side) {
        const info = report.baseInfo;
        const label = side === "base" ? "基准" : "对比";
        const name = info[side + "NodeName"];
        if (name && info.baseNodeName !== info.targetNodeName) return name;
        const scope = name || (info[side + "NodeId"] ? "节点 " + info[side + "NodeId"] : row.nodeName || row.nodeId);
        if (info.compareMode === "同版本自检") return scope || "流程级";
        return [scope, label, info[side + "Version"]].filter(Boolean).join(" · ");
    }

    function fieldPermission(value) {
        const flags = Object.create(null);
        for (const [key, raw] of Object.entries(value)) {
            if (raw == null || typeof raw === "object") continue;
            const name = key.toLowerCase();
            const code = String(raw).trim().toLowerCase();
            if (["0", "1", "true", "false"].includes(code)) {
                flags[ownValue(fieldAliases, name) || name] = code === "1" || code === "true";
            }
        }
        if (flags.isview === false || flags.hidden) return "不显示";
        if (flags.ismandatory) return "必填";
        if (flags.readonly || flags.disabled || flags.isedit === false) return "只读";
        if (flags.isedit) return "编辑";
        if (flags.isview) return "只读";
        return "未提供权限";
    }

    function permissionSource(table, value) {
        // 优先采用节点权限，其次为布局权限和普通模板字段，避免选项或联动记录覆盖权限。
        if (!value) return table === "workflow_nodeform" ? { status: "不显示（无）", priority: 1 } : null;
        if (table === "layout_cell") {
            return { status: ownValue(cellVisibilityStates, value.cellhidden), priority: value.cellhidden === "1" ? 6 : 5 };
        }
        const status = fieldPermission(value);
        if (status === "未提供权限") return { status, priority: 0 };
        if (table === "workflow_nodeform") return { status, priority: 4 };
        if (table === "workflow_modeview") return { status, priority: 3 };
        return { status, priority: 2 };
    }

    const overviewViews = { field: "字段属性", formula: "公式", sql: "字段属性 SQL" };
    const formulaPlatforms = { 0: "PC 端", 1: "打印", 2: "EM端" };
    const formulaSyncDirections = {
        pcToMobile: { source: "0", target: "2" },
        mobileToPc: { source: "2", target: "0" }
    };
    const overviewSearch = byId("overview-search");
    const overviewStatus = byId("overview-status");
    const overviewChanged = byId("overview-changed");
    const overviewFilterClear = byId("overview-filter-clear");
    const overviewSync = byId("overview-sync");
    const overviewDelete = byId("overview-delete");
    const overviewSyncClear = byId("overview-sync-clear");
    const overviewFieldViews = byId("overview-field-views");
    const overviewPager = OaonesTable.pager({ key: "checkdiff-overview", el: "overview-pager", size: 50, onChange: renderOverview });
    let overviewView = "script";
    let overviewFieldView = "tree";
    byId("overview-views").addEventListener("click", (event) => {
        const view = event.target.dataset.view;
        if (busy || !overviewData || (!ownValue(overviewViews, view) && view !== "cells" && view !== "script") || view === overviewView) return;
        overviewView = view;
        overviewData.selection.clear();
        renderOverview();
    });
    overviewFieldViews.addEventListener("click", (event) => {
        const view = event.target.dataset.fieldView;
        if (!overviewData || overviewView !== "field" || !view || view === overviewFieldView) return;
        overviewFieldView = view;
        renderOverview();
    });
    bindSearch(overviewSearch, () => renderOverview());
    overviewStatus.addEventListener("change", renderOverview);
    overviewChanged.addEventListener("change", renderOverview);
    overviewFilterClear.addEventListener("click", () => {
        overviewSearch.value = "";
        overviewChanged.checked = false;
        overviewStatus.value = "";
        renderOverview();
        overviewSearch.focus({ preventScroll: true });
    });
    byId("browse-overview-nodes").addEventListener("click", () => {
        const data = overviewData;
        const { nodes, selected } = data;
        OaonesPicker.open({
            key: "check-diff-overview-nodes", title: "选择节点", multiple: true, tree: false, allowEmpty: false,
            rows: nodes, idOf: (scope) => scope.key,
            textOf: (scope) => scope.name || "未命名节点",
            detailOf: (scope) => "ID " + scope.id,
            badgeOf: (scope) => scope.versionLabel,
            initialSelected: selected.length === nodes.length ? [] : selected.map((scope) => scope.key),
            labels: { search: "搜索节点名称、ID 或版本" },
            onConfirm: ({ ids }) => {
                if (data === overviewData) updateOverviewSelection(ids);
            }
        });
    });
    byId("reset-overview-nodes").addEventListener("click", () => {
        updateOverviewSelection([]);
        byId("browse-overview-nodes").focus();
    });

    function updateOverviewSyncControls() {
        const { selection, nodes } = overviewData;
        const previewDelete = byId("overview-cell-preview").querySelector(".overview-preview-delete");
        if (previewDelete) previewDelete.disabled = overviewLocked() || Boolean(overviewData.cellPreview?.refreshNeeded);
        if (overviewView === "script") {
            for (const button of byId("overview-grid").querySelectorAll("[data-sync-script]")) {
                button.disabled = overviewLocked();
            }
            return;
        }
        const cells = overviewSelectedCells(overviewData);
        const multipleSources = cells.length > selection.size;
        const hasTarget = cells.length && !multipleSources
            && (overviewView === "formula" ? formulaSyncTargets(overviewData, cells).length > 0 : nodes.length > 1);
        const missingLayoutField = overviewView === "field"
            && cells.some(({ rowId, scope, platforms }) =>
                [...platforms].some((platform) => fieldRowFields(scope, rowId, platform) === undefined));
        const formulaView = overviewView === "formula";
        const inheritedOnly = formulaView && cells.some(({ rowId, scope, platforms }) => {
            const { desktop, mobile, other } = overviewData.rows.formula.get(rowId).formulaGroups.get(scope.key);
            const groups = { 0: desktop, 2: mobile, other };
            return [...platforms].some((platform) => groups[platform].every(({ inherited }) => inherited));
        });
        const count = cells.reduce((total, { platforms }) => total + platforms.size, 0);
        const fieldSyncHint = overviewFieldView === "tree" ? "勾选同一节点的多个字段后，可在表格预览中用端别表头的箭头批量同步"
            : "勾选同一节点的多个字段后，可用端别表头的箭头批量同步";
        overviewSync.disabled = overviewLocked() || !hasTarget;
        overviewDelete.disabled = overviewLocked() || !cells.length || missingLayoutField || inheritedOnly;
        overviewSyncClear.hidden = !cells.length;
        overviewSyncClear.disabled = overviewLocked();
        byId("overview-sync-count").textContent = count ? "已勾选 " + count + " 项"
            + (multipleSources ? " · 同行选中多项，无法批量同步" : "")
            + (missingLayoutField ? " · 有字段未在勾选端的节点自有布局中定位，无法批量删除" : "")
            + (inheritedOnly ? " · 继承的公式可用于同步，删除请到所属表单模板操作" : "")
            : overviewView === "field" ? fieldSyncHint
                : "可勾选同行的多个节点进行批量删除，批量同步每行需选一个来源";
        const grid = byId("overview-grid");
        for (const choice of grid.querySelectorAll(".overview-sync-choice")) {
            choice.disabled = overviewLocked();
            choice.checked = selection.get(choice.dataset.rowId)?.get(choice.dataset.nodeKey)
                ?.platforms.has(choice.dataset.platform) || false;
            choice.closest("td").classList.toggle("overview-sync-selected", choice.checked);
        }
        const syncSources = new Set();
        for (const { scope, rowId, platforms } of cells) {
            for (const platform of platforms) {
                if (overviewView === "field" && !canSyncFieldPlatform(rowId, scope, platform, platform === "0" ? "2" : "0")) continue;
                syncSources.add(scope.key + "/" + platform);
            }
        }
        for (const choice of grid.querySelectorAll(".overview-sync-node-choice")) {
            const { scope, cells: options } = overviewHeaders.get(choice);
            const selected = options.filter(({ rowId, platform }) =>
                selection.get(rowId)?.get(scope.key)?.platforms.has(platform)).length;
            const total = options.length;
            choice.disabled = overviewLocked() || !total;
            choice.checked = total > 0 && selected === total;
            choice.indeterminate = selected > 0 && !choice.checked;
        }
        for (const button of grid.querySelectorAll(".overview-platform-sync[data-available]")) {
            const { selectionKey } = button.dataset;
            button.disabled = overviewLocked() || (selectionKey !== undefined && !syncSources.has(selectionKey));
        }
    }

    overviewSyncClear.addEventListener("click", () => {
        overviewData.selection.clear();
        updateOverviewSyncControls();
        byId("overview-grid").focus({ preventScroll: true });
    });

    overviewSync.addEventListener("click", () => {
        const data = overviewData;
        if (overviewSync.disabled || busy || !data?.selection.size) return;
        const cells = overviewSelectedCells(data);
        const type = overviewView;
        const sources = cells.map((cell) => {
            const ref = overviewCellRef(cell);
            if (type === "field") {
                const platforms = [...cell.platforms].filter((platform) =>
                    ["0", "2"].includes(platform) && fieldInDesign(cell.scope, cell.rowId, platform));
                if (platforms.length) ref.platforms = platforms;
            }
            return ref;
        });
        const sourceKeys = new Set(cells.map(({ scope }) => scope.key));
        const formula = type === "formula";
        let rows = formula ? formulaSyncTargets(data, cells)
            : data.nodes.filter(({ key }) => sourceKeys.size > 1 || !sourceKeys.has(key));
        let mode = "overwrite";
        let sourceLayoutType = "";
        const picker = OaonesPicker.open({
            key: "check-diff-sync-nodes", title: "同步" + overviewViews[type] + (formula ? " · 选择目标模板" : " · 选择目标节点"), multiple: true,
            tree: false, allowEmpty: false, confirmText: "预览同步",
            rows,
            idOf: ({ key }) => key,
            textOf: ({ name, platform }) => [name || "未命名节点", platform].filter(Boolean).join(" · "),
            detailOf: ({ id, layout, layoutId }) => [layout, "节点 ID " + id, layout && "模板 ID " + layoutId].filter(Boolean).join(" · "),
            badgeOf: ({ versionLabel }) => versionLabel,
            labels: { search: formula ? "搜索节点、模板、端别或版本" : "搜索节点名称、ID 或版本" },
            mountFilters: (container) => {
                const options = node("fieldset", undefined, "overview-sync-modes");
                options.append(node("legend", "同步方式"));
                for (const [value, title] of [["add", "增加"], ["overwrite", "覆盖"]]) {
                    const label = node("label");
                    const radio = node("input");
                    radio.type = "radio";
                    radio.name = "overview-sync-mode";
                    radio.value = value;
                    radio.checked = mode === value;
                    radio.addEventListener("change", () => { mode = radio.value; });
                    label.append(radio, document.createTextNode(" " + title));
                    options.append(label);
                }
                options.append(node("p", "增加会保留已有配置并补入缺项。覆盖会替换已勾选项在目标节点中的对应配置。", "diff-help"));
                if (type === "field") {
                    options.append(node("p", "目标端布局中缺少的字段将追加到对应表格末尾，字段权限由两端共用。", "diff-help"));
                }
                if (formula && rows.some(({ layout }) => layout)) {
                    const source = node("label", "公式同步方向 ");
                    const platform = node("select");
                    platform.append(new Option("自动匹配", ""), new Option("PC 端 → EM端", "pcToMobile"),
                        new Option("EM端 → PC 端", "mobileToPc"),
                        new Option("指定来源为 PC 端", "0"), new Option("指定来源为EM端", "2"));
                    for (const option of [...platform.options].slice(1)) {
                        const direction = ownValue(formulaSyncDirections, option.value);
                        option.disabled = !formulaSyncTargets(data, cells, direction?.source || option.value, direction?.target)
                            .some(({ layout }) => layout);
                    }
                    platform.addEventListener("change", () => {
                        const direction = ownValue(formulaSyncDirections, platform.value);
                        sourceLayoutType = direction?.source || platform.value;
                        rows = formulaSyncTargets(data, cells, sourceLayoutType, direction?.target);
                        picker.setSelection([]);
                        picker.setRows(rows);
                    });
                    source.append(platform);
                    options.append(source, node("p", "自动匹配优先使用同端公式。含单元格坐标引用的公式仅支持同端同步。", "diff-help"));
                }
                if (type !== "field") {
                    options.append(node("p", "同一字段的联动公式和字段属性 SQL 共用一条配置，覆盖可能替换原有的联动方式。", "diff-help"));
                }
                container.append(options);
            },
            onConfirm: ({ ids }) => {
                if (data !== overviewData || type !== overviewView || overviewSync.disabled || busy) return;
                const keys = new Set(ids);
                const targets = rows.filter(({ key }) => keys.has(key))
                    .map(({ id, versionId, layoutId }) => ({ nodeId: id, versionId, layoutId }));
                const selection = { type, mode, sources, targets };
                if (sourceLayoutType) selection.sourceLayoutType = sourceLayoutType;
                previewOverviewSync(data, selection, cells, rows.filter(({ key }) => keys.has(key)));
            }
        });
    });

    function previewOverviewSync(data, selection, cells, targets) {
        if (!targets.length) return;
        const modal = byId("sync-preview");
        const picker = byId("sync-preview-target");
        const body = byId("sync-preview-rows");
        const { type, mode, sourceLayoutType } = selection;
        const label = (scope) => [scope.versionLabel, scope.name || "未命名节点", "ID " + scope.id,
            scope.platform, scope.layout, scope.layoutId && "模板 ID " + scope.layoutId].filter(Boolean).join(" · ");
        const modeText = mode === "overwrite" ? "覆盖对应配置" : "保留已有配置，仅补充缺项";
        const script = type === "script";
        byId("sync-preview-summary").textContent = script
            ? "将使用 " + scriptPlatforms[sourceLayoutType] + "的 JS 代码覆盖 " + targets.length + " 个所选目标布局。"
            : overviewViews[type] + " · " + cells.length + " 个来源项 · "
            + targets.length + " 个目标。将" + modeText + "。"
            + (type === "field" ? "字段权限两端共用，缺失的布局字段可能追加到表格末尾。"
                : "联动公式与字段属性 SQL 可能共用一条记录，覆盖会影响原联动方式。");
        picker.replaceChildren(...targets.map((target, i) => new Option(label(target), i)));
        const describe = (row, scope, source) => {
            const key = scope.versionId + "/" + scope.id;
            if (type === "field") {
                const state = row.platforms.get(key) || overviewFieldStatus(row, scope);
                return "PC 端 " + state.desktop + "\nEM 端 " + state.mobile;
            }
            const entries = (row.cells.get(key) || []).filter((entry) => type !== "formula"
                || (source ? !sourceLayoutType || entry.platform === sourceLayoutType
                    : String(entry.layoutId || "0") === String(scope.layoutId)));
            return entries.map((entry) => [ownValue(formulaPlatforms, entry.platform), entry.displayText || entry.text || entry.label]
                .filter(Boolean).join(" · ")).join("\n") || "当前视图无记录";
        };
        picker.onchange = () => {
            const target = targets[picker.selectedIndex];
            if (script) {
                const source = cells[0].scope;
                const targetType = target.layoutType;
                const panes = scriptSourcePanes([scriptOf(source, sourceLayoutType), scriptOf(target, targetType)],
                    [sourceLayoutType, targetType]);
                const tr = node("tr");
                tr.append(node("td", label(source)));
                [sourceLayoutType, targetType].forEach((platform, i) => {
                    tr.insertCell().append(node("strong", scriptPlatforms[platform]), panes[i]);
                });
                body.replaceChildren(tr);
                return;
            }
            const targetKey = target.versionId + "/" + target.id;
            const targetRows = data.selected.some(({ key }) => key === targetKey) ? data.rows[type]
                : collectOverviewRows(data.snapshots, [{ ...target, key: targetKey }], type).rows[type];
            body.replaceChildren();
            for (const { rowId, scope, platforms } of cells) {
                const row = data.rows[type].get(rowId);
                const tr = node("tr");
                const ends = [...platforms].map((key) => ownValue(formulaPlatforms, key)).filter(Boolean);
                tr.append(node("td", row.title + "\n" + label(scope) + (ends.length ? "\n勾选 " + ends.join("、") : "")),
                    node("td", describe(row, scope, true)), node("td", describe(targetRows.get(rowId) || row, target, false)));
                body.append(tr);
            }
        };
        picker.onchange();
        byId("sync-preview-submit").onclick = () => {
            OaonesModal.close(modal);
            if (type === overviewView) saveOverview("sync", selection, data);
        };
        OaonesModal.open(modal);
    }

    function formulaSyncTargets(data, cells, sourceType = "", targetType) {
        const layoutSources = new Set();
        const sharedSources = new Set();
        for (const { rowId, scope } of cells) {
            for (const { layoutId, platform } of data.rows.formula.get(rowId)?.cells.get(scope.key) || []) {
                if (layoutId && (!sourceType || sourceType === platform)) layoutSources.add(scope.key + "/" + layoutId);
                if (!layoutId) sharedSources.add(scope.key);
            }
        }
        return data.nodes.flatMap((scope) => {
            const targets = [];
            for (const [layout, layoutId] of Object.entries(scope.layoutIds || {})) {
                const type = layout.split("/")[0];
                const platform = ownValue(formulaPlatforms, type);
                const key = scope.key + "/" + layoutId;
                if (platform && (!targetType || type === targetType) && (!sourceType || type !== "1")
                    && layoutSources.size > Number(layoutSources.has(key))) {
                    targets.push({ ...scope, key, layoutId, platform, layout: layoutTitle(layout, undefined, "active（已启用）") });
                }
            }
            if (!targetType && sharedSources.size > Number(sharedSources.has(scope.key))) {
                targets.push({ ...scope, key: scope.key + "/0", layoutId: "0", platform: "节点通用" });
            }
            return targets;
        });
    }

    function setOverviewCell(rowId, scope, checked, platform) {
        const { selection } = overviewData;
        if (!selection.has(rowId)) selection.set(rowId, new Map());
        const cells = selection.get(rowId);
        if (checked && !cells.has(scope.key)) cells.set(scope.key, { scope, platforms: new Set() });
        const cell = cells.get(scope.key);
        if (checked) cell.platforms.add(platform);
        else cell?.platforms.delete(platform);
        if (!cell?.platforms.size) cells.delete(scope.key);
        if (!cells.size) selection.delete(rowId);
    }

    function overviewSelectedCells({ selection }) {
        return Array.from(selection, ([rowId, cells]) =>
            Array.from(cells.values(), (cell) => ({ rowId, ...cell }))).flat();
    }

    function overviewCellRef({ rowId, scope: { id, versionId } }) {
        return { rowId, nodeId: id, versionId };
    }

    const overviewDeleteOptions = byId("overview-delete-options");
    const overviewDeleteRows = byId("overview-delete-rows");
    overviewDelete.addEventListener("click", () => {
        const data = overviewData;
        const type = overviewView;
        if (overviewDelete.disabled || busy || !data?.selection.size) return;
        const selected = overviewSelectedCells(data).flatMap((cell) =>
            [...cell.platforms].map((platform) => ({ ...cell, platform })));
        const formula = type === "formula";
        const cells = selected.map((cell) => type === "sql" ? overviewCellRef(cell)
            : { ...overviewCellRef(cell), platform: cell.platform });
        const nodeCount = new Set(selected.map(({ scope }) => scope.key)).size;
        const submit = (selection) => {
            if (!busy && data === overviewData && type === overviewView) saveOverview("delete", selection, data);
        };
        const options = { title: "批量删除", okText: "确认删除", danger: true };
        if (type !== "field") {
            const platforms = formula ? [...new Set(cells.map(({ platform }) => formulaPlatforms[platform] || "其他"))] : [];
            const label = formula ? platforms.join("、") + "公式" : overviewViews[type];
            const prompt = "确定删除 " + nodeCount + " 个节点中勾选的 " + cells.length + " 项「" + label + "」配置吗？";
            const selection = formula ? { type, mode: "platform", cells } : { type, cells };
            OaonesToast.confirm(prompt, () => submit(selection), options);
            return;
        }
        const rowCells = selected.map(({ scope, rowId, platform }, index) => ({
            ...cells[index], rowFields: fieldRowFields(scope, rowId, platform)
        }));
        const counts = ["0", "2"].map((platform) => {
            const count = cells.filter((cell) => cell.platform === platform).length;
            return count ? formulaPlatforms[platform] + " " + count + " 项" : "";
        }).filter(Boolean);
        byId("overview-delete-summary").textContent = "已选择 " + nodeCount + " 个节点中的字段，" + counts.join("、") + "。";
        const companions = [...new Set(rowCells.flatMap(({ rowFields }) => rowFields || []))];
        if (companions.length) {
            byId("overview-delete-summary").textContent += " 同行关联字段包括"
                + companions.slice(0, 12).map((id) => data.rows.field.get(String(id))?.title || "字段 " + id).join("、")
                + (companions.length > 12 ? "等 " + companions.length + " 个字段。" : "。");
        }
        overviewDeleteRows.disabled = rowCells.some(({ rowFields }) => !Array.isArray(rowFields));
        overviewDeleteRows.title = overviewDeleteRows.disabled ? "有字段的布局行无法定位" : "";
        byId("overview-delete-fields").onclick = () => {
            OaonesModal.close(overviewDeleteOptions);
            submit({ type, mode: "platform", cells });
        };
        overviewDeleteRows.onclick = () => {
            OaonesModal.close(overviewDeleteOptions);
            const selection = { type, mode: "platformRow", cells: rowCells };
            if (rowCells.some(({ rowFields }) => rowFields.length)) {
                OaonesToast.confirm("勾选端的布局行中还有其他字段，确认一并删除这些字段和整行数据？",
                    () => submit({ ...selection, sharedRowConfirmed: true }), options);
            } else {
                submit(selection);
            }
        };
        OaonesModal.open(overviewDeleteOptions);
    });

    async function saveOverview(action, selection, data) {
        if (overviewLocked() || data !== overviewData) return;
        const layoutDeletion = action === "deletePair";
        if (!layoutDeletion) {
            const revisions = new Map(data.nodes.map((scope) => [scope.key, scope.revision]));
            const refs = selection.cells || [...selection.sources, ...selection.targets];
            selection.revisions = {};
            for (const ref of refs) {
                const key = ref.versionId + "/" + ref.nodeId;
                selection.revisions[key] = revisions.get(key);
            }
        }
        const deleting = layoutDeletion || action === "delete";
        const flowId = flowIdValue();
        busy = true;
        updateForm();
        updateOverviewSyncControls();
        let message;
        try {
            const result = await writeConfiguration(action, flowId, selection);
            message = layoutDeletion ? "删除完成，已从选中布局移除 " + result.deleted + " 项字段。"
                : deleting && selection.type === "field"
                ? (selection.mode === "platformRow" ? "删除完成，已移除 " + result.deletedRows + " 个布局行及 " + result.deleted
                    + " 项字段。" : "删除完成，已从节点布局移除 " + result.deleted + " 项字段。")
                : (deleting ? "删除完成，已删除 " + result.deleted : "同步完成，已更新 " + result.updated)
                    + " 项配置，跳过 " + result.skipped + " 项。";
            if (!layoutDeletion && data === overviewData) {
                for (const ref of selection.cells || selection.sources) {
                    const cells = data.selection.get(ref.rowId);
                    if (!cells) continue;
                    const key = ref.versionId + "/" + ref.nodeId;
                    const platform = ref.platform ?? selection.sourceLayoutType;
                    const selected = cells.get(key);
                    if (platform !== undefined) selected?.platforms.delete(platform);
                    if (platform === undefined || !selected?.platforms.size) cells.delete(key);
                    if (!cells.size) data.selection.delete(ref.rowId);
                }
            }
            if ((deleting ? result.deleted || result.deletedRows : result.updated) && data === overviewData) {
                if (data.cellPreview) {
                    data.cellPreview.refreshNeeded = true;
                    if (layoutDeletion) {
                        data.cellPreview.selection = null;
                        data.cellPreview.staleVersions = new Set([selection.target.versionId]);
                    }
                }
                const snapshots = await readOverviewSnapshots(flowId, data.snapshots.map(({ versionId }) => versionId));
                if (data === overviewData) {
                    const keys = data.selected.length === data.nodes.length ? [] : data.selected.map(({ key }) => key);
                    const previous = data.rows[overviewView];
                    data.nodes = overviewNodes(snapshots, new Map(data.nodes.map((scope) => [scope.key, scope])));
                    data.snapshots = snapshots;
                    updateOverviewSelection(keys, previous);
                }
            }
            notifyMutation(message);
        } catch (error) {
            if (data === overviewData) markStale(overviewStale, message, error);
            notifyMutation(message ? message + " 页面数据更新失败：" + error.message
                : (deleting ? "删除失败：" : "同步失败：") + error.message, true);
        } finally {
            busy = false;
            updateForm();
            if (overviewData) updateOverviewSyncControls();
            if (data === overviewData && overviewView === "cells" && data.cellPreview?.refreshNeeded) showOverviewCellPreview(data);
        }
    }

    function overviewNodes(snapshots, existing = new Map()) {
        return snapshots.flatMap(({ versionId, snapshot }) => snapshot.nodes.map((scope) => {
            const key = versionId + "/" + scope.id;
            return Object.assign(existing.get(key) || {}, scope, {
                versionId, key, versionLabel: snapshot.version ? "V" + snapshot.version : "版本 ID " + versionId
            });
        }));
    }

    function overviewFieldGroups({ snapshots, nodes, selected }) {
        const group = (scopes) => ({
            scopes,
            name: scopes.find(({ name }) => name)?.name || "未命名节点",
            columns: ["0", "2"].flatMap((platform) => scopes.map((scope) => ({ scope, platform })))
        });
        if (snapshots.length < 2) return selected.map((scope) => group([scope]));

        const [base, target] = snapshots.map(({ versionId }) => nodes.filter((scope) => scope.versionId === versionId));
        const uniqueBy = (scopes, keyOf) => {
            const index = new Map();
            for (const scope of scopes) {
                const key = keyOf(scope);
                if (key) index.set(key, index.has(key) ? null : scope);
            }
            return index;
        };
        const matches = new Map();
        const matchedTargets = new Set();
        const matchBy = (keyOf, canPair = () => true) => {
            const peers = uniqueBy(target, keyOf);
            for (const [key, scope] of uniqueBy(base, keyOf)) {
                const peer = peers.get(key);
                if (!scope || !peer || matches.has(scope) || matchedTargets.has(peer) || !canPair(scope, peer)) continue;
                matches.set(scope, peer);
                matchedTargets.add(peer);
            }
        };
        const hasLineage = ({ matchId, id }) => matchId && matchId !== id;
        matchBy(({ id }) => id);
        matchBy(({ matchId, id }) => matchId || id);
        // 两边均缺少节点沿袭信息时，才用各自唯一的同名节点配对。
        matchBy(({ name }) => name?.trim(), (scope, peer) => !hasLineage(scope) && !hasLineage(peer));

        const selectedScopes = new Set(selected);
        const groups = [];
        for (const scope of base) {
            const scopes = [scope, matches.get(scope)].filter((entry) => selectedScopes.has(entry));
            if (scopes.length) groups.push(group(scopes));
        }
        for (const scope of target) {
            if (selectedScopes.has(scope) && !matchedTargets.has(scope)) groups.push(group([scope]));
        }
        return groups;
    }

    function showOverview(snapshots) {
        closeScriptMatches();
        overviewData = { snapshots, nodes: overviewNodes(snapshots), selection: new Map(), openFields: new Set(), openTreeFields: new Set() };
        overviewView = "script";
        overviewSearch.value = "";
        overviewChanged.checked = false;
        overviewStatus.value = "";
        byId("field-overview").hidden = false;
        updateOverviewSelection([]);
    }

    function updateOverviewSelection(ids, previous) {
        const { nodes, snapshots, selection } = overviewData;
        const keys = new Set(ids);
        const selected = keys.size ? nodes.filter((scope) => keys.has(scope.key)) : nodes;
        const versionIds = new Set(selected.map((scope) => scope.versionId));
        const selectedSnapshots = snapshots.filter(({ versionId }) => versionIds.has(versionId));
        overviewData.selected = selected;
        const { rows, formulaFields } = collectOverviewRows(selectedSnapshots, selected);
        overviewData.rows = rows;
        byId("overview-views").querySelector('[data-view="formula"]').textContent =
            "公式（" + countConfigFields(formulaFields) + "）";
        byId("overview-views").querySelector('[data-view="sql"]').textContent =
            "字段属性 SQL（" + countConfigFields(rows.sql.keys()) + "）";
        const list = rows[overviewView];
        const allowed = new Map(selected.map((scope) => [scope.key, scope]));
        for (const [id, cells] of selection) {
            const row = list?.get(id);
            for (const [key, cell] of cells) {
                const scope = allowed.get(key);
                if (!row || !scope) {
                    cells.delete(key);
                    continue;
                }
                cell.scope = scope;
                for (const platform of cell.platforms) {
                    const configured = overviewView === "field" ? fieldPlatformChoice(row, scope, platform || "0") === platform
                        : overviewView === "formula" ? row.formulaGroups.get(key)[{ 0: "desktop", 2: "mobile", other: "other" }[platform]].length
                            : row.cells.has(key);
                    if (!configured) cell.platforms.delete(platform);
                }
                if (!cell.platforms.size) cells.delete(key);
            }
            if (!cells.size) selection.delete(id);
        }
        overviewData.warnings = selectedSnapshots.reduce((total, { versionId, snapshot }) => total
            + snapshot.warnings.filter(({ nodeId }) => !nodeId || !keys.size || keys.has(versionId + "/" + nodeId)).length, 0);
        const all = selected.length === nodes.length;
        byId("reset-overview-nodes").hidden = all;
        byId("overview-node-count").textContent = all ? "全部 " + nodes.length + " 个节点"
            : "已选 " + selected.length + " / " + nodes.length + " 个节点";
        renderOverview(Boolean(previous), previous);
    }

    function overviewAttribute({ table, option, layout }, value) {
        const attrs = { ...value };
        // E9 的节点权限列也会以空串或空格保存未勾选的状态。
        if (table === "workflow_nodeform" || table === "workflow_modeview") {
            for (const key of ["isview", "isedit", "ismandatory"]) {
                if (key in attrs && !String(attrs[key] ?? "").trim()) attrs[key] = "0";
            }
        }
        const attributes = Object.keys(attrs).sort().map((key) => {
            const rule = ownValue(fieldRules, ownValue(fieldAliases, key) || key);
            const raw = attrs[key];
            const name = rule?.[0] || ownValue(fieldReferences, key) || key;
            const states = rule?.[2];
            const code = Array.isArray(states) && /^(true|false)$/i.test(raw) ? Number(String(raw).toLowerCase() === "true") : raw;
            const display = ownValue(states, code) ?? (raw === "" || raw == null ? "（空）" : formatted(raw));
            return { key, name, display };
        });
        const label = [ownValue(fieldConfigs, table) || "字段属性", table === "layout_cell" && option].filter(Boolean).join(" · ");
        return { label, attributes, platform: layout?.split("/")[0], desktop: !layout || /^0\/[^/]*\/active(?:\/\d+)?$/.test(layout),
            text: attributes.map(({ name, display }) => name + "　" + display).join("\n"), source: permissionSource(table, attrs) };
    }

    function overviewFieldStatus(row, scope) {
        const entries = row.cells.get(scope.key) || [];
        const best = (configs) => configs.reduce((status, { source }) =>
            !status || source.priority > status.priority ? source : status, null)?.status;
        const display = (status) => status === "编辑" ? "可编辑（选填）" : status;
        const permission = display(best(entries.filter(({ source }) => source.priority === 3 || source.priority === 4)))
            || "未提供权限";
        const layoutStatus = (layout) => {
            if (layout === null) return "未配置布局";
            if (!layout?.fields) return "无法判断";
            const state = ownValue(layout.fields, row.id);
            if (state == null) return layout.partial ? "无法判断" : "未配置字段";
            if (state === 2) return "单元格隐藏";
            return state === 3 && permission !== "不显示" ? permission + " · 部分单元格隐藏" : permission;
        };
        const desktopLayout = scope.desktopLayout;
        const hasDesktopField = desktopLayout && (!desktopLayout.partial || ownValue(desktopLayout.fields, row.id) != null);
        const desktop = hasDesktopField ? layoutStatus(desktopLayout)
            : display(best(entries.filter((entry) => entry.desktop))) || "未配置";
        return { desktop, mobile: layoutStatus(scope.mobileLayout) };
    }

    function fieldRowFields(scope, rowId, platform) {
        return ownValue(scope.layoutRowFieldsByPlatform?.[platform], rowId);
    }

    function overviewLayoutRowStatus(scope, rowId, platform) {
        const companions = fieldRowFields(scope, rowId, platform);
        if (!Array.isArray(companions)) return "无法判断";
        return companions.length ? "与其他字段同行" : "独占一行";
    }

    function formulaDisplayText(text, lookup, fieldLinkage) {
        const tokens = /("(?:\\.|""|[^"\\])*"|'(?:\\.|''|[^'\\])*')|\$?\[(main|sys|detail_(\d+))\.([\w-]+)\]\$?|\b(main|sys|detail_(\d+))\.(-?\d+|[a-z_]\w*)|(\$field_?-?\d+(?:_\d+)?\$|\bfield_?-?\d+(?:_\d+)?\b|\$\{(?:field[.:])?[\w-]+\})|\$(-?\d+)\$/gi;
        return text.replace(tokens, (token, literal, bracketScope, bracketDetail, bracketId, bareScope, bareDetail, bareId, placeholder, numericId) => {
            if (literal) {
                // 字段联动把公式放在字符串参数中，参数里的 $123$ 仍是字段引用。
                return fieldLinkage ? literal.replace(/\$(-?\d+)\$/g, (reference, field) => {
                    const name = lookup(field);
                    return name ? "[" + name + "]" : reference;
                }) : literal;
            }
            const scope = bracketScope || bareScope;
            const detail = bracketDetail || bareDetail;
            const id = fieldId(bracketId || bareId || placeholder || numericId);
            const systemId = scope?.toLowerCase() === "sys" && ownValue(formSystemControls, id.toLowerCase());
            const name = lookup(systemId || id);
            if (!name) return token;
            const table = detail ? "明细" + detail : scope && (scope.toLowerCase() === "sys" ? "系统" : "主表");
            return "[" + (table ? table + "." : "") + name + "]";
        });
    }

    function formulaOriginal(text) {
        const details = node("details", undefined, "diff-formula-original");
        details.append(node("summary", "查看公式原文"), node("pre", text));
        return details;
    }

    function exportPreviewLayout(scope, platform) {
        const activeKey = new RegExp("^" + platform + "/[^/]*/active(?:/\\d+)?$");
        const layout = scope.properties.find(({ id, type }) => type === "node" && id.startsWith("layout/")
            && activeKey.test(id.slice(7)));
        const tables = Object.values(layout?.value.design?.eformdesign?.etables || {});
        const fields = Object.create(null);
        const companions = Object.create(null);
        let readable = false;
        for (const table of tables) {
            if (!Array.isArray(table?.ec)) continue;
            readable = true;
            const placements = [];
            let knownPositions = true;
            for (const cell of table.ec) {
                const id = String(cell?.field ?? "").trim();
                if (!id || id === "0") continue;
                const type = String(cell.etype);
                if (type === "3") {
                    const hidden = String(cell.attrs?.hide ?? "").trim().toLowerCase() === "y";
                    fields[id] = (fields[id] || 0) | (hidden ? 2 : 1);
                }
                const position = /^(\d+),\d+$/.exec(cell.id);
                if (position) placements.push({ id, type, row: Number(position[1]), span: Math.max(1, Number(cell.rowspan) || 1) });
                else knownPositions = false;
            }
            if (!knownPositions) continue;
            for (const { id, type, row } of placements) {
                if (!["2", "3", "18", "19"].includes(type)) continue;
                const others = companions[id] || (companions[id] = new Set());
                for (const entry of placements) {
                    if (entry.id !== id && entry.row <= row && entry.row + entry.span > row) others.add(entry.id);
                }
            }
        }
        if (readable) {
            scope.layoutRowFieldsByPlatform[platform] = Object.fromEntries(
                Object.entries(companions).map(([id, others]) => [id, [...others]]));
            return { fields };
        }
        for (const { type, id, value } of scope.properties) {
            if (type !== "field") continue;
            const config = fieldConfig(id);
            if (config.table !== "layout_cell" || !(activeKey.test(config.layout) || (platform === "0" && config.layout === "default"))) continue;
            const state = value.cellhidden === "partial" ? 3 : value.cellhidden === "1" ? 2 : 0;
            if (state) fields[config.field] = (fields[config.field] || 0) | state;
        }
        return Object.keys(fields).length ? { fields, partial: true } : undefined;
    }

    const reportMatchId = (row) => JSON.stringify([row.baseNodeId, row.targetNodeId,
        !row.baseNodeId && !row.targetNodeId ? row.nodeId || row.nodeName : ""]);

    function reportSnapshots() {
        const sides = report.baseInfo.compareMode === "同版本自检" ? ["base"] : ["base", "target"];
        const snapshots = sides.map((versionId) => {
            const { common = {}, nodes = {} } = report.fieldNames?.[versionId] || {};
            const fieldLabels = Object.create(null);
            for (const labels of Object.values(nodes)) Object.assign(fieldLabels, labels);
            Object.assign(fieldLabels, common);
            const version = report.baseInfo[versionId + "Version"];
            return { versionId, snapshot: { version, fieldLabels, properties: [], nodes: [] } };
        });
        const scopes = new Map();
        function getScope(versionId, snapshot, matchId, id, name) {
            const key = JSON.stringify([versionId, matchId]);
            if (!scopes.has(key)) {
                const version = snapshot.version;
                const label = version ? (/^v/i.test(version) ? version : "V" + version)
                    : versionId === "base" ? "基准" : "对比";
                const fieldLabels = ownValue(report.fieldNames?.[versionId]?.nodes, id);
                const scope = { versionId, key, matchId, id, name, versionLabel: label, fieldLabels, properties: [], html: Object.create(null),
                    layoutIds: Object.create(null), layoutRowFieldsByPlatform: Object.create(null) };
                scopes.set(key, scope);
                snapshot.nodes.push(scope);
            }
            return scopes.get(key);
        }
        for (const row of [...report.propDiffList, ...report.htmlDiffList]) {
            const { itemId: id, type } = row;
            const nodeBase = type === "node" && id === "base";
            const layoutKey = type === "html" ? id : type === "node" && id.startsWith("layout/") ? id.slice(7) : "";
            const hasNode = row.baseNodeId || row.targetNodeId || row.nodeId || row.nodeName || nodeBase;
            const matchId = reportMatchId(row);
            for (const { versionId, snapshot } of snapshots) {
                const value = row[versionId + "Value"];
                const nodeId = row[versionId + "NodeId"] || "";
                if (!hasNode) {
                    if (value != null && type !== "html") snapshot.properties.push({ type, id, value, reportSource: row });
                    continue;
                }
                if (value == null && !nodeId) continue;
                const scope = getScope(versionId, snapshot, matchId, nodeId, row.nodeName || "");
                if (value == null) continue;
                if (nodeBase) scope.name = value.nodename || value.nodeName || value.name || "";
                const layoutId = row[versionId + "LayoutId"];
                if (layoutKey && layoutId) scope.layoutIds[layoutKey] = layoutId;
                if (type === "html") scope.html[id] = value;
                else scope.properties.push({ type, id, value, reportSource: row });
            }
        }
        return { snapshots, getScope };
    }

    function collectExportPreview(view) {
        const { snapshots, getScope } = reportSnapshots();
        const needsFlowScope = view === "field" ? snapshots.every(({ snapshot }) => !snapshot.nodes.length) : snapshots.some(({ snapshot }) =>
            snapshot.properties.some(({ type, id, value }) => type === view
                && (view !== "sql" || fieldAttributeSqlField(id, value))));
        for (const { versionId, snapshot } of snapshots) {
            if (needsFlowScope) {
                getScope(versionId, snapshot, "flow", "", "流程级").properties = snapshot.properties;
            }
            if (view === "field") {
                for (const scope of snapshot.nodes) {
                    scope.desktopLayout = exportPreviewLayout(scope, "0");
                    scope.mobileLayout = exportPreviewLayout(scope, "2");
                }
            }
        }
        const nodes = snapshots.flatMap(({ snapshot }) => snapshot.nodes);
        return { snapshots, nodes, list: collectOverviewRows(snapshots, nodes, view).rows[view] };
    }

    function collectOverviewRows(snapshots, nodes, view) {
        const rows = { field: new Map(), formula: new Map(), sql: new Map() };
        const formulaFields = new Set();
        const namesByVersion = new Map();
        const ensureRow = (type, id, title, names) => {
            const list = rows[type];
            if (!list.has(id)) {
                const caption = title || namedField(names.get(id.toLowerCase()), id);
                if (caption) list.set(id, { id, title: caption, cells: new Map() });
            }
            return list.get(id);
        };
        // 字典只提供行和名称，不能把流程级字段定义当成每个节点的实际权限。
        for (const { versionId, snapshot } of snapshots) {
            const names = new Map([...formSystemFieldNames, ...Object.entries(snapshot.fieldLabels || {})]);
            for (const item of Object.values(snapshot.properties)) {
                if (item.type !== "field" || item.id.includes("/")) continue;
                const id = fieldId(item.id);
                const key = id.toLowerCase();
                const label = names.get(key) || fieldName(id, "base", "", item.value);
                if (label) names.set(key, label);
                if (!view || view === "field") {
                    const row = ensureRow("field", id, "", names);
                    if (row && item.reportSource) (row.reportSources ||= new Set()).add(item.reportSource);
                }
            }
            namesByVersion.set(versionId, names);
        }
        for (const scope of nodes) {
            const names = namesByVersion.get(scope.versionId);
            const lookup = (id) => ownValue(scope.fieldLabels, id.toLowerCase()) || names.get(id.toLowerCase());
            const layoutKeys = new Map(Object.entries(scope.layoutIds || {}).map(([key, id]) => [String(id), key]));
            if (!view || view === "field") {
                scope.layoutFieldIds = new Set(scope.layoutFields || []);
                for (const id of scope.layoutFieldIds) ensureRow("field", id, "", names);
                for (const layout of [scope.desktopLayout, scope.mobileLayout]) {
                    for (const field of Object.keys(layout?.fields || {})) ensureRow("field", field, "", names);
                }
            }
            for (const item of Object.values(scope.properties)) {
                const { type, value, id } = item;
                if ((view && type !== view) || !ownValue(overviewViews, type)) continue;
                const config = fieldConfig(id);
                let targets, entry;
                if (type === "formula") {
                    const formula = formulaSide({ itemId: id, baseValue: value }, "base");
                    for (const field of formula.fields) formulaFields.add(field);
                    const fields = targetList(value.destfield).map((target) => cellAddress(target) || fieldId(target));
                    targets = fields.length ? fields : [...formula.targets];
                    if (!targets.length) targets.push("");
                    const configuredLayoutId = value.layoutid ?? value.layoutId;
                    const key = formula.layout || layoutKeys.get(String(configuredLayoutId));
                    const layoutId = ownValue(scope.layoutIds, key) || configuredLayoutId;
                    const platform = key?.split("/")[0] || String(value.layouttype ?? value.layoutType ?? "");
                    const layout = key ? layoutTitle(key) : ownValue(layoutTypes, platform) || "节点通用";
                    entry = { label: [layout, value.inheritedLayout && "继承的表单模板", value.formulaname || value.name]
                        .filter(Boolean).join(" · "),
                        platform, inherited: Boolean(value.inheritedLayout),
                        layoutId: /^[1-9]\d*$/.test(layoutId) ? String(layoutId) : "",
                        targetRows: targets.map((target) => target || "formula/" + id),
                        text: formula.text || "（未提供公式原文）",
                        description: formula.description,
                        displayText: formulaDisplayText(formula.description || formula.text, lookup,
                            config.table === "workflow_nodefieldattr") };
                } else {
                    const owner = type === "sql" ? fieldAttributeSqlField(id, value)
                        : fieldId(value.fieldid || value.fieldId || config.field);
                    if (!owner || owner === "0") continue;
                    targets = [owner];
                    if (type === "sql") {
                        entry = { text: fieldAttributeSqlText(value) || "（未提供 SQL 原文）" };
                    } else {
                        entry = overviewAttribute(config, value);
                    }
                }
                for (const target of new Set(targets)) {
                    const title = target ? cellAddress(target) : value.formulaname || value.name || "公式 " + id;
                    const row = ensureRow(type, target || "formula/" + id, title, names);
                    if (!row) continue;
                    if (item.reportSource) (row.reportSources ||= new Set()).add(item.reportSource);
                    if (!row.cells.has(scope.key)) row.cells.set(scope.key, []);
                    row.cells.get(scope.key).push(entry);
                }
            }
        }
        for (const row of rows.field.values()) {
            row.platforms = new Map(nodes.map((scope) => {
                const { desktop, mobile } = overviewFieldStatus(row, scope);
                const platformChanged = desktop !== mobile && desktop !== "无法判断" && mobile !== "无法判断"
                    && !(desktop.startsWith("未配置") && mobile.startsWith("未配置"));
                const desktopRow = overviewLayoutRowStatus(scope, row.id, "0");
                const mobileRow = overviewLayoutRowStatus(scope, row.id, "2");
                return [scope.key, { desktop, mobile, platformChanged, desktopRow, mobileRow }];
            }));
        }
        for (const row of rows.formula.values()) {
            row.formulaGroups = new Map(nodes.map(({ key }) => [key, overviewFormulaGroups(row.cells.get(key) || [])]));
        }
        // 依据原始配置比较差异，避免转换后的同名字段合并不同公式。
        for (const list of Object.values(rows)) {
            for (const row of list.values()) {
                const signatures = new Set();
                if (row.cells.size < nodes.length) signatures.add("");
                for (const entries of row.cells.values()) {
                    const configs = entries.map(({ displayText, layoutId, targetRows, ...config }) => JSON.stringify(config));
                    signatures.add(configs.sort().join("\n"));
                }
                const statuses = Array.from(row.platforms?.values() || []);
                row.changed = signatures.size > 1 || statuses.some(({ platformChanged }) => platformChanged)
                    || new Set(statuses.map(({ desktop, mobile, desktopRow, mobileRow }) =>
                        [desktop, mobile, desktopRow, mobileRow].join("\n"))).size > 1
                    || [...(row.formulaGroups?.values() || [])].some(({ different }) => different);
            }
        }
        return { rows, formulaFields };
    }

    function overviewFormulaGroups(entries) {
        const desktop = entries.filter(({ platform }) => platform === "0");
        const mobile = entries.filter(({ platform }) => platform === "2");
        const other = entries.filter(({ platform }) => platform !== "0" && platform !== "2");
        const signature = (formulas) => JSON.stringify(formulas.map(({ text, description }) =>
            JSON.stringify([text, description])).sort());
        return { desktop, mobile, other, different: signature(desktop) !== signature(mobile) };
    }

    function overviewNodeFormulaCells(scope, rows) {
        const cells = [];
        for (const row of rows.values()) {
            const { desktop, mobile, other } = row.formulaGroups.get(scope.key);
            for (const [platform, entries] of [["0", desktop], ["2", mobile], ["other", other]]) {
                if (entries.length) cells.push({ rowId: row.id, platform });
            }
        }
        return cells;
    }

    function fieldPlatformLayout(scope, platform) {
        return platform === "0" ? scope.desktopLayout : scope.mobileLayout;
    }

    function fieldInDesign(scope, rowId, platform) {
        const layout = fieldPlatformLayout(scope, platform);
        return layout?.designReadable && ownValue(layout.fields, rowId) != null;
    }

    function canSyncFieldPlatform(rowId, scope, source, target) {
        const to = fieldPlatformLayout(scope, target);
        return fieldInDesign(scope, rowId, source) && to?.editable && ownValue(to.fields, rowId) != null;
    }

    function fieldPlatformChoice(row, scope, platform) {
        if (fieldRowFields(scope, row.id, platform) !== undefined || fieldInDesign(scope, row.id, platform)) return platform;
        if (platform === "0" && fieldRowFields(scope, row.id, "2") === undefined
            && (row.cells.has(scope.key) || scope.layoutFieldIds.has(row.id))) return "";
        return null;
    }

    function overviewNodeFieldCells(scope, rows) {
        const cells = [];
        for (const row of rows.values()) {
            for (const type of ["0", "2"]) {
                const platform = fieldPlatformChoice(row, scope, type);
                if (platform !== null) cells.push({ rowId: row.id, platform });
            }
        }
        return cells;
    }

    const overviewHeaders = new WeakMap();

    function overviewHeaderChoice(scope, cells, description) {
        const choice = node("input", undefined, "overview-sync-node-choice");
        choice.type = "checkbox";
        overviewHeaders.set(choice, { scope, cells });
        choice.setAttribute("aria-label", description);
        choice.title = description + "，包括其他页和筛选隐藏的配置";
        choice.addEventListener("change", () => {
            const header = overviewHeaders.get(choice);
            for (const { rowId, platform } of header.cells) {
                setOverviewCell(rowId, header.scope, choice.checked, platform);
            }
            updateOverviewSyncControls();
        });
        return choice;
    }

    function overviewNodeHeader(scope, rows, platformCells, editable = true) {
        const title = scope.name || "未命名节点";
        const version = [scope.versionLabel, scope.id && "ID " + scope.id].filter(Boolean).join(" · ");
        const th = node("th");
        th.scope = "col";
        if (!editable) {
            th.append(document.createTextNode(title), node("small", version));
            return th;
        }
        const cells = platformCells || [...rows.values()].filter((row) => row.cells.has(scope.key))
            .map((row) => ({ rowId: row.id, platform: "" }));
        const label = node("label", undefined, "overview-sync-node");
        const choice = overviewHeaderChoice(scope, cells, "选择「" + title + "」的全部配置 · " + version);
        label.append(choice, document.createTextNode(title));
        th.append(label, node("small", version));
        return th;
    }

    function overviewFieldGroupHeader({ name, scopes }, rows, choices) {
        if (scopes.length === 1) return overviewNodeHeader(scopes[0], rows, choices?.get(scopes[0].key), Boolean(choices));
        const heading = node("th", name);
        for (const scope of scopes) {
            const version = [scope.versionLabel, scope.name !== name && scope.name, scope.id && "ID " + scope.id].filter(Boolean).join(" · ");
            if (!choices) {
                heading.append(node("small", version));
                continue;
            }
            const meta = node("small");
            const label = node("label", undefined, "overview-sync-node");
            label.append(overviewHeaderChoice(scope, choices.get(scope.key), "选择「" + (scope.name || name) + "」的全部配置 · " + version),
                document.createTextNode(version));
            meta.append(label);
            heading.append(meta);
        }
        return heading;
    }

    function overviewPlatformHeader(scope, platform, platformCells, fieldView, showVersion = false) {
        const title = node("th");
        title.scope = "col";
        const platformLabel = formulaPlatforms[platform];
        const text = showVersion ? scope.versionLabel + " " + platformLabel : platformLabel;
        if (!platformCells) {
            title.textContent = text;
            return title;
        }
        const label = node("label", undefined, "overview-sync-node");
        const cells = platformCells.filter((cell) => cell.platform === platform);
        const description = "全选「" + (scope.name || "未命名节点") + "」的" + platformLabel + (fieldView ? "字段" : "公式")
            + " · " + scope.versionLabel + " · ID " + scope.id;
        label.append(overviewHeaderChoice(scope, cells, description), document.createTextNode(text));
        title.append(label);
        if (fieldView) {
            const target = platform === "0" ? "2" : "0";
            if (cells.some(({ rowId }) => canSyncFieldPlatform(rowId, scope, platform, target))) {
                addOverviewFieldSync(title, scope, platform, target);
            }
        } else {
            addOverviewFormulaSync(title, scope, platform === "0" ? formulaSyncDirections.pcToMobile : formulaSyncDirections.mobileToPc);
        }
        return title;
    }

    function overviewCell(row, scope, entries = row.cells.get(scope.key), platform = "", editable = true) {
        if (!entries?.length) return node("td", "未配置", "overview-missing");
        const cell = overviewValueCell(row, scope, editable, platform);
        const content = cell.querySelector(".overview-sync-content");
        for (const entry of entries) {
            if (entry.label) content.append(node("strong", entry.label));
            content.append(node("pre", entry.displayText || entry.text));
            if (entry.displayText && entry.displayText !== entry.text && entry.text !== "（未提供公式原文）") {
                content.append(formulaOriginal(entry.text));
            }
        }
        gridCellValue.set(cell, JSON.stringify(entries));
        return cell;
    }

    function overviewValueCell(row, scope, selectable, platform = "") {
        const cell = node("td");
        const group = node("div", undefined, "overview-sync-cell");
        const content = node("div", undefined, "overview-sync-content");
        if (selectable) {
            const choice = node("input", undefined, "overview-sync-choice");
            choice.type = "checkbox";
            choice.dataset.rowId = row.id;
            choice.dataset.nodeKey = scope.key;
            choice.dataset.platform = platform;
            const label = "选择「" + row.title + "」的「" + (scope.name || "未命名节点") + "」配置";
            choice.setAttribute("aria-label", [label, formulaPlatforms[platform], scope.versionLabel, "ID " + scope.id]
                .filter(Boolean).join(" · "));
            choice.addEventListener("change", () => {
                setOverviewCell(row.id, scope, choice.checked, platform);
                updateOverviewSyncControls();
            });
            group.append(choice);
        }
        group.append(content);
        cell.append(group);
        return cell;
    }

    function renderOverviewFieldRow(tr, row, columns, editable = true) {
        for (const { scope, platform } of columns) {
            const { desktop, mobile, platformChanged, desktopRow, mobileRow } = row.platforms.get(scope.key);
            const isPc = platform === "0";
            const status = isPc ? desktop : mobile;
            const layoutRow = isPc ? desktopRow : mobileRow;
            const choice = editable ? fieldPlatformChoice(row, scope, platform) : null;
            const cell = overviewValueCell(row, scope, choice !== null, choice ?? "");
            const content = cell.querySelector(".overview-sync-content");
            gridCellValue.set(cell, JSON.stringify([status, layoutRow,
                (row.cells.get(scope.key) || []).filter((entry) => !entry.platform || entry.platform === platform)]));
            content.append(document.createTextNode(status));
            if (layoutRow !== "无法判断") {
                content.append(node("small", "布局行 · " + layoutRow, "overview-layout-row"));
            }
            if (platformChanged) {
                cell.classList.add("overview-outlier");
                cell.title = "PC 端与 EM端状态不一致";
                const target = isPc ? "2" : "0";
                if (editable && canSyncFieldPlatform(row.id, scope, platform, target)) addOverviewFieldSync(cell, scope, platform, target, row);
            }
            tr.append(cell);
        }
    }

    function addOverviewFieldSync(cell, scope, source, target, row) {
        const data = overviewData;
        const direction = formulaPlatforms[source] + " → " + formulaPlatforms[target];
        const title = "同步字段属性 · " + direction;
        const button = node("button", source === "0" ? "→" : "←", "overview-platform-sync");
        button.type = "button";
        button.title = title + " · " + (row?.title || "已勾选字段");
        button.setAttribute("aria-label", [button.title, scope.name || "未命名节点", scope.versionLabel, "ID " + scope.id].join(" · "));
        button.dataset.available = "";
        if (!row) button.dataset.selectionKey = scope.key + "/" + source;
        cell.classList.add(source === "0" ? "overview-platform-sync-pc" : "overview-platform-sync-em");
        cell.append(button);
        const canSync = () => !overviewLocked() && overviewView === "field" && overviewData === data;
        button.addEventListener("click", () => {
            if (!canSync()) return;
            const selected = row ? [{ rowId: row.id, scope }] : overviewSelectedCells(data)
                .filter((entry) => entry.scope.key === scope.key && entry.platforms.has(source)
                    && canSyncFieldPlatform(entry.rowId, scope, source, target));
            const sources = selected.map(overviewCellRef);
            if (!sources.length) return;
            OaonesToast.confirm("将「" + (scope.name || "未命名节点") + "」的 " + sources.length + " 个字段的单元格隐藏状态按 "
                + direction + " 同步。", () => {
                if (!canSync()) return;
                saveOverview("sync", { type: "field", mode: "overwrite", sources,
                    targets: [{ nodeId: scope.id, versionId: scope.versionId }],
                    sourceLayoutType: source, targetLayoutType: target }, data);
            }, { title, okText: "确认同步" });
        });
    }

    function renderOverviewFormulaRow(body, tr, title, row, nodes, editable) {
        const hasOther = [...row.formulaGroups.values()].some(({ other }) => other.length);
        const otherRow = hasOther ? body.insertRow() : null;
        if (otherRow) {
            title.rowSpan = 2;
            markOverviewRow(otherRow, row.id, "other");
        }
        for (const scope of nodes) {
            const { desktop, mobile, other, different } = row.formulaGroups.get(scope.key);
            const pc = overviewCell(row, scope, desktop, "0", editable);
            const em = overviewCell(row, scope, mobile, "2", editable);
            if (different) {
                pc.classList.add("overview-outlier");
                em.classList.add("overview-outlier");
                pc.title = em.title = "PC 端与 EM端公式不一致";
                if (editable) {
                    addOverviewFormulaSync(pc, scope, formulaSyncDirections.pcToMobile, row);
                    addOverviewFormulaSync(em, scope, formulaSyncDirections.mobileToPc, row);
                }
            }
            tr.append(pc, em);
            if (otherRow) {
                const cell = overviewCell(row, scope, other, "other", editable);
                cell.colSpan = 2;
                otherRow.append(cell);
            }
        }
    }

    function addOverviewFormulaSync(cell, scope, { source, target }, row) {
        const data = overviewData;
        const fromPc = source === "0";
        const selectionKey = scope.key + "/" + source;
        const description = row ? row.title : "已选公式";
        const action = "将" + formulaPlatforms[source] + "的" + description + "同步到" + formulaPlatforms[target];
        const button = node("button", fromPc ? "→" : "←", "overview-platform-sync");
        button.type = "button";
        button.setAttribute("aria-label", action + " · " + (scope.name || "未命名节点")
            + " · " + scope.versionLabel + " · ID " + scope.id);
        cell.classList.add(fromPc ? "overview-platform-sync-pc" : "overview-platform-sync-em");
        cell.append(button);

        const sourceGroup = fromPc ? "desktop" : "mobile";
        const targetGroup = fromPc ? "mobile" : "desktop";
        const canCopy = !row || row.formulaGroups.get(scope.key)[sourceGroup].some(({ layoutId }) => layoutId);
        const hasTarget = Object.keys(scope.layoutIds || {}).some((key) => key.startsWith(target + "/"));
        if (!canCopy || !hasTarget) {
            button.disabled = true;
            button.title = canCopy ? formulaPlatforms[target] + "缺少节点自有模板" : formulaPlatforms[source] + "没有可同步的公式";
            return;
        }
        button.dataset.available = "";
        if (!row) button.dataset.selectionKey = selectionKey;
        button.title = "双击" + action;
        const canSync = () => !overviewLocked() && overviewData === data && overviewView === "formula";
        const activate = () => {
            if (button.disabled || !canSync()) return;
            const cells = row ? [{ rowId: row.id, scope }] : overviewSelectedCells(data)
                .filter((cell) => cell.scope.key === scope.key && cell.platforms.has(source));
            if (!cells.length) return;
            const sameNode = { nodes: [scope], rows: data.rows };
            const targets = formulaSyncTargets(sameNode, cells, source, target);
            const groups = cells.map(({ rowId }) => data.rows.formula.get(rowId).formulaGroups.get(scope.key));
            const existing = targets.filter(({ layoutId }) => groups.every((group) =>
                group[targetGroup].some((entry) => entry.layoutId === layoutId)));
            const candidates = existing.length === 1 ? existing : targets;
            if (!candidates.length) {
                notifyMutation("所选项没有可同步的公式或目标模板。", true);
                return;
            }
            const selectedIds = new Set(cells.map(({ rowId }) => rowId));
            // 一条公式可以同时写入多个目标字段。要求它的全部目标行都在本次来源内。
            if (groups.some((group) => group[sourceGroup].some(({ targetRows }) => targetRows.some((id) => !selectedIds.has(id))))) {
                notifyMutation("部分公式关联多个目标行。请在来源端勾选所有关联行，再双击该端的表头箭头。", true);
                return;
            }
            const sync = (layoutId) => {
                if (!canSync()) return;
                saveOverview("sync", { type: "formula", mode: "overwrite", sources: cells.map(overviewCellRef),
                    targets: [{ nodeId: scope.id, versionId: scope.versionId, layoutId }], sourceLayoutType: source }, data);
            };
            if (candidates.length === 1) {
                sync(candidates[0].layoutId);
                return;
            }
            OaonesPicker.open({
                key: "check-diff-formula-quick-sync", title: action + " · 选择目标模板", tree: false,
                allowEmpty: false, confirmText: "确认同步", rows: candidates,
                idOf: ({ layoutId }) => layoutId, textOf: ({ layout }) => layout,
                detailOf: ({ layoutId }) => "模板 ID " + layoutId,
                onConfirm: ({ ids: [layoutId] }) => sync(layoutId)
            });
        };
        button.addEventListener("dblclick", activate);
        button.addEventListener("click", (event) => {
            if (event.detail === 0) activate();
        });
    }

    function overviewDetailRow(name, label, columns) {
        const tr = node("tr", undefined, "overview-detail");
        const heading = node("th");
        heading.scope = "row";
        if (label) heading.append(node("small", label));
        heading.append(document.createTextNode(name));
        tr.append(heading);
        const counts = new Map();
        const signatures = columns.map((column) => {
            if (column === undefined) return undefined;
            const signature = JSON.stringify(column);
            counts.set(signature, (counts.get(signature) || 0) + 1);
            return signature;
        });
        const frequencies = [...counts.values()];
        const max = Math.max(...frequencies);
        // 不同值出现的次数一样（例如双节点对比）时，标出所有差异值。
        const tied = counts.size > 1 && frequencies.every((count) => count === max);
        columns.forEach((column, index) => {
            const cell = node("td", column === undefined ? "—" : column?.join("\n") ?? "未配置", column ? "" : "overview-missing");
            if (column !== undefined && (tied || counts.get(signatures[index]) < max)) {
                cell.classList.add("overview-outlier");
                cell.title = "此项配置有差异";
            }
            tr.append(cell);
        });
        return tr;
    }

    function overviewDetailRows(row, columns, includeStatus = true) {
        const configs = new Map();
        const scopes = new Set(columns.map(({ scope }) => scope.key));
        for (const [scope, entries] of row.cells) {
            if (!scopes.has(scope)) continue;
            for (const { label, attributes, platform } of entries) {
                const key = JSON.stringify([label, platform]);
                if (!configs.has(key)) configs.set(key, { label, platform, attributes: new Map() });
                const config = configs.get(key).attributes;
                for (const { key, name, display } of attributes) {
                    if (!config.has(key)) config.set(key, { name, values: new Map() });
                    const { values } = config.get(key);
                    if (!values.has(scope)) values.set(scope, []);
                    values.get(scope).push(display);
                }
            }
        }
        const rows = [];
        if (includeStatus) {
            const status = overviewDetailRow("字段状态", "", columns.map(({ scope, platform }) => {
                const { desktop, mobile } = row.platforms.get(scope.key);
                return [platform === "0" ? desktop : mobile];
            }));
            markOverviewRow(status, row.id, "status");
            rows.push(status);
        }
        for (const [configKey, { label, platform, attributes }] of configs) {
            let section = label;
            for (const [attribute, { name, values }] of attributes) {
                const detail = overviewDetailRow(name, section, columns.map(({ scope, platform: columnPlatform }) => {
                    if (platform && (platform === "2") !== (columnPlatform === "2")) return undefined;
                    return values.get(scope.key)?.sort() ?? null;
                }));
                markOverviewRow(detail, row.id, configKey, attribute);
                rows.push(detail);
                section = "";
            }
        }
        return rows;
    }

    function addOverviewDetails(body, title, row, columns, { fields, grid, render }) {
        const open = fields.has(row.id);
        const button = node("button", open ? "收起详细" : "查看详细", "link overview-detail-toggle");
        button.type = "button";
        button.setAttribute("aria-expanded", String(open));
        button.setAttribute("aria-label", button.textContent + "「" + row.title + "」");
        title.append(button);
        button.addEventListener("click", () => {
            if (fields.has(row.id)) fields.delete(row.id);
            else fields.add(row.id);
            const focused = document.activeElement === button;
            const key = button.closest("tr").dataset.rowKey;
            render();
            if (focused) {
                const rows = grid.querySelectorAll("tr[data-overview-id]");
                Array.from(rows).find((tr) => tr.dataset.rowKey === key)
                    ?.querySelector(".overview-detail-toggle")?.focus({ preventScroll: true });
            }
        });
        if (open) body.append(...overviewDetailRows(row, columns));
    }

    function markOverviewRow(tr, id, ...detail) {
        tr.dataset.rowKey = JSON.stringify([id, ...detail]);
        tr.dataset.overviewId = id;
    }

    function appendOverviewRow(body, row, nodes, fieldColumns, { view, editable, details, rowChoice }) {
        const tr = body.insertRow();
        markOverviewRow(tr, row.id);
        const title = node("th", row.title);
        title.scope = "row";
        if (rowChoice) title.prepend(rowChoice(row));
        if (row.changed) title.append(node("span", "差异", "diff-label diff-update"));
        tr.append(title);
        if (view === "formula") renderOverviewFormulaRow(body, tr, title, row, nodes, editable);
        else if (view === "field") {
            renderOverviewFieldRow(tr, row, fieldColumns, editable);
            if (row.cells.size || row.changed) addOverviewDetails(body, title, row, fieldColumns, details);
        } else for (const scope of nodes) tr.append(overviewCell(row, scope, undefined, "", editable));
    }

    function overviewTreeNode(row, { name, columns }) {
        const section = node("section", undefined, "overview-field-node");
        const table = node("table", undefined, "grid overview-table overview-field");
        table.setAttribute("aria-label", row.title + " · " + name);
        const header = table.createTHead().insertRow();
        const attribute = node("th", "属性");
        attribute.scope = "col";
        header.append(attribute);
        for (const { scope, platform } of columns) {
            const title = node("th", scope.versionLabel + " " + formulaPlatforms[platform]);
            title.scope = "col";
            title.append(node("small", [scope.name !== name && scope.name, "ID " + scope.id].filter(Boolean).join(" · ")));
            header.append(title);
        }
        const body = table.createTBody();
        const status = body.insertRow();
        const title = node("th", "字段状态");
        title.scope = "row";
        status.append(title);
        renderOverviewFieldRow(status, row, columns);
        body.append(...overviewDetailRows(row, columns, false));
        section.append(node("h3", name), table);
        return section;
    }

    function renderOverviewFieldTree(grid, rows, groups, emptyMessage) {
        const tree = node("div", undefined, "overview-field-tree");
        const { openTreeFields } = overviewData;
        for (const row of rows) {
            const branch = node("details", undefined, "overview-field-branch");
            const summary = node("summary", row.title);
            if (row.changed) summary.append(node("span", "差异", "diff-label diff-update"));
            branch.append(summary);
            const showNodes = () => branch.append(...groups.map((group) => overviewTreeNode(row, group)));
            if (openTreeFields.has(row.id)) {
                branch.open = true;
                showNodes();
            }
            branch.addEventListener("toggle", () => {
                if (!branch.isConnected) return;
                if (branch.open) {
                    openTreeFields.add(row.id);
                    if (branch.children.length === 1) showNodes();
                } else {
                    openTreeFields.delete(row.id);
                    for (const section of Array.from(branch.children).slice(1)) section.remove();
                }
                updateOverviewSyncControls();
            });
            tree.append(branch);
        }
        if (!rows.length) tree.append(node("p", emptyMessage, "diff-help"));
        grid.replaceChildren(tree);
    }

    const overviewSearchIndex = new WeakMap();
    function matchesOverviewSearch(row, query) {
        if (!query) return true;
        if (!overviewSearchIndex.has(row)) {
            const text = [row.title, row.id];
            for (const { desktop, mobile, desktopRow, mobileRow } of row.platforms?.values() || []) {
                text.push("pc 端 电脑端 " + desktop + " 布局行 " + desktopRow + " em端 em 端 " + mobile + " 布局行 " + mobileRow);
            }
            for (const entries of row.cells.values()) {
                for (const entry of entries) text.push([entry.label, ownValue(formulaPlatforms, entry.platform),
                    entry.displayText, entry.text, entry.source?.status].join(" "));
            }
            overviewSearchIndex.set(row, text.join("\n").toLowerCase());
        }
        return overviewSearchIndex.get(row).includes(query);
    }

    function matchesFieldStatus(row, filter) {
        if (!filter) return true;
        for (const { desktop, mobile, platformChanged } of row.platforms.values()) {
            if (filter === "different") {
                if (platformChanged) return true;
            } else if ([desktop, mobile].some((status) => filter === "hidden"
                    ? /隐藏|不显示/.test(status) : status.startsWith(filter))) return true;
        }
        return false;
    }

    const scriptPlatforms = { 0: "PC 端", 2: "EM 端" };
    const scriptPlatformKeys = Object.keys(scriptPlatforms);
    const scriptNumberLimit = 200;
    let scriptSourceId = 0;

    function scriptOf(scope, platform) {
        return fieldPlatformLayout(scope, platform)?.script;
    }

    function scriptTargetUnavailable(source, target) {
        if (!target) return "无可用布局";
        if (target.error) return target.error;
        if (target.inherited) return "继承模板";
        if (!target.layoutId) return "无可用布局";
        if (target.formKey !== source.formKey) return "表单不同";
        return target.text === source.text ? "代码一致" : "";
    }

    function previewScriptSync(data, source, sourceLayoutType, targets) {
        if (overviewLocked() || data !== overviewData || overviewView !== "script") return;
        closeScriptMatches();
        const ref = ({ id, versionId }) => ({ nodeId: id, versionId });
        const layouts = targets.map(({ scope, layoutType }) => ({
            ...scope, layoutType, layoutId: scriptOf(scope, layoutType).layoutId, platform: scriptPlatforms[layoutType]
        }));
        previewOverviewSync(data, {
            type: "script", mode: "overwrite", sourceLayoutType,
            sources: [ref(source)],
            targets: layouts.map((layout) => ({ ...ref(layout), layoutType: layout.layoutType, layoutId: layout.layoutId }))
        }, [{ scope: source }], layouts);
    }

    function chooseScriptTargets(data, source, platform) {
        if (overviewLocked() || data !== overviewData || overviewView !== "script") return;
        closeScriptMatches();
        const modal = byId("script-targets");
        const search = byId("script-targets-search");
        const unconfigured = byId("script-targets-unconfigured");
        const bulk = byId("script-targets-all");
        const body = byId("script-targets-rows");
        const preview = byId("script-targets-preview");
        const columns = Object.keys(scriptPlatforms).map((layoutType) => ({
            layoutType, input: byId("script-targets-all-" + layoutType)
        }));
        const block = scriptOf(source, platform);
        const label = ({ name, id, versionLabel }) => (name || "未命名节点") + " · " + versionLabel + " · ID " + id;
        byId("script-targets-source").textContent = "来源 " + label(source) + " · " + scriptPlatforms[platform];
        search.value = "";
        unconfigured.checked = false;
        body.replaceChildren();
        const rows = [];
        for (const scope of data.nodes) {
            if (scope.key === source.key) continue;
            const candidates = columns.map(({ layoutType }) => {
                const target = scriptOf(scope, layoutType);
                return { layoutType, configured: Boolean(target?.text), unavailable: scriptTargetUnavailable(block, target) };
            });
            if (candidates.every(({ unavailable }) => unavailable)) continue;
            const row = body.insertRow();
            const title = label(scope);
            const heading = node("th", title);
            heading.scope = "row";
            row.append(heading);
            const choices = candidates.map(({ layoutType, configured, unavailable }) => {
                const input = node("input");
                input.type = "checkbox";
                input.setAttribute("aria-label", title + " · " + scriptPlatforms[layoutType]);
                const status = node("span");
                const option = node("label");
                option.append(input, document.createTextNode(" "), status);
                row.insertCell().append(option);
                return { input, status, scope, layoutType, configured, unavailable };
            });
            rows.push({ row, title: title.toLowerCase(), choices });
        }
        const empty = body.insertRow();
        const message = empty.insertCell();
        message.colSpan = 3;
        const choices = rows.flatMap((row) => row.choices);
        let visibleChoices = [];
        const visibleColumn = (layoutType) => visibleChoices.filter((choice) => choice.layoutType === layoutType);
        const isChecked = ({ input }) => input.checked;
        const refreshControls = () => {
            const selectedCount = choices.filter(isChecked).length;
            preview.disabled = !selectedCount;
            preview.textContent = selectedCount ? "预览同步（" + selectedCount + "）" : "预览同步";
            bulk.disabled = !visibleChoices.length;
            bulk.textContent = !bulk.disabled && visibleChoices.every(isChecked) ? "取消全选" : "一键全选";
            for (const { layoutType, input } of columns) {
                const visible = visibleColumn(layoutType);
                const checkedCount = visible.filter(isChecked).length;
                input.disabled = !visible.length;
                input.checked = checkedCount > 0 && checkedCount === visible.length;
                input.indeterminate = checkedCount > 0 && !input.checked;
            }
        };
        const applyFilters = () => {
            const query = search.value.trim().toLowerCase();
            const onlyUnconfigured = unconfigured.checked;
            const configuredStatus = onlyUnconfigured ? "已配置" : "将覆盖";
            visibleChoices = [];
            for (const { row, title, choices } of rows) {
                for (const { input, status, configured, unavailable } of choices) {
                    input.disabled = Boolean(unavailable) || (onlyUnconfigured && configured);
                    if (input.disabled) input.checked = false;
                    status.textContent = unavailable || (configured ? configuredStatus : "未配置");
                }
                const available = choices.filter(({ input }) => !input.disabled);
                row.hidden = !title.includes(query) || !available.length;
                if (!row.hidden) visibleChoices.push(...available);
            }
            empty.hidden = visibleChoices.length > 0;
            message.textContent = onlyUnconfigured ? "没有匹配的未配置目标。" : "没有匹配的目标节点。";
            refreshControls();
        };
        const batchSelect = (targets, checked) => {
            for (const { input } of targets) input.checked = checked;
            refreshControls();
        };
        body.onchange = refreshControls;
        search.oninput = applyFilters;
        unconfigured.onchange = applyFilters;
        bulk.onclick = () => batchSelect(visibleChoices, !visibleChoices.every(isChecked));
        for (const { layoutType, input } of columns) {
            input.onchange = () => batchSelect(visibleColumn(layoutType), input.checked);
        }
        preview.onclick = () => {
            const selected = choices.filter(isChecked).map(({ scope, layoutType }) => ({ scope, layoutType }));
            if (!selected.length) return;
            OaonesModal.close(modal);
            previewScriptSync(data, source, platform, selected);
        };
        applyFilters();
        OaonesModal.open(modal);
    }

    function scriptSourcePanes(blocks, platforms) {
        const sources = blocks.map((block) => block?.text?.replace(/\r\n?|[\u2028\u2029]/g, "\n") || "");
        const lineCounts = sources.map((text) => text ? text.split("\n").length : 0);
        const maxLines = Math.max(...lineCounts, 1);
        const panes = sources.map((text, i) => {
            const pane = node("div", undefined, "script-source");
            pane.tabIndex = 0;
            pane.setAttribute("role", "region");
            pane.setAttribute("aria-label", scriptPlatforms[platforms[i]] + " JS 源码");
            pane.style.setProperty("--script-lines", maxLines);
            if (text) {
                const numbers = Array.from({ length: lineCounts[i] }, (_, index) => index + 1).join("\n");
                const gutter = node("span", numbers, "script-line-numbers");
                gutter.setAttribute("aria-hidden", "true");
                pane.append(gutter, node("code", text));
            } else {
                pane.append(node("span", blocks[i]?.error || (blocks[i] ? "未配置" : "无可用布局"), "script-source-empty"));
            }
            return pane;
        });
        const positions = [0, 0];
        panes.forEach((pane, i) => {
            pane.addEventListener("scroll", () => {
                if (pane.scrollTop === positions[i]) return;
                const other = panes[1 - i];
                positions[i] = pane.scrollTop;
                other.scrollTop = pane.scrollTop;
                positions[1 - i] = other.scrollTop;
            });
        });
        return panes;
    }

    function addScriptViewer(row, heading, blocks) {
        const button = node("button", "查看代码", "link overview-script-open");
        button.type = "button";
        button.setAttribute("aria-expanded", "false");
        const detail = node("tr");
        detail.hidden = true;
        button.addEventListener("click", () => {
            if (!detail.cells.length) {
                detail.id = "script-source-" + ++scriptSourceId;
                detail.insertCell();
                for (const pane of scriptSourcePanes(blocks, scriptPlatformKeys)) detail.insertCell().append(pane);
                row.after(detail);
                button.setAttribute("aria-controls", detail.id);
            }
            detail.hidden = !detail.hidden;
            button.setAttribute("aria-expanded", String(!detail.hidden));
            button.textContent = detail.hidden ? "查看代码" : "收起代码";
        });
        heading.append(button);
    }

    function indexScripts(nodes) {
        const variants = new Map();
        const writable = new Map();
        for (const platform of scriptPlatformKeys) {
            for (const scope of nodes) {
                const block = scriptOf(scope, platform);
                if (!block || block.error) continue;
                const { text, formKey } = block;
                if (text && !variants.has(text)) variants.set(text, variants.size + 1);
                if (!block.layoutId || block.inherited) continue;
                if (!writable.has(formKey)) writable.set(formKey, { total: 0, byText: new Map() });
                const stats = writable.get(formKey);
                stats.total++;
                stats.byText.set(text, (stats.byText.get(text) || 0) + 1);
            }
        }
        return { variants, writable };
    }

    function scriptRows(scopes) {
        const stats = scriptPlatformKeys.map((platform) => {
            const counts = new Map();
            for (const scope of scopes) {
                const block = scriptOf(scope, platform);
                if (!block || block.error) continue;
                const { text } = block;
                counts.set(text, (counts.get(text) || 0) + 1);
            }
            const max = Math.max(0, ...counts.values());
            const tied = counts.size > 1 && [...counts.values()].filter((count) => count === max).length > 1;
            return (text) => tied || counts.get(text) < max;
        });
        return scopes.map((scope) => {
            const blocks = scriptPlatformKeys.map((platform) => scriptOf(scope, platform));
            const mismatch = blocks.every((block) => block && !block.error) && blocks[0].text !== blocks[1].text;
            const differences = blocks.map((block, i) => !block || block.error || mismatch || stats[i](block.text));
            return { scope, blocks, differences, mismatch };
        });
    }

    function scriptNumberLabel(text, variants) {
        if (!text) return "未配置";
        const number = variants.get(text);
        return number <= scriptNumberLimit ? "代码 " + number : "未编号";
    }

    function closeScriptMatches() {
        for (const dialog of [...app.querySelectorAll(".overview-script-dialog[open]")].reverse()) {
            dialog.close();
            dialog.remove();
        }
    }

    function openScriptMatches(data, index, source, platform, same, trigger) {
        if (data !== overviewData || overviewView !== "script") return;
        const { text } = scriptOf(source, platform);
        const matches = data.nodes.filter((scope) => {
            const block = scriptOf(scope, platform);
            return scope.key !== source.key && block && !block.error && (block.text === text) === same;
        });
        const rows = scriptRows(matches);
        const label = same ? "相同" : "不同";
        const depth = app.querySelectorAll(".overview-script-dialog[open]").length + 1;
        const dialog = node("dialog", undefined, "overview-script-dialog");
        const title = node("h2", "JS 代码" + label + "的节点");
        title.id = "overview-script-matches-" + depth;
        dialog.setAttribute("aria-labelledby", title.id);
        const header = node("header", undefined, "diff-report-heading");
        const close = node("button", "关闭", "btn secondary small");
        close.type = "button";
        close.autofocus = true;
        header.append(title, close);
        const summary = node("p", [source.name || "未命名节点", source.versionLabel, "ID " + source.id, scriptPlatforms[platform],
            scriptNumberLabel(text, index.variants), matches.length + " 个其他节点"].join(" · "), "diff-result-feedback");
        const grid = node("div", undefined, "diff-overview-grid");
        grid.tabIndex = 0;
        grid.setAttribute("role", "region");
        grid.setAttribute("aria-label", "JS 代码" + label + "的节点表格");
        const pagination = node("div", undefined, "pager");
        const render = () => {
            grid.replaceChildren(scriptTable(data, index, pager.apply(rows), "没有找到同端 JS 代码" + label + "的其他节点。"));
            grid.scrollTop = 0;
            pager.render();
        };
        const pager = OaonesTable.pager({ key: "checkdiff-script-matches-" + depth, el: pagination, size: 50, onChange: render });
        pager.reset();
        render();
        pagination.hidden = !rows.length;
        dialog.append(header, summary, grid, pagination);
        const dismiss = () => {
            dialog.close();
            dialog.remove();
            trigger.focus({ preventScroll: true });
        };
        close.addEventListener("click", dismiss);
        dialog.addEventListener("cancel", (event) => {
            event.preventDefault();
            dismiss();
        });
        dialog.addEventListener("keydown", (event) => {
            if (event.key === "Escape") event.stopPropagation();
        });
        app.append(dialog);
        dialog.showModal();
    }

    function scriptTable(data, index, rows, emptyMessage) {
        const { variants, writable } = index;
        const table = node("table", undefined, "grid diff-permissions overview-table overview-scripts");
        table.setAttribute("aria-label", "各节点 JS 代码块");
        table.createTHead().insertRow().append(node("th", "流程节点"), node("th", "PC 端"), node("th", "EM 端"));
        const body = table.createTBody();
        for (const { scope, blocks, differences, mismatch } of rows) {
            const tr = body.insertRow();
            const head = node("th", scope.name || "未命名节点");
            head.scope = "row";
            head.append(node("small", scope.versionLabel + " · ID " + scope.id));
            if (mismatch) head.append(node("strong", "PC 与 EM 不一致"));
            if (blocks.some((block) => block?.text && !block.error)) addScriptViewer(tr, head, blocks);
            tr.append(head);
            blocks.forEach((block, i) => {
                const td = tr.insertCell();
                if (differences[i]) td.classList.add("overview-outlier");
                if (!block || block.error) {
                    td.textContent = block?.error || "无可用布局";
                    return;
                }
                const meta = node("div", undefined, "overview-script-meta");
                const platform = scriptPlatformKeys[i];
                const label = node("span");
                label.append(node("span", scriptNumberLabel(block.text, variants), block.text ? "overview-script-number" : ""));
                if (block.text) label.append(" · " + block.text.length + " 字符");
                if (block.inherited) label.append(" · 继承模板");
                meta.append(label);
                const comparisons = node("div", undefined, "overview-script-actions");
                for (const [same, action] of [[true, "查看相同节点"], [false, "查看不同节点"]]) {
                    const button = node("button", action, "link");
                    button.type = "button";
                    button.dataset.scriptMatch = same ? "same" : "different";
                    button.setAttribute("aria-haspopup", "dialog");
                    button.setAttribute("aria-label", scope.name + " · " + scope.versionLabel + " · " + scriptPlatforms[platform] + " · " + action);
                    button.addEventListener("click", () => openScriptMatches(data, index, scope, platform, same, button));
                    comparisons.append(button);
                }
                td.append(meta, comparisons);
                if (!block.text) return;
                const ownTarget = !scriptTargetUnavailable(block, blocks[1 - i]);
                const quickSync = i === 0 && ownTarget;
                if (quickSync) {
                    const button = node("button", "同步到 EM 端 →", "link");
                    button.type = "button";
                    button.dataset.syncScript = "pc-to-em";
                    button.disabled = overviewLocked();
                    button.addEventListener("click", () => previewScriptSync(data, scope, "0", [{ scope, layoutType: "2" }]));
                    meta.append(button);
                }
                const targets = writable.get(block.formKey);
                if (targets && targets.total - (targets.byText.get(block.text) || 0) > Number(ownTarget)) {
                    const button = node("button", "同步到其他节点", "link");
                    button.type = "button";
                    button.disabled = overviewLocked();
                    button.dataset.syncScript = platform;
                    button.setAttribute("aria-label", scope.name + " " + scriptPlatforms[platform] + " JS 同步到其他节点");
                    button.addEventListener("click", () => chooseScriptTargets(data, scope, platform));
                    meta.append(button);
                } else if (!quickSync) {
                    meta.append(node("small", "无可同步的目标"));
                }
            });
        }
        if (!rows.length) {
            const td = body.insertRow().insertCell();
            td.colSpan = 3;
            td.textContent = emptyMessage;
        }
        return table;
    }

    function renderScripts(data, query, changed) {
        const index = indexScripts(data.nodes);
        const rows = scriptRows(data.selected);
        const filtered = rows.filter(({ scope, blocks, differences }) => (!changed || differences.some(Boolean))
            && (!query || [scope.name, scope.id, scope.versionLabel, ...blocks.map((block) => block?.text)]
                .some((value) => value?.toLowerCase().includes(query))));
        overviewFilterClear.hidden = !query && !changed;
        byId("overview-info").textContent = "显示 " + filtered.length + " / " + rows.length + " 个节点 · "
            + index.variants.size + " 种 JS 代码 · 相同编号表示代码一致。"
            + (index.variants.size > scriptNumberLimit ? "前 " + scriptNumberLimit + " 种代码已编号。" : "")
            + "高亮显示两端不一致、同端少数配置或布局异常。";
        overviewPager.resetIfChanged(JSON.stringify([requestedNodes, data.selected.map(({ key }) => key), "script", query, changed]));
        const emptyMessage = changed && !query ? "所选节点的 JS 代码块一致。" : "没有匹配的流程节点。";
        byId("overview-grid").replaceChildren(scriptTable(data, index, overviewPager.apply(filtered), emptyMessage));
        overviewPager.render();
        updateOverviewSyncControls();
    }

    function renderOverview(preserveScroll, previous) {
        if (!overviewData) return;
        const showCells = overviewView === "cells";
        for (const button of byId("overview-views").querySelectorAll("button")) {
            button.setAttribute("aria-pressed", String(button.dataset.view === overviewView));
        }
        byId("overview-cell-preview").hidden = !showCells;
        for (const id of ["overview-review-controls", "overview-info", "overview-sync-tools", "overview-grid", "overview-pager"]) {
            byId(id).hidden = showCells;
        }
        if (showCells) {
            showOverviewCellPreview(overviewData);
            return;
        }
        const { selected: nodes, rows, warnings } = overviewData;
        const list = rows[overviewView];
        const query = overviewSearch.value.trim().toLowerCase();
        const changed = overviewChanged.checked;
        const scripts = overviewView === "script";
        overviewSearch.placeholder = scripts ? "搜索节点、ID 或 JS 代码" : "搜索字段名、ID 或配置";
        overviewSearch.setAttribute("aria-label", overviewSearch.placeholder);
        overviewStatus.hidden = overviewView !== "field";
        overviewFieldViews.hidden = overviewView !== "field";
        byId("overview-sync-tools").hidden = scripts;
        if (scripts) {
            renderScripts(overviewData, query, changed);
            return;
        }
        const status = overviewStatus.hidden ? "" : overviewStatus.value;
        const hasFilters = Boolean(query || changed || status);
        const filtered = Array.from(list.values()).filter((row) => (!changed || row.changed)
            && matchesFieldStatus(row, status) && matchesOverviewSearch(row, query));
        const changedCount = filtered.filter((row) => row.changed).length;
        overviewFilterClear.hidden = !hasFilters;
        const count = hasFilters ? "匹配 " + filtered.length + " / " + list.size + " 行" : "共 " + list.size + " 行";
        byId("overview-info").textContent = count + " · " + changedCount + " 行有差异"
            + (overviewView === "sql" ? " · PC 和 EM 共用字段属性 SQL。" : "")
            + (warnings ? " · 有 " + warnings + " 条配置解析提示，结果可能不完整" : "");
        overviewPager.resetIfChanged(JSON.stringify([requestedNodes, nodes.map((scope) => scope.key), overviewView, query, changed, status]));
        const total = overviewPager.total();
        const visible = overviewPager.apply(filtered);
        const fieldView = overviewView === "field";
        for (const button of overviewFieldViews.querySelectorAll("button")) {
            button.setAttribute("aria-pressed", String(button.dataset.fieldView === overviewFieldView));
        }
        const grid = byId("overview-grid");
        const emptyMessage = !list.size ? "所选节点没有可查看的" + overviewViews[overviewView] + "。"
            : query || status ? "没有找到匹配的记录。可调整搜索词或清除筛选。"
                : "所选节点的当前配置没有差异。清除筛选即可查看全部记录。";
        const fieldGroups = fieldView ? overviewFieldGroups(overviewData) : [];
        if (fieldView && overviewFieldView === "tree") {
            renderOverviewFieldTree(grid, visible, fieldGroups, emptyMessage);
            if (preserveScroll !== true) grid.scrollTop = 0;
            if (!previous || total !== overviewPager.total()) overviewPager.render();
            updateOverviewSyncControls();
            return;
        }

        const options = {
            view: overviewView, editable: true, emptyMessage,
            details: { fields: overviewData.openFields, grid, render: () => renderOverview(true) }
        };
        const table = overviewTable(nodes, list, visible, fieldGroups, options);
        if (preserveScroll === true) {
            const signature = (row) => row && JSON.stringify([row.title, row.changed, [...row.cells], [...(row.platforms || [])]]);
            const changedRow = ({ dataset: { overviewId } }) => previous && overviewId !== undefined
                && signature(previous.get(overviewId)) !== signature(list.get(overviewId));
            const departingRows = new Map();
            const fieldColumns = fieldGroups.flatMap(({ columns }) => columns);
            patchGrid(grid, table, {
                flash: Boolean(previous),
                inserted: (row) => { if (changedRow(row)) highlightSync(row); },
                departing: (row) => {
                    if (!changedRow(row)) return;
                    const id = row.dataset.overviewId;
                    const entry = list.get(id);
                    if (!entry) return null;
                    if (!departingRows.has(id)) {
                        const pending = node("tbody");
                        appendOverviewRow(pending, entry, nodes, fieldColumns, options);
                        departingRows.set(id, new Map(Array.from(pending.rows, (draft) => [draft.dataset.rowKey, draft])));
                    }
                    return departingRows.get(id).get(row.dataset.rowKey) || null;
                }
            });
        } else {
            patchGrid(grid, table);
            grid.scrollTop = 0;
        }
        if (!previous || total !== overviewPager.total()) overviewPager.render();
        updateOverviewSyncControls();
    }

    function overviewTable(nodes, list, visible, fieldGroups, options) {
        const { view, editable } = options;
        const formulaView = view === "formula";
        const fieldView = view === "field";
        const fieldColumns = fieldGroups.flatMap(({ columns }) => columns);
        const splitPlatforms = formulaView || fieldView;
        const columnSpans = fieldView ? fieldGroups.map(({ columns }) => columns.length)
            : nodes.map(() => formulaView ? 2 : 1);
        const table = node("table", undefined, "grid diff-permissions overview-table overview-" + view
            + (splitPlatforms ? " overview-platforms" : ""));
        table.dataset.gridKey = JSON.stringify([view, editable,
            fieldView ? fieldGroups.map(({ scopes }) => scopes.map(({ key }) => key)) : nodes.map(({ key }) => key)]);
        table.setAttribute("aria-label", overviewViews[view]);
        if (splitPlatforms) {
            table.append(node("colgroup"));
            for (const span of columnSpans) {
                const group = node("colgroup");
                group.span = span;
                table.append(group);
            }
        }
        const header = table.createTHead().insertRow();
        header.dataset.rowKey = "nodes";
        const heading = node("th", formulaView ? "目标字段 / 坐标" : "字段");
        heading.scope = "col";
        if (splitPlatforms) heading.rowSpan = 2;
        header.append(heading);
        const platforms = splitPlatforms ? table.tHead.insertRow() : null;
        if (platforms) platforms.dataset.rowKey = "platforms";
        if (fieldView) {
            const choices = editable ? new Map(nodes.map((scope) => [scope.key, overviewNodeFieldCells(scope, list)])) : null;
            for (const group of fieldGroups) {
                const column = overviewFieldGroupHeader(group, list, choices);
                column.colSpan = group.columns.length;
                column.scope = "colgroup";
                header.append(column);
                for (const { scope, platform } of group.columns) {
                    platforms.append(overviewPlatformHeader(scope, platform, choices?.get(scope.key), true, group.scopes.length > 1));
                }
            }
        } else {
            for (const scope of nodes) {
                const platformCells = formulaView && editable ? overviewNodeFormulaCells(scope, list) : null;
                const column = overviewNodeHeader(scope, list, platformCells, editable);
                if (formulaView) {
                    column.colSpan = 2;
                    column.scope = "colgroup";
                    for (const platform of ["0", "2"]) platforms.append(overviewPlatformHeader(scope, platform, platformCells, false));
                }
                header.append(column);
            }
        }
        const body = table.createTBody();
        for (const row of visible) appendOverviewRow(body, row, nodes, fieldColumns, options);
        if (!visible.length) {
            const row = body.insertRow();
            row.dataset.rowKey = "empty";
            const empty = row.insertCell();
            empty.colSpan = columnSpans.reduce((total, span) => total + span, 1);
            empty.textContent = options.emptyMessage || (list.size ? "没有符合筛选条件的记录。"
                : "所选节点没有可展示的" + overviewViews[view] + "。");
        }
        return table;
    }

    function renderExportPreview(key, view, preserveScroll = false) {
        if (!exportPreviews.has(view)) exportPreviews.set(view, collectExportPreview(view));
        const { nodes, list, snapshots } = exportPreviews.get(view);
        const fieldGroups = view === "field" ? overviewFieldGroups({ snapshots, nodes, selected: nodes }) : [];
        const changed = previewChanged.checked;
        const query = resultSearch.value.trim().toLowerCase();
        const rows = Array.from(list.values()).filter((row) => (!changed || row.changed) && matchesOverviewSearch(row, query));
        const pager = pagers[key];
        pager.resetIfChanged(JSON.stringify([reportNumber, "table", changed, query]));
        const grid = byId(key + "-overview");
        patchGrid(grid, overviewTable(nodes, list, pager.apply(rows), fieldGroups, {
            view, editable: false,
            rowChoice: (row) => resultDeleteChoice(row.reportSources || [], row.title),
            emptyMessage: !list.size ? "当前报告没有可预览的" + overviewViews[view] + "。"
                : changed && !query ? "没有差异，取消“仅显示差异”可查看全部记录。" : undefined,
            details: { fields: openExportFields, grid, render: () => renderExportPreview(key, view, true) }
        }));
        if (!preserveScroll) {
            grid.scrollTop = 0;
            pager.render();
        }
        updateResultDeleteControls();
        return { total: list.size, matched: rows.length, sourceRows: rows.flatMap((row) => [...(row.reportSources || [])]) };
    }

    function renderPermissionPreview(syncRows, previous, query) {
        const container = byId("props-overview");
        const { table, total, items } = permissionTable(Boolean(previous), query);
        if (!total) {
            container.replaceChildren(node("p", "没有可预览的字段，其他配置请查看字段树。", "diff-help"));
            return { total, matched: 0 };
        }
        for (const item of items) syncRows.push(item);
        const rowsByKey = (grid) => new Map(Array.from(grid.tBodies?.[0]?.rows || [], (row) => [row.dataset.rowKey, row]));
        const before = previous ? rowsByKey(previous) : new Map();
        const after = rowsByKey(table);
        for (const row of after.values()) {
            if (row.dataset.filtered === "true") row.remove();
        }
        const matched = table.tBodies[0].rows.length;
        if (!matched) {
            const empty = table.tBodies[0].insertRow();
            empty.dataset.rowKey = "empty";
            const cell = empty.appendChild(node("th", query ? "没有符合筛选条件的字段。" : "没有权限差异的字段。"));
            cell.colSpan = table.tHead.rows[0].cells.length;
        }
        const signature = (row) => row && Array.from(row.cells, gridValue).join("\n");
        const changed = (row) => signature(before.get(row.dataset.rowKey)) !== signature(after.get(row.dataset.rowKey));
        patchGrid(container, table, {
            flash: Boolean(previous),
            inserted: (row) => { if (previous && changed(row)) highlightSync(row); },
            departing: (row) => {
                if (!previous || !changed(row)) return;
                return after.get(row.dataset.rowKey) || null;
            }
        });
        if (!previous) container.scrollTop = 0;
        return { total, matched };
    }

    function permissionTable(includeFiltered, query = "") {
        const info = report.baseInfo;
        const sides = info.compareMode === "同版本自检" ? ["base"] : ["base", "target"];
        const onlyChanged = sides.length === 2 && previewChanged.checked;
        const scopeOf = (row) => info.baseNodeId ? "selected" : row.nodeId || row.nodeName || "";
        // 有节点字段时排除流程级字典列，保留没有字段记录的节点。
        const useNodes = report.propDiffList.some((row) => row.type === "field" && scopeOf(row));
        const scopes = new Map();
        for (const row of [...report.propDiffList, ...report.htmlDiffList]) {
            const scope = scopeOf(row);
            if (Boolean(scope) === useNodes && !scopes.has(scope)) scopes.set(scope, row);
        }
        const fields = new Map();
        // 从完整报告取权限，其他属性的筛选、分页和变化不会抹掉一致的权限记录。
        for (const group of propertyGroups) {
            if (!group.id) continue;
            for (const row of group.rows) {
                if (row.type !== "field") continue;
                const scope = scopeOf(row);
                if (!scopes.has(scope)) continue;
                if (!fields.has(group)) fields.set(group, new Map());
                const byScope = fields.get(group);
                if (!byScope.has(scope)) byScope.set(scope, {});
                const permissions = byScope.get(scope);
                const { table } = fieldConfig(String(row.itemId));
                for (const side of sides) {
                    const source = permissionSource(table, row[side + "Value"]);
                    if (source && (!permissions[side] || source.priority > permissions[side].priority)) permissions[side] = source;
                }
            }
        }
        if (!fields.size) return { total: 0 };
        const table = node("table", undefined, "grid diff-permissions");
        table.dataset.gridKey = JSON.stringify([...scopes.keys(), ...sides]);
        table.setAttribute("aria-label", onlyChanged ? "有差异的字段权限" : "全部字段权限");
        const header = table.createTHead().insertRow();
        header.dataset.rowKey = "nodes";
        header.append(node("th", "字段"));
        for (const row of scopes.values()) {
            for (const side of sides) header.append(node("th", propertyHeading(row, side)));
        }
        for (const cell of header.cells) cell.scope = "col";
        const body = table.createTBody();
        const items = [];
        for (const [group, byScope] of fields) {
            const syncRows = group.rows.filter((row) => row.type === "field");
            const permissionsByScope = Array.from(scopes.keys(), (scope) => {
                const permissions = byScope.get(scope);
                const states = sides.map((side) => permissions?.[side]?.status || "不显示（无）");
                return { states, changed: states.length === 2 && states[0] !== states[1] };
            });
            const changed = permissionsByScope.some((permission) => permission.changed);
            const matches = !query || syncRows.some((row) => matchesResultSearch(row, query, group))
                || permissionsByScope.some(({ states }) => states.some((state) => state.toLowerCase().includes(query)));
            const visible = matches && (!onlyChanged || changed);
            if (!visible && !includeFiltered) continue;
            const tr = body.insertRow();
            tr.dataset.rowKey = group.id;
            tr.dataset.filtered = String(!visible);
            const name = node("th", group.title);
            name.scope = "row";
            if (visible) {
                for (const row of syncRows) items.push(row);
            }
            name.prepend(resultSyncChoice(syncRows, group.title), resultDeleteChoice(syncRows, group.title));
            tr.append(name);
            for (const { states, changed } of permissionsByScope) {
                states.forEach((state, i) => tr.append(node("td", state, changed ? (i ? "diff-add" : "diff-delete") : "")));
            }
        }
        return { table, total: fields.size, items };
    }

    const nodeRules = {
        nodename: ["节点名称", "流程图和办理记录中的节点名称可能改变。"],
        nodetitle: ["节点标题", "办理人看到的节点标题可能改变。"],
        nodetype: ["节点类型", "节点可执行的操作及提交后的处理方式可能改变。", { 0: "创建", 1: "批准", 2: "提交", 3: "归档" }],
        nodeorder: ["节点顺序", "节点在列表中的排列位置可能改变。"],
        isreject: ["退回权限", "影响办理人能否将流程退回。", ["不允许退回", "允许退回"]],
        totalgroups: ["操作者组数", "可参与此节点办理的人员范围可能改变。"],
        condition: ["出口条件", "相同表单数据可能进入不同的后续节点。"],
        conditioncn: ["条件说明", "出口条件的文字说明发生变化，需核对实际判断条件。"],
        destnodeid: ["目标节点", "满足该出口条件时，流程可能转交给不同节点。"],
        layoutname: ["布局名称", "选择模板时显示的布局名称可能改变。"],
        isactive: ["启用状态", "影响该配置是否生效。", ["停用", "启用"]],
        design: ["表单设计", "表格布局、字段位置或样式可能改变。"]
    };
    const layoutRules = {
        type: ["布局类型", "影响布局在哪种场景下使用。", layoutTypes],
        viewtype: ["视图类型", "影响布局应用的表单视图。", layoutViews]
    };
    const fieldReferences = {
        fieldid: "关联字段", destfield: "目标字段", sourcefieldid: "来源字段", srcfieldid: "来源字段",
        destfieldid: "目标字段", targetfieldid: "目标字段", childfieldid: "子字段", triggerfieldid: "触发字段"
    };
    const detailRules = {
        isadd: ["新增明细", "影响办理人能否增加明细行。", ["禁止", "允许"]],
        isedit: ["编辑明细", "影响办理人能否修改已有明细。", ["禁止", "允许"]],
        isdelete: ["删除明细", "影响办理人能否移除明细行。", ["禁止", "允许"]],
        isneed: ["明细必填", "要求明细时，空明细可能无法提交。", ["可留空", "需填写"]],
        defaultrows: ["默认行数", "新增表单时预先生成的明细行数可能改变。"]
    };

    function propertyRule(row, key) {
        const config = row.targetValue || row.baseValue;
        const field = ownValue(fieldReferences, key);
        if (field) return [key === "fieldid" && row.type === "formula" ? "目标字段" : field,
            "影响此配置引用的字段。"];
        if (row.type === "field") return fieldRules[fieldAliases[key] || key];
        if (row.type === "node") {
            if (String(row.itemId).startsWith("layout/")) return ownValue(layoutRules, key) || nodeRules[key];
            return String(row.itemId).startsWith("workflow_nodeformgroup/") ? detailRules[key] : nodeRules[key];
        }
        if (row.type === "formula") {
            if (key === "formulatype") return ["公式类型", "公式的用途或触发时机可能改变。"];
            if (["expression", "formula", "formulatxt", "srcformulatxt", "text"].includes(key)) {
                const type = config.formulaType || config.formulatype;
                if (type === "校验") return ["校验公式", "相同输入可能得到不同的校验结果，影响能否提交。"];
                if (type === "计算") return ["计算公式", "相同输入可能算出不同的字段值。"];
                return ["公式表达式", "计算结果、联动赋值或提交校验可能改变。"];
            }
        }
        if (row.type === "sql" && ["sql", "sqlstr", "sqlcontent", "conditions", "whereclause", "text", "sqltype"].includes(key)) {
            const type = config.sqlType || config.sqltype;
            if (type === "联动") return ["联动查询", "修改触发字段后，自动带出的内容可能改变。"];
            if (type === "数据来源") return ["数据来源", "表单可引用的数据范围或回填内容可能改变。"];
            return ["查询配置", "相同条件下返回的记录、排序或可选项可能改变。"];
        }
    }

    function propertyDisplay(value, states) {
        if (value === undefined) return "未配置";
        if (value === null || value === "") return "空值";
        if (typeof value === "object") return "结构化配置";
        const raw = String(value);
        if (states) {
            let code = raw;
            if (Array.isArray(states) && /^(true|false)$/i.test(raw)) code = raw.toLowerCase() === "true" ? "1" : "0";
            if ((!Array.isArray(states) || /^\d+$/.test(code)) && ownValue(states, code)) return states[code];
        }
        return raw.length > 80 ? raw.slice(0, 80) + "…" : raw;
    }

    function propertyChanges(row) {
        const base = row.baseValue || {};
        const target = row.targetValue || {};
        const changes = [];
        const unknown = [];
        for (const key of new Set([...Object.keys(base), ...Object.keys(target)])) {
            const before = Object.prototype.hasOwnProperty.call(base, key) ? base[key] : undefined;
            const after = Object.prototype.hasOwnProperty.call(target, key) ? target[key] : undefined;
            if (JSON.stringify(before) === JSON.stringify(after)) continue;
            const property = key.toLowerCase();
            const rule = propertyRule(row, property);
            if (!Array.isArray(rule)) {
                unknown.push(key);
                continue;
            }
            const [label, impact, states, effects] = rule;
            const display = (value, side) => {
                const nodeId = row[side + "NodeId"];
                if (ownValue(fieldReferences, property) && ["number", "string"].includes(typeof value)) {
                    const id = fieldId(value);
                    if (/^[\w-]+$/.test(id)) return fieldTitle(id, side, nodeId) || propertyDisplay(value);
                }
                if (row.type === "field" && (fieldAliases[property] || property) === "fieldlabel" && /^-?\d+$/.test(value)) {
                    const id = fieldId(fieldConfig(row.itemId).field);
                    return lookupFieldName(id, side, nodeId) || propertyDisplay(value);
                }
                return propertyDisplay(value, states);
            };
            const from = display(before, "base");
            const to = display(after, "target");
            const effect = effects && effects[states.indexOf(to)];
            changes.push([label, from, to, effect || impact]);
        }
        if (unknown.length || !changes.length) {
            const key = unknown[0];
            const label = unknown.join("、") || types[row.type];
            const value = (data) => data == null ? "无此配置" : unknown.length === 1 ? propertyDisplay(data[key]) : "见原值";
            changes.push([label, value(row.baseValue), value(row.targetValue), "需结合 E9 中该配置的用途确认实际影响。"]);
        }
        return changes;
    }

    function propertyTable(row) {
        const table = node("table", undefined, "grid diff-properties");
        const header = table.createTHead().insertRow();
        ["变化属性", "基准表现", "对比表现", "可能影响"].forEach((title) => header.append(node("th", title)));
        const body = table.createTBody();
        propertyChanges(row).forEach((values) => {
            const tr = body.insertRow();
            const classes = ["", row.baseValue && values[1] !== "未配置" ? "diff-delete" : "",
                row.targetValue && values[2] !== "未配置" ? "diff-add" : "", ""];
            values.forEach((value, i) => tr.append(node("td", value, classes[i])));
        });
        return table;
    }

    function htmlDetail(row) {
        const item = node("details", undefined, "diff-row");
        const summary = node("summary");
        const fields = row.fieldDiffs || [];
        const deleteRows = resultRowsForDeletion("html", [row]);
        summary.append(resultSyncChoice(fields, itemTitle(row) + "的全部差异字段"),
            resultDeleteChoice(deleteRows, itemTitle(row)),
            node("span", labels[row.changeType], "diff-label diff-" + row.changeType),
            document.createTextNode([row.nodeName || row.nodeId || "流程级", types[row.type], itemTitle(row)].filter(Boolean).join(" · ")));
        item.append(summary);
        lazyResultDetails(item, () => {
            if (deletingResult() && deleteScope("html") !== "report") {
                item.append(layoutDeleteChoices([row]));
                updateResultDeleteControls();
            } else if (!deletingResult() && fields.length) {
                const choices = node("div", undefined, "diff-layout-fields");
                choices.append(node("strong", "可同步的布局字段"));
                for (const entry of fields) {
                    const title = fieldTitle(entry.fieldId, "base", row.baseNodeId)
                        || fieldTitle(entry.fieldId, "target", row.targetNodeId) || "字段 " + entry.fieldId;
                    const label = node("label");
                    label.append(resultSyncChoice([entry], title), document.createTextNode(title));
                    choices.append(label);
                }
                item.append(choices);
                updateResultSyncControls();
            } else if (reportRequest && !deletingResult() && row.changeType !== "same") {
                item.append(node("p", "两侧布局中没有可一一对应的差异字段。", "diff-help"));
            }
            const wholeLayout = row[resultSyncDirection.value + "SyncItem"];
            if (reportRequest && !deletingResult() && row.changeType !== "same" && wholeLayout?.type === "html") {
                item.append(fullLayoutSync(wholeLayout, "同步整份布局"));
            }
            const hasCellChanges = cellComparison(item, row);
            if (row.fragments && row.fragments.length) {
                const lines = node("details", undefined, "diff-fragments");
                lines.dataset.detailKey = "fragments";
                lines.append(node("summary", "行差异（" + row.fragments.length + "）"));
                lines.open = !hasCellChanges;
                if (row.logicalLines) lines.append(node("p", "行号对应忽略换行后的片段。", "diff-help"));
                const hunks = node("div", undefined, "diff-hunks");
                hunks.tabIndex = 0;
                hunks.setAttribute("role", "region");
                hunks.setAttribute("aria-label", "HTML 行差异");
                const heading = node("div", undefined, "diff-line diff-value-header");
                heading.append(node("strong", "基准"), node("strong", "对比"));
                hunks.append(heading);
                row.fragments.slice(0, 300).forEach((fragment) => {
                    const line = node("div", undefined, "diff-line");
                    const oldText = fragment.baseLine == null ? "" : fragment.baseLine + "  − " + fragment.baseText;
                    const newText = fragment.targetLine == null ? "" : fragment.targetLine + "  + " + fragment.targetText;
                    line.append(node("code", oldText, oldText ? "diff-delete" : ""),
                        node("code", newText, newText ? "diff-add" : ""));
                    hunks.append(line);
                });
                lines.append(hunks);
                if (row.fragments.length > 300) lines.append(node("p", "完整差分见导出的报告。", "diff-help"));
                item.append(lines);
            }
            const values = node("details");
            values.dataset.detailKey = "source";
            values.append(node("summary", "查看完整源码"));
            lazyResultDetails(values, () => {
                const sides = alignedValues(row);
                values.append(sides);
                const firstChange = sides.querySelector(".diff-delete, .diff-add");
                if (firstChange) sides.scrollTop = firstChange.offsetTop - 84;
            });
            item.append(values);
        });
        return item;
    }

    // 按后端的行号切分，同时保留原文中被忽略的字符。
    function sourceLines(value, logical) {
        if (value == null) return [];
        const text = value.replace(/\r\n?/g, "\n");
        if (!logical && !htmlOptions.ignoreComments) return text.split("\n");
        let mask = text;
        if (htmlOptions.ignoreComments) mask = mask.replace(htmlComments, (part) => " ".repeat(part.length));
        const lines = [];
        let start = 0;
        const separator = logical ? "<" : "\n";
        for (let i = mask.indexOf(separator); i >= 0; i = mask.indexOf(separator, i + 1)) {
            if (logical && !lines.length && !cellKey(text.slice(0, i))) continue;
            lines.push(text.slice(start, i));
            start = logical ? i : i + 1;
        }
        lines.push(text.slice(start));
        return lines;
    }

    function htmlLines(row, append) {
        const base = sourceLines(row.baseValue, row.logicalLines);
        const target = sourceLines(row.targetValue, row.logicalLines);
        let a = 0;
        let b = 0;
        // 仅含注释的行在后端不占行号，独立展示，避免跟随下一行一起高亮。
        function leadingComments(line) {
            if (!htmlOptions.ignoreComments || !line) return "";
            const match = line.match(/^(?:[\t ]*<!--(?:(?!-->)[\s\S])*-->[\t ]*\n)+/);
            return match ? match[0] : "";
        }
        for (const part of row.fragments || []) {
            const gap = part.baseLine == null ? part.targetLine - 1 - b : part.baseLine - 1 - a;
            for (let i = 0; i < gap; i++) append(base[a++], target[b++], false);
            let before = part.baseLine == null ? undefined : base[a++];
            let after = part.targetLine == null ? undefined : target[b++];
            const oldComments = leadingComments(before);
            const newComments = leadingComments(after);
            if (oldComments || newComments) {
                append(oldComments.trimEnd(), newComments.trimEnd(), false);
                if (oldComments) before = before.slice(oldComments.length);
                if (newComments) after = after.slice(newComments.length);
            }
            append(before, after, true);
        }
        while (a < base.length || b < target.length) append(base[a++], target[b++], false);
    }

    // 只保留通向变化值的路径。数组按原下标标识，避免隐藏相同项后下标前移。
    function changedValues(base, target, context) {
        if (base === target) return;
        if (!base || !target || typeof base !== "object" || typeof target !== "object"
                || Array.isArray(base) !== Array.isArray(target)) return [base, target];
        const left = Object.create(null);
        const right = Object.create(null);
        let changed = false;
        for (const key of new Set([...Object.keys(base), ...Object.keys(target)])) {
            const pair = changedValues(ownValue(base, key), ownValue(target, key), context);
            if (!pair) continue;
            if (pair[0] !== undefined) left[key] = pair[0];
            if (pair[1] !== undefined) right[key] = pair[1];
            changed = true;
        }
        if (!changed) return;
        if (Array.isArray(base)) context.indexed = true;
        return [left, right];
    }

    // 同一属性按键对齐，单边插入的键不会使后面的所有行错位。
    function propertyLines(base, target, append, indent = "", label = "", aComma = "", bComma = "") {
        const prefix = indent + label;
        if (!base || !target || typeof base !== "object" || typeof target !== "object"
                || Array.isArray(base) !== Array.isArray(target)) {
            const line = (value, comma) => value === undefined ? undefined
                : prefix + JSON.stringify(value, null, 2).replace(/\n/g, "\n" + indent) + comma;
            append(line(base, aComma), line(target, bComma), base !== target);
            return;
        }
        const array = Array.isArray(base);
        const open = prefix + (array ? "[" : "{");
        append(open, open, false);
        const keys = new Set([...Object.keys(base), ...Object.keys(target)]);
        let aRemaining = Object.keys(base).length;
        let bRemaining = Object.keys(target).length;
        for (const key of keys) {
            const hasBase = Object.prototype.hasOwnProperty.call(base, key);
            const hasTarget = Object.prototype.hasOwnProperty.call(target, key);
            propertyLines(hasBase ? base[key] : undefined, hasTarget ? target[key] : undefined, append,
                indent + "  ", array ? "" : JSON.stringify(key) + ": ",
                hasBase && --aRemaining ? "," : "", hasTarget && --bRemaining ? "," : "");
        }
        const close = indent + (array ? "]" : "}");
        append(close + aComma, close + bComma, false);
    }

    function alignedValues(row) {
        const sides = node("div", undefined, "diff-values");
        sides.tabIndex = 0;
        sides.setAttribute("aria-label", row.type === "html" ? "完整源码对比" : "属性原值对比");
        const header = node("div", undefined, "diff-line diff-value-header");
        for (const side of ["base", "target"]) {
            const label = side === "base" ? "基准" : "对比";
            const title = row.type === "html" ? label : propertyHeading(row, side);
            header.append(node("strong", title + (row[side + "Value"] == null ? "（无）" : "")));
        }
        sides.append(header);
        function append(base, target, changed) {
            const line = node("div", undefined, "diff-line");
            line.append(node("code", base, changed && base !== undefined ? "diff-delete" : ""),
                node("code", target, changed && target !== undefined ? "diff-add" : ""));
            sides.append(line);
        }
        if (row.type === "html") htmlLines(row, append);
        else {
            const base = row.baseValue ?? undefined;
            const target = row.targetValue ?? undefined;
            const context = {};
            const values = fullJson.checked ? [base, target] : changedValues(base, target, context);
            if (values) propertyLines(values[0], values[1], append);
            else sides.append(node("p", "没有差异。", "diff-help"));
            if (context.indexed) sides.append(node("p", "数组仅列出变化项，数字键为原下标，从 0 开始。", "diff-help"));
        }
        return sides;
    }

    function formatted(value) {
        if (value === null || value === undefined) return "（无）";
        return typeof value === "string" ? value : JSON.stringify(value, null, 2);
    }

    function markdown(report) {
        const inline = (value) => String(value == null ? "" : value).replace(/\s+/g, " ")
            .replace(/[\\\x60*_{}\[\]()#+.!<>|\-&~]/g, "\\$&");
        const block = (value, language) => {
            const text = formatted(value);
            const max = (text.match(/~+/g) || []).reduce((length, run) => Math.max(length, run.length), 2);
            const fence = "~".repeat(max + 1);
            return fence + language + "\n" + text + "\n" + fence;
        };
        const info = report.baseInfo;
        const sections = [
            "# 流程模板对比报告",
            "流程：" + inline(info.flowName) + "（" + inline(info.flowId) + "）  \n"
                + "模式：" + inline(info.compareMode) + "  \n"
                + "基准版本：" + inline(info.baseVersion || "未记录") + " " + inline(info.baseVersionTime) + "  \n"
                + "对比版本：" + inline(info.targetVersion || "未记录") + " " + inline(info.targetVersionTime) + "  \n"
                + (info.baseNodeId ? "基准节点：" + inline(nodeDescription(info, "base")) + "  \n"
                    + "对比节点：" + inline(nodeDescription(info, "target")) + "  \n" : "")
                + "报告时间：" + info.comparedAt,
            Object.keys(labels).map((key) => labels[key] + " " + report.summary[key]).join(" · ")
        ];
        [["HTML 差异", report.htmlDiffList], ["属性差异", report.propDiffList]].forEach(([title, rows]) => {
            sections.push("## " + title);
            if (!rows.length) sections.push("暂无记录。");
            rows.forEach((row) => {
                sections.push("### " + labels[row.changeType] + " · " + inline(row.nodeName || row.nodeId || "流程级")
                    + " · " + types[row.type] + " · " + inline(itemTitle(row)));
                if (row.type !== "html" && row.changeType !== "same") {
                    sections.push(propertyChanges(row).map(([name, before, after, impact]) =>
                        "- " + inline(name) + "　" + inline(before) + " → " + inline(after) + "　" + impact).join("\n"));
                }
                if (row.fragments && row.fragments.length) {
                    const lines = [];
                    row.fragments.forEach((part) => {
                        if (part.baseLine != null) lines.push("- " + part.baseLine + " " + part.baseText);
                        if (part.targetLine != null) lines.push("+ " + part.targetLine + " " + part.targetText);
                    });
                    sections.push(block(lines.join("\n"), "diff"));
                }
                sections.push("基准值\n\n" + block(row.baseValue, row.type === "html" ? "html" : "json"));
                sections.push("对比值\n\n" + block(row.targetValue, row.type === "html" ? "html" : "json"));
            });
        });
        sections.push("## 告警");
        sections.push(report.warnList.map((row) => "- " + inline(warning(row).textContent)).join("\n") || "无告警。");
        return sections.join("\n\n") + "\n";
    }

    function download(extension) {
        if (!report) return;
        const json = extension === "json";
        const withTitle = (row) => ({ ...row, displayName: itemTitle(row) });
        const contents = json ? JSON.stringify({ ...report,
            htmlDiffList: report.htmlDiffList.map(withTitle), propDiffList: report.propDiffList.map(withTitle),
            warnList: report.warnList.map((row) => ({ ...row, displaySubject: warningSubject(row) }))
        }, null, 2) : markdown(report);
        const blob = new Blob([contents], { type: (json ? "application/json" : "text/markdown") + ";charset=utf-8" });
        const url = URL.createObjectURL(blob);
        const a = node("a");
        a.href = url;
        a.download = "workflow-diff-" + (report.baseInfo.flowId || "report").replace(/[^\w-]/g, "_") + "." + extension;
        document.body.append(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    }

    byId("export-json").addEventListener("click", () => download("json"));
    byId("export-md").addEventListener("click", () => download("md"));
})();
