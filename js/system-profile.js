// ------------------------------------------------------------
// 機器構成・運用条件の説明をアプリへ組み込む。資料の過去の稼働記録を現時点の機器状態として表示しない。
// ------------------------------------------------------------
'use strict';
/** 仕様書の手順を転載せず、運用画面に必要な機器構成と判断上の制約を表示する。 */
function flow() {
    const sample = current?.latest;
    $('flowDiagram').replaceChildren(
        card('供給側 / 取付候補', ['ﾁﾗｰ → 供給配管 → 成形機・金型', 'GP-M010T：圧力・ｾﾝｻ温度 / NQ PORT1', 'FD-XS8・FD-XA1：流量 / NQ PORT3',
            '流量の実測・換算は未確認。品質状態を確認してください。'
        ]),
        card('戻り側 / 取付候補', ['成形機・金型 → 戻り配管 → ﾁﾗｰ', 'FI-T15：配管表面温度 / NQ PORT2', '表面温度は水温そのものではありません。',
            '本番の配管構成・設置位置は未確定です。'
        ]),
        card('選択収集元の記録', series.map((metric, i) => metric.name + ' ' + (permitted(sample, i, true) ? number(sample,
            i) : '―') + ' ' + metric.unit + ' / ' + qInfo(sample, i)[0])));
}
/** 成功記録は現在状態へ置き換えず、現在状態は測定行の時刻・通信・品質で判断する。 */
/** 確認済みの構成情報と未確認の実機条件を区別して表示する。画面から収集サービスやmapping_verifiedを変更しない。 */
function renderCollectionArchitecture() {
    $('collectionArchitecture').replaceChildren(
        card('制御・収集経路', ['IO-Linkｾﾝｻ → NQ-MP8L → EtherNet/IP → KV-X500 PORT2',
            'KV-X500 PORT1 → OPC UA（参照）→ Raspberry Pi', 'collector → SQLite → mysql_sync → MariaDB → Web',
            'Webは保存済み測定値を参照。PLCへの制御出力はありません。'
        ]),
        card('取得と鮮度', ['仕様参照 ' + systemProfile.revision + ' ／ 実装・稼働の版とは別管理', '目標収集 ' + systemProfile
            .collectionSeconds + '秒 ／ 通常DB転送 ' + systemProfile.syncSeconds + '秒', 'Web鮮度判定 ' + systemProfile
            .staleSeconds + '秒 ／ 実測時刻で判定', 'Pi・各serviceの状態は管理・保全のシステム状態で確認してください。資料のactive記録を現在状態として表示しません。'
        ]),
        card('公開仕様と受入条件', ['資料記録：PLC登録37変数 / OPC UA公開15変数', '15 NodeId・符号・倍率・測定精度は実機受入で確認します。',
            'mapping_verifiedは収集設定で管理し、Webから変更しません。', '停止中の4収集・処理ｻｰﾋﾞｽは受入前に有効化しません。'
        ]),
        card('測定値の扱い', ['PLCで物理量へ換算済みのDB値を使用し、Webで倍率を再適用しません。', '圧力：MPa、温度：℃、流量：mL/min',
            '0だけでｾﾝｻ正常を判断せず、communication_okと各品質を確認します。', 'UNVERIFIEDは参考表示、NOT_CONFIGUREDは未設定、NULLは欠測値として区別します。'
        ]));
}
if (signedIn) api('api/system-profile').then(profile => {
    if (typeof profile.revision === 'string') systemProfile = {
        ...systemProfile,
        ...profile
    };
    renderCollectionArchitecture();
    if (activeTab === 'overview') flow();
}).catch(() => {
    renderCollectionArchitecture();
    $('collectionArchitecture').append(el('p', '', '運用条件の取得に失敗しました。既定値で表示しています。'));
});
document.addEventListener('cwm-tab', event => {
    if (event.detail === 'operations') renderCollectionArchitecture();
});
