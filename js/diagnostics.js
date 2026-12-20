// ------------------------------------------------------------
// collector1.2.0の診断JSONを解釈する。旧形式、取得異常、型不一致、Heartbeat未確認を正常値に補完しない。診断原文はHTMLとして実行しない。
// ------------------------------------------------------------
'use strict';
// collector 1.2.0 の診断JSON。旧形式・欠測・不正値を正常に補完しない。
const diagnosticFields = [
    ['CommunicationOK', 'EtherNet/IP通信', 'bool'],
    ['Heartbeat', 'Heartbeat', 999999],
    ['GP_Valid', 'PORT1 通信ﾃﾞｰﾀ有効', 'bool'],
    ['GP_Error', 'PORT1 ｴﾗｰ', 127],
    ['FI_T_Valid', 'PORT2 通信ﾃﾞｰﾀ有効', 'bool'],
    ['FI_T_DataValid', 'PORT2 測定値有効', 'bool'],
    ['FI_T_Error', 'PORT2 ｴﾗｰ', 31],
    ['FD_X_Valid', 'PORT3 通信ﾃﾞｰﾀ有効', 'bool'],
    ['FD_X_Error', 'PORT3 ｴﾗｰ', 255],
    ['FD_X_Stability', 'PORT3 検出安定度', 7],
    ['FD_X_Alert', 'PORT3 ｱﾗｰﾄ', 'bool']
];
const diagnosticReasons = {
    OK: '正常',
    DIAGNOSTIC_READ: '診断値取得異常',
    VALID_FLAG_OR_ERROR: '有効ﾌﾗｸﾞ・ｴﾗｰ異常',
    FI_DATA_INVALID: 'FI測定値無効',
    FLOW_ENCODING_RANGE: '流量数値範囲異常',
    FLOW_NOT_DETECTABLE: '流量検出不能・未定義',
    FLOW_LOW_STABILITY_OR_ALERT: '流量安定度低・ｱﾗｰﾄ',
    COMM_OR_HEARTBEAT_OK: '通信異常',
    COMM_OR_HEARTBEAT_WAIT: 'Heartbeat確認待ち',
    COMM_OR_HEARTBEAT_STALE: 'Heartbeat停止',
    COMM_OR_HEARTBEAT_BAD: 'Heartbeat取得異常'
};

/** 診断JSONの連想オブジェクトを判定する。nullや配列を正常な診断構造として扱わない。 */
function diagnosticObject(value) {
    return value !== null && typeof value === 'object' && !Array.isArray(value);
}
/** JSONの版と形を確認する。上限超過・不正JSON・旧形式を例外で画面停止させず、未確認として扱う。 */
function parseDiagnostic(detail) {
    if (typeof detail !== 'string' || !detail || detail.length > 16384) return null;
    try {
        const d = JSON.parse(detail);
        return diagnosticObject(d) && d.version === '1.2.0' ? d : null;
    } catch (e) {
        return null;
    }
}
/** read_statusがOKで、型と値域も正しい診断値だけを採用する。欠測を数値0やfalseへ暗黙変換しない。 */
function diagnosticValue(d, key, type) {
    if (!diagnosticObject(d?.values) || !diagnosticObject(d?.read_status) || d.read_status[key] !== 'OK') return null;
    const v = d.values[key];
    return (type === 'bool' ? typeof v === 'boolean' : Number.isInteger(v) && v >= 0 && v <= type) ? v : null;
}

/** 通信・ポート別有効性・エラー・Heartbeat・品質理由を表示用の行へ変換する。 */
function diagnosticRows(d) {
    const states = {
        OK: '変化確認済',
        WAIT: '変化確認待ち',
        STALE: '停止',
        BAD: '取得異常'
    };
    const out = [
        ['Heartbeat状態', typeof d?.heartbeat_state === 'string' && Object.hasOwn(states, d.heartbeat_state) ? states[
            d.heartbeat_state] : '未確認']
    ];
    for (const [key, label, type] of diagnosticFields) {
        const v = diagnosticValue(d, key, type);
        let text = '未確認';
        if (v !== null) {
            if (key === 'FD_X_Alert') text = v ? 'あり' : 'なし';
            else if (type === 'bool') text = v ? '有効 / 正常' : '無効 / 異常';
            else if (key === 'FD_X_Stability') text = ({
                0: '0：検出不能',
                1: '1：低',
                2: '2：中低',
                3: '3：中高',
                4: '4：高'
            })[v] || `${v}：判定対象外`;
            else if (key.endsWith('_Error')) text = v === 0 ? '0：ｴﾗｰなし' : `${v}（0x${v.toString(16).toUpperCase()}）`;
            else text = String(v);
        }
        out.push([label, text]);
    }
    for (const [key, label] of [
            ['PressureMPa', '圧力'],
            ['TemperatureC', 'ｾﾝｻ温度'],
            ['FI_T_TemperatureC', '配管表面温度'],
            ['FlowMLMin', '流量']
        ]) {
        const r = diagnosticObject(d?.reasons) ? d.reasons[key] : null;
        out.push([label + ' 品質理由', typeof r === 'string' && Object.hasOwn(diagnosticReasons, r) ? diagnosticReasons[r] :
            typeof r === 'string' && r === key ? '測定値取得・数値異常' : '未確認'
        ]);
    }
    return out;
}
/** 診断の要約と原文をDOM要素で組み立てる。外部文字列はtextContentとして扱い、HTMLタグやイベント属性を実行させない。 */
function diagnosticContent(sample) {
    const root = document.createElement('div');
    root.className = 'diagnostic-content';
    const d = parseDiagnostic(sample?.detail);
    if (!d) {
        root.append(el('p', '', sample?.detail ? '旧形式・未対応の診断情報（原文参照）' : '診断情報なし'));
    } else if (!diagnosticObject(d.values) || !diagnosticObject(d.read_status)) {
        root.append(el('p', '', '取得異常・診断値未取得（原文参照）'));
    } else {
        const dl = el('dl', 'diagnostic-grid');
        for (const [label, value] of diagnosticRows(d)) {
            const item = el('div', 'diagnostic-item');
            item.append(el('dt', '', label), el('dd', '', value));
            dl.append(item);
        }
        root.append(dl);
    }
    if (typeof sample?.detail === 'string' && sample.detail) {
        const raw = el('details', 'diagnostic-raw');
        raw.append(el('summary', '', '診断原文'), el('pre', '', sample.detail.slice(0, 16384) + (sample.detail.length >
            16384 ? '…（画面表示上限・出力ﾌｧｲﾙ参照）' : '')));
        root.append(raw);
    }
    return root;
}
let diagnosticSignature = null;
/** 時刻・原文・鮮度が同じ場合は表示要素を維持する。診断値自体と、現在も新鮮な記録かどうかを分けて表示する。 */
function renderDiagnostics(sample, fresh) {
    const signature = JSON.stringify([sample?.time, sample?.detail, !!fresh]);
    if (signature === diagnosticSignature) return;
    diagnosticSignature = signature;
    const title = $('diagnosticStatus');
    title.textContent = !sample ? '未取得' : !fresh ? '過去値・鮮度要確認' : parseDiagnostic(sample.detail) ? '収集時の診断情報' :
    '未確認・旧形式';
    $('diagnosticBody').replaceChildren(diagnosticContent(sample));
}

/** 履歴1件の診断を折畳み表示にする。大きな原文で一覧の操作領域を占有しない。 */
function historyDiagnostic(sample) {
    const d = el('details', 'history-diagnostic');
    d.append(el('summary', '', sample.detail ? '診断詳細' : '診断情報なし'), diagnosticContent(sample));
    return d;
}
