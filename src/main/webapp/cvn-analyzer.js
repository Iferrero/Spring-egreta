(() => {
    const dropZone = document.getElementById("dropZone");
    const fileInput = document.getElementById("fileInput");
    const loadingBanner = document.getElementById("loadingBanner");
    const errorBanner = document.getElementById("errorBanner");
    const warningsBanner = document.getElementById("warningsBanner");
    const resultsContainer = document.getElementById("resultsContainer");
    const profileCard = document.getElementById("profileCard");
    const kpiGrid = document.getElementById("kpiGrid");
    const itemsBody = document.getElementById("itemsBody");

    const filterPureType = document.getElementById("filterPureType");
    const filterStatus = document.getElementById("filterStatus");
    const filterSearch = document.getElementById("filterSearch");
    const chkMaster = document.getElementById("chkMaster");

    let currentAnalysis = null;
    const selectedIds = new Set();
    const expandedIds = new Set();
    const vllmResults = new Map();
    const vllmFitResults = new Map();
    let codeDictionary = { sections: {}, fields: {} };

    fetch("api/cvn/code-labels")
        .then((r) => (r.ok ? r.json() : null))
        .then((d) => { if (d) codeDictionary = d; })
        .catch(() => {});

    dropZone.addEventListener("click", () => fileInput.click());
    dropZone.addEventListener("dragover", (e) => {
        e.preventDefault();
        dropZone.classList.add("drop-zone-active");
    });
    dropZone.addEventListener("dragleave", () => dropZone.classList.remove("drop-zone-active"));
    dropZone.addEventListener("drop", (e) => {
        e.preventDefault();
        dropZone.classList.remove("drop-zone-active");
        if (e.dataTransfer.files.length) analyzeFile(e.dataTransfer.files[0]);
    });
    fileInput.addEventListener("change", () => {
        if (fileInput.files.length) {
            const f = fileInput.files[0];
            fileInput.value = "";
            analyzeFile(f);
        }
    });

    [filterPureType, filterStatus, filterSearch].forEach((el) => el.addEventListener("input", renderTable));

    document.getElementById("btnSelectNew").addEventListener("click", () => {
        selectedIds.clear();
        getFilteredItems().forEach((entry) => {
            if (entry.duplicateStatus === "NEW" && entry.loadable) selectedIds.add(entry.item.itemId);
        });
        renderTable();
    });

    document.getElementById("btnSelectAll").addEventListener("click", () => {
        getFilteredItems().forEach((entry) => selectedIds.add(entry.item.itemId));
        renderTable();
    });

    chkMaster.addEventListener("change", () => {
        const visible = getFilteredItems();
        if (chkMaster.checked) visible.forEach((e) => selectedIds.add(e.item.itemId));
        else visible.forEach((e) => selectedIds.delete(e.item.itemId));
        renderTable();
    });

    document.getElementById("btnExportPureJson").addEventListener("click", exportPureJson);
    document.getElementById("btnExportJson").addEventListener("click", exportJson);
    document.getElementById("btnExportExcel").addEventListener("click", exportExcel);

    async function analyzeFile(file) {
        errorBanner.classList.add("hidden");
        warningsBanner.classList.add("hidden");
        loadingBanner.classList.remove("hidden");

        const formData = new FormData();
        formData.append("file", file);
        formData.append("env", document.getElementById("envSelect").value);
        formData.append("livePureCheck", String(document.getElementById("livePureCheck").checked));

        try {
            const resp = await fetch("api/cvn/analyze", { method: "POST", body: formData });
            const text = await resp.text();
            let data = {};
            try { data = text ? JSON.parse(text) : {}; } catch (_) { data = { error: text }; }
            if (!resp.ok) {
                showError(data.error || `Error HTTP ${resp.status} analizando el CVN`, data.diagnostics || []);
                return;
            }
            currentAnalysis = data;
            selectedIds.clear();
            expandedIds.clear();
            vllmResults.clear();
            vllmFitResults.clear();
            data.items.forEach((entry) => {
                if (entry.duplicateStatus === "NEW" && entry.loadable) selectedIds.add(entry.item.itemId);
            });
            renderAll();
        } catch (err) {
            showError("Error de red al contactar con Kraken: " + err.message, []);
        } finally {
            loadingBanner.classList.add("hidden");
        }
    }

    function showError(msg, diagnostics) {
        resultsContainer.classList.add("hidden");
        errorBanner.innerHTML = `<div class="font-semibold">${escapeHtml(msg)}</div>` +
            (diagnostics.length ? `<ul class="list-disc pl-5 text-xs">${diagnostics.map((d) => `<li>${escapeHtml(d)}</li>`).join("")}</ul>` : "");
        errorBanner.classList.remove("hidden");
    }

    function renderAll() {
        if (!currentAnalysis) return;
        resultsContainer.classList.remove("hidden");
        if (currentAnalysis.warnings && currentAnalysis.warnings.length) {
            warningsBanner.innerHTML = currentAnalysis.warnings.map((w) => `<div><i class="fa-solid fa-triangle-exclamation mr-1"></i>${escapeHtml(w)}</div>`).join("");
            warningsBanner.classList.remove("hidden");
        }
        renderProfile();
        renderKpis();
        renderTable();
    }

    function renderProfile() {
        const p = currentAnalysis.profile || {};
        const personBadge = p.egretaPersonUuid
            ? `<span class="px-2.5 py-1 rounded-full text-xs font-medium bg-emerald-100 text-emerald-800">En Egreta: ${escapeHtml(p.egretaPersonUuid)}</span>`
            : `<span class="px-2.5 py-1 rounded-full text-xs font-medium bg-amber-100 text-amber-800">Persona no encontrada en Persons</span>`;
        profileCard.innerHTML = `
            <div>
                <div class="text-lg font-bold text-slate-900">${escapeHtml(p.fullName || "Investigador sin nombre")}</div>
                <div class="text-xs text-slate-600 flex flex-wrap gap-3 mt-1">
                    <span>ORCID: <strong>${escapeHtml(p.orcid || "—")}</strong></span>
                    <span>Afiliación: <strong>${escapeHtml(p.currentAffiliation || "—")}</strong></span>
                </div>
            </div>
            <div class="flex items-center gap-2">
                <span class="px-2.5 py-1 rounded-full text-xs font-medium bg-slate-100 text-slate-700">Fuente XML: ${escapeHtml(currentAnalysis.extractionSource)}</span>
                ${personBadge}
            </div>`;
    }

    function renderKpis() {
        const s = currentAnalysis.byDuplicateStatus || {};
        const t = currentAnalysis.byPureType || {};
        const cards = [
            { label: "Total ítems", val: currentAnalysis.totalItems || 0, cls: "border-slate-200" },
            { label: "Nuevos", val: s.NEW || 0, cls: "border-emerald-200 bg-emerald-50/40" },
            { label: "Posibles dup.", val: s.POSSIBLE_DUPLICATE || 0, cls: "border-amber-200 bg-amber-50/40" },
            { label: "Ya en Egreta", val: s.LIKELY_IN_EGRETA || 0, cls: "border-rose-200 bg-rose-50/40" },
            { label: "Research Output", val: t.RESEARCH_OUTPUT || 0, cls: "border-slate-200" },
            { label: "Project / Activity", val: (t.PROJECT || 0) + (t.ACTIVITY || 0), cls: "border-slate-200" }
        ];
        kpiGrid.innerHTML = cards.map((c) => `
            <div class="bg-white rounded-xl border ${c.cls} p-3">
                <div class="text-xs text-slate-500">${c.label}</div>
                <div class="text-2xl font-bold tabular-nums text-slate-900 mt-0.5">${c.val}</div>
            </div>`).join("");
    }

    function getFilteredItems() {
        if (!currentAnalysis) return [];
        const pt = filterPureType.value;
        const st = filterStatus.value;
        const q = filterSearch.value.trim().toLowerCase();
        return currentAnalysis.items.filter((entry) => {
            if (pt && entry.pureType !== pt) return false;
            if (st && entry.duplicateStatus !== st) return false;
            if (q) {
                const hay = [entry.item.title, entry.item.cvnSectionName, JSON.stringify(entry.item.identifiers || {})]
                    .join(" ").toLowerCase();
                if (!hay.includes(q)) return false;
            }
            return true;
        });
    }

    function renderTable() {
        const list = getFilteredItems();
        itemsBody.innerHTML = list.map((entry) => {
            const it = entry.item;
            const checked = selectedIds.has(it.itemId) ? "checked" : "";
            const isExpanded = expandedIds.has(it.itemId);
            const idsText = Object.entries(it.identifiers || {}).map(([k, v]) => `${k}: ${v}`).join(" · ");
            const vllm = vllmResults.get(it.itemId);
            const vllmFit = vllmFitResults.get(it.itemId);
            const showFitBtn = entry.duplicateStatus === "NOT_APPLICABLE" || entry.pureType === "PROFILE_ONLY";

            let rowHtml = `
                <tr class="hover:bg-slate-50">
                    <td class="p-3"><input type="checkbox" class="row-chk" data-id="${escapeHtml(it.itemId)}" ${checked}></td>
                    <td class="p-3 text-xs text-slate-600">${escapeHtml(it.cvnSectionName || "")}<div class="text-[11px] text-slate-400">${escapeHtml(it.cvnSectionCode || "")}</div></td>
                    <td class="p-3">${pureBadge(entry.pureType)}<div class="text-[11px] text-slate-500 mt-0.5">${escapeHtml(entry.suggestedSubtype || "")}</div></td>
                    <td class="p-3"><div class="font-medium text-slate-900">${escapeHtml(it.title || "—")}</div>${idsText ? `<div class="text-xs text-slate-500 mt-0.5">${escapeHtml(idsText)}</div>` : ""}</td>
                    <td class="p-3 tabular-nums">${it.year ?? "—"}</td>
                    <td class="p-3">${statusBadge(entry.duplicateStatus)}${vllm ? `<div class="text-xs mt-1 text-indigo-700">vLLM: <strong>${escapeHtml(vllm.verdict)}</strong> (${Math.round((vllm.confidence || 0) * 100)}%)</div>` : ""}${vllmFit ? `<div class="text-xs mt-1 text-violet-700">Encaje vLLM: <strong>${escapeHtml(vllmFit.suggestedPureType)}</strong> (${Math.round((vllmFit.confidence || 0) * 100)}%)</div>` : ""}</td>
                    <td class="p-3 space-x-1">
                        <button class="btn-expand px-2 py-1 text-xs rounded border border-slate-300 hover:bg-slate-100" data-id="${escapeHtml(it.itemId)}">${isExpanded ? "Ocultar" : "Detalle"}</button>
                        ${entry.candidates && entry.candidates.length ? `<button class="btn-vllm px-2 py-1 text-xs rounded bg-indigo-600 text-white hover:bg-indigo-700" data-id="${escapeHtml(it.itemId)}">vLLM</button>` : ""}
                        ${showFitBtn ? `<button class="btn-vllm-fit px-2 py-1 text-xs rounded bg-violet-600 text-white hover:bg-violet-700" data-id="${escapeHtml(it.itemId)}">Encaje vLLM</button>` : ""}
                    </td>
                </tr>`;

            if (isExpanded) {
                const cands = (entry.candidates || []).map((c) => `
                    <li class="text-xs bg-white border border-slate-200 rounded p-2">
                        <strong>[${escapeHtml(c.source)}] ${escapeHtml(c.uuid)}</strong> — ${escapeHtml(c.title)} (${c.year ?? "s/a"})
                        <span class="text-slate-500">· Score ${Math.round(c.matchScore * 100)}% · ${escapeHtml((c.matchReasons || []).join(", "))}</span>
                    </li>`).join("");
                const metaParts = [
                    it.authors && it.authors.length ? `<strong>Autores:</strong> ${escapeHtml(it.authors.join("; "))}` : "",
                    it.organization ? `<strong>Entidad:</strong> ${escapeHtml(it.organization)}` : "",
                    it.funder ? `<strong>Financiador:</strong> ${escapeHtml(it.funder)}` : "",
                    it.role ? `<strong>Rol:</strong> ${escapeHtml(it.role)}` : "",
                    it.amount ? `<strong>Cuantía:</strong> ${escapeHtml(it.amount)}` : "",
                    it.date ? `<strong>Fecha:</strong> ${escapeHtml(it.date)}` : ""
                ].filter(Boolean).join(" · ");
                const rawEntries = Object.entries(it.rawFields || {}).map(([k, v]) =>
                    `<span class="inline-block bg-white border border-slate-200 rounded px-1.5 py-0.5 text-[11px]"><strong>${escapeHtml(describeFieldCode(k))}</strong> <span class="text-slate-400">(${escapeHtml(k)})</span>: ${escapeHtml(v)}</span>`
                ).join(" ");
                rowHtml += `
                    <tr class="bg-slate-50">
                        <td colspan="7" class="p-4 space-y-2">
                            <div class="text-xs text-slate-600"><strong>Motivo mapeo:</strong> ${escapeHtml(entry.mappingReason || "")}</div>
                            ${metaParts ? `<div class="text-xs text-slate-700">${metaParts}</div>` : ""}
                            ${vllm ? `<div class="text-xs bg-indigo-50 border border-indigo-200 rounded p-2 text-indigo-900"><strong>vLLM (${escapeHtml(vllm.verdict)}):</strong> ${escapeHtml(vllm.explanation || "")}</div>` : ""}
                            ${vllmFit ? `<div class="text-xs bg-violet-50 border border-violet-200 rounded p-2 text-violet-900"><strong>Sugerencia encaje vLLM (${escapeHtml(vllmFit.suggestedPureType)}${vllmFit.suggestedSubtype ? " / " + escapeHtml(vllmFit.suggestedSubtype) : ""}):</strong> ${escapeHtml(vllmFit.explanation || "")}</div>` : ""}
                            ${cands ? `<div><div class="text-xs font-semibold text-slate-700 mb-1">Candidatos en Egreta:</div><ul class="space-y-1">${cands}</ul></div>` : `<div class="text-xs text-slate-500">Sin candidatos en Egreta.</div>`}
                            ${rawEntries ? `<div><div class="text-xs font-semibold text-slate-700 mb-1">Campos CVN originales:</div><div class="flex flex-wrap gap-1">${rawEntries}</div></div>` : ""}
                        </td>
                    </tr>`;
            }
            return rowHtml;
        }).join("");

        chkMaster.checked = list.length > 0 && list.every((e) => selectedIds.has(e.item.itemId));

        itemsBody.querySelectorAll(".row-chk").forEach((chk) => {
            chk.addEventListener("change", () => {
                if (chk.checked) selectedIds.add(chk.dataset.id);
                else selectedIds.delete(chk.dataset.id);
                chkMaster.checked = list.length > 0 && list.every((e) => selectedIds.has(e.item.itemId));
            });
        });
        itemsBody.querySelectorAll(".btn-expand").forEach((btn) => {
            btn.addEventListener("click", () => {
                const id = btn.dataset.id;
                if (expandedIds.has(id)) expandedIds.delete(id);
                else expandedIds.add(id);
                renderTable();
            });
        });
        itemsBody.querySelectorAll(".btn-vllm").forEach((btn) => {
            btn.addEventListener("click", () => verifyWithVllm(btn.dataset.id, btn));
        });
        itemsBody.querySelectorAll(".btn-vllm-fit").forEach((btn) => {
            btn.addEventListener("click", () => suggestFitWithVllm(btn.dataset.id, btn));
        });
    }

    async function suggestFitWithVllm(itemId, btn) {
        const entry = currentAnalysis.items.find((e) => e.item.itemId === itemId);
        if (!entry) return;
        btn.disabled = true;
        btn.textContent = "...";
        try {
            const resp = await fetch("api/cvn/suggest-fit", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ item: entry.item })
            });
            if (!resp.ok) {
                throw new Error(`HTTP ${resp.status}`);
            }
            const res = await resp.json();
            vllmFitResults.set(itemId, res);
            expandedIds.add(itemId);
            renderTable();
        } catch (err) {
            vllmFitResults.set(itemId, { suggestedPureType: "NONE", suggestedSubtype: "", fitsInEgreta: false, confidence: 0, explanation: "Error llamando a vLLM: " + err.message });
            expandedIds.add(itemId);
            renderTable();
        } finally {
            btn.disabled = false;
            btn.textContent = "Encaje vLLM";
        }
    }

    async function verifyWithVllm(itemId, btn) {
        const entry = currentAnalysis.items.find((e) => e.item.itemId === itemId);
        if (!entry) return;
        btn.disabled = true;
        btn.textContent = "...";
        try {
            const resp = await fetch("api/cvn/verify-duplicate", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ item: entry.item, candidates: entry.candidates })
            });
            if (!resp.ok) {
                throw new Error(`HTTP ${resp.status}`);
            }
            const res = await resp.json();
            vllmResults.set(itemId, res);
            expandedIds.add(itemId);
            renderTable();
        } catch (err) {
            vllmResults.set(itemId, { verdict: "UNCERTAIN", confidence: 0, explanation: "Error llamando a vLLM: " + err.message });
            expandedIds.add(itemId);
            renderTable();
        } finally {
            btn.disabled = false;
            btn.textContent = "vLLM";
        }
    }

    function getSelectedItems() {
        if (!currentAnalysis) return [];
        return currentAnalysis.items.filter((e) => selectedIds.has(e.item.itemId));
    }

    async function exportPureJson() {
        try {
            const payload = { profile: currentAnalysis.profile, items: getSelectedItems() };
            const resp = await fetch("api/cvn/export-pure-json", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify(payload)
            });
            if (!resp.ok) {
                throw new Error(`HTTP ${resp.status}`);
            }
            const blob = await resp.blob();
            triggerDownload(blob, "egreta-import.json");
        } catch (err) {
            warningsBanner.innerHTML = `<div><i class="fa-solid fa-triangle-exclamation mr-1"></i>Error generando JSON Pure: ${escapeHtml(err.message)}</div>`;
            warningsBanner.classList.remove("hidden");
        }
    }

    function exportJson() {
        const payload = { profile: currentAnalysis.profile, items: getSelectedItems() };
        const blob = new Blob([JSON.stringify(payload, null, 2)], { type: "application/json" });
        triggerDownload(blob, "cvn-analisis-pure.json");
    }

    async function exportExcel() {
        try {
            const payload = { profile: currentAnalysis.profile, items: getSelectedItems() };
            const resp = await fetch("api/cvn/export", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify(payload)
            });
            if (!resp.ok) {
                throw new Error(`HTTP ${resp.status}`);
            }
            const blob = await resp.blob();
            triggerDownload(blob, "cvn-analisis-pure.xlsx");
        } catch (err) {
            warningsBanner.innerHTML = `<div><i class="fa-solid fa-triangle-exclamation mr-1"></i>Error exportando Excel: ${escapeHtml(err.message)}</div>`;
            warningsBanner.classList.remove("hidden");
        }
    }

    function triggerDownload(blob, filename) {
        const url = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = url;
        a.download = filename;
        a.click();
        URL.revokeObjectURL(url);
    }

    function pureBadge(type) {
        const colors = {
            RESEARCH_OUTPUT: "bg-blue-100 text-blue-800",
            PROJECT: "bg-purple-100 text-purple-800",
            ACTIVITY: "bg-teal-100 text-teal-800",
            PRIZE: "bg-amber-100 text-amber-800",
            AWARD: "bg-indigo-100 text-indigo-800",
            STUDENT_THESIS: "bg-cyan-100 text-cyan-800",
            PROFILE_ONLY: "bg-slate-100 text-slate-600"
        };
        return `<span class="px-2 py-0.5 rounded-full text-xs font-semibold ${colors[type] || "bg-slate-100"}">${escapeHtml(type)}</span>`;
    }

    function statusBadge(status) {
        const map = {
            NEW: ["bg-emerald-100 text-emerald-800", "Nuevo"],
            POSSIBLE_DUPLICATE: ["bg-amber-100 text-amber-800", "Posible duplicado"],
            LIKELY_IN_EGRETA: ["bg-rose-100 text-rose-800", "Ya en Egreta"],
            NOT_APPLICABLE: ["bg-slate-100 text-slate-600", "No aplica"]
        };
        const [cls, label] = map[status] || ["bg-slate-100", status];
        return `<span class="px-2 py-0.5 rounded-full text-xs font-semibold ${cls}">${escapeHtml(label)}</span>`;
    }

    function describeFieldCode(code) {
        if (codeDictionary.fields && codeDictionary.fields[code]) {
            return codeDictionary.fields[code];
        }
        const idx = code.lastIndexOf(".");
        const suffix = idx >= 0 ? code.slice(idx) : code;
        const suffixes = {
            ".010": "Título / Nombre",
            ".020": "Entidad / Descripción",
            ".030": "Tipo / Categoría",
            ".040": "Tipo / Categoría",
            ".050": "País / Ámbito",
            ".060": "Ciudad / Entidad",
            ".070": "Financiador / Idioma",
            ".080": "Ciudad / Entidad",
            ".090": "Código / Referencia",
            ".100": "Entidad",
            ".110": "Tipo / Categoría",
            ".120": "Tipo / Categoría",
            ".130": "Año",
            ".140": "Fecha / Nombre",
            ".170": "Fecha / Nombre",
            ".180": "Año",
            ".190": "Duración / ISSN",
            ".200": "ISBN / Otros",
            ".210": "Dedicación / DOI",
            ".250": "Descripción",
            ".270": "Fecha de inicio",
            ".280": "Fecha de fin",
            ".310": "Año",
            ".420": "Descripción"
        };
        return suffixes[suffix] || "Campo";
    }

    function escapeHtml(str) {
        return String(str ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;" }[c]));
    }
})();
