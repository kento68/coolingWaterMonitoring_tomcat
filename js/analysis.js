// ------------------------------------------------------------
// 共通マスタ、全設備、比較分析の表示を管理する。分析結果は取得済み有効値を基本とし、画面表示だけで操作権限を判定しない。
// ------------------------------------------------------------
'use strict';
// 共通ﾏｽﾀ参照・分析。追加SQLを必要としない機能だけを有効化する。
let masterData = null,
    overviewData = null,
    overviewBusy = false,
    comparisonRequest = 0;
/** 参照APIを期限付きで呼び出し、HTTP異常を正常データとして扱わない。認証切れは公開監視画面へ戻る。 */
async function api(path) {
    const r = await fetch(path, {
        cache: 'no-store',
        signal: AbortSignal.timeout(15000)
    });
    if (r.status === 401) {
        location.replace('./'); // セッション失効時は公開監視画面へ戻す。
        throw Error('ﾛｸﾞｲﾝが必要です。');
    }
    if (!r.ok)
        throw Error('HTTP ' + r.status);
    return r.json();
}

/** 表示カードの文字列をDOMで構成する。渡された文字列をHTMLとして実行しない。 */
function card(title, lines) {
    const a = el('article', 'extra-card');
    a.append(el('h3', '', title), ...lines.map(v => el('p', '', v)));
    return a;
}

/** 列名と行データから表示表を生成する。文字列はテキストとして挿入してマスタ由来のHTMLを実行しない。 */
function tableAt(id, headers, rows) {
    const t = el('table'),
        head = el('thead'),
        hr = el('tr'),
        body = el('tbody');
    hr.append(...headers.map(v => el('th', '', v)));
    head.append(hr);
    for (const row of rows) {
        const tr = el('tr');
        tr.append(...row.map(v => el('td', '', String(v ?? '―'))));
        body.append(tr);
    }
    t.append(head, body);
    $(id).replaceChildren(t);
}

/** 有限な測定値を項目ごとの桁数で表示し、欠測はダッシュで表す。 */
function fmt(v, i) {
    return Number.isFinite(v) ? v.toFixed(series[i].digits) : '―';
}

/** 統計対象の測定だけを抽出する。通信・品質・数値の有効性はpermittedへ集約する。 */
function validRows(d, i) {
    return (d?.rows || []).filter(s => permitted(s, i, false));
}

/** 有効行を抽出した後に平均を求める。対象なしは算出不能を返し、0で代用しない。 */
function mean(d, i) {
    return average(validRows(d, i).map(s => s.values[i]));
}
/** ログインユーザーの現在権限とCSRFを取得する。画面の保存ボタン表示は補助であり、サーバー側の権限検査も維持する。 */
async function sessionInfo() {
    try {
        const u = await api('api/session');
        $('loginUser').textContent = [u.name, u.role].filter(Boolean).join(' / ');
        $('csrf').value = u.csrf;
        canEditThreshold = u.role === '管理者';
        fillSettings();
        $('clearThreshold').disabled = !canEditThreshold;
        $('reloadThreshold').disabled = !canEditThreshold;
        if (!canEditThreshold)
            $('settingMessage').textContent = '閲覧専用';
    } catch (e) {
        $('loginUser').textContent = '認証情報取得失敗';
    }
}
/** 既存設備・品番マスタを取得し、選択肢の再構成を各画面へ通知する。 */
async function mastersLoad() {
    try {
        masterData = await api('api/masters');
        $('masterMessage').textContent = `設備 ${masterData.machines.length}台 ／ 品番 ${masterData.parts.length}件`;
        document.dispatchEvent(new CustomEvent('cwm-masters'));
        masterFilters();
        renderMasters();
        if (overviewData)
            renderOverview();
    } catch (e) {
        masterData = null;
        $('masterMessage').textContent = e.message.includes('管理者') ? e.message : '共通ﾏｽﾀ取得失敗：接続・SELECT権限確認';
        $('masterTable').replaceChildren();
    }
}

/** マスタに存在する工場・区分から検索選択肢を構成する。 */
function masterFilters() {
    const list = masterData?.[$('masterKind').value] || [];
    for (const [id, key] of [
            ['masterFactory', 'factory'],
            ['masterCategory', 'category']
        ]) {
        const v = $(id).value;
        $(id).replaceChildren(...['', ...new Set(list.map(x => x[key]))].map(x => {
            const o = el('option', '', x || 'すべて');
            o.value = x;
            return o;
        }));
        if ([...$(id).options].some(x => x.value === v))
            $(id).value = v;
    }
}

/** 選択された工場・区分と検索文字列で、取得済みのマスタ一覧を表示する。 */
function renderMasters() {
    const kind = $('masterKind').value,
        list = masterData?.[kind] || [],
        f = $('masterFactory').value,
        c = $('masterCategory').value,
        q = $('masterSearch').value.toLowerCase();
    const rows = list.filter(x => (!f || x.factory === f) && (!c || x.category === c) && Object.values(x).some(v =>
        String(v ?? '').toLowerCase().includes(q)));
    const cols = kind === 'machines' ? ['id', 'factory', 'category', 'machine_code', 'asplas_machine_code',
        'manufacturer', 'machine_name', 'model', 'clamping_force_ton'
    ] : ['id', 'factory', 'category', 'partnumber', 'productname', 'cycle', 'cavity_count'];
    tableAt('masterTable', kind === 'machines' ? ['ID', '工場', '区分', '設備ｺｰﾄﾞ', 'AsPLAs', 'ﾒｰｶｰ', '名称', '型式', '型閉力'] : [
        'ID', '工場', '区分', '品番', '品名', 'ｻｲｸﾙ', '取数'
    ], rows.map(x => cols.map(k => x[k])));
}
/** 全設備の最新記録を取得する。並行取得を避け、接続障害と未紐付けを区別する。 */
let overviewFailed = false;
async function overviewLoad() {
    if (overviewBusy)
        return;
    overviewBusy = true;
    try {
        overviewData = await api('api/overview');
        overviewFailed = false;
        renderOverview();
    } catch (e) {
        // 取得失敗でカードを消すと配置が動くため、枠を保って値を伏せる。
        overviewFailed = true;
        if (overviewData) renderOverview();
        $('overviewMessage').textContent = '取得状態：取得不可';
    } finally {
        overviewBusy = false;
    }
}

/** 小型カードでも成形機の向きが分かるよう、左の型締め部と右の射出部を1つの輪郭で描く。 */
function overviewMachineIcon() {
    const icon = svgEl('svg', {viewBox: '0 0 112 52', class: 'overview-machine', 'aria-hidden': 'true'});
    icon.append(
        svgEl('path', {class: 'overview-machine-frame', d: 'M5 37h102v10H5z M12 47v3m85-3v3 M10 35V13a3 3 0 0 1 3-3h39a3 3 0 0 1 3 3v22 M55 21h49v10H55 M74 31v6 M91 31v6 M80 4h17v5l-6 7v5h-5v-5l-6-7z'}),
        svgEl('path', {d: 'M15 16h16v15H15z M34 16h16v15H34z M27 21v5m11-5v5 M60 25h18m3-4v10m8-10v10m8-10v10 M13 42h86'})
    );
    return icon;
}

/** 監視区分と設備名を別々に表示し、収集元が名称を兼ねる場合は繰り返し表示しない。 */
function overviewCard(title, side, sourceLabel) {
    const article = el('article', 'extra-card overview-equipment');
    const heading = el('div', 'overview-heading');
    heading.append(overviewMachineIcon(), el('span', 'pill overview-side', side));
    article.append(heading, el('h3', 'overview-name', title));
    if (sourceLabel) article.append(el('p', 'overview-source', sourceLabel));
    return article;
}

/** 収集元単位で通信・測定値・アラームを表示する。古い値は現在値として扱わない。 */
function renderOverview() {
    const data = overviewData;
    if (!data) return;
    const machines = masterData?.machines || [];
    const items = data.items;
    const mapped = new Set(items.map(s => s.machineId).filter(Boolean));
    $('overviewMessage').textContent = `収集元 ${items.length}件 ／ 設備マスタ ${masterData ? machines.length : '未取得'}台`;
    const side = $('scadaOverviewSide').value;
    const circuits = items.map(item => ({item, circuit: window.cwmScadaCircuit?.(item.source)}));
    const cards = circuits.filter(({circuit}) => circuit?.enabled !== '0'
            && (!side || (circuit?.side_code || 'UNSET') === side))
        .sort((a, b) => Number(a.circuit?.display_order || 0) - Number(b.circuit?.display_order || 0))
        .map(({item, circuit}) => {
            const sample = item.latest;
            const machine = machines.find(row => row.id === item.machineId);
            const age = sample ? Date.parse(data.serverTime) - Date.parse(sample.time) : Infinity;
            const fresh = age <= systemProfile.staleSeconds * 1000 && age >= -5000;
            const state = acquisitionState(sample, fresh, overviewFailed);
            const title = circuit?.display_name || machine?.machine_name || item.source;
            const sideText = {CORE: 'コア側', CAVITY: 'キャビ側'}[circuit?.side_code] || '未設定';
            const article = overviewCard(title, sideText, title === item.source ? '' : '収集元 ' + item.source);
            const status = el('div', 'overview-status');
            const badge = el('span');
            pill(badge, ...state);
            status.append(badge, el('span', 'overview-last', '最終取得 ' + time(sample?.time)), el('span', 'overview-alarm', '未復旧アラーム ' + (circuit?.active_alarms ?? '―') + '件'));

            const readings = el('dl', 'overview-readings');
            for (const [i, metric] of series.entries()) {
                const row = el('div', 'overview-reading');
                const reading = el('dd');
                const value = !overviewFailed && fresh && permitted(sample, i, true) ? number(sample, i) : '―';
                const quality = overviewFailed || sample && !fresh ? '―' : qInfo(sample, i)[0];
                reading.append(el('strong', '', value), el('span', 'overview-unit', metric.unit));
                row.append(el('dt', '', metric.name), reading, el('dd', 'overview-quality', quality));
                readings.append(row);
            }
            const button = el('button', '', '詳細監視');
            button.type = 'button';
            button.dataset.source = item.source;
            article.append(status, readings, button);
            return article;
        });

    for (const machine of machines.filter(row => (!side || side === 'UNSET') && !mapped.has(row.id))) {
        const code = [machine.factory, machine.machine_code].filter(Boolean).join(' / ');
        const article = overviewCard(machine.machine_name || code, '未設定', machine.machine_name ? code : '');
        article.append(el('p', 'overview-status', '監視未紐付け'));
        cards.push(article);
    }
    // 定周期更新でボタンを作り直すとキーボードのフォーカスが消えるため、値と属性だけを反映する。
    updateStableChildren($('equipmentCards'), cards);
}

/** 同じ行で両項目が有効な組だけから相関係数を求める。3組未満や分散0は算出不能とする。 */
function corr(rows, i, j) {
    const a = rows.filter(s => permitted(s, i, false) && permitted(s, j, false));
    if (a.length < 3)
        return ['―', a.length];
    const x = average(a.map(s => s.values[i])),
        y = average(a.map(s => s.values[j]));
    let xx = 0,
        yy = 0,
        xy = 0;
    for (const s of a) {
        const dx = s.values[i] - x,
            dy = s.values[j] - y;
        xx += dx * dx;
        yy += dy * dy;
        xy += dx * dy;
    }
    return [xx && yy ? Math.max(-1, Math.min(1, xy / Math.sqrt(xx * yy))).toFixed(3) : '―', a.length];
}

/** 有効値を基に相関・参考管理図等を表示する。管理限界は原因の断定や設備制御の指示ではない。 */
function detailAnalysis() {
    scatterPlot();
    const rows = current?.rows || [],
        i = Number($('analysisMetric').value || 0);
    const pairs = [];
    for (let a = 0; a < 4; a++)
        for (let b = a + 1; b < 4; b++) {
            const [r, n] = corr(rows, a, b);
            pairs.push([series[a].name, series[b].name, r, n]);
        }
    tableAt('correlation', ['項目A', '項目B', '相関係数', '組数'], pairs);
    const r = validRows(current, i).slice().reverse(),
        values = r.map(s => s.values[i]),
        avg = average(values),
        sd = values.length > 1 ? Math.sqrt(values.reduce((a, v) => a + (v - avg) ** 2, 0) / (values.length - 1)) : null;
    const chart = svgEl('svg', {
        viewBox: '0 0 700 210',
        class: 'extra-chart',
        role: 'img',
        'aria-label': '参考管理図'
    });
    if (sd === null) {
        chart.append(svgEl('text', {
            x: 20,
            y: 40,
            fill: '#526777'
        }, '有効値が不足しています'));
    } else {
        const low = avg - 3 * sd,
            high = avg + 3 * sd,
            lo = Math.min(low, ...values),
            hi = Math.max(high, ...values),
            pad = Math.max((hi - lo) * .06, 10 ** (-series[i].digits));
        const y = v => 15 + (hi + pad - v) / (hi - lo + 2 * pad) * 166,
            x = j => 85 + j * 600 / Math.max(1, values.length - 1);
        for (const [name, v, color] of [
                ['+3σ', high, '#b13e46'],
                ['平均', avg, '#5e7582'],
                ['-3σ', low, '#b13e46']
            ]) {
            chart.append(svgEl('line', {
                x1: 85,
                x2: 685,
                y1: y(v),
                y2: y(v),
                stroke: color,
                'stroke-dasharray': '4 3'
            }), svgEl('text', {
                x: 3,
                y: y(v) + 4,
                fill: color,
                'font-size': 11
            }, name + ' ' + fmt(v, i)));
        }
        let path = '';
        r.forEach((s, j) => {
            path += (j && Date.parse(s.time) - Date.parse(r[j - 1].time) <= 3000 ? ' L' : ' M') + x(j) + ',' +
                y(s.values[i]) + ' l0.01,0';
        });
        chart.append(svgEl('path', {
            d: path,
            fill: 'none',
            stroke: series[i].color,
            'stroke-width': 1.5
        }));
    }
    $('controlChart').replaceChildren(chart, el('p', '',
        `有効 ${values.length}件 / 平均 ${fmt(avg, i)} / 標準偏差 ${fmt(sd, i)}`));
    const start = Date.parse(current?.start),
        end = Date.parse(current?.serverTime);
    const bins = Array.from({
        length: 12
    }, () => []);
    if (end > start)
        for (const s of r) {
            const b = Math.floor((Date.parse(s.time) - start) / (end - start) * 12);
            if (b >= 0 && b <= 12)
                bins[Math.min(11, b)].push(s.values[i]);
        }
    const means = bins.map(average),
        good = means.filter(Number.isFinite),
        min = Math.min(...good),
        max = Math.max(...good);
    $('heatmap').replaceChildren(...means.map((v, j) => {
        const a = card(Number.isFinite(start) ? jstShort.format(new Date(start + (end - start) * j / 12)) :
            '区間 ' + (j + 1), [fmt(v, i) + ' ' + series[i].unit, bins[j].length + '件']);
        if (v !== null)
            a.style.setProperty('--heat-tone', `hsl(${210 - 140 * (max === min ? .5 : (v - min) / (max - min))} 60% 48%)`);
        return a;
    }));
    const stats = series.map((m, k) => {
        const a = validRows(current, k).slice().reverse();
        const first = a[0],
            last = a.at(-1),
            minutes = first && last ? (Date.parse(last.time) - Date.parse(first.time)) / 60000 : 0;
        return [m.name, minutes > 0 ? fmt((last.values[k] - first.values[k]) / minutes, k) + ' ' + m.unit +
            '/分' : '―', a.length
        ];
    });
    tableAt('evaluation', ['項目', '期間全体の変化率（参考）', '有効件数'], stats);
}
/** 比較収集元・日時・期間を確定して取得する。古い要求の応答で新しい比較条件を上書きしない。 */
async function compare() {
    const n = ++comparisonRequest,
        baseSource = $('source').value,
        src = $('compareSource').value || baseSource,
        minutes = Number($('period').value),
        offset = $('compareOffset').value === 'period' ? minutes : Number($('compareOffset').value);
    $('comparison').replaceChildren();
    if (!src || !current) {
        $('compareMessage').textContent = '測定ﾃﾞｰﾀなし';
        return;
    }
    const base = current;
    try {
        const d = await api('api/measurements?' + new URLSearchParams({
            source: src,
            minutes,
            offset,
            end: $('compareEnd').value
        }));
        if (n !== comparisonRequest || baseSource !== $('source').value || minutes !== Number($('period').value))
            return;
        $('compareMessage').textContent =
            `比較収集元 ${window.cwmScadaTitle?.(src) || src} ／ 比較 ${time(d.start)} ～ ${time(d.serverTime)} ／ 現在 ${time(base.start)} ～ ${time(base.serverTime)}${d.truncated || base.truncated ? '（部分取得）' : ''}。有効値のみ。`;
        $('comparison').replaceChildren(...series.map((m, i) => {
            const a = mean(base, i),
                b = mean(d, i);
            const result = card(m.name, ['現在平均 ' + fmt(a, i), '比較平均 ' + fmt(b, i), '差 ' + fmt(a !== null &&
                b !== null ? a - b : null, i), m.unit]);
            if (src !== baseSource && offset === 0 && !$('compareEnd').value) {
                // 同時刻比較では目盛を共通にし、各系統の閾値を相手のグラフに表示しない。
                const grid = el('div', 'scada-compare');
                const ranges = [base, d].flatMap(data => validRows(data, i).map(row => row.values[i]));
                const range = ranges.length ? [Math.min(...ranges), Math.max(...ranges)] : [];
                for (const [data, source] of [[base, baseSource], [d, src]]) {
                    const group = el('div');
                    group.append(el('h4', '', window.cwmScadaTitle?.(source) || source),
                        measurementChart(m, i, [...data.rows].reverse(), false, Date.parse(base.start),
                            Date.parse(base.serverTime), [], range));
                    grid.append(group);
                }
                result.append(grid);
            }
            return result;
        }));
    } catch (e) {
        if (n === comparisonRequest)
            $('compareMessage').textContent = '比較取得失敗';
    }
}

/** ブラウザ側で確認できる運用情報を表示する。サーバー機器の正常稼働と同一視しない。 */
function system() {
    const status = el('ul', 'operations-status');
    for (const id of ['dbState', 'plcState']) {
        const indicator = $(id);
        status.append(el('li', indicator.className, indicator.textContent));
    }
    status.append(el('li', 'pill', masterData ? '共通マスタ取得済' : '共通マスタ未取得・異常'),
        el('li', 'pill', 'Raspberry Pi 容量・稼働状態 未取得'));
    $('systemStatus').replaceChildren(el('h3', '', '接続状態'), status);
}

/** 表示中の傾向統計をCSVとして出力し、対象期間と除外条件を利用者が追跡できるようにする。 */
function summaryCsv() {
    if (!current || failed)
        return;
    const header = '設備・監視区分,項目,単位,有効件数,平均,最小,最大';
    const label = window.cwmScadaTitle?.(current.source) || current.source;
    const safe = /^[\s]*[=+@-]/.test(label) ? "'" + label : label;
    const identity = '"' + safe.replaceAll('"', '""') + '"';
    const lines = series.map((m, i) => {
        const a = validRows(current, i).map(s => s.values[i]);
        return [identity, m.name, m.unit, a.length, fmt(average(a), i), fmt(a.length ? Math.min(...a) : null, i), fmt(a
            .length ? Math.max(...a) : null, i)].join(',');
    });
    const b = new Blob(['\ufeff' + [header, ...lines].join('\r\n')], {
            type: 'text/csv;charset=utf-8'
        }),
        url = URL.createObjectURL(b),
        a = el('a');
    a.href = url;
    a.download = 'cooling_summary.csv';
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
}
for (let i = 0; i < 4; i++) {
    const o = el('option', '', series[i].name);
    o.value = i;
    $('analysisMetric').append(o);
}
$('analysisMetric').onchange = detailAnalysis;
$('compareRun').onclick = compare;
$('overviewReload').onclick = overviewLoad;
$('scadaOverviewSide').onchange = renderOverview;
// 自動更新後も詳細監視ボタンが動作するよう、一覧の親要素でクリックを受ける。
$('equipmentCards').addEventListener('click', event => {
    const button = event.target.closest('button[data-source]');
    if (!button || ![...$('source').options].some(option => option.value === button.dataset.source)) return;
    $('source').value = button.dataset.source;
    change();
    selectTab('monitor');
});
$('masterReload').onclick = mastersLoad;
$('masterKind').onchange = () => {
    masterFilters();
    renderMasters();
};
for (const id of ['masterFactory', 'masterCategory', 'masterSearch'])
    $(id).oninput = renderMasters;
$('summaryCsv').onclick = summaryCsv;
$('printReport').onclick = () => {
    selectTab('trend');
    window.print();
};
/** 利用者のクリックから全画面表示へ切り替える。ブラウザに許可されなかった場合は画面内で案内する。 */
async function enterMonitorScreen() {
    selectTab('monitor');
    try {
        await document.documentElement.requestFullscreen();
        document.body.classList.add('fullscreen-monitor');
        $('exitMonitorScreen').hidden = false;
    } catch (e) {
        note('全画面表示できません。');
    }
}
$('fullMonitor').onclick = enterMonitorScreen;
$('monitorScreen').onclick = enterMonitorScreen;
$('exitMonitorScreen').onclick = () => {
    if (document.fullscreenElement) document.exitFullscreen().catch(() => note('全画面を終了できません。'));
};
document.addEventListener('fullscreenchange', () => {
    if (!document.fullscreenElement) {
        document.body.classList.remove('fullscreen-monitor');
        $('exitMonitorScreen').hidden = true;
    }
});
document.addEventListener('cwm-tab', e => {
    if (e.detail === 'overview') {
        overviewLoad();
        flow();
    }
    if (e.detail === 'masters' && !masterData)
        mastersLoad();
    if (e.detail === 'analysis') {
        detailAnalysis();
        compare();
    }
    if (e.detail === 'operations')
        system();
});
document.addEventListener('cwm-data', () => {
    if (activeTab === 'overview')
        flow();
    if (activeTab === 'analysis')
        detailAnalysis();
    if (activeTab === 'operations')
        system();
});
setInterval(() => {
    if (activeTab === 'overview' && $('auto').checked && !document.hidden)
        overviewLoad();
}, MONITOR_REFRESH_MS);
if (signedIn) {
    sessionInfo();
    mastersLoad();
}
