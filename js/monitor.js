// ------------------------------------------------------------
// リアルタイム監視の状態・品質・鮮度とグラフを管理する。APIは1秒周期で取得し、同じ値ではDOM/SVGを保持する。欠測・通信失敗・過去値を正常判定へ混ぜない。
// ------------------------------------------------------------
'use strict';
// 文書改訂と運用周期を外部設定で管理する。実測の品質コードは文書から上書きしない。
let systemProfile = {
    revision: 'Rev.09（2026-12-12）',
    collectionSeconds: 1,
    syncSeconds: 5,
    staleSeconds: 15,
    gapSeconds: 3
};
const $ = id => document.getElementById(id);
// 本文を覆わない左メニューを開閉する。項目切替後も開閉状態を保持する。
const monitorMenu = $('monitorMenu');
const monitorMenuToggle = $('monitorMenuToggle');
function setMonitorMenu(open) {
    monitorMenu.hidden = !open;
    monitorMenuToggle.setAttribute('aria-expanded', String(open));
    if (open) {
        monitorMenu.querySelector('[aria-selected="true"]')?.focus({ preventScroll: true });
    }
}
monitorMenuToggle.onclick = () => setMonitorMenu(monitorMenu.hidden);

document.addEventListener('keydown', event => {
    if (event.key !== 'Escape' || monitorMenu.hidden) return;
    setMonitorMenu(false);
    monitorMenuToggle.focus({ preventScroll: true });
});
// Web表示だけの更新間隔。PLCの収集周期、DBへの転送周期とは独立している。
const MONITOR_REFRESH_MS = 1000;
const signedIn = document.body.dataset.signedIn === 'true';
const series = [{
    name: '圧力',
    model: 'GP-M010T',
    unit: 'MPa',
    digits: 3,
    color: '#5dd9ed'
}, {
    name: 'ｾﾝｻ温度',
    model: 'GP-M010T',
    unit: '℃',
    digits: 1,
    color: '#edb96b'
}, {
    name: '配管表面温度',
    model: 'FI-T15',
    unit: '℃',
    digits: 1,
    color: '#67d5b5'
}, {
    name: '流量',
    model: 'FD-XS8 / FD-XA1',
    unit: 'mL/min',
    digits: 1,
    color: '#b3a1ee'
}];
const quality = {
    VALID: ['有効', 'good'],
    UNVERIFIED: ['未確認', 'warn'],
    INVALID_SENSOR: ['ｾﾝｻ無効', 'bad'],
    BAD_OPC: ['OPC異常', 'bad'],
    BAD_VALUE: ['数値異常', 'bad'],
    COMM_ERROR: ['通信異常', 'bad'],
    NOT_CONFIGURED: ['未設定', '']
};
const jst = new Intl.DateTimeFormat('ja-JP', {
    timeZone: 'Asia/Tokyo',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hourCycle: 'h23'
});
const jstShort = new Intl.DateTimeFormat('ja-JP', {
    timeZone: 'Asia/Tokyo',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hourCycle: 'h23'
});
const time = v => v ? jst.format(new Date(v)) : '―';

/** 監視表示用の要素を生成し、外部文字列はテキストとして設定する。 */
function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls)
        e.className = cls;
    if (text !== undefined)
        e.textContent = text;
    return e;
}

/** 表示内容が変化した場合だけテキストを書き換え、周期更新の不要なDOM変更を減らす。 */
function setDisplayText(element, value) {
    if (element.textContent !== value) {
        if (element.childNodes.length === 1 && element.firstChild.nodeType === Node.TEXT_NODE) element.firstChild
            .nodeValue = value;
        else element.textContent = value;
    }
}

/** 状態ラベルと業務上の色を対応付ける。色だけに依存せず状態名も表示する。 */
function pill(e, text, kind = '') {
    const cls = 'pill ' + kind;
    if (e.className !== cls) e.className = cls;
    setDisplayText(e, text);
}

/** 取得中・正常・注意・障害の通知を更新し、過去値表示の判断材料を残す。 */
function note(text, kind = '') {
    const element = $('notice'),
        cls = 'notice ' + kind;
    if (element.className !== cls) element.className = cls;
    setDisplayText(element, text);
}

/** 測定品質をラベルと表示クラスへ変換する。未取得や未設定をVALIDで代用しない。 */
function qInfo(s, i) {
    if (!s)
        return ['ﾃﾞｰﾀなし', ''];
    return quality[s.quality[i]] || ['不明', 'warn'];
}

/** 測定項目の桁数で値を表示する。欠測はダッシュ、有効な0は数値として表示する。 */
function number(s, i) {
    const v = s?.values[i];
    return typeof v === 'number' && Number.isFinite(v) ? v.toFixed(series[i].digits) : '―';
}
/** 通信・品質・数値の状態から表示/集計への採用可否を決める。参考表示の許可と正常判定の許可を区別する。 */
function permitted(s, i, unverified = true) {
    return !!s && s.communication && typeof s.values[i] === 'number' && Number.isFinite(s.values[i]) && (s.quality[
        i] === 'VALID' || unverified && s.quality[i] === 'UNVERIFIED');
}
let current = null,
    busy = false,
    pending = false,
    failed = false,
    lastFetchMs = 0,
    activeTab = 'monitor',
    historyPage = 0;
// 稼働中の閾値はDBで管理する。
const limitNames = ['criticalLow', 'warnLow', 'warnHigh', 'criticalHigh'];
const blankLimits = () => series.map(() => [null, null, null, null]);
let detection = [0, 0, 0, 0],
    recovery = [0, 0, 0, 0],
    mappedThreshold = false,
    limitsReady = false;
let limits = blankLimits(),
    loadedSource = null,
    storageWarning = '',
    canEditThreshold = false;

/** 閾値配列の形・有限数・大小順を検査し、不正な応答で正常判定を行わない。 */
function validateLimits(a) {
    if (!Array.isArray(a) || a.length !== 4)
        throw Error('設定形式が不正です');
    for (let i = 0; i < 4; i++) {
        const r = a[i];
        if (!Array.isArray(r) || r.length !== 4 || r.some(v => v !== null && (typeof v !== 'number' || !Number.isFinite(
                v))))
            throw Error(series[i].name + '：有限の数値を入力してください');
        const ordered = r.filter(v => v !== null);
        if (ordered.some((v, j) => j > 0 && v <= ordered[j - 1]))
            throw Error(series[i].name + '：重大下限 ＜ 注意下限 ＜ 注意上限 ＜ 重大上限の順に設定してください');
    }
    return a;
}
// 収集元ごとの現行設定を取得する。
/** 収集元が切り替わった時に現行閾値を読み直す。以前の収集元への応答で選択中の入力欄を上書きしない。 */
async function loadLimits(source) {
    loadedSource = source || null;
    limits = blankLimits();
    detection = [0, 0, 0, 0];
    recovery = [0, 0, 0, 0];
    mappedThreshold = false;
    limitsReady = false;
    storageWarning = '';
    fillSettings();
    if (!source) return;
    try {
        const r = await fetch((signedIn ? 'api/thresholds?' : 'api/realtime-thresholds?') + new URLSearchParams({
            source
        }), {
            cache: 'no-store'
        });
        if (!r.ok) throw Error();
        const a = await r.json();
        if (loadedSource !== source) return;
        applyThreshold(a);
        fillSettings();
        render(current);
    } catch (e) {
        if (loadedSource === source) {
            storageWarning = '閾値を取得できません。未設定として扱います。';
            fillSettings();
        }
    }
}

/** DBから取得した現行閾値・検出秒・復旧秒・紐付け状態を同時に反映する。 */
function applyThreshold(a) {
    limits = validateLimits(a.limits);
    detection = a.detection;
    recovery = a.recovery;
    mappedThreshold = a.mapped;
    limitsReady = true;
    storageWarning = mappedThreshold ? '' : '先に設備・冷却回路を登録してください。';
}
/** 有効かつ新鮮な測定だけを閾値と比較する。下限未満・上限超過で判定し、重大を注意より優先する。 */
function level(s, i) {
    if (!permitted(s, i, false))
        return 'unknown';
    const r = limits[i];
    if (r.every(v => v === null))
        return 'unset';
    const v = s.values[i];
    if ((r[0] !== null && v < r[0]) || (r[3] !== null && v > r[3]))
        return 'critical';
    if ((r[1] !== null && v < r[1]) || (r[2] !== null && v > r[2]))
        return 'warning';
    return 'normal';
}
const levels = {
    unknown: ['判定不可', ''],
    unset: ['閾値未設定', ''],
    critical: ['重大', 'bad'],
    warning: ['注意', 'warn'],
    normal: ['範囲内', 'good']
};

/** 選択収集元の現在設定を入力欄へ表示する。未紐付け・未取得・権限不足では保存させない。 */
function fillSettings() {
    $('settingSource').textContent = loadedSource ? (window.cwmScadaTitle?.(loadedSource) || loadedSource) : '未登録';
    $('saveThreshold').disabled = !loadedSource || !canEditThreshold || !mappedThreshold || !limitsReady;
    $('thresholdRows').replaceChildren(...series.map((m, i) => {
        const tr = el('tr');
        tr.append(el('th', '', m.name + '（' + m.unit + '）'));
        for (let j = 0; j < 4; j++) {
            const td = el('td'),
                input = el('input');
            input.type = 'text';
            input.inputMode = 'decimal';
            input.step = 'any';
            input.id = 'limit-' + i + '-' + j;
            input.setAttribute('aria-label', m.name + ' ' + ['重大下限', '注意下限', '注意上限', '重大上限'][j]);
            input.placeholder = '未設定';
            input.value = limits[i][j] ?? '';
            input.disabled = !loadedSource || !canEditThreshold || !mappedThreshold || !limitsReady;
            td.append(input);
            tr.append(td);
        }
        for (const [prefix, values, title] of [
                ['d', detection, '検出継続秒'],
                ['r', recovery, '復旧継続秒']
            ]) {
            const td = el('td'),
                input = el('input');
            input.type = 'number';
            input.min = '0';
            input.max = '3600';
            input.step = '1';
            input.required = true;
            input.id = prefix + '-' + i;
            input.value = values[i];
            input.setAttribute('aria-label', m.name + ' ' + title);
            input.disabled = !loadedSource || !canEditThreshold || !mappedThreshold || !limitsReady;
            td.append(input);
            tr.append(td);
        }
        return tr;
    }));
    $('settingMessage').textContent = storageWarning;
}
// 入力値を画面とｻｰﾊﾞの両方で検証し、管理者の変更をDBに保存する。
/** 入力値を正規化してCSRFと共に閾値APIへ送る。成功後はDBから返った値を画面へ反映し、通信失敗を保存成功として表示しない。 */
async function saveLimits(e) {
    e.preventDefault();
    if (!loadedSource || !canEditThreshold || !mappedThreshold || !limitsReady) return;
    const source = loadedSource;
    try {
        const form = new URLSearchParams({
            source,
            csrf: $('csrf').value
        });
        for (let i = 0; i < 16; i++) {
            const input = $('limit-' + Math.floor(i / 4) + '-' + i % 4);
            const value = input.value.replace(/[！-～]/g, c => String.fromCharCode(c.charCodeAt(0) - 0xfee0)).replace(
                /　/g, ' ').trim();
            if (value && !/^-?[0-9]+(\.[0-9]+)?$/.test(value)) throw Error('整数または小数で入力してください。');
            input.value = value;
            form.set('v' + i, value);
        }
        // 空欄を飛ばし、入力された上下限の順序を測定項目ごとに確認する。
        for (let metric = 0; metric < series.length; metric++) {
            let previous = -Infinity;
            for (let column = 0; column < 4; column++) {
                const input = $('limit-' + metric + '-' + column);
                if (!input.value) continue;
                const value = Number(input.value);
                if (value < previous) {
                    const message = series[metric].name + 'の閾値は下限から上限へ小さい順に入力してください。';
                    input.setCustomValidity(message);
                    input.reportValidity();
                    input.setCustomValidity('');
                    throw Error(message);
                }
                previous = value;
            }
        }
        for (let i = 0; i < 4; i++) {
            form.set('d' + i, $('d-' + i).value);
            form.set('r' + i, $('r-' + i).value);
        }
        const r = await fetch('api/thresholds', {
            method: 'POST',
            body: form
        });
        const a = await r.json();
        if (!r.ok) throw Error(a.error || '設定失敗');
        if (source !== loadedSource) return;
        applyThreshold(a);
        fillSettings();
        $('settingMessage').textContent = '閾値をDBに保存しました。';
        render(current);
    } catch (ex) {
        $('settingMessage').textContent = ex.message;
    }
}

/** 設定済みの境界だけを単位付きの説明へ変換し、未設定を0として表示しない。 */
function thresholdText(i) {
    const r = limits[i];
    return ['重大下限未満 ', '注意下限未満 ', '注意上限超過 ', '重大上限超過 '].map((n, j) => r[j] === null ? '' : n + r[j]).filter(Boolean)
        .join(' / ') || '閾値：未設定';
}

/** 項目ごとの参考判定を集計する。古い測定や欠測は判定外とし、正式履歴は管理・保全で確認する。 */
function alarm(s, fresh) {
    const states = series.map((_, i) => fresh ? level(s, i) : 'unknown');
    const crit = states.filter(v => v === 'critical').length,
        warn = states.filter(v => v === 'warning').length,
        normal = states.filter(v => v === 'normal').length;
    const other = 4 - crit - warn - normal;
    const kind = crit ? 'bad' : warn ? 'warn' : other ? '' : 'good';
    pill($('alarmState'), `参考：重大 ${crit} ／ 注意 ${warn} ／ 判定外 ${other}`, kind);
}

/** 最後のサーバー時刻と取得後の経過から測定の鮮度を求める。最新行がない場合は無限大で未取得扱いにする。 */
function sampleAge(data) {
    return data?.latest ? Date.parse(data.serverTime) - Date.parse(data.latest.time) + Math.max(0, Date.now() -
        lastFetchMs) : Infinity;
}

/** 既存DOMを再利用して値・属性だけを差分反映する。自動更新時のちらつきと不要なレイアウト計算を減らす。 */
function updateStableChildren(parent, children) {
    /** 監視表示のノード構造を比較し、必要な属性・子要素だけを反映する。 */
    function sync(oldNode, newNode) {
        if (oldNode.nodeType !== newNode.nodeType || oldNode.nodeName !== newNode.nodeName) {
            oldNode.replaceWith(newNode);
            return;
        }
        if (oldNode.nodeType === Node.TEXT_NODE) {
            if (oldNode.nodeValue !== newNode.nodeValue) oldNode.nodeValue = newNode.nodeValue;
            return;
        }
        if (oldNode.nodeType !== Node.ELEMENT_NODE) return;
        for (const attr of [...oldNode.attributes])
            if (!newNode.hasAttribute(attr.name)) oldNode.removeAttribute(attr.name);
        for (const attr of [...newNode.attributes])
            if (oldNode.getAttribute(attr.name) !== attr.value) oldNode.setAttribute(attr.name, attr.value);
        const target = [...newNode.childNodes];
        for (let i = 0; i < target.length; i++) {
            if (oldNode.childNodes[i]) sync(oldNode.childNodes[i], target[i]);
            else oldNode.append(target[i]);
        }
        while (oldNode.childNodes.length > target.length) oldNode.lastChild.remove();
    }
    children.forEach((child, i) => {
        if (parent.childNodes[i]) sync(parent.childNodes[i], child);
        else parent.append(child);
    });
    while (parent.childNodes.length > children.length) parent.lastChild.remove();
}

let lastMetricSignature = "";
/**
 * 通常監視とショールームで、測定値・品質・閾値のカード構成を揃える。
 * 通常監視では過去値を明示して表示し、ショールームでは鮮度が確認できる値だけを表示する。
 */
function measurementCard(m, i, s, fresh, showPast = true) {
    const c = el('article', 'metric');
    c.dataset.level = fresh ? level(s, i) : 'unknown';
    c.dataset.stale = String(!!s && !fresh);
    c.style.setProperty('--accent', m.color);
    c.append(el('div', 'metric-name', m.name), el('div', 'metric-model', m.model + ' / NQ PORT' + (i <
        2 ? 1 : i === 2 ? 2 : 3)));
    // 数字を独立した要素にし、全画面で文字を拡大しても単位の領域に重ならないようにする。
    const reading = (fresh || showPast) && permitted(s, i) ? number(s, i) : '―';
    const val = el('div', 'value');
    val.style.setProperty('--metric-length', String(reading.length));
    val.append(el('span', 'metric-number', reading),
        el('small', '', m.unit));
    c.append(val);
    const [label, kind] = qInfo(s, i);
    const badge = el('span', 'pill ' + kind, label);
    const qr = el('div', 'quality');
    qr.append(badge);
    if (s && !fresh)
        qr.append(el('span', 'metric-reference', showPast ? '参考・過去値' : '鮮度要確認'));
    const [lv, lc] = levels[fresh ? level(s, i) : 'unknown'];
    qr.append(el('span', 'pill ' + lc, lv));
    // カードには設定の有無を表示し、境界値は既存の詳細表示と同じ説明を付ける。
    const limitLabel = el('div', 'limits', limits[i].some(value => value !== null) ? '閾値：設定済' : '閾値：未設定');
    limitLabel.setAttribute('aria-label', thresholdText(i));
    limitLabel.title = thresholdText(i);
    c.append(qr, limitLabel);
    return c;
}

/** 現在値を通信・測定品質・鮮度と併せて表示する。数値が存在しても古い値は正常な現在値として扱わない。 */
function acquisitionState(sample, fresh, unavailable = false) {
    if (unavailable) return ['取得不可', 'bad'];
    if (!sample) return ['未取得', ''];
    if (!fresh) return ['取得停止', 'warn'];
    if (!sample.communication) return ['PLC通信異常', 'bad'];
    if (sample.quality.some(value => value !== 'VALID' && value !== 'NOT_CONFIGURED')) return ['品質要確認', 'warn'];
    if (sample.quality.includes('NOT_CONFIGURED')) return ['センサー未設定', 'warn'];
    return ['正常', 'good'];
}

/** 現在値・通信状態を更新する。 */
function metrics(data) {
    const s = data?.latest;
    const age = sampleAge(data);
    const fresh = s && !failed && age <= systemProfile.staleSeconds * 1000 && age >= -5000;
    const signature = JSON.stringify([s, !!fresh, failed, limits]);
    if (signature === lastMetricSignature) return;
    lastMetricSignature = signature;
    if (signedIn) renderDiagnostics(s, fresh);
    $('latestTime').textContent = time(s?.time);
    alarm(s, fresh);
    const [status, tone] = acquisitionState(s, fresh, failed);
    pill($('plcState'), '取得状態：' + status, tone);
    updateStableChildren($('metrics'), series.map((metric, index) => measurementCard(metric, index, s, fresh)));
}
const NS = 'http://www.w3.org/2000/svg';

/** グラフ用のSVG要素を正しい名前空間で生成し、属性と文字を明示的に設定する。 */
function svgEl(tag, attrs = {}, text) {
    const e = document.createElementNS(NS, tag);
    for (const [k, v] of Object.entries(attrs))
        e.setAttribute(k, v);
    if (text !== undefined)
        e.textContent = text;
    return e;
}
/**
 * 描画枠の実寸から軸の位置を決める。SVGを縦横に引き伸ばさず、余白と文字を同じ尺度で保つ。
 * 比較画面など、描画前に実寸を取得できない呼出元には既定値を使う。
 */
function measurementBounds(width = 600, height = 130) {
    const w = width > 0 ? Math.max(150, Math.round(width)) : 600;
    const h = height > 0 ? Math.max(68, Math.round(height)) : 130;
    return {width: w, height: h, left: w < 275 ? 37 : 50, right: w - 12, top: 11, bottom: h - 23};
}

let chartSignature = '';
/** データと表示条件のシグネチャを比較し、変化した時だけグラフを更新する。欠測区間を直線で結んで誤った推移を示さない。 */
function renderCharts(data) {
    // 空ﾃﾞｰﾀや同じ取得結果ではSVGに一切触れない。選択条件の変更は別判定する。
    const rowsForSignature = data?.rows || [];
    // 診断原文や識別子を比較から除外し、描画に使う時刻・測定値・通信・品質だけを比較する。
    const graphRows = rowsForSignature.map(row => [row.time, row.values, row.communication, row.quality]);
    const plots = [...$('charts').querySelectorAll('.chart-plot')];
    const bounds = series.map((_, i) => measurementBounds(plots[i]?.clientWidth, plots[i]?.clientHeight));
    const signature = JSON.stringify([bounds, graphRows, graphRows.length ? [data.start, data.serverTime] : null,
        limits, systemProfile.gapSeconds, $('showUnverified').checked, $('movingAverage').checked
    ]);
    if (signature === chartSignature) return;
    chartSignature = signature;
    const rows = (data?.rows || []).slice().reverse();
    const show = $('showUnverified').checked;
    const start = Date.parse(data?.start) || Date.now() - 900000,
        end = Date.parse(data?.serverTime) || Date.now();
    updateStableChildren($('charts'), series.map((metric, index) => {
        const card = measurementChart(metric, index, rows, show, start, end, limits[index], [], bounds[index]);
        const heading = el('div', 'chart-card-heading');
        heading.append(card.firstChild);
        const plot = el('div', 'chart-plot');
        plot.append(card.firstChild);
        const opener = el('button', 'chart-open', '拡大 ↗');
        opener.type = 'button';
        opener.dataset.detailMetric = index;
        opener.setAttribute('aria-label', metric.name + 'のグラフを拡大');
        heading.append(opener);
        card.append(heading, plot);
        return card;
    }));
}

/** 監視と詳細で同じ品質・閾値・欠測ルールを適用して測定グラフを描画する。 */
function measurementChart(m, i, rows, show, start, end, thresholds = limits[i], compareRange = [],
        bounds = measurementBounds()) {
    const {width, height, left, right, top, bottom} = bounds;
    const card = el('article', 'chart');
    card.append(el('h3', '', m.name + '（' + m.unit + '）'));
    const svg = svgEl('svg', {
        viewBox: `0 0 ${width} ${height}`,
        role: 'img',
        'aria-label': m.name + '推移'
    });
    card.append(svg);
    const good = rows.filter(s => permitted(s, i, show));
    if (!good.length) {
        svg.append(svgEl('text', {
            x: width / 2,
            y: height / 2,
            'text-anchor': 'middle',
            'dominant-baseline': 'middle',
            fill: '#748797',
            'font-size': width < 245 ? 10 : 12
        }, '表示できる測定値がありません'));
        return card;
    }
    const vals = good.map(s => s.values[i]).concat(thresholds.filter(v => v !== null), compareRange);
    let lo = Math.min(...vals),
        hi = Math.max(...vals);
    const pad = Math.max((hi - lo) * .12, 2 * 10 ** (-m.digits));
    lo -= pad;
    hi += pad;
    const x = t => left + Math.max(0, Math.min(1, (Date.parse(t) - start) / (end - start || 1))) * (right - left);
    const y = v => top + (hi - v) / (hi - lo) * (bottom - top);
    // 軸ラベルが窮屈な枠では目盛り数を減らし、時刻と数値の重なりを防ぐ。
    const ySteps = height < 100 ? 2 : 4;
    const xSteps = width < 430 ? 2 : 4;
    for (let k = 0; k <= ySteps; k++) {
        const yy = top + k * (bottom - top) / ySteps;
        svg.append(svgEl('line', {
            x1: left,
            x2: right,
            y1: yy,
            y2: yy,
            stroke: '#dfe8ed'
        }), svgEl('text', {
            x: left - 6,
            y: yy + 4,
            'text-anchor': 'end',
            'font-size': 11,
            fill: '#5c7181'
        }, (hi - (hi - lo) * k / ySteps).toFixed(m.digits)));
    }
    for (let k = 0; k <= xSteps; k++) {
        svg.append(svgEl('text', {
            x: left + k * (right - left) / xSteps,
            y: bottom + 16,
            'text-anchor': k === 0 ? 'start' : k === xSteps ? 'end' : 'middle',
            'font-size': 11,
            fill: '#5c7181'
        }, jstShort.format(new Date(start + (end - start) * k / xSteps))));
    }
    for (let j = 0; j < 4; j++) {
        const v = thresholds[j];
        if (v !== null) {
            const line = svgEl('line', {
                x1: left,
                x2: right,
                y1: y(v),
                y2: y(v),
                stroke: j === 0 || j === 3 ? '#bd3343' : '#d59620',
                'stroke-width': 1.5,
                'stroke-dasharray': '7 3'
            });
            line.append(svgEl('title', {}, ['重大下限', '注意下限', '注意上限', '重大上限'][j] + ': ' + v));
            svg.append(line);
        }
    }
    // 無効・欠測・品質切替の境界は線でつながない。
    let paths = {
            VALID: [],
            UNVERIFIED: []
        },
        prev = null;
    for (const s of rows) {
        if (!permitted(s, i, show)) {
            prev = null;
            continue;
        }
        const q = s.quality[i];
        const t = Date.parse(s.time);
        const point = x(s.time).toFixed(2) + ',' + y(s.values[i]).toFixed(2);
        if (prev && prev.q === q && t - prev.t <= systemProfile.gapSeconds * 1000 && t >= prev.t)
            paths[q].push('L' + point);
        else {
            paths[q].push('M' + point);
            svg.append(svgEl('circle', {cx: x(s.time), cy: y(s.values[i]), r: 2, fill: m.color}));
        }
        prev = {
            q,
            t
        };
    }
    // 有効値10点の移動平均。欠測相当の時間差・無効行で窓を破棄し、空白区間をつながない。
    if ($('movingAverage').checked) {
        let windowValues = [],
            previousTime = null,
            path = '',
            connected = false;
        for (const sample of rows) {
            const t = Date.parse(sample.time);
            if (!permitted(sample, i, false) || previousTime !== null && t - previousTime >
                systemProfile.gapSeconds * 1000) {
                windowValues = [];
                connected = false;
            }
            previousTime = t;
            if (!permitted(sample, i, false)) continue;
            windowValues.push(sample.values[i]);
            if (windowValues.length > 10) windowValues.shift();
            if (windowValues.length === 10) {
                path += (connected ? ' L' : ' M') + x(sample.time) + ',' + y(average(windowValues));
                connected = true;
            }
        }
        if (path) svg.append(svgEl('path', {
            d: path,
            fill: 'none',
            stroke: '#c8dce9',
            'stroke-dasharray': '5 2',
            'stroke-width': 1.5
        }));
    }
    for (const q of ['VALID', 'UNVERIFIED'])
        if (paths[q].length)
            svg.append(svgEl('path', {
                d: paths[q].join(' '),
                fill: 'none',
                stroke: m.color,
                'stroke-width': 2,
                'stroke-linecap': 'round',
                ...(q === 'UNVERIFIED' ? {
                    'stroke-dasharray': '4 4',
                    opacity: .75
                } : {})
            }));
    return card;
}

/** 対象0件はnullを返す。平均計算で値を合算してから割らず、各値の寄与を加算する。 */
function average(a) {
    return a.length ? a.reduce((sum, v) => sum + v / a.length, 0) : null;
}

/** 統計値と品質件数を見出し付きの項目・値の組にし、縦位置を測定カード間で揃える。 */
function trendGroup(title, className, entries) {
    const group = el('section', 'trend-group ' + className);
    const list = el('dl');
    for (const [label, value] of entries) list.append(el('dt', '', label), el('dd', '', String(value)));
    group.append(el('h4', '', title), list);
    return group;
}

/** 選択期間の有効値から統計と12分割した時間帯の参考平均を表示する。欠測区間は補完しない。 */
function trend(data) {
    const rows = data?.rows || [],
        start = Date.parse(data?.start),
        end = Date.parse(data?.serverTime),
        mid = (start + end) / 2,
        reference = $('trendReference').checked;
    const comm = rows.filter(s => !s.communication).length;
    $('analysisSummary').replaceChildren(...[`対象 ${rows.length.toLocaleString()}件`, `通信異常 ${comm.toLocaleString()}件`,
        reference ? '参考集計（未確認値を含む）' : '有効値のみ集計', data?.truncated ? '上限10,000件：部分集計' : '選択期間内の取得分', failed ?
        '更新失敗：前回取得分' : ''
    ].filter(Boolean).map(t => el('span', '', t)));
    const cards = series.map((m, i) => {
        const valid = rows.filter(s => permitted(s, i, false)),
            ref = rows.filter(s => permitted(s, i, true) && s.quality[i] === 'UNVERIFIED'),
            used = reference ? valid.concat(ref) : valid;
        const vals = used.map(s => s.values[i]),
            avg = average(vals),
            first = average(used.filter(s => Date.parse(s.time) < mid).map(s => s.values[i])),
            last = average(used.filter(s => Date.parse(s.time) >= mid).map(s => s.values[i])),
            delta = first === null || last === null ? null : last - first;
        const fmt = v => v === null || !Number.isFinite(v) ? '―' : v.toFixed(m.digits);
        const dir = delta === null ? '判定不可' : Math.abs(delta) < 0.5 * 10 ** (-m.digits) ? '→ 横ばい' : delta >
            0 ? '↗ 上昇' : '↘ 下降';
        const states = valid.map(s => level(s, i));
        const configured = limits[i].some(v => v !== null);
        const c = el('article', 'trend-card');
        c.style.borderTop = '3px solid ' + m.color;
        const heading = el('div', 'trend-card-heading');
        heading.append(el('h3', '', m.name + '（' + m.unit + '）'),
            el('span', 'trend-direction', dir + (reference ? '（参考）' : '')));
        c.append(heading);
        const mainValue = el('p', 'trend-average');
        mainValue.append(el('span', '', '平均'), el('strong', '', fmt(avg)), el('span', '', m.unit));
        c.append(mainValue);

        // 計算結果は統計と品質・閾値に分け、時系列グラフと同じ測定項目のカード内にまとめる。
        const ordered = vals.slice().sort((a, b) => a - b);
        const median = ordered.length ? (ordered[Math.floor((ordered.length - 1) / 2)]
            + ordered[Math.floor(ordered.length / 2)]) / 2 : null;
        const sd = vals.length > 1 ? Math.sqrt(vals.reduce((sum, v) => sum + (v - avg) ** 2, 0)
            / (vals.length - 1)) : null;
        const stats = trendGroup('期間統計', 'trend-statistics', [
            ['最小', fmt(vals.length ? Math.min(...vals) : null)],
            ['最大', fmt(vals.length ? Math.max(...vals) : null)],
            ['中央値', fmt(median)],
            ['標準偏差（n-1）', fmt(sd)],
            ['変動幅', fmt(vals.length ? Math.max(...vals) - Math.min(...vals) : null)],
            ['前半→後半差', fmt(delta)]
        ]);
        const quality = trendGroup('品質・閾値', 'trend-quality', [
            ['有効 / 未確認', valid.length + ' / ' + ref.length],
            ['集計除外', rows.length - used.length],
            ['値なし（NULL）', rows.filter(s => s.values[i] === null).length],
            ['欠測', '周期未確定'],
            ['注意件数', configured && valid.length ? states.filter(v => v === 'warning').length : '―'],
            ['重大件数', configured && valid.length ? states.filter(v => v === 'critical').length : '―']
        ]);
        const buckets = Array.from({
            length: 12
        }, () => []);
        if (Number.isFinite(start) && end > start)
            for (const s of used) {
                const idx = Math.floor((Date.parse(s.time) - start) / (end - start) * 12);
                if (idx >= 0 && idx <= 12)
                    buckets[Math.min(idx, 11)].push(s.values[i]);
            }
        const points = buckets.map(average);
        const chart = el('div', 'trend-plot');
        chart.append(el('h4', '', '時間帯別平均の推移'));
        const svg = svgEl('svg', {
            viewBox: '0 0 320 130',
            role: 'img',
            'aria-label': m.name + '時間帯別平均'
        });
        chart.append(svg);
        const good = points.filter(v => v !== null);
        if (!good.length)
            svg.append(svgEl('text', {
                x: 160,
                y: 68,
                'text-anchor': 'middle',
                fill: '#748797'
            }, '集計できる測定値がありません'));
        else {
            let lo = Math.min(...good),
                hi = Math.max(...good);
            const pad = Math.max((hi - lo) * .12, 2 * 10 ** (-m.digits));
            lo -= pad;
            hi += pad;
            const x = j => 49 + (j + .5) * 260 / 12,
                y = v => 12 + (hi - v) / (hi - lo) * 88;
            for (let k = 0; k <= 4; k++) {
                const yy = 12 + k * 22;
                svg.append(svgEl('line', {
                    x1: 49,
                    x2: 309,
                    y1: yy,
                    y2: yy,
                    stroke: '#dfe8ed'
                }), svgEl('text', {
                    x: 44,
                    y: yy + 4,
                    'text-anchor': 'end',
                    fill: 'currentColor'
                }, fmt(hi - (hi - lo) * k / 4)));
                // グラフが小さいときも時刻を判読できるよう、開始・中央・終了の3点に絞る。
                if (k % 2 === 0) {
                    svg.append(svgEl('text', {
                        x: 49 + k * 65,
                        y: 117,
                        'text-anchor': k === 0 ? 'start' : k === 4 ? 'end' : 'middle',
                        fill: 'currentColor'
                    }, jstShort.format(new Date(start + (end - start) * k / 4))));
                }
            }
            let d = '',
                prev = false;
            points.forEach((v, j) => {
                if (v === null) {
                    prev = false;
                    return;
                }
                d += (prev ? ' L' : ' M') + x(j) + ',' + y(v);
                prev = true;
            });
            svg.append(svgEl('path', {
                d,
                fill: 'none',
                stroke: m.color,
                'stroke-width': 2,
                ...(reference ? {
                    'stroke-dasharray': '5 3'
                } : {})
            }));
            points.forEach((v, j) => {
                if (v !== null) {
                    const dot = svgEl('circle', {
                        cx: x(j),
                        cy: y(v),
                        r: 3,
                        fill: m.color
                    });
                    dot.append(svgEl('title', {}, fmt(v) + ' / ' + buckets[j].length + '件'));
                    svg.append(dot);
                }
            });
        }
        c.append(chart, stats, quality);
        return c;
    });
    updateStableChildren($('trendCards'), cards);
}

/** 現在の選択タブに必要な表示だけを更新し、取得結果を関連画面へ通知する。 */
function render(data) {
    metrics(data);
    if (activeTab === 'monitor')
        renderCharts(data);
    // 履歴表示はhistory.jsの独立検索で更新する。
    if (activeTab === 'trend') {
        setDisplayText($('scadaTrendIdentity'), data?.source ? (window.cwmScadaTitle?.(data.source) || data.source) : '');
        trend(data);
    }
    document.dispatchEvent(new CustomEvent('cwm-data'));
}

/** 9画面の表示とARIA状態を同時に切り替える。タブ固有の読込処理へイベントを通知する。 */
function selectTab(tab) {
    // ゲストのタブ操作では認証ダイアログだけを開き、保護APIを起動しない。
    if (!signedIn && tab !== 'monitor') {
        openLogin();
        return;
    }
    // 長い一覧の末尾からタブを移動した場合は、新しい画面の先頭へ戻す。
    const changed = activeTab !== tab;
    activeTab = tab;
    for (const id of ['monitor', 'historyPanel', 'trend', 'settings', 'overview', 'analysis', 'masters', 'operations',
            'management'
        ]) {
        $(id).hidden = id !== tab;
        $('tab-' + id).setAttribute('aria-selected', String(id === tab));
    }
    if (changed) {
        document.querySelector('main').scrollTop = 0;
        window.scrollTo(0, 0);
    }
    if (tab === 'settings') loadLimits($('source').value);
    render(current);
    document.dispatchEvent(new CustomEvent('cwm-tab', {
        detail: tab
    }));
}

/** 監視APIへ送る収集元と表示期間を現在の選択状態から確定する。 */
function params() {
    return new URLSearchParams({
        source: $('source').value,
        minutes: $('period').value
    });
}

/* 履歴の出力は検索確定条件に固定する。実処理はhistory.jsへ集約する。 */
/** 要求中の二重取得を防ぎ、条件が変わった古い応答は採用しない。取得失敗時は過去値を明示し、認証失効時は公開監視へ戻る。 */
async function refresh() {
    if (busy) {
        pending = true;
        return;
    }
    busy = true;
    const request = params().toString();
    try {
        const r = await fetch((signedIn ? 'api/measurements?' : 'api/realtime?') + request, {
            cache: 'no-store',
            signal: AbortSignal.timeout(15000)
        });
        if (r.status === 401) {
            location.replace('./');
            return;
        }
        if (!r.ok)
            throw Error('HTTP ' + r.status);
        const d = await r.json();
        if (request !== params().toString()) {
            pending = true;
            return;
        }
        if (!signedIn) {
            systemProfile.staleSeconds = d.staleSeconds;
            systemProfile.gapSeconds = d.gapSeconds;
        }
        current = d;
        failed = false;
        lastFetchMs = Date.now();
        const opts = d.sources.map(s => {
            const o = el('option', '', window.cwmScadaTitle?.(s) || s);
            o.value = s;
            return o;
        });
        if (!opts.length) {
            const o = el('option', '', '未登録');
            o.value = '';
            opts.push(o);
        }
        if (JSON.stringify([...$('source').options].map(o => [o.value, o.text])) !== JSON.stringify(opts.map(o => [o
                .value, o.text
            ]))) $('source').replaceChildren(...opts);
        const comparisonSource = $('compareSource').value;
        if (JSON.stringify([...$('compareSource').options].map(o => o.value)) !== JSON.stringify(['', ...d
            .sources]))
            $('compareSource').replaceChildren(...['', ...d.sources].map(s => {
                const option = el('option', '', s ? (window.cwmScadaTitle?.(s) || s) : '現在と同じ');
                option.value = s;
                return option;
            }));
        if (d.sources.includes(comparisonSource)) $('compareSource').value = comparisonSource;
        $('source').value = d.source || '';
        if (loadedSource !== d.source)
            loadLimits(d.source);
        pill($('dbState'), 'DB接続：正常', 'good');
        if (!d.latest)
            note('測定ﾃﾞｰﾀ未登録。収集ﾌﾟﾛｸﾞﾗﾑからの登録を待っています。');
        else if (Date.parse(d.serverTime) - Date.parse(d.latest.time) > systemProfile.staleSeconds * 1000 || Date
            .parse(d.latest.time) - Date.parse(d.serverTime) > 5000)
            note('最終ﾃﾞｰﾀが古い、または時刻同期に異常があります。収集・転送状態を確認してください。');
        else if (!d.latest.communication)
            note('PLC通信異常が記録されています。', 'error');
        else if (d.latest.quality.some(q => q !== 'VALID'))
            note('未確認・無効・未設定の測定項目があります。正常判定には使用しないでください。');
        else
            note('最新ﾃﾞｰﾀを取得しました。', 'good');
        render(d);

    } catch (e) {
        if (request !== params().toString()) {
            pending = true;
            return;
        }
        failed = true;
        pill($('dbState'), 'DB接続：異常', 'bad');
        note('ﾃﾞｰﾀ取得に失敗しました。DB接続設定・MariaDB・権限を確認してください。表示中の値は過去値です。', 'error');
        render(current);

    } finally {
        busy = false;
        if (pending) {
            pending = false;
            refresh();
        }
    }
}
/** 監視条件を変更した時に古い表示状態をクリアし、新しい条件で取り直す。収集元が変わった場合は閾値も再取得する。 */
function change() {
    current = null;
    failed = false;
    historyPage = 0;
    if (loadedSource !== $('source').value)
        loadLimits($('source').value);
    render(null);

    note('選択条件のﾃﾞｰﾀ取得中…');
    refresh();
}
$('source').addEventListener('change', change);
$('period').addEventListener('change', change);
$('refresh').addEventListener('click', refresh);
$('showUnverified').addEventListener('change', () => render(current));
$('movingAverage').addEventListener('change', () => render(current));
// ウィンドウやメニューの変更時にも描画領域の実寸に合わせて軸を更新する。
new ResizeObserver(() => {
    if (activeTab === 'monitor') renderCharts(current);
}).observe($('charts'));

$('auto').addEventListener('change', () => {
    if ($('auto').checked && activeTab === 'monitor')
        refresh();
});
for (const id of ['monitor', 'historyPanel', 'trend', 'settings', 'overview', 'analysis', 'masters', 'operations',
        'management'
    ])
    $('tab-' + id).addEventListener('click', () => selectTab(id));

$('trendReference').addEventListener('change', () => trend(current));
// 狭い画面では必要な測定項目・表示内容を選ぶ。統計計算や期間・品質条件には影響しない。
$('trendMetric').addEventListener('change', event => { $('trendCards').dataset.metric = event.target.value; });
$('trendView').addEventListener('change', event => { $('trendCards').dataset.view = event.target.value; });
$('thresholdForm').addEventListener('submit', saveLimits);
$('clearThreshold').addEventListener('click', () => {
    document.querySelectorAll('#thresholdRows input[id^=limit-]').forEach(e => e.value = '');
    $('settingMessage').textContent = '未保存：保存すると閾値が解除されます。';
});
$('reloadThreshold').addEventListener('click', () => loadLimits(loadedSource));
fillSettings();
setInterval(() => {
    if ($('auto').checked && !busy && !document.hidden && activeTab === 'monitor')
        refresh();
}, MONITOR_REFRESH_MS);
setInterval(() => {
    setDisplayText($('clock'), time(Date.now()));
    if (current?.latest && sampleAge(current) > systemProfile.staleSeconds * 1000) {
        metrics(current);
        if (!failed && Date.now() - lastFetchMs > systemProfile.staleSeconds * 1000)
            note('画面更新が停止しています。表示値の取得鮮度を確認してください。');
    }
}, 1000);
setDisplayText($('clock'), time(Date.now()));
render(null);
refresh();
