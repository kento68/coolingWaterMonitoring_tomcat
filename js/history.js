// ------------------------------------------------------------
// 確定した検索条件とページを管理する。検索中に条件が変わった応答は破棄し、CSV/Excelにも同じ条件を渡す。
// ------------------------------------------------------------
'use strict';
// 履歴は自動更新せず、検索確定条件でﾍﾟｰｼﾞを移動する。古い応答による上書きを防止する。
let historyRequest = 0,
    historyCriteria = null,
    historyMappings = [];
const localJst = d => new Date(d.getTime() + 9 * 3600000).toISOString().slice(0, 19);
$('historyTo').value = localJst(new Date());
$('historyFrom').value = localJst(new Date(Date.now() - 3600000));

/** 既存設備マスタから工場・区分・設備の選択肢を構成し、取得できる条件だけを画面に出す。 */
function historyOptions() {
    const machines = masterData?.machines || [];
    for (const [id, key] of [
            ['historyFactory', 'factory'],
            ['historyCategory', 'category']
        ]) {
        const selected = $(id).value;
        $(id).replaceChildren(...['', ...new Set(machines.map(m => m[key]).filter(Boolean))].map(v => {
            const o = el('option', '', v || 'すべて');
            o.value = v;
            return o;
        }));
        $(id).value = selected;
    }
    const f = $('historyFactory').value,
        c = $('historyCategory').value;
    $('historyMachine').replaceChildren(el('option', '', 'すべて'), ...machines.filter(m => (!f || m.factory === f) && (!
        c || m.category === c)).map(m => {
        const o = el('option', '', m.machine_code);
        o.value = m.id;
        return o;
    }));
    $('historyMachine').firstChild.value = '';
}
document.addEventListener('cwm-masters', historyOptions);
$('historyFactory').onchange = historyOptions;
$('historyCategory').onchange = historyOptions;
/** 検索確定条件と要求番号を固定してDB側のページ検索を行う。再検索で古いダウンロード条件が残らないよう、出力リンクも更新する。 */
async function historySearch(page = 0, reuse = false) {
    const sequence = ++historyRequest;
    $('export').removeAttribute('href');
    $('xlsxExport').removeAttribute('href');
    $('prevPage').disabled = true;
    $('nextPage').disabled = true;
    try {
        let query = reuse && historyCriteria ? new URLSearchParams(historyCriteria) : new URLSearchParams({
            source: $('source').value,
            from: $('historyFrom').value,
            to: $('historyTo').value,
            quality: $('filter').value,
            sort: $('historySort').value,
            side: $('historySide').value,
            page: 0
        });
        query.set('page', page);
        // 異なるDBをJOINせず、設備ﾏｽﾀと明示設定から収集元の適合を確認する。
        if (!reuse && ($('historyFactory').value || $('historyCategory').value || $('historyMachine').value)) {
            const overview = await api('api/overview');
            if (sequence !== historyRequest) return;
            const mapping = overview.items.find(x => x.source === query.get('source'));
            const m = masterData?.machines.find(x => x.id === mapping?.machineId);
            if (!m || $('historyFactory').value && m.factory !== $('historyFactory').value || $('historyCategory')
                .value && m.category !== $('historyCategory').value || $('historyMachine').value && m.id !== $(
                    'historyMachine').value) throw Error('選択収集元が設備条件に一致しません。収集元と設備の紐付けを確認してください。');
        }
        $('rowCount').textContent = '検索中…';
        const d = await api('api/history?' + query);
        if (sequence !== historyRequest) return;
        historyCriteria = query.toString();
        historyPage = d.page;
        $('history').replaceChildren(...d.rows.map(s => {
            const tr = el('tr');
            const stamp = el('td', '', time(s.time));
            stamp.append(el('small', 'sub', s.machineName + ' ／ ' + ({CORE:'コア側',CAVITY:'キャビ側'}[s.side] || '未設定')));
            tr.append(stamp);
            for (let i = 0; i < 4; i++) {
                const td = el('td', 'num', number(s, i));
                td.append(el('span', 'sub', qInfo(s, i)[0]));
                tr.append(td);
            }
            const diagnostic = el('td', '');
            diagnostic.append(historyDiagnostic(s));
            tr.append(el('td', '', s.communication ? '正常' : '異常'), diagnostic);
            return tr;
        }));
        $('rowCount').textContent = `このﾍﾟｰｼﾞ ${d.rows.length}件 ／ 1ﾍﾟｰｼﾞ50件・DB側検索`;
        $('pageLabel').textContent = `${d.page+1}ﾍﾟｰｼﾞ`;
        $('prevPage').disabled = d.page === 0;
        $('nextPage').disabled = !d.more;
        for (const [id, format] of [
                ['export', 'csv'],
                ['xlsxExport', 'xlsx']
            ]) {
            const exportQuery = new URLSearchParams(query);
            exportQuery.set('page', 0);
            exportQuery.set('format', format);
            $(id).href = 'api/history-export?' + exportQuery;
            $(id).classList.remove('disabled');
            $(id).setAttribute('aria-disabled', 'false');
        }
    } catch (ex) {
        if (sequence !== historyRequest) return;
        $('history').replaceChildren();
        $('rowCount').textContent = ex.message;
    }
}
$('historySearch').onclick = () => historySearch();
$('prevPage').onclick = () => historySearch(historyPage - 1, true);
$('nextPage').onclick = () => historySearch(historyPage + 1, true);
document.addEventListener('cwm-tab', e => {
    if (e.detail === 'historyPanel' && !historyCriteria) historySearch();
});
