// ------------------------------------------------------------
// 帳票条件と集計結果を管理する。母標準偏差と標本標準偏差を区別し、CSVの数式実行を防ぐ。印刷は利用者が選択した条件を表示して行う。
// ------------------------------------------------------------
'use strict';
// 日・月・年集計は有効値だけをDB側集計し、画面の条件とともに帳票へ残す。
let reportIdentity = '';
let reportRows = [],
    reportSerial = 0,
    reportModeRevision = 0,
    reportParams = null;
const reportHeaders = ['期間（JST）', '測定項目', '全件数', '有効件数', '除外件数', '平均', '最小', '最大', '標準偏差（n-1）'];
/** 帳票の表示名と単位を監視画面に揃える。CSV・ExcelはDBの集計値をそのまま出力する。 */
const reportMetricKeys = ['pressure_mpa', 'temperature_c', 'pipe_temperature_c', 'flow_rate_ml_min'];

function reportDisplayRow([period, key, total, valid, excluded, ...stats]) {
    const metric = series[reportMetricKeys.indexOf(key)];
    if (!metric) return [period, key, total, valid, excluded, ...stats];
    return [period, `${metric.name}（${metric.unit}）`, total, valid, excluded,
        ...stats.map(value => Number.isFinite(value) ? value.toFixed(metric.digits) : '―')];
}

/** 集計条件の変更時は前回の結果と出力データを同時に解除する。 */
function resetReport() {
    reportRows = [];
    reportParams = null;
    $('reportCsv').disabled = true;
    $('reportExcel').disabled = true;
    $('reportPrint').disabled = true;
    $('reportTable').replaceChildren();
}

/** 日別集計へ切り替えたときだけ回路を取得し、切替前の応答は画面へ反映しない。 */
$('reportMode').onchange = async () => {
    const revision = ++reportModeRevision;
    reportSerial++;
    resetReport();
    $('reportMessage').textContent = '条件を選んで「集計」を押してください。';
    const summary = $('reportMode').value === 'summary';
    $('reportConnectionLabel').hidden = !summary;
    if (!summary) return;

    const select = $('reportConnection');
    const selected = select.value;
    select.replaceChildren(new Option('取得中…', ''));
    select.disabled = true;
    try {
        const {rows} = await api('api/management?view=connections');
        if (revision !== reportModeRevision) return;
        select.replaceChildren(new Option(rows.length ? '選択' : '登録回路なし', ''));
        for (const row of rows) {
            select.add(new Option(`#${row.id} ${row.circuit_name} / ${row.source_id}`, row.id));
        }
        if ([...select.options].some(option => option.value === selected)) select.value = selected;
    } catch {
        if (revision !== reportModeRevision) return;
        select.replaceChildren(new Option('取得失敗', ''));
        $('reportMessage').textContent = '冷却回路を取得できませんでした。集計元を選び直してください。';
    } finally {
        if (revision === reportModeRevision) select.disabled = false;
    }
};
$('reportRun').onclick = async () => {
    const serial = ++reportSerial;
    resetReport();
    const source = $('source').value,
        from = $('historyFrom').value,
        to = $('historyTo').value,
        unit = $('reportUnit').value,
        mode = $('reportMode').value,
        connection = $('reportConnection').value;
    reportHeaders[8] = mode === 'summary' ? '標準偏差（母）' : '標準偏差（n-1）';
    // 測定履歴の時刻はJST。開始・終了の順を確認し、無効な条件は集計APIに送らない。
    if (!from || !to || Date.parse(from + '+09:00') >= Date.parse(to + '+09:00')) {
        $('reportMessage').textContent = '「測定履歴」で開始より後の終了日時を指定してください。';
        return;
    }
    if (mode === 'raw' && !source) {
        $('reportMessage').textContent = '上部で収集元を選択してください。';
        return;
    }
    if (mode === 'summary' && (!connection || !/T00:00(?::00)?$/.test(from) || !/T00:00(?::00)?$/.test(to))) {
        $('reportMessage').textContent = '冷却回路とJST 0:00～0:00の期間を指定してください。';
        return;
    }
    $('reportMessage').textContent = '集計中…';
    try {
        const result = await api('api/report?' + new URLSearchParams({
            source,
            from,
            to,
            unit,
            mode,
            connection,
            metadata: '1'
        }));
        if (serial !== reportSerial) return;
        const rows = result.rows;
        reportIdentity = result.equipment;
        reportRows = rows;
        reportParams = {
            source,
            from,
            to,
            unit,
            mode,
            connection
        };
        $('reportExcel').disabled = !rows.length;
        if (rows.length) tableAt('reportTable', reportHeaders, rows.map(reportDisplayRow));
        $('reportMessage').textContent =
            `${reportIdentity ? reportIdentity + ' ／ ' : ''}${mode==='summary'?'冷却回路 #'+connection+'（集計済みのみ・母標準偏差）':'収集元 '+source} ／ ${from} ～ ${to}（終了を含まない・JST）／ ${rows.length ? '有効値のみ。欠測は算出対象外。' : '該当する集計結果はありません。'}`;
        $('reportCsv').disabled = !rows.length;
        $('reportPrint').disabled = !rows.length;
    } catch (e) {
        if (serial === reportSerial) $('reportMessage').textContent = '集計失敗：期間を絞るかDB接続を確認してください。';
    }
};
$('reportCsv').onclick = () => {
    const quote = v => {
        let text = String(v ?? '');
        if (/^[\s]*[=+@-]/.test(text) && typeof v !== 'number') text = "'" + text;
        return '"' + text.replaceAll('"', '""') + '"';
    };
    if (!reportParams || !reportRows.length) return;
    const {mode, connection, source, from, to} = reportParams;
    const origin = mode === 'summary' ? '冷却回路 #' + connection : '収集元 ' + source;
    const headers = ['集計元', '設備・監視区分', '開始（JST）', '終了（JST・含まず）', ...reportHeaders];
    const rows = reportRows.map(row => [origin, reportIdentity, from, to, ...row]);
    const blob = new Blob(['\ufeff' + [headers, ...rows].map(row => row.map(quote).join(',')).join(
            '\r\n')], {
            type: 'text/csv;charset=utf-8'
        }),
        url = URL.createObjectURL(blob),
        link = el('a');
    link.href = url;
    link.download = 'cooling_report.csv';
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
};
$('reportExcel').onclick = async () => {
    if (!reportParams) return;
    const params = {
        ...reportParams,
        format: 'xlsx'
    };
    try {
        const r = await fetch('api/report?' + new URLSearchParams(params), {
            cache: 'no-store',
            signal: AbortSignal.timeout(30000)
        });
        if (r.status === 401) {
            location.replace('./');
            return;
        }
        if (!r.ok || !r.headers.get('Content-Type')?.includes('spreadsheetml')) throw Error('Excel出力失敗');
        const url = URL.createObjectURL(await r.blob()),
            link = el('a');
        link.href = url;
        link.download = 'cooling_report.xlsx';
        link.click();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (e) {
        $('reportMessage').textContent = 'Excel出力失敗：接続・集計条件を確認してください。';
    }
};
$('reportPrint').onclick = () => { if (reportParams && reportRows.length) window.print(); };
for (const id of ['reportUnit', 'reportConnection', 'source', 'historyFrom', 'historyTo']) {
    $(id).addEventListener('change', () => {
        reportSerial++;
        resetReport();
        $('reportMessage').textContent = '条件を変更しました。集計し直してください。';
    });
}

// 管理者だけに表示する資料登録フォーム。サーバーでも権限とCSRFを確認する。
const managementDocumentForm = $('managementDocumentForm');
if (managementDocumentForm) managementDocumentForm.onsubmit = async event => {
    event.preventDefault();
    const status = $('managementDocumentStatus');
    const submit = managementDocumentForm.querySelector('button');
    if (managementDocumentForm.elements.pdf.files[0].size > 20 * 1024 * 1024) {
        status.textContent = '20MB以内のPDFを指定してください。';
        return;
    }
    submit.disabled = true;
    try {
        const response = await fetch('api/management-document', {method: 'POST',
            headers: {'X-CWM-CSRF': $('csrf').value}, body: new FormData(managementDocumentForm)});
        if (!response.ok) throw Error((await response.json()).error);
        status.textContent = '資料を登録しました。';
        managementDocumentForm.reset();
    } catch (error) {
        status.textContent = error.message || '資料を保存できませんでした。';
    } finally {
        submit.disabled = false;
    }
};

/** 同じ測定行の圧力・温度のみ組にする。最大1,000点に間引いた表示であることを明記する。 */
function scatterPlot() {
    const rows = (current?.rows || []).filter(s => permitted(s, 0, false) && permitted(s, 1, false));
    const step = Math.max(1, Math.ceil(rows.length / 1000));
    const shown = rows.filter((_, i) => i % step === 0);
    const svg = svgEl('svg', {
        viewBox: '0 0 700 220',
        class: 'extra-chart',
        role: 'img',
        'aria-label': '圧力と温度の散布図'
    });
    if (shown.length) {
        const xs = shown.map(s => s.values[0]),
            ys = shown.map(s => s.values[1]),
            xmin = Math.min(...xs),
            xmax = Math.max(...xs),
            ymin = Math.min(...ys),
            ymax = Math.max(...ys);
        svg.append(svgEl('line', {
            x1: 60,
            x2: 680,
            y1: 180,
            y2: 180,
            stroke: '#999'
        }), svgEl('line', {
            x1: 60,
            x2: 60,
            y1: 10,
            y2: 180,
            stroke: '#999'
        }));
        for (const s of shown) {
            const dot = svgEl('circle', {
                cx: 60 + (s.values[0] - xmin) / (xmax - xmin || 1) * 620,
                cy: 180 - (s.values[1] - ymin) / (ymax - ymin || 1) * 165,
                r: 2,
                fill: '#167c75'
            });
            dot.append(svgEl('title', {}, `${s.values[0]} MPa / ${s.values[1]} ℃`));
            svg.append(dot);
        }
        svg.append(svgEl('text', {
            x: 60,
            y: 205
        }, `${xmin} ～ ${xmax} MPa ／ 縦軸 ${ymin} ～ ${ymax} ℃`));
    }
    $('scatter').replaceChildren(svg, el('p', '', `有効な組 ${rows.length}件 ／ 表示 ${shown.length}点（均等間引き・相関係数は全取得分）`));
}
