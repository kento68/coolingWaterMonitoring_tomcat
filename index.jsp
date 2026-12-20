<%@ page contentType="text/html; charset=UTF-8" pageEncoding="UTF-8" session="false" %>
<!DOCTYPE html>
<html lang="ja">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>冷却水見える化</title>
<link rel="stylesheet" href="${pageContext.request.contextPath}/css/app-common.css?v=20261218-v096dev">
<%-- 工場管制塔をｲﾒｰｼﾞした共通ﾃｰﾏ。機能ID・送信先は維持する。 --%>
<link rel="stylesheet" href="${pageContext.request.contextPath}/css/control-room.css?v=098-zoom">
<link rel="stylesheet" href="css/scada.css?v=098-showroom-unit">
<link rel="stylesheet" href="css/monitor-theme.css?v=098-layout-tidy">
</head>
<body data-signed-in="<%= servlet.Login.user(request) != null %>">
<header>
<div>
<div class="eyebrow">COOLING WATER  /  CONTROL ROOM</div>
<h1>冷却水見える化</h1>
</div>
<div class="topright"><button type="button" id="monitorMenuToggle" aria-expanded="false" aria-controls="monitorMenu">☰ メニュー</button><label><input type="checkbox" id="scadaTheme">ライト</label><label><input type="checkbox" id="scadaBlink">重大点滅</label>
<span id="dbState" class="pill">接続確認中</span>
<div id="clock">―</div>
<% model.User viewer = servlet.Login.user(request); %>
<span id="loginUser"><%= viewer == null ? "閲覧専用" : util.Inputs.html(viewer.name() + " / " + viewer.role()) %></span>
<% if (viewer == null) { %>
<button type="button" id="headerLogin" aria-haspopup="dialog">ログイン</button>
<% } %>

<%-- 認証後は権限に応じた操作を許可し、終了時にはセッションを破棄する。 --%>
<form id="adminModeExit" <%= viewer == null ? "hidden" : "" %> action="${pageContext.request.contextPath}/Logout" method="post">
<input type="hidden" name="csrf" id="csrf" value="<%=util.Inputs.html(viewer == null ? null : request.getSession(false).getAttribute("csrfToken"))%>">
<button type="submit">ﾛｸﾞｱｳﾄ</button>
</form>
</div>
</header>
<% if (viewer == null) { %>
<%-- 一覧の取得はボタン操作後。認証とCSRFの検証は既存のLogin Servletで行う。 --%>
<dialog id="loginDialog" class="cwm-dialog login-dialog" aria-labelledby="headerLoginTitle">
<div class="dialog-heading"><h2 id="headerLoginTitle">担当者ログイン</h2><button type="button" id="closeLogin">閉じる</button></div>
<form id="headerLoginForm" action="${pageContext.request.contextPath}/Login" method="post">
<input type="hidden" name="csrf">
<label for="headerLoginChoice">担当者</label>
<%-- 候補はダイアログ内で開き、担当者IDは既存フォームの項目名で送信する。 --%>
<button type="button" id="headerLoginChoice" aria-expanded="false" aria-controls="headerLoginId" disabled>担当者を選択してください</button>
<select id="headerLoginId" name="name" aria-label="担当者一覧" size="5" hidden></select>
<label for="headerLoginPin">PIN（3～4文字）</label>
<input id="headerLoginPin" name="pass" type="password" autocomplete="current-password" maxlength="4" required>
<p id="headerLoginMessage" role="status"></p>
<button type="button" id="retryHeaderLogin" hidden>担当者一覧を再取得</button>
<button class="primary" id="headerLoginSubmit" type="submit" disabled>ログイン</button>
</form>
</dialog>
<% } %>
<nav id="monitorMenu" hidden aria-labelledby="monitorMenuTitle">
<h2 id="monitorMenuTitle">メニュー</h2>
<div class="monitor-menu-items" role="tablist" aria-labelledby="monitorMenuTitle" aria-orientation="vertical">
<button role="tab" id="tab-monitor" aria-controls="monitor" aria-selected="true">▦ ﾘｱﾙﾀｲﾑ監視</button>
<button role="tab" id="tab-historyPanel" aria-controls="historyPanel" aria-selected="false">≡ 測定履歴</button>
<button role="tab" id="tab-trend" aria-controls="trend" aria-selected="false">↗ 傾向分析</button>
<button role="tab" id="tab-settings" aria-controls="settings" aria-selected="false">⚙ 閾値設定</button>
<button role="tab" id="tab-overview" aria-controls="overview" aria-selected="false">▦ 全設備監視</button>
<button role="tab" id="tab-analysis" aria-controls="analysis" aria-selected="false">↗ 比較・詳細分析</button>
<button role="tab" id="tab-masters" aria-controls="masters" aria-selected="false">≡ 共通ﾏｽﾀ</button>
<button role="tab" id="tab-operations" aria-controls="operations" aria-selected="false">⚙ 運用・帳票</button>
<button role="tab" id="tab-management" aria-controls="management" aria-selected="false">⚙ 管理・保全</button>
</div>
</nav>
<main>
<section class="toolbar">
<label>収集元 <select id="source">
<option value="">取得中</option>
</select>
</label>
<label>表示期間 <select id="period">
<option value="5">直近5分</option>
<option value="15" selected>直近15分</option>
<option value="60">直近60分</option>
<option value="120">直近120分</option>
</select>
</label>
<label class="check">
<input type="checkbox" id="auto" checked> 自動更新（1秒）</label>
<button id="refresh">更新</button><button id="monitorScreen" type="button">全画面</button>
<span class="toolbar-time">最終取得：<span id="latestTime">―</span> JST</span>
</section>
<div id="notice" role="status" class="notice">ﾃﾞｰﾀﾍﾞｰｽへ接続しています。</div>
<%-- 測定APIの値・品質・鮮度を表示する。欠測を0にせず、診断原文は必要時にだけ展開する。 --%>
<section id="monitor" role="tabpanel" aria-labelledby="tab-monitor" class="panel monitor-panel">
<div class="sectionhead">
<h2>リアルタイム監視</h2><button id="exitMonitorScreen" type="button" hidden>全画面終了</button>
<div class="status-group">
<span id="alarmState" class="pill">閾値判定：未確認</span>
<span id="plcState" class="pill">取得状態：未取得</span>
</div>
</div>
<%-- 実測値を使用する冷却系統図。GP-M010Tの温度とFI-T15の表面温度を区別する。 --%>
<div class="scada-stage">
<section class="scada" aria-labelledby="scadaTitle">
<div class="scada-heading"><div><h2 id="scadaTitle">冷却水系統</h2><span id="scadaIdentity"></span></div>
<strong id="scadaDiagnosis" role="status">判定不可</strong>
<div><button type="button" id="scadaShow">ショールーム</button> <button type="button" id="scadaExit" hidden>通常表示へ</button></div></div>
<div class="scada-diagram" id="scadaDiagram" data-state="unknown" aria-label="冷却水供給装置と成形機の循環系統">
<%-- 機器・配管の位置はD案の概念図に合わせる。計測値は上の系統選択に連動する。 --%>
<div class="scada-schematic">
<svg viewBox="0 0 760 355" preserveAspectRatio="none" class="scada-drawing" aria-hidden="true">
<defs>
    <g id="cwmFan"><circle r="16" class="machine-panel"/><path d="M0 0C-22-4-10-21 0-6C8-21 23-3 6 1C14 18-5 23-4 6C-17 12-21-1 0 0Z"/><circle r="3"/></g>
    <g id="cwmValve"><path d="M-11-5L11 5V-5L-11 5Z"/><path d="M0 0V-11H7"/></g>
</defs>
<g class="return-pipe"><path class="pipe-shell" d="M577 222H541Q533 222 533 230V240Q533 249 524 249H208Q199 249 199 240V230Q199 222 190 222H166"/><path class="pipe-water" d="M577 222H541Q533 222 533 230V240Q533 249 524 249H208Q199 249 199 240V230Q199 222 190 222H166"/><path class="pipe-flow" d="M577 222H541Q533 222 533 230V240Q533 249 524 249H208Q199 249 199 240V230Q199 222 190 222H166"/></g>
<g class="supply-pipe"><path class="pipe-shell" d="M166 144H190Q199 144 199 135V120Q199 111 208 111H524Q533 111 533 120V135Q533 144 542 144H577"/><path class="pipe-water" d="M166 144H190Q199 144 199 135V120Q199 111 208 111H524Q533 111 533 120V135Q533 144 542 144H577"/><path class="pipe-flow" d="M166 144H190Q199 144 199 135V120Q199 111 208 111H524Q533 111 533 120V135Q533 144 542 144H577"/></g>
<g id="scadaSupplyUnit" class="scada-equipment" transform="translate(52 105)">
    <rect x="0" y="0" width="114" height="148" rx="3"/><rect x="8" y="8" width="98" height="90" class="machine-panel"/>
    <use href="#cwmFan" x="57" y="31"/><use href="#cwmFan" x="57" y="73"/>
    <rect x="8" y="105" width="98" height="33" class="machine-panel"/><path d="M15 113H99M15 121H99M15 129H99"/>
    <path d="M10 148v8h13v-8m68 0v8h13v-8"/>
    <text x="57" y="-13" class="equipment-label">冷却水供給装置</text><text x="57" y="170">循環ユニット</text>
</g>
<g id="scadaMoldingMachine" class="scada-equipment" transform="translate(576 135)">
    <path d="M0 76h140v28H0zM5 104v9h15v-9m100 0v9h15v-9"/>
    <rect x="8" y="83" width="31" height="14" class="machine-panel"/><rect x="45" y="83" width="39" height="14" class="machine-panel"/><rect x="91" y="83" width="41" height="14" class="machine-panel"/>
    <rect x="2" y="6" width="61" height="70" rx="4"/><rect x="9" y="13" width="23" height="54" class="machine-panel"/><rect x="36" y="13" width="20" height="54" class="machine-panel"/>
    <path d="M14 21h10v37H14m31-37h7v37h-7M12 36h12m20 0h9"/>
    <path d="M63 28h34v31H63zM69 35h20m-20 7h20m-20 7h20M98 28h32v31H98zM104 28v31m7-31v31m7-31v31m7-31v31"/>
    <path d="M97-9h30v9l-10 17v11h-10V17L97 0zM98 0h28M77 59v17m30-17v17"/>
    <text x="70" y="-23" class="equipment-label">横型射出成形機</text><text x="70" y="133">冷却水接続口</text>
</g>
<g class="scada-equipment scada-instruments">
    <use href="#cwmValve" x="223" y="111"/><use href="#cwmValve" x="223" y="249"/>
    <text x="223" y="132">バルブ</text><text x="223" y="270">バルブ</text>
    <rect x="348" y="89" width="22" height="15" rx="2"/><path d="M352 94h14m-7 10v7"/>
    <rect x="487" y="102" width="28" height="18" rx="2"/><path d="M494 102v18m14-18v18"/>
    <rect x="494" y="159" width="17" height="33" rx="2"/><path d="M498 165h9m-9 6h9m-9 6h9m-9 6h9m-5-24v-39" class="meter-link"/>
    <text x="502" y="205">FD-XA1</text><text x="502" y="216">アンプ</text>
    <rect x="365" y="241" width="22" height="16" rx="2"/><path d="M376 257v7"/>
</g>
<g class="scada-sensor-leaders">
    <path id="scadaLeader0"/><path id="scadaLeader1"/>
    <path id="scadaLeader2"/><path id="scadaLeader3"/>
</g>
<text class="flow-label" x="375" y="143">供給側 →</text>
<text class="flow-label" x="375" y="233">← 戻り側</text>
</svg>
<div class="scada-sensors" id="scadaSensors"></div>
</div>
</div>
<div class="scada-legend"><span>供給側</span><span>戻り側</span><span>注意</span><span>重大</span><span>センサーを選択して詳細表示</span></div>
<div class="scada-status"><span id="scadaTransmission"></span><span id="scadaTrend"></span></div>

<%-- ショールームの4枚の測定カード。通常監視と同じ表示構成で、鮮度を確認できる値を表示する。 --%>
<section class="scada-digital scada-readouts" id="scadaDigital" aria-labelledby="scadaDigitalTitle">
<h2 id="scadaDigitalTitle">現在の測定値</h2>
<div id="scadaDigitalMeters" class="metrics"></div>
</section>
<div id="scadaTourControls" hidden><label>巡回間隔（秒） <input type="number" id="scadaTourSeconds" value="15" min="3" max="3600"></label>
<button type="button" id="scadaTour">巡回開始</button></div>
</section>
<section class="scada-trend-panel" aria-labelledby="scadaTrendTitle">
<div class="sectionhead">
<div>
<h2 id="scadaTrendTitle">測定値推移</h2>
<p>有効：実線 ／ 未確認：点線 ／ 閾値：黄・赤の横線</p>
</div>
<%-- グラフの表示条件をまとめ、狭い枠ではラベル単位で折り返す。 --%>
<div class="chart-toggles">
<label class="check"><input type="checkbox" id="showUnverified" checked> 未確認値を表示</label>
<label class="check"><input type="checkbox" id="movingAverage">移動平均（有効10点）</label>
</div>
</div>
<div id="charts" class="charts"></div>
</section>
</div>
<aside class="scada-readouts" aria-labelledby="scadaReadoutTitle">
<h2 id="scadaReadoutTitle">現在の測定値</h2>
<div class="metrics" id="metrics"></div>
</aside>
<%-- 診断は必要時だけ展開し、監視画面の表示領域と差分更新を維持する。 --%>
<div class="monitor-diagnostics">
<details class="diagnostic-panel">
<summary>収集・通信診断 <span id="diagnosticStatus"><%= viewer == null ? "要ログイン" : "未取得" %></span></summary>
<div id="diagnosticBody">
<% if (viewer == null) { %><p>診断詳細を表示するには、画面上部のログインから認証してください。</p><% } %>
</div>
</details>
<details class="diagnostic-panel" id="scadaDetails">
<summary>正常範囲・安定度・異常履歴</summary>
<div class="scada-detail-body">
<p>配管色はGP-M010Tのセンサ温度を使用します。FI-T15は配管表面温度です。</p>
<div class="scada-detail-controls">
<label for="scadaCold">低温表示の目安（℃）<input id="scadaCold" type="number" step="0.1" min="-100" max="200"></label>
<label for="scadaMin">安定度の最小有効点数<input id="scadaMin" type="number" value="30" min="2" max="10000"></label>
<label for="scadaTarget">正常範囲内の目標割合（%）<input id="scadaTarget" type="number" value="95" min="0" max="100"></label>
</div>
<h3>正常範囲・安定度</h3>
<div id="scadaStatistics" class="scada-table"></div>
<h3>異常履歴</h3>
<div id="scadaAlarms" class="scada-table"></div>
</div>
</details>
</div>
<p class="footnote">画面は現行RUNNING閾値による参考判定です。正式な異常・復旧履歴は管理・保全ﾀﾌﾞを参照。</p>
</section>
<%-- 期間・品質・設備条件をHistoryServletへ渡す。検索後の出力とページ切替は確定条件を引き継ぐ。 --%>
<section id="historyPanel" role="tabpanel" aria-labelledby="tab-historyPanel" class="panel" hidden>
<div class="sectionhead"><h2>測定履歴</h2></div>
<%-- 日時は日本時間・開始含む／終了含まない。品質と収集元は完全一致。 --%>
<div class="history-conditions">
<label>工場<select id="historyFactory"><option value="">すべて</option></select></label>
<label>製造区分<select id="historyCategory"><option value="">すべて</option></select></label>
<label>設備<select id="historyMachine"><option value="">すべて</option></select></label>
<label>開始（JST）<input type="datetime-local" id="historyFrom" step="1" required></label>
<label>終了（JST・含まない）<input type="datetime-local" id="historyTo" step="1" required></label>
<label>監視区分<select id="historySide"><option value="">すべて</option><option value="CORE">コア側</option><option value="CAVITY">キャビ側</option><option value="UNSET">未設定</option></select></label>
<label>並び順<select id="historySort"><option value="desc">新しい順</option><option value="asc">古い順</option></select></label>
<label>品質絞込 <select id="filter">
<option value="all">すべて</option>
<option value="valid">全項目有効</option>
<option value="review">未確認・異常・未設定あり</option>
<option value="comm">通信異常</option>
</select>
</label>
<button id="historySearch" type="button">検索</button>
</div>
<div class="workbench-actions">
<p id="rowCount" role="status">―</p>
<a class="button disabled" id="export" aria-disabled="true">CSV出力（最大10,000件）</a>
<a class="button disabled" id="xlsxExport">Excel出力</a>
</div>
<p class="footnote">収集元は上部で選択。設備条件は冷却水DBの現行の紐付けを使います。</p>
<div class="tablewrap history-table">
<table>
<thead>
<tr>
<th>取得日時（JST）</th>
<th>圧力 MPa</th>
<th>ｾﾝｻ温度 ℃</th>
<th>配管温度 ℃</th>
<th>流量 mL/min</th>
<th>PLC通信</th>
<th>詳細</th>
</tr>
</thead>
<tbody id="history">
</tbody>
</table>
</div>
<div class="pagination">
<button id="prevPage">前へ</button>
<span id="pageLabel">1 / 1</span>
<button id="nextPage">次へ</button>
</div>
</section>
<%-- 有効値を基本に統計を算出する。未確認値の参考集計は利用者が明示的に選択した場合だけ行う。 --%>
<section id="trend" role="tabpanel" aria-labelledby="tab-trend" class="panel" hidden>
<div class="sectionhead trend-heading">
<div>
<h2>傾向分析</h2>
<p id="scadaTrendIdentity"></p>
</div>
<div class="trend-controls">
<label class="trend-metric-control">測定項目
<select id="trendMetric">
<option value="0">圧力</option>
<option value="1">センサ温度</option>
<option value="2">配管表面温度</option>
<option value="3">流量</option>
</select>
</label>
<label class="trend-view-control">表示内容
<select id="trendView">
<option value="chart">推移</option>
<option value="stats">統計</option>
<option value="quality">品質・閾値</option>
</select>
</label>
<label class="check"><input type="checkbox" id="trendReference">未確認値を参考集計に含める</label>
</div>
</div>
<div class="analysis-summary" id="analysisSummary"></div>
<%-- 横幅が狭いときは選んだ測定項目を表示する。印刷時は4項目の集計とグラフを出力する。 --%>
<div id="trendCards" class="trend-cards" data-metric="0" data-view="chart"></div>
<p class="footnote trend-note">推移は選択期間を12等分した平均です。欠損区間は接続しません。前半と後半の差は傾向の参考です。</p>
</section>
<%-- 管理者が閾値と継続秒を設定する。空欄は判定なしであり0とは異なる。保存時はCSRFとサーバー検証を必須とする。 --%>
<section id="settings" role="tabpanel" aria-labelledby="tab-settings" class="panel" hidden>
<div class="sectionhead">
<div>
<h2>閾値設定</h2>
<p>収集元ごとに注意・重大の上下限を設定</p>
</div>
<span class="pill">稼働中の閾値・DB保存</span>
</div>
<div class="settings-card">
<p>設定対象：<strong id="settingSource">―</strong>　／　空欄は判定しない。境界値は正常範囲に含む（下限未満・上限超過）。重大判定を優先します。</p>
<form id="thresholdForm">
<div class="tablewrap">
<table class="threshold-table">
<thead>
<tr>
<th>測定項目</th>
<th>重大下限</th>
<th>注意下限</th>
<th>注意上限</th>
<th>重大上限</th><th>検出継続秒</th><th>復旧継続秒</th>
</tr>
</thead>
<tbody id="thresholdRows">
</tbody>
</table>
</div>
<div class="settings-actions">
<button type="submit" class="primary" id="saveThreshold">閾値を保存</button>
<button type="button" id="clearThreshold">入力を全消去</button>
<button type="button" id="reloadThreshold">反映済みに戻す</button>
<span id="settingMessage" role="status">
</span>
</div>
</form>
</div>
<p class="footnote">稼働中（RUNNING）の閾値を履歴付きでDBに保存します。設備・冷却回路の紐付けが必要です。検出・復旧継続時間を項目別に0～3600秒で指定できます。0秒は即時判定。画面の判定は現行設定による参考表示であり、異常履歴・正式な継続時間判定とは区別します。PLC制御は行いません。</p>
</section>
<%-- 既存設備マスタと有効な収集元の紐付けを使う。未接続・未測定を正常な設備として表示しない。 --%>
<section id="overview" class="panel extra-panel" role="tabpanel" hidden>
<div class="sectionhead">
<h2>全設備監視・冷却水系統</h2>
<button id="overviewReload">一覧更新</button>
</div>
<div class="overview-filter">
<label>監視区分 <select id="scadaOverviewSide"><option value="">すべて</option><option value="CORE">コア側</option><option value="CAVITY">キャビ側</option><option value="UNSET">未設定</option></select></label>
<p id="overviewMessage">取得中</p>
</div>
<div id="equipmentCards" class="extra-grid">
</div>
<details class="workbench-disclosure">
<summary>冷却水系統の概念図・設置条件</summary>
<p>供給側のGP-M010T／FD-X、戻り側のFI-T15は取付候補です。配管表面温度は水温と区別します。</p>
<div id="flowDiagram" class="extra-grid"></div>
<p>配管位置と往復路は現地確認後に設定します。未紐付けの設備は監視対象外です。</p>
</details>
</section>
<%-- 比較元・対象期間を利用者が指定する。無効値を除き、分析を制御指示や原因の断定に使わない。 --%>
<section id="analysis" class="panel extra-panel" role="tabpanel" hidden>
<div class="sectionhead">
<h2>比較・詳細分析</h2>
</div>
<div class="extra-controls">
<label>比較対象 <select id="compareOffset">
<option value="period">直前の同じ長さ</option>
<option value="0">同じ時間帯</option>
<option value="1440">前日同時刻</option>
<option value="10080">前週同時刻</option>
</select>
</label>
<label>比較収集元<select id="compareSource"><option value="">現在と同じ</option></select></label>
<label>任意の比較終了日時（JST・空欄は左の指定）<input id="compareEnd" type="datetime-local" step="1"></label>
<button id="compareRun">比較実行</button><button id="scadaCompare" type="button">同じ成形機のコア／キャビ比較</button>
</div>
<p id="compareMessage" class="footnote" role="status">有効値のみ・選択期間の取得分。比較条件の一致は保証されません。</p>
<div id="comparison" class="extra-grid">
</div>
<%-- 利用時だけ分析グラフを開く。表や描画の対象IDは同じため、計算と期間選択は共通。 --%>
<details class="workbench-disclosure">
<summary>相関分析・散布図・管理図</summary>
<div id="correlation" class="tablewrap"></div>
<div class="analysis-plot-pair">
<section aria-labelledby="scatterTitle">
<h4 id="scatterTitle">散布図（圧力とセンサ温度・有効値のみ）</h4>
<div id="scatter"></div>
</section>
<section aria-labelledby="controlTitle">
<h4 id="controlTitle">管理図（参考、平均±3σ）</h4>
<label>測定項目 <select id="analysisMetric"></select></label>
<div id="controlChart"></div>
</section>
</div>
<p class="footnote">相関係数は同時刻の有効値から算出します。相関から原因は断定できません。管理図の線は規格限界を示しません。</p>
</details>
<details class="workbench-disclosure">
<summary>時間帯別平均・冷却状態の参考評価</summary>
<h4>時間帯別平均（12区間）</h4>
<div id="heatmap" class="extra-grid"></div>
<h4>変化率・冷却状態の参考評価</h4>
<div id="evaluation" class="tablewrap"></div>
</details>
</section>
<%-- 設備・品番の既存共通マスタを参照する。Webから既存マスタの更新は行わない。 --%>
<section id="masters" class="panel extra-panel" role="tabpanel" hidden>
<div class="sectionhead">
<h2>共通ﾏｽﾀ（参照専用）</h2>
<button id="masterReload">再取得</button>
</div>

<div class="extra-controls">
<label>種類 <select id="masterKind">
<option value="machines">設備</option>
<option value="parts">品番</option>
</select>
</label>
<label>工場 <select id="masterFactory">
<option value="">すべて</option>
</select>
</label>
<label>区分 <select id="masterCategory">
<option value="">すべて</option>
</select>
</label>
<label>検索 <input id="masterSearch" placeholder="ｺｰﾄﾞ・名称">
</label>
</div>
<p id="masterMessage" class="footnote" role="status">取得中</p>
<div id="masterTable" class="extra-table tablewrap">
</div>
</section>
<%-- 帳票と監視用の操作を分け、集計条件から結果・出力までを順に確認できるようにする。 --%>
<section id="operations" class="panel extra-panel" role="tabpanel" aria-labelledby="tab-operations" hidden>
<div class="sectionhead"><h2>運用・帳票</h2></div>
<section class="operations-card" aria-labelledby="reportHeading">
<h3 id="reportHeading">日報・月報・年間集計</h3>
<div class="operations-controls report-controls">
<label>集計元
<select id="reportMode">
<option value="raw">元測定データ（収集元）</option>
<option value="summary">日別集計（冷却回路）</option>
</select>
</label>
<label id="reportConnectionLabel" hidden>冷却回路
<select id="reportConnection"><option value="">選択</option></select>
</label>
<label>集計単位
<select id="reportUnit">
<option value="day">日別</option>
<option value="month">月別</option>
<option value="year">年別</option>
</select>
</label>
<button id="reportRun" type="button" class="primary">集計</button>
</div>
<p class="operations-note">上部の収集元と「測定履歴」の期間を使用します。日別集計は開始・終了ともに 00:00（JST）を指定してください。</p>
<%-- 結果と出力を隣接させ、集計に使った期間・設備を印刷時にも残す。 --%>
<div class="operations-result">
<h4>集計結果</h4>
<div class="operations-controls report-actions">
<button id="reportCsv" type="button" disabled>CSV</button>
<button id="reportExcel" type="button" disabled>Excel</button>
<button id="reportPrint" type="button" disabled>印刷・PDF</button>
</div>
</div>
<p id="reportMessage" role="status">条件を選んで「集計」を押してください。</p>
<div id="reportTable" class="tablewrap"></div>
<details class="operations-help">
<summary>集計・出力の条件</summary>
<p>元測定データは品質 VALID、通信正常、欠測以外の値を集計します。日別集計は紐付け済みの集計データを使用します。欠測件数は算出しません。Excel出力時は表示結果と同じ条件で再集計します。</p>
</details>
</section>
<section class="operations-card management-document" aria-labelledby="managementDocumentTitle">
<div class="management-document-heading">
<h3 id="managementDocumentTitle">冷却水見える化 開発・環境構築管理資料</h3>
<a class="button" href="api/management-document" target="_blank" rel="noopener">PDFを開く</a>
</div>
<% if (viewer != null && "管理者".equals(viewer.role())) { %>
<details class="management-document-edit">
<summary>資料の登録・差し替え</summary>
<%-- 閲覧を主操作とし、管理者用のファイル選択欄は開いたときだけ表示する。 --%>
<form id="managementDocumentForm" class="operations-controls">
<label for="managementDocumentFile">PDFファイル（20 MBまで）</label>
<input id="managementDocumentFile" type="file" name="pdf" accept=".pdf,application/pdf" required>
<button type="submit" class="primary">保存</button>
</form>
<p id="managementDocumentStatus" role="status"></p>
</details>
<% } %>
</section>
<div class="operations-support">
<section class="operations-card" aria-labelledby="monitorActionsHeading">
<h3 id="monitorActionsHeading">監視・傾向分析</h3>
<div class="operations-controls">
<button id="fullMonitor" type="button">監視を全画面表示</button>
<button id="printReport" type="button">傾向分析を印刷</button>
<button id="summaryCsv" type="button">傾向分析CSV（Excel対応）</button>
</div>
</section>
<section id="systemStatus" class="operations-card" aria-label="接続状態"></section>
</div>
<details class="operations-card operations-help operations-reference">
<summary>収集経路・運用条件</summary>
<div id="collectionArchitecture" class="collection-architecture"></div>
<p>処理状況やサービス・HDDの状態は「管理・保全」で確認します。保存期間・自動削除は未実装です。</p>
<p>PLC稼働状態・流量・通信経路別状態・冷却能力低下原因の判定は実機側の情報確定後に有効化します。</p>
</details>
</section>
<%-- 稼働・異常確認・基準値・保全を権限に応じて操作する。確認と復旧は別の業務状態として扱う。 --%>
<section id="management" class="panel extra-panel" role="tabpanel" aria-labelledby="tab-management" hidden>
<div class="sectionhead"><div><h2>管理・保全</h2><p>設備・稼働条件・異常履歴を一元管理。登録日時はｻｰﾊﾞ時刻、表示はJST。</p></div><button id="mgReload">再取得</button></div>
<% if (viewer != null && "管理者".equals(viewer.role())) { %>
<details id="scadaSettings"><summary>設備名称・コア／キャビ設定</summary>
<form id="scadaForm" class="scada-settings">
<label>監視系統 <select name="connection" id="scadaConnection" required></select></label>
<label>区分 <select name="side"><option value="UNSET">未設定</option><option value="CORE">コア側</option><option value="CAVITY">キャビ側</option></select></label>
<label>成形機表示名 <input name="name" maxlength="100"></label>
<label>設置場所 <input name="location" maxlength="100"></label>
<label>表示順 <input name="order" type="number" min="0" max="999999" value="0" required></label>
<label>表示 <select name="enabled"><option value="1">有効</option><option value="0">無効</option></select></label>
<label>備考 <input name="remarks" maxlength="240"></label>
<button type="submit">保存</button><span id="scadaSaveStatus" role="status"></span>
</form></details>
<% } %>
<div class="extra-controls management-tools"><label>機能<select id="mgView"></select></label><label id="mgConnectionLabel">冷却回路<select id="mgConnection"><option value="">すべて</option></select></label><label id="mgUnitLabel" hidden>集計単位<select id="mgUnit"><option value="DAILY">日別</option><option value="HOURLY">時間別</option></select></label></div>
<div class="mg-filterbar" aria-label="一覧の絞り込み">
<label id="mgMetricLabel" hidden>測定項目<select id="mgMetric"><option value="pressure_mpa">圧力 MPa</option><option value="temperature_c">ｾﾝｻ温度 ℃</option><option value="pipe_temperature_c">配管温度 ℃</option><option value="flow_rate_ml_min">流量 mL/min</option></select></label>
<label>一覧検索<input id="mgSearch" type="search" placeholder="ID・ｺｰﾄﾞ・内容など"></label>
<label id="mgSideLabel" hidden>異常履歴の区分<select id="mgSide"><option value="">すべて</option><option value="CORE">コア側</option><option value="CAVITY">キャビ側</option><option value="UNSET">未設定</option></select></label>
<label id="mgAlarmLabel" hidden>異常状態<select id="mgAlarmFilter"><option value="all">すべて</option><option value="open">未復旧</option><option value="unacked">未確認</option><option value="critical">重大異常</option><option value="recovered">復旧済</option></select></label>
<label>開始日<input id="mgFrom" type="date"></label><label>終了日（含む）<input id="mgTo" type="date"></label>
<button id="mgApply" type="button">検索</button><button id="mgClear" type="button">絞込解除</button><button id="mgCsv" type="button" disabled>一覧CSV</button><button id="mgPrint" type="button" disabled>一覧印刷</button></div>
<p class="footnote">履歴・集計はDB全期間を検索（200件／頁）。文字検索はDBのID・ｺｰﾄﾞ・内容。その他の一覧は取得範囲内。CSV・印刷・ｸﾞﾗﾌは表示頁のみ。</p>
<div class="workbench-actions"><button id="mgPrev" type="button" disabled>前頁</button><span id="mgPage">1頁</span><button id="mgNext" type="button" disabled>次頁</button><p id="mgMessage" role="status">取得待ち</p></div><div id="mgVisual" hidden></div><div id="mgStatus"></div><div id="mgForms" class="settings-card" hidden></div><div id="mgTable" class="tablewrap"></div>
<p class="footnote">設定・比較一覧は最大500件（共通ﾕｰｻﾞｰは1,000件）。既存ﾏｽﾀは参照のみ。異常確認は復旧を意味しません。紐付け・稼働条件は実測開始前に登録してください。</p>
</section>
</main>
<%-- 未認証時はリアルタイム監視を公開する。他タブと保護APIは認証を要求し、変更APIは権限とCSRFも確認する。 --%>
<%@ include file="/footer.jsp" %>
<%-- 拡大画面は監視と同じ表示期間を使用する。詳細一覧はページ切替で画面内に収める。 --%>
<dialog id="chartDetail" class="cwm-dialog chart-detail" aria-labelledby="chartDetailTitle">
<div class="dialog-heading"><h2 id="chartDetailTitle">測定グラフ詳細</h2><button type="button" id="closeChartDetail" autofocus>閉じる</button></div>
<div class="detail-controls">
<label>表示期間 <select id="detailPeriod"><option value="5">直近5分</option><option value="15">直近15分</option><option value="60">直近60分</option><option value="120">直近120分</option></select></label>
<label>ズーム <select id="detailZoom"><option value="1">全範囲</option><option value="2">2倍</option><option value="4">4倍</option><option value="8">8倍</option></select></label>
<label>表示位置 <input id="detailPan" type="range" min="0" max="100" value="100" disabled></label>
</div>
<div class="detail-summary"><div id="detailWindow"></div><div id="detailStats"></div></div>
<div id="detailPlot"></div>
<p id="detailTooltip"></p>
<div class="detail-list" tabindex="0" aria-label="詳細データ一覧">
<table><thead><tr><th scope="col">測定時刻（JST）</th><th scope="col">測定値</th><th scope="col">品質</th></tr></thead><tbody id="detailRows"></tbody></table>
</div>
<div class="detail-pages"><button type="button" id="detailPrev">前へ</button><span id="detailPageText"></span><button type="button" id="detailNext">次へ</button></div>
</dialog>
<%-- deferで共通関数の定義順を維持する。 --%>
<script src="js/diagnostics.js?v=20261218-v096dev" defer></script>
<script src="js/monitor.js?v=098-docs" defer></script>
<script src="js/login-dialog.js?v=098-login-tight" defer></script>
<script src="js/chart-detail.js?v=098-stable" defer></script>
<script src="js/analysis.js?v=098-stable" defer></script>
<script src="js/history.js?v=20261218-v096dev" defer></script>
<script src="js/report.js?v=098-docs" defer></script>
<script src="js/system-profile.js?v=098-layout" defer></script>
<script src="js/management.js?v=098-docs" defer></script>
<script src="js/scada.js?v=098-sensor-unit" defer></script>
</body>
</html>

