// グラフ詳細の時間窓・統計・一覧を同期する。監視の再取得時にもズームとページを保持する。
'use strict';
let detailMetric = 0;
let detailSnapshot = null;
let detailPage = 0;
let detailRendered = null;
let detailPointer = null;
const detailPageSize = 6;

/** 選んだ測定項目を開き、詳細条件を監視画面の期間に合わせる。 */
function openChartDetail(index) {
    detailMetric = index;
    detailSnapshot = current;
    detailPage = 0;
    detailRendered = null;
    detailPointer = null;
    $('detailPeriod').value = $('period').value;
    $('detailZoom').value = '1';
    $('detailPan').value = '100';
    $('chartDetail').showModal();
    renderChartDetail();
}

/** 詳細画面の描画枠・表示する時間窓に合わせてグラフ、統計、一覧を同期する。 */
function renderChartDetail() {
    if (!$('chartDetail').open) return;
    // 拡大中は同じ取得分を使い、監視の自動更新で時刻範囲や一覧のページが動かないようにする。
    detailSnapshot ??= current;
    const rows = detailSnapshot?.rows || [];
    const dataEnd = Date.parse(detailSnapshot?.serverTime) || Date.now();
    const dataStart = Date.parse(detailSnapshot?.start) || dataEnd - Number($('period').value) * 60000;
    const span = (dataEnd - dataStart) / Number($('detailZoom').value);
    const pan = Number($('detailPan').value) / 100;
    const start = dataStart + (dataEnd - dataStart - span) * pan;
    const end = start + span;
    const i = detailMetric;
    const metric = series[i];
    const show = $('showUnverified').checked;
    const moving = $('movingAverage').checked;
    const viewRows = rows.filter(row => {
        const stamp = Date.parse(row.time);
        return stamp >= start && stamp <= end && (show || row.quality[i] !== 'UNVERIFIED');
    });
    const values = viewRows.filter(row => permitted(row, i, false)).map(row => row.values[i]);
    const visibleSamples = viewRows.map(row => [row.time, row.values[i], row.communication, row.quality[i]]);
    const plotArea = $('detailPlot');
    const bounds = measurementBounds(plotArea.clientWidth, plotArea.clientHeight);
    const {left, right, top, bottom} = bounds;
    const signature = JSON.stringify([bounds, i, visibleSamples, [start, end], show, moving,
        limits[i], systemProfile.gapSeconds, detailPage, failed, detailSnapshot?.truncated]);
    if (detailRendered === signature) return;
    detailRendered = signature;
    $('chartDetailTitle').textContent = metric.name + '（' + metric.unit + '）';
    $('detailPan').disabled = span >= dataEnd - dataStart;
    $('detailWindow').textContent = time(start) + ' ～ ' + time(end) + ' JST'
        + (failed ? ' ／ 過去値' : '') + (detailSnapshot?.truncated ? ' ／ 取得上限あり' : '');
    const label = value => Number.isFinite(value) ? value.toFixed(metric.digits) : '―';
    $('detailStats').textContent = '有効 ' + values.length + '件 ／ 最小 '
        + label(values.length ? Math.min(...values) : null) + ' ／ 最大 '
        + label(values.length ? Math.max(...values) : null) + ' ／ 平均 ' + label(average(values));

    // 線は既存の品質・欠測・閾値の描画を再利用する。一覧で隠す未確認点も欠測境界として渡す。
    const chronological = rows.filter(row => {
        const stamp = Date.parse(row.time);
        return stamp >= start && stamp <= end;
    }).reverse();
    const nextPlot = measurementChart(metric, i, chronological, show, start, end, limits[i], [], bounds)
        .querySelector('svg');
    const plotted = chronological.filter(row => permitted(row, i, show));
    nextPlot.append(svgEl('line', {
        class: 'detail-cursor', y1: top, y2: bottom, stroke: 'currentColor', 'stroke-dasharray': '3 3', hidden: ''
    }));
    // 取得ごとにSVGを作り直して差し替えると、指している測定値やフォーカスが途切れる。
    // 要素を差分更新し、マウスが止まっていても同じ画面位置から最新の時刻を調べ直す。
    updateStableChildren(plotArea, [nextPlot]);
    const plot = plotArea.firstElementChild;
    const cursor = plot.querySelector('.detail-cursor');
    const tooltip = $('detailTooltip');
    function inspect() {
        const transform = plot.getScreenCTM();
        const point = detailPointer && transform
            ? new DOMPoint(detailPointer.x, detailPointer.y).matrixTransform(transform.inverse()) : null;
        if (!plotted.length || !point || point.x < left || point.x > right || point.y < top || point.y > bottom) {
            cursor.setAttribute('hidden', '');
            setDisplayText(tooltip, plotted.length ? 'グラフを指すと、最も近い時刻の測定値を表示します。' : '');
            return;
        }
        const target = start + (point.x - left) / (right - left) * span;
        // 時刻順の配列から最寄りの測定行を二分探索する。
        let low = 0;
        let high = plotted.length - 1;
        while (low < high) {
            const middle = (low + high) >>> 1;
            if (Date.parse(plotted[middle].time) < target) low = middle + 1;
            else high = middle;
        }
        const sample = low && target - Date.parse(plotted[low - 1].time) < Date.parse(plotted[low].time) - target
            ? plotted[low - 1] : plotted[low];
        const x = left + (Date.parse(sample.time) - start) / span * (right - left);
        cursor.setAttribute('x1', x);
        cursor.setAttribute('x2', x);
        cursor.removeAttribute('hidden');
        setDisplayText(tooltip, time(sample.time) + ' ／ ' + label(sample.values[i]) + ' ' + metric.unit
            + ' ／ ' + qInfo(sample, i)[0]);
    }
    plot.onpointermove = plot.onpointerdown = event => {
        detailPointer = { x: event.clientX, y: event.clientY };
        inspect();
    };
    plot.onpointerleave = () => {
        detailPointer = null;
        inspect();
    };
    inspect();

    const pages = Math.max(1, Math.ceil(viewRows.length / detailPageSize));
    detailPage = Math.min(detailPage, pages - 1);
    const pageRows = viewRows.slice(detailPage * detailPageSize, (detailPage + 1) * detailPageSize);
    const detailRows = pageRows.map(row => {
        const tr = el('tr');
        const qi = qInfo(row, i);
        tr.append(el('td', '', time(row.time)), el('td', '', label(row.values[i])), el('td', '', qi[0]));
        return tr;
    });
    if (!detailRows.length) {
        const row = el('tr');
        const cell = el('td', 'detail-empty-row', '表示期間内の測定記録はありません。');
        cell.colSpan = 3;
        row.append(cell);
        detailRows.push(row);
    }
    $('chartDetail').classList.toggle('detail-no-rows', !pageRows.length);
    updateStableChildren($('detailRows'), detailRows);
    $('detailPageText').textContent = (detailPage + 1) + ' / ' + pages + ' ページ（' + viewRows.length + '件）';
    $('detailPrev').disabled = !detailPage;
    $('detailNext').disabled = detailPage >= pages - 1;
}

$('charts').addEventListener('click', event => {
    const opener = event.target.closest('[data-detail-metric]');
    if (opener) openChartDetail(Number(opener.dataset.detailMetric));
});
$('closeChartDetail').onclick = () => $('chartDetail').close();
$('detailPeriod').onchange = () => {
    detailSnapshot = null;
    $('period').value = $('detailPeriod').value;
    detailPage = 0;
    change();
};
for (const id of ['detailZoom', 'detailPan']) {
    $(id).oninput = () => {
        detailPage = 0;
        renderChartDetail();
    };
}
$('detailPrev').onclick = () => { detailPage--; renderChartDetail(); };
$('detailNext').onclick = () => { detailPage++; renderChartDetail(); };
$('chartDetail').addEventListener('close', () => { detailSnapshot = null; });
document.addEventListener('cwm-data', renderChartDetail);
new ResizeObserver(renderChartDetail).observe($('detailPlot'));
