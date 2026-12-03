// Excel de repartiment del pressupost dels instituts propis.
// Reprodueix el quadre "Repartiment_Instituts Propis.xlsx" amb dades d'EGRETA:
//   - Personal (30%): PDI + TSR acreditat adscrit l'any en curs-2 (completa = 1, parcial = 0,5)
//   - Ingressos (60%): ajuts any en curs-4 .. any en curs-2 (mateixa font que la pestanya Ajuts)
//   - Tesis (10%): any en curs-4 .. any en curs-2, 1 / nombre de directors (només els de l'institut)
//   - Equipament: import introduït a mà a REPARTIMENT_CONFIG (no és a EGRETA)
// Depèn de dedicacio.js (normalizeDedication, esComputableRepartiment, esAcademic...) i d'ExcelJS.

// Valors que no són a EGRETA: s'han d'actualitzar cada any amb Gestió.
const REPARTIMENT_CONFIG = {
    pressupostTotal: 200000,
    minimInstitut: 5000,
    fix1r: { personal: 24000, ingressos: 48000, tesis: 8000, equipament: 30000 },
    fix2n: { personal: 24000, ingressos: 48000, tesis: 8000, equipament: 20000 },
    // Font: Repartiment_Instituts Propis.xlsx (repartiment 2026)
    instituts: [
        { sigla: 'IBB', uuid: '9d0d3c14-4ef3-4049-a578-ef345bda5949', codi: 'I072000', equipament: 4181496.54,
          r1: 'MCRE 2026 0910001067', s1: 'MCRE 2026 0910001284', r2: 'MCRE 2026 0910002375', s2: 'MCRE 2026 0910002376' },
        { sigla: 'ICTA', uuid: '934bc0c2-c0fc-42b0-a3b6-30813bea72a3', codi: 'I073000', equipament: 3381422.03,
          r1: 'MCRE 2026 0910001068', s1: 'MCRE 2026 0910001285', r2: 'MCRE 2026 0910002377', s2: 'MCRE 2026 0910002378' },
        { sigla: 'INc', uuid: '12554081-c98c-4c05-8fe4-18d9feccb69c', codi: 'I051500', equipament: 3150766.74,
          r1: 'MCRE 2026 0910001069', s1: 'MCRE 2026 0910001286', r2: 'MCRE 2026 0910002379', s2: 'MCRE 2026 0910002380' },
        { sigla: 'IGOP', uuid: 'cef2952b-595e-4186-b6ca-f2e9d6c20c22', codi: 'I074600', equipament: null,
          r1: 'MCRE 2026 0910001070', r2: 'MCRE 2026 0910002381' },
        { sigla: 'IET', uuid: 'a0d8eedc-8171-4eec-8579-212b00aa807d', codi: 'I229500', equipament: null,
          r1: 'MCRE 2026 0910001071', r2: 'MCRE 2026 0910002382' },
        { sigla: 'IEM', uuid: '66655575-a8ee-4f04-b5b1-d6498a098661', codi: 'I076000', equipament: null,
          r1: 'MCRE 2026 0910001072', r2: 'MCRE 2026 0910002383' },
        { sigla: 'IRE', uuid: 'bb2e02c7-ff18-4e31-a2d7-676d0dcc6444', codi: 'I293600', equipament: null,
          r1: 'MCRE 2026 0910001073', r2: 'MCRE 2026 0910002384' },
        { sigla: 'IHC', uuid: '0d863539-0d7e-4f0c-86c7-3c8aa0e7eae7', codi: 'I298100', equipament: null,
          r1: 'MCRE 2026 0910001074', r2: 'MCRE 2026 0910002385' }
    ]
};

function repApi(path) {
    return (typeof apiUrl === 'function') ? apiUrl(path) : path;
}

async function repGetJson(path, params) {
    const res = await fetch(`${repApi(path)}?${new URLSearchParams(params)}`);
    if (!res.ok) throw new Error(`${path}: HTTP ${res.status}`);
    return res.json();
}

function motiuPersonal(row, anyPersonal) {
    const emp = normalizeTextAcademic(row.empleo_departamento);
    let motiu;
    if (emp.includes('tsr') && emp.includes('acredit')) motiu = 'TSR acreditat';
    else if (esTecnicSuportNoAcreditat(row)) motiu = 'TSR no acreditat';
    else if (CLAUS_PREDOCTORAL.some(k => emp.includes(k))) motiu = 'Personal predoctoral / en formació';
    else if (esAcademic(row)) motiu = 'PDI / personal investigador';
    else motiu = 'Personal no acadèmic';
    const computa = esComputableRepartiment(row);
    if (computa && !estaActiuAny(row, anyPersonal)) return { computa: false, motiu: `No adscrit/a l'any ${anyPersonal}` };
    return { computa, motiu };
}

async function carregarDadesInstitut(inst, desde, hasta, anyPersonal) {
    const [pers, tesis, ingressos] = await Promise.all([
        repGetJson('/persons/associations/latest', {
            orgUuid: inst.uuid, startDate: `${anyPersonal}-01-01`, endDate: `${anyPersonal}-12-31`, filtrePersonal: 'periode'
        }),
        repGetJson('/student-theses/stats/list-institute', { orgUuid: inst.uuid, desde, hasta, filtrePersonal: 'periode' }),
        repGetJson('/awards/stats/powertable', { collaboratorUuid: inst.uuid, desde, hasta })
    ]);
    const personal = (pers || []).map(d => {
        const row = {
            nombre: (d.lastName && d.firstName) ? `${d.lastName}, ${d.firstName}` : (d.nombre || '-'),
            empleo_departamento: d.empleo || d.empleo_departamento || '-',
            staff_type: d.staff_type || '',
            dedicacion: normalizeDedication(d.dedicacion ?? d.dedicacio ?? d.dedication),
            inicio_instituto: dataIso(d.inicio_asociacion_IBB || d.inicio_instituto) || '',
            fin_instituto: dataIso(d.fin_asociacion_IBB || d.fin_instituto) || ''
        };
        return { ...row, ...motiuPersonal(row, anyPersonal) };
    });
    return { inst, personal, tesis: tesis || [], ingressos: ingressos || [] };
}

// ---------- Construcció del llibre ----------
const XL_FONT = { name: 'Arial', size: 10 };
const XL_BOLD = { name: 'Arial', size: 10, bold: true };
const XL_GREEN = { name: 'Arial', size: 10, color: { argb: 'FF008000' } };
const XL_BLUE = { name: 'Arial', size: 10, color: { argb: 'FF0000FF' } };
const XL_HEAD_FILL = { type: 'pattern', pattern: 'solid', fgColor: { argb: 'FFD9E1F2' } };
const XL_TOTAL_FILL = { type: 'pattern', pattern: 'solid', fgColor: { argb: 'FFF2F2F2' } };
const FMT_EUR = '#,##0.00';
const FMT_DEC = '0.00';

function setCell(ws, addr, value, opts = {}) {
    const c = ws.getCell(addr);
    c.value = value;
    c.font = opts.font || XL_FONT;
    if (opts.numFmt) c.numFmt = opts.numFmt;
    if (opts.fill) c.fill = opts.fill;
    if (opts.note) c.note = opts.note;
    if (opts.align) c.alignment = opts.align;
    return c;
}

function afegirFullaDetall(wb, nom, columnes, files) {
    const ws = wb.addWorksheet(nom, { views: [{ state: 'frozen', ySplit: 1 }] });
    ws.columns = columnes.map(c => ({ header: c.header, key: c.key, width: c.width }));
    files.forEach(f => ws.addRow(f));
    ws.eachRow((row, n) => row.eachCell({ includeEmpty: true }, cell => { cell.font = n === 1 ? XL_BOLD : XL_FONT; }));
    ws.getRow(1).eachCell(c => { c.fill = XL_HEAD_FILL; c.alignment = { wrapText: true, vertical: 'middle' }; });
    columnes.forEach((c, i) => { if (c.numFmt) ws.getColumn(i + 1).numFmt = c.numFmt; });
    ws.autoFilter = { from: { row: 1, column: 1 }, to: { row: Math.max(1, files.length + 1), column: columnes.length } };
    return ws;
}

function escriureBlocRepartiment(ws, cfg, primeraFila, esPrimer) {
    const fix = esPrimer ? cfg.fix1r : cfg.fix2n;
    const filaTitol = primeraFila;            // 13 / 26
    const filaCap = primeraFila + 1;          // 14 / 27
    const filaFix = primeraFila + 2;          // 15 / 28
    const f0 = primeraFila + 3;               // 16 / 29
    const fN = f0 + cfg.instituts.length - 1; // 23 / 36
    const fT = fN + 1;                        // 24 / 37

    setCell(ws, `A${filaTitol}`, esPrimer ? 'PRIMER REPARTIMENT' : 'SEGON REPARTIMENT', { font: XL_BOLD });
    const caps = { B: 'Mínim (A)', C: 'PERSONAL 30%', F: 'Ingressos 60%', I: 'Tesis 10%', L: 'S/indicadors (B)',
        M: 'Equipament', P: 'CODI COMPTABLE', Q: 'TOTAL', R: esPrimer ? 'BASE+ INDICADORS' : 'INDICADORS', S: 'EQUIPAMENTS' };
    Object.entries(caps).forEach(([col, txt]) => setCell(ws, `${col}${filaCap}`, txt, { font: XL_BOLD, fill: XL_HEAD_FILL }));
    ['C', 'F', 'I', 'M'].forEach(col => {
        const fi = String.fromCharCode(col.charCodeAt(0) + 2);
        ws.mergeCells(`${col}${filaCap}:${fi}${filaCap}`);
        ws.mergeCells(`${col}${filaFix}:${fi}${filaFix}`);
    });
    setCell(ws, `B${filaFix}`, 'FIX', { font: XL_BOLD });
    setCell(ws, `C${filaFix}`, fix.personal, { font: XL_BLUE, numFmt: FMT_EUR, align: { horizontal: 'center' } });
    setCell(ws, `F${filaFix}`, fix.ingressos, { font: XL_BLUE, numFmt: FMT_EUR, align: { horizontal: 'center' } });
    setCell(ws, `I${filaFix}`, fix.tesis, { font: XL_BLUE, numFmt: FMT_EUR, align: { horizontal: 'center' } });
    setCell(ws, `M${filaFix}`, fix.equipament, { font: XL_BLUE, numFmt: FMT_EUR, align: { horizontal: 'center' } });

    cfg.instituts.forEach((inst, i) => {
        const r = f0 + i;
        setCell(ws, `A${r}`, inst.sigla, { font: XL_BOLD });
        if (esPrimer) setCell(ws, `B${r}`, cfg.minimInstitut, { font: XL_BLUE, numFmt: FMT_EUR });
        setCell(ws, `C${r}`, { formula: `SUMIFS(Personal!$K:$K,Personal!$A:$A,$A${r})` }, { font: XL_GREEN, numFmt: FMT_DEC });
        setCell(ws, `D${r}`, { formula: `C${r}/$C$${fT}` }, { numFmt: FMT_DEC });
        setCell(ws, `E${r}`, { formula: `D${r}*$C$${filaFix}` }, { numFmt: FMT_EUR });
        setCell(ws, `F${r}`, { formula: `SUMIFS(Ingressos!$F:$F,Ingressos!$A:$A,$A${r})` }, { font: XL_GREEN, numFmt: FMT_EUR });
        setCell(ws, `G${r}`, { formula: `F${r}/$F$${fT}` }, { numFmt: FMT_DEC });
        setCell(ws, `H${r}`, { formula: `$F$${filaFix}*G${r}` }, { numFmt: FMT_EUR });
        setCell(ws, `I${r}`, { formula: `SUMIFS(Tesis!$H:$H,Tesis!$A:$A,$A${r})` }, { font: XL_GREEN, numFmt: FMT_DEC });
        setCell(ws, `J${r}`, { formula: `I${r}/$I$${fT}` }, { numFmt: FMT_DEC });
        setCell(ws, `K${r}`, { formula: `J${r}*$I$${filaFix}` }, { numFmt: FMT_EUR });
        setCell(ws, `L${r}`, { formula: `B${r}+E${r}+H${r}+K${r}` }, { numFmt: FMT_EUR });
        if (inst.equipament !== null && inst.equipament !== undefined) {
            setCell(ws, `M${r}`, inst.equipament, { font: XL_BLUE, numFmt: FMT_EUR,
                note: "Import de l'equipament: valor introduït a mà (no disponible a EGRETA)." });
            setCell(ws, `N${r}`, { formula: `M${r}/$M$${fT}` }, { numFmt: FMT_DEC });
            setCell(ws, `O${r}`, { formula: `N${r}*$M$${filaFix}` }, { numFmt: FMT_EUR });
        }
        setCell(ws, `P${r}`, inst.codi);
        setCell(ws, `Q${r}`, { formula: `L${r}+O${r}` }, { numFmt: FMT_EUR, font: XL_BOLD });
        setCell(ws, `R${r}`, esPrimer ? (inst.r1 || '') : (inst.r2 || ''));
        setCell(ws, `S${r}`, esPrimer ? (inst.s1 || '') : (inst.s2 || ''));
    });

    setCell(ws, `A${fT}`, esPrimer ? 'TOTAL' : 'TOTAL 2N', { font: XL_BOLD, fill: XL_TOTAL_FILL });
    'BCDEFGHIJKLMNOQ'.split('').forEach(col => {
        const fmt = 'CDGJN'.includes(col) ? FMT_DEC : FMT_EUR;
        setCell(ws, `${col}${fT}`, { formula: `SUM(${col}${f0}:${col}${fN})` }, { font: XL_BOLD, fill: XL_TOTAL_FILL, numFmt: fmt });
    });
    return { f0, fN, fT };
}

async function construirExcelRepartiment(dades, anyRep, desde, hasta, anyPersonal) {
    const cfg = REPARTIMENT_CONFIG;
    const wb = new ExcelJS.Workbook();
    wb.creator = 'EGRETA';
    wb.calcProperties.fullCalcOnLoad = true;
    const ws = wb.addWorksheet('Full1');
    [10, 11, 10, 8, 11, 15, 8, 11, 9, 8, 11, 13, 15, 8, 11, 11, 13, 22, 22, 13, 26].forEach((w, i) => { ws.getColumn(i + 1).width = w; });

    // Criteris
    setCell(ws, 'A1', 'Criteris de repartiment', { font: { name: 'Arial', size: 11, bold: true } });
    setCell(ws, 'A2', '-  1er repartiment 60% pressupost  (Any en curs-4/Any en curs-2)', { font: XL_BOLD });
    setCell(ws, 'A3', 'A', { font: XL_BOLD });
    setCell(ws, 'B3', `•  S'incorpora un mínim de ${cfg.minimInstitut.toLocaleString('ca-ES')}€ per cada institut`);
    setCell(ws, 'B4', '(només 1er repartiment)');
    setCell(ws, 'A5', 'B', { font: XL_BOLD });
    setCell(ws, 'B5', '•  Indicadors de Recerca');
    setCell(ws, 'B6', '•  Número de PDI+TSR Acreditat (30%)_(Any en curs-2)');
    setCell(ws, 'B7', '•  Ingressos per recerca (60%)_(Any en curs-4/Any en curs-2)');
    setCell(ws, 'B8', '•  Tesis llegides (10%)_(Any en curs-4/Any en curs-2)');
    setCell(ws, 'A9', 'C', { font: XL_BOLD });
    setCell(ws, 'B9', "•  Import de l'equipament científic existent a l'institut (ICTA/IBB/INc)");
    setCell(ws, 'A10', '-  2n repartiment 40% pressupost  (Any en curs-4/Any en curs-2)', { font: XL_BOLD });
    setCell(ws, 'B11', 'Mateixos criteris sense part fixa');
    setCell(ws, 'A12', `Repartiment ${anyRep}. Dades EGRETA generades el ${new Date().toLocaleDateString('ca-ES')}: ` +
        `personal adscrit l'any ${anyPersonal}; ingressos i tesis ${desde}-${hasta}. Equipament: valors introduïts a mà.`,
        { font: { name: 'Arial', size: 9, italic: true, color: { argb: 'FF595959' } } });

    const b1 = escriureBlocRepartiment(ws, cfg, 13, true);
    escriureBlocRepartiment(ws, cfg, b1.fT + 2, false);

    // Quadre auxiliar del pressupost (columnes T-U), com a l'original
    const aux = [
        ['T15', cfg.pressupostTotal, 'U15', 'TOTAL'],
        ['T16', { formula: 'T15*60/100' }, 'U16', 0.6],
        ['T17', { formula: `B${b1.fT}` }, 'U17', 'FIX PRIMER REPARTIMENT'],
        ['T18', { formula: 'T16-T17' }, 'U18', 'VARIABLE 1ER REPARTIMENT'],
        ['T19', { formula: 'T18*30/100' }, 'U19', 'PERSONAL 30%'],
        ['T20', { formula: 'T18*60/100' }, 'U20', 'INGRESSOS 60%'],
        ['T21', { formula: 'T18*10/100' }, 'U21', 'TESIS 10%'],
        ['T22', { formula: 'T15-T16' }, 'U22', '2N REPARTIMENT'],
        ['T23', { formula: 'T22*30/100' }, 'U23', 'PERSONAL 30%'],
        ['T24', { formula: 'T22*60/100' }, 'U24', 'INGRESSOS 60%'],
        ['T25', { formula: 'T22*10/100' }, 'U25', 'TESIS 10%']
    ];
    aux.forEach(([tc, tv, uc, uv]) => {
        setCell(ws, tc, tv, { numFmt: FMT_EUR, font: typeof tv === 'number' ? XL_BLUE : XL_FONT });
        setCell(ws, uc, uv, { numFmt: typeof uv === 'number' ? '0%' : undefined });
    });

    // Fulles de detall
    const personal = dades.flatMap(d => d.personal.map(p => ({ inst: d.inst.sigla, ...p })))
        .sort((a, b) => a.inst.localeCompare(b.inst) || a.nombre.localeCompare(b.nombre));
    afegirFullaDetall(wb, 'Personal', [
        { header: 'Institut', key: 'a', width: 9 }, { header: 'Nom', key: 'b', width: 34 },
        { header: 'Càrrec', key: 'c', width: 40 }, { header: 'Tipus personal', key: 'd', width: 14 },
        { header: 'Dedicació', key: 'e', width: 13 }, { header: 'Inici adscripció', key: 'f', width: 13 },
        { header: 'Fi adscripció', key: 'g', width: 13 }, { header: 'Computa', key: 'h', width: 9 },
        { header: 'Motiu', key: 'i', width: 32 }, { header: '', key: 'j', width: 2 },
        { header: `Punts ${anyPersonal}`, key: 'k', width: 10, numFmt: '0.0' }
    ], personal.map((p, i) => {
        const r = i + 2;
        return { a: p.inst, b: p.nombre, c: p.empleo_departamento, d: p.staff_type, e: p.dedicacion,
            f: p.inicio_instituto, g: p.fin_instituto, h: p.computa ? 'Sí' : 'No', i: p.motiu,
            k: { formula: `IF(H${r}="Sí",IF(E${r}="Parcial",0.5,1),0)` } };
    }));

    const tesis = dades.flatMap(d => d.tesis.map(t => ({ inst: d.inst.sigla, ...t })))
        .sort((a, b) => a.inst.localeCompare(b.inst) || (a.any || 0) - (b.any || 0));
    afegirFullaDetall(wb, 'Tesis', [
        { header: 'Institut', key: 'a', width: 9 }, { header: 'Any', key: 'b', width: 7 },
        { header: 'Títol', key: 'c', width: 60 }, { header: 'Autor/a', key: 'd', width: 26 },
        { header: 'Directors/es', key: 'e', width: 40 }, { header: 'Nº directors (total)', key: 'f', width: 12 },
        { header: "Nº directors de l'institut", key: 'g', width: 14 }, { header: 'Punts', key: 'h', width: 9, numFmt: FMT_DEC }
    ], tesis.map((t, i) => {
        const r = i + 2;
        return { a: t.inst, b: t.any, c: t.titol || '', d: (t.autors || []).join(', '), e: (t.directors || []).join(', '),
            f: t.nDirectors ?? 0, g: t.nDirectorsInstitut ?? 0, h: { formula: `IF(F${r}>0,G${r}/F${r},0)` } };
    }));

    const ingressos = dades.flatMap(d => d.ingressos.map(a => ({ inst: d.inst.sigla, ...a })))
        .sort((a, b) => a.inst.localeCompare(b.inst) || String(a.anio || a.any || '').localeCompare(String(b.anio || b.any || '')));
    afegirFullaDetall(wb, 'Ingressos', [
        { header: 'Institut', key: 'a', width: 9 }, { header: 'Any', key: 'b', width: 7 },
        { header: 'Tipus', key: 'c', width: 45 }, { header: 'Categoria', key: 'd', width: 30 },
        { header: 'Nº ajuts', key: 'e', width: 10 }, { header: 'Import (€)', key: 'f', width: 16, numFmt: FMT_EUR }
    ], ingressos.map(a => ({ a: a.inst, b: String(a.anio || a.any || a.anyo || ''),
        c: a.type_term || a.tipo || a.tipus || '(Sense tipus)', d: a.categoria || '',
        e: Number(a.ajuts || 0), f: Number(a.import || 0) })));

    const wc = wb.addWorksheet('Criteris');
    wc.getColumn(1).width = 140;
    [
        ["Criteris aplicats a les dades d'EGRETA", true],
        ['', false],
        [`Personal (30%): PDI + TSR acreditat adscrit a l'institut durant l'any ${anyPersonal} (any en curs-2).`, false],
        ['   · Dedicació completa = 1 punt; dedicació parcial = 0,5 punts.', false],
        ['   · Personal contractat sense dedicació informada a EGRETA (postdocs, investigadors/es, TSR acreditat): 1 punt.', false],
        ['   · No computa: personal predoctoral / en formació, estudiants de doctorat, TSR no acreditat, personal no acadèmic.', false],
        [`Ingressos (60%): imports dels ajuts ${desde}-${hasta}, mateixa font que la pestanya Ajuts de la pàgina de dedicació.`, false],
        [`Tesis (10%): tesis doctorals aprovades ${desde}-${hasta}. Cada tesi val 1 i es divideix pel nombre de directors/es (no tutors/es, interns o externs).`, false],
        ["   · L'institut només suma la part dels directors/es que hi estaven adscrits/es en el període avaluat.", false],
        ["Equipament, pressupost, part fixa i codis comptables: valors introduïts a mà (no són a EGRETA).", false],
        ['', false],
        ['Llegenda de colors: blau = valor introduït a mà; verd = enllaç a una altra fulla; negre = fórmula.', false]
    ].forEach(([t, b], i) => {
        const c = wc.getCell(`A${i + 1}`);
        c.value = t;
        c.font = b ? { name: 'Arial', size: 11, bold: true } : XL_FONT;
    });

    return wb.xlsx.writeBuffer();
}

async function exportarExcelRepartiment() {
    if (typeof ExcelJS === 'undefined') {
        alert("No s'ha pogut carregar la llibreria per generar l'Excel (ExcelJS).");
        return;
    }
    const input = document.getElementById('anyRepartiment');
    const anyRep = parseInt(input && input.value, 10) || new Date().getFullYear();
    const desde = anyRep - 4;
    const hasta = anyRep - 2;
    const anyPersonal = anyRep - 2;
    const btn = document.getElementById('btnExcelRepartiment');
    try {
        if (btn) btn.disabled = true;
        showLoadingDemo();
        const dades = await Promise.all(REPARTIMENT_CONFIG.instituts.map(inst =>
            carregarDadesInstitut(inst, desde, hasta, anyPersonal)));
        const buffer = await construirExcelRepartiment(dades, anyRep, desde, hasta, anyPersonal);
        const blob = new Blob([buffer], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' });
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = `Repartiment_Instituts_Propis_${anyRep}_${new Date().toISOString().slice(0, 10)}.xlsx`;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(a.href), 5000);
    } catch (e) {
        console.error('Error generant l\'Excel de repartiment', e);
        alert("Error generant l'Excel de repartiment: " + (e.message || e));
    } finally {
        hideLoadingDemo();
        if (btn) btn.disabled = false;
    }
}
