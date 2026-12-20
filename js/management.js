// ------------------------------------------------------------
// 管理・保全の参照、入力、登録、確認を管理する。画面では権限に応じて操作を制限し、更新時はサーバーでも権限・CSRF・整合性を再検査する。
// ------------------------------------------------------------
'use strict';
// 既存の監視画面と分離した管理画面。表示文字列はtextContentのみ使用。
(() => {
    const $m = id => document.getElementById(id);
    const node = (tag, text) => {
        const e = document.createElement(tag);
        if (text != null) e.textContent = text;
        return e;
    };
    const metrics = {
        pressure_mpa: '圧力 MPa',
        temperature_c: 'ｾﾝｻ温度 ℃',
        pipe_temperature_c: '配管表面温度 ℃',
        flow_rate_ml_min: '流量 mL/min'
    };
    const states = {
        RUNNING: '稼働中',
        STOPPED: '停止中',
        SETUP: '段取り',
        MAINTENANCE: '保全中',
        UNKNOWN: '不明'
    };
    const types = {
        CLEANING: '清掃',
        INSPECTION: '点検',
        REPLACEMENT: '交換',
        OTHER: 'その他'
    };
    const views = {
        connections: '設備・冷却回路',
        operations: '稼働履歴',
        alarms: '異常履歴',
        baselines: '基準値管理',
        baselineComparison: '基準値比較',
        maintenances: '保全履歴',
        maintenanceDue: '保全予定',
        summaries: '長期集計',
        users: 'ﾕｰｻﾞｰ管理',
        status: '処理状況・容量',
        logs: 'ｼｽﾃﾑﾛｸﾞ',
        loginHistory: '認証履歴'
    };
    const numericKeys = new Set(['measured_value', 'threshold_value', 'baseline_value', 'baseline_min',
        'baseline_max', 'current_value', 'difference', 'min_value', 'max_value', 'avg_value', 'stddev_value'
    ]);
    const adminViews = new Set(['users', 'status', 'logs', 'loginHistory']);
    const labels = {
        sample_at_utc: '測定日時',
        current_value: '現在値',
        difference: '基準値との差',
        comparison: '比較状態',
        due_status: '予定状態',
        id: 'ID',
        connection_id: '回路ID',
        machine_name: '成形機名称',
        side_code: '監視区分',
        duration_seconds: '継続秒',
        source_id: '収集元',
        machine_id: '設備',
        circuit_name: '冷却回路',
        valid_from_utc: '有効開始',
        valid_to_utc: '有効終了',
        enabled: '登録時有効',
        remarks: '備考',
        part_id: '品目',
        mold_code: '金型',
        operating_state: '稼働状態',
        started_at_utc: '開始',
        ended_at_utc: '終了',
        operator_id: '登録者ID',
        metric: '測定項目',
        severity: '異常区分',
        occurred_at_utc: '発生日時',
        recovered_at_utc: '復旧日時',
        acknowledged_at_utc: '確認日時',
        acknowledged_by: '確認者ID',
        measured_value: '測定値',
        threshold_value: '閾値',
        detail: '詳細',
        baseline_value: '基準値',
        baseline_min: '下限',
        baseline_max: '上限',
        created_by: '登録者ID',
        maintenance_type: '保全区分',
        performed_at_utc: '実施日時',
        performed_by: '実施者ID',
        next_due_date: '次回予定',
        description: '内容',
        result: '結果',
        summary_type: '集計単位',
        period_start_utc: '開始',
        period_end_utc: '終了',
        sample_count: '全件数',
        valid_count: '有効件数',
        min_value: '最小',
        max_value: '最大',
        avg_value: '平均',
        stddev_value: '標準偏差',
        updated_at_utc: '更新',
        userid: 'ﾕｰｻﾞｰID',
        department: '所属',
        name: '氏名',
        authority: '権限',
        condition: '状態',
        processor_name: '処理名',
        last_measurement_id: '処理済ID',
        latest_id: '最新ID',
        logged_at_utc: '日時',
        log_level: '区分',
        component: '処理',
        event_code: '事象',
        user_id: 'ﾕｰｻﾞｰID',
        message: '内容',
        attempted_at_utc: '試行日時',
        login_id: '入力ID',
        client_ip: '接続元'
    };
    let role = '',
        connections = [],
        masters = {
            machines: [],
            parts: []
        },
        loading = false,
        initialized = false,
        loadedRows = [],
        loadedView = '',
        visibleRows = [];
    const admin = () => role === '管理者',
        approve = () => admin() || role === '承認者';
    const current = () => $m('mgConnection').value;
    const mapped = () => connections.find(r => r.id === current());
    const active = r => r && ['1', 'true'].includes(r.enabled) && !r.valid_to_utc && Date.parse(r.valid_from_utc
        .replace(' ', 'T') + 'Z') <= Date.now();
    const option = (v, t) => {
        const o = node('option', t);
        o.value = v;
        return o;
    };
    /** 管理APIの参照と更新を期限付きで実行する。サーバーの拒否・DB障害メッセージを入力欄の近くへ通知する。 */
    async function request(url, body) {
        const r = await fetch(url, body ? {
            method: 'POST',
            body,
            signal: AbortSignal.timeout(30000)
        } : {
            cache: 'no-store',
            signal: AbortSignal.timeout(30000)
        });
        if (r.status === 401) {
            location.replace('./'); // セッション失効時は公開監視画面へ戻す。
            throw Error('ﾛｸﾞｲﾝが必要です。');
        }
        const d = await r.json();
        if (!r.ok) throw Error(d.error || '取得失敗');
        return d;
    }
    const serverViews = new Set(['alarms', 'operations', 'baselines', 'maintenances', 'summaries', 'logs',
        'loginHistory'
    ]);
    let page = 0,
        hasNext = false;
    const api = (view, connection = '', unit = 'DAILY') => {
        const params = {
            view,
            connection,
            unit,
            metric: $m('mgMetric').value
        };
        if (serverViews.has(view)) Object.assign(params, {
            page,
            from: $m('mgFrom').value,
            to: $m('mgTo').value,
            q: normalizeInput($m('mgSearch').value),
            alarm: $m('mgAlarmFilter').value,
            side: $m('mgSide').value
        });
        return request('api/management?' + new URLSearchParams(params));
    };

    /** 取得・登録・入力エラーを管理画面の通知領域へ表示する。内部値をHTMLとして解釈しない。 */
    function msg(t) {
        $m('mgMessage').textContent = t;
    }

    /** 共通設備マスタIDを表示用の工場・区分・設備名へ対応付ける。該当なしは元のIDを残す。 */
    function machineLabel(id) {
        const x = masters.machines.find(m => m.id === id);
        return x ? [x.factory, x.category, x.machine_code, x.machine_name].filter(Boolean).join(' / ') : id;
    }

    /** 品番マスタIDを品番・品名へ対応付け、確認時の取り違えを減らす。 */
    function partLabel(id) {
        const x = masters.parts.find(m => m.id === id);
        return x ? [x.partnumber, x.productname].filter(Boolean).join(' / ') : id;
    }

    /** DB列の型に応じてUTCをJSTへ、状態コードを表示名へ変換する。NULLと数値0を区別する。 */
    function format(k, v) {
        if (v == null) return '―';
        if (numericKeys.has(k) && Number.isFinite(Number(v))) return String(Number(Number(v).toPrecision(10)));
        if (k.endsWith('_utc')) {
            const t = new Date(v.replace(' ', 'T') + 'Z');
            return isNaN(t) ? v : new Intl.DateTimeFormat('ja-JP', {
                timeZone: 'Asia/Tokyo',
                dateStyle: 'short',
                timeStyle: 'medium',
                hourCycle: 'h23'
            }).format(t);
        }
        if (k === 'metric') return metrics[v] || v;
        if (k === 'operating_state') return states[v] || v;
        if (k === 'maintenance_type') return types[v] || v;
        if (k === 'connection_id') {
            const c = connections.find(r => r.id === v);
            return c ? `#${v} ${c.circuit_name} / ${machineLabel(c.machine_id)}` : v;
        }
        if (k === 'machine_id') return machineLabel(v);
        if (k === 'part_id') return partLabel(v);
        if (k === 'severity') return v === 'CRITICAL' ? '重大異常' : '注意';
        if (k === 'summary_type') return v === 'DAILY' ? '日別' : '時間別';
        return v;
    }
    // form入力を確認前に正規化し、サーバーのInputsと同じ規則で表記ゆれを防ぐ。
    /** 登録確認の前に全角英数字・空白を正規化する。サーバーと同じ文字制限を使い、入力形式の違いによる検索不一致・登録エラーを防ぐ。 */
    function normalizeInput(value) {
        const raw = String(value ?? '');
        if (raw.length > 500) throw Error('入力が長すぎます。');
        // Unicodeの空白も半角へ統一し、Java側のCharacter.SPACE_SEPARATORと揃える。
        const text = raw.replace(/[！-～]/g, c => String.fromCharCode(c.charCodeAt(0) - 0xfee0)).replace(/\p{Zs}/gu, ' ');
        // JavaはUTF-16のサロゲートを拒否するため、画面側でも絵文字等を同じ基準で拒否する。
        if (/[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}<>"'`\\;&|]/u.test(text) || /[\uD800-\uDFFF]/.test(text)) throw Error('使用できない文字が含まれています。');
        return text.trim().replace(/ +/g, ' ');
    }
    /** 操作名・入力値・セッションCSRFを管理APIへ送る。入力の最終検査と更新範囲の決定はDAO側でも行う。 */
    async function change(action, params) {
        const body = new URLSearchParams(params);
        body.set('action', action);
        body.set('csrf', $m('csrf').value);
        await request('api/management', body);
    }

    /** 入力種別・必須・最大長と選択肢をフォームへ設定する。項目の最終チェックはサーバーでも実行する。 */
    function field(form, name, title, options, required = false, type = 'text', max = 100) {
        const label = node('label', title);
        const e = node(options ? 'select' : 'input');
        e.name = name;
        e.required = required;
        if (options) {
            for (const [v, t] of options) e.append(option(v, t));
        } else {
            e.type = type;
            e.maxLength = max;
            if (type === 'number') e.step = 'any';
        }
        label.append(e);
        form.append(label);
        return e;
    }
    /** 登録フォームを組み立てる。正規化・必須確認の後に利用者確認を行い、送信中は二重操作を防ぐ。 */
    function form(action, title, build) {
        const holder = $m('mgForms');
        holder.hidden = false;
        const f = node('form');
        f.className = 'mg-form';
        // 回路追加は入力欄の幅を揃え、登録操作を最後の入力欄の隣に置く。
        if (action === 'map') f.classList.add('mg-map-form');
        f.append(node('h3', title));
        build(f);
        const submit = node('button', '登録');
        submit.type = 'submit';
        f.append(submit);
        holder.append(f);
        f.addEventListener('submit', async e => {
            e.preventDefault();
            try {
                for (const input of f.querySelectorAll('input,textarea')) input.value = normalizeInput(
                    input.value);
                if (!f.reportValidity()) return;
            } catch (err) {
                msg(err.message);
                return;
            }
            if (!confirm('登録してよろしいですか？')) return;
            submit.disabled = true;
            try {
                const p = new URLSearchParams(new FormData(f));
                if (action !== 'map') p.set('connection', current());
                await change(action, p);
                await reload();
                msg('登録しました。');
            } catch (err) {
                msg(err.message);
            } finally {
                submit.disabled = false;
            }
        });
    }

    /** 選択回路の設備と同じ工場・区分の品目だけを候補にする。マスタ自体は変更しない。 */
    function partOptions() {
        const m = masters.machines.find(x => x.id === mapped()?.machine_id);
        return [
            ['', '未指定'], ...masters.parts.filter(p => m && p.factory === m.factory && p.category === m.category)
            .map(p => [p.id, partLabel(p.id)])
        ];
    }

    /** 選択機能・権限・回路有効状態に合う入力フォームだけを表示し、誤操作を減らす。 */
    function showForms(view) {
        const holder = $m('mgForms');
        holder.replaceChildren();
        holder.hidden = true;
        if (view === 'connections' && admin()) {
            form('map', '冷却回路の新規登録', f => {
                field(f, 'source', '収集元ID（転送設定と一致）', null, true, 'text', 64);
                field(f, 'machine', '設備', [
                    ['', '選択'], ...masters.machines.map(x => [x.id, machineLabel(x.id)])
                ], true);
                field(f, 'circuit', '冷却回路名', null, true);
                field(f, 'remarks', '備考', null, false, 'text', 500);
            });
        }
        if (!active(mapped())) return;
        if (view === 'operations') form('operation', '稼働状態の登録', f => {
            field(f, 'state', '状態', Object.entries(states), true);
            field(f, 'part', '品目（稼働中必須）', partOptions());
            field(f, 'mold', '金型ｺｰﾄﾞ');
            field(f, 'remarks', '備考', null, false, 'text', 500);
        });
        if (view === 'baselines' && admin()) form('baseline', '基準値の登録（手動）', f => {
            field(f, 'metric', '項目', Object.entries(metrics), true);
            field(f, 'part', '品目', partOptions());
            field(f, 'mold', '金型ｺｰﾄﾞ');
            field(f, 'value', '基準値', null, true, 'number');
            field(f, 'min', '下限', null, false, 'number');
            field(f, 'max', '上限', null, false, 'number');
            field(f, 'remarks', '備考', null, false, 'text', 500);
        });
        if (view === 'maintenances' && approve()) form('maintenance', '保全実績登録（現在時刻）', f => {
            field(f, 'type', '区分', Object.entries(types), true);
            field(f, 'description', '内容', null, true, 'text', 500);
            field(f, 'result', '結果', null, false, 'text', 500);
            field(f, 'due', '次回予定日', null, false, 'date');
        });
    }

    /** 履歴行の現在状態から終了・異常確認の操作候補を作る。最終的な可否は更新APIで再検査する。 */
    function rowAction(view, r) {
        if (view === 'connections' && admin() && active(r)) return ['closeMap', '紐付け終了', {
            connection: r.id
        }];
        if (view === 'operations' && !r.ended_at_utc) return ['endOperation', '稼働終了', {
            connection: r.connection_id,
            record: r.id
        }];
        if (view === 'baselines' && admin() && !r.valid_to_utc) return ['closeBaseline', '基準値終了', {
            connection: r.connection_id,
            record: r.id
        }];
        if (view === 'alarms' && approve() && !r.acknowledged_at_utc) return ['ack', '異常確認', {
            record: r.id
        }];
        return null;
    }

    /** 管理一覧と行操作ボタンを組み立てる。表示文字列はtextContentで扱い、送信中の二重操作を防ぐ。 */
    function table(view, rows) {
        const wrap = $m('mgTable');
        wrap.replaceChildren();
        if (!rows.length) {
            wrap.append(node('p', '登録ﾃﾞｰﾀなし'));
            return;
        }
        const keys = Object.keys(rows[0]);
        const t = node('table'),
            head = node('thead'),
            tr = node('tr');
        for (const k of keys) tr.append(node('th', labels[k] || k));
        const hasActions = rows.some(r => rowAction(view, r));
        if (hasActions) {
            const th = node('th', '操作');
            th.className = 'mg-action';
            tr.append(th);
        }
        head.append(tr);
        t.append(head);
        const b = node('tbody');
        for (const r of rows) {
            const line = node('tr');
            for (const k of keys) {
                const cell = node('td', format(k, r[k]));
                if (k === 'severity') cell.className = r[k] === 'CRITICAL' ? 'mg-bad' : 'mg-warn';
                if (k === 'comparison' || k === 'due_status') cell.className = ['範囲外', '期限超過'].includes(r[k]) ?
                    'mg-bad' : ['範囲内', '予定内'].includes(r[k]) ? 'mg-good' : ['本日', '7日以内'].includes(r[k]) ?
                    'mg-warn' : '';
                line.append(cell);
            }
            const td = node('td');
            td.className = 'mg-action';
            const a = rowAction(view, r);
            if (a) {
                const btn = node('button', a[1]);
                btn.addEventListener('click', async () => {
                    if (!confirm(a[1] + 'しますか？')) return;
                    btn.disabled = true;
                    try {
                        await change(a[0], a[2]);
                        await reload();
                        msg('処理しました。');
                    } catch (e) {
                        msg(e.message);
                    } finally {
                        btn.disabled = false;
                    }
                });
                td.append(btn);
            }
            if (hasActions) line.append(td);
            b.append(line);
        }
        t.append(b);
        wrap.append(t);
    }
    // 取得済み一覧だけを対象にする。表示・CSV・印刷で同じ行を使用。
    const dayKeys = {
        connections: 'valid_from_utc',
        operations: 'started_at_utc',
        alarms: 'occurred_at_utc',
        baselines: 'valid_from_utc',
        baselineComparison: 'sample_at_utc',
        maintenances: 'performed_at_utc',
        maintenanceDue: 'next_due_date',
        summaries: 'period_start_utc',
        logs: 'logged_at_utc',
        loginHistory: 'attempted_at_utc',
        status: 'updated_at_utc'
    };
    const exportsAllowed = new Set(['connections', 'operations', 'alarms', 'baselines', 'baselineComparison',
        'maintenances', 'maintenanceDue', 'summaries'
    ]);
    const parseUtc = v => v ? Date.parse(v.replace(' ', 'T') + 'Z') : NaN;
    const dayJst = t => new Date(t + 9 * 3600000).toISOString().slice(0, 10);
    const finite = v => v != null && v !== '' && Number.isFinite(Number(v));

    /** 取得済み行へ基準差・判定・保全予定等の表示用情報を追加する。欠測値から正常判定を作らない。 */
    function decorate(view, rows) {
        return rows.map(r => {
            const x = {
                ...r
            };
            if (view === 'alarms') x.side_code = ({CORE:'コア側', CAVITY:'キャビ側'}[r.side_code] || '未設定');
            if (view === 'baselineComparison') {
                const ok = finite(r.current_value) && finite(r.baseline_value);
                x.difference = ok ? String(Number((Number(r.current_value) - Number(r.baseline_value))
                    .toPrecision(10))) : null;
                x.comparison = !ok ? '判定不可' : (finite(r.baseline_min) && Number(r.current_value) < Number(r
                        .baseline_min) || finite(r.baseline_max) && Number(r.current_value) > Number(r
                        .baseline_max)) ? '範囲外' : finite(r.baseline_min) || finite(r.baseline_max) ? '範囲内' :
                    '範囲未設定';
            }
            if (view === 'maintenanceDue') {
                const today = dayJst(Date.now());
                const days = r.next_due_date ? (Date.parse(r.next_due_date) - Date.parse(today)) /
                    86400000 : NaN;
                x.due_status = !Number.isFinite(days) ? '未設定' : days < 0 ? '期限超過' : days === 0 ? '本日' :
                    days <= 7 ? '7日以内' : '予定内';
            }
            return x;
        });
    }

    /** 取得済み・表示対象の行からKPIやグラフを組み立てる。未取得の全期間統計として解釈しない。 */
    function showVisual(view, rows) {
        const box = $m('mgVisual');
        box.replaceChildren();
        box.hidden = true;
        if (view === 'alarms' || view === 'maintenanceDue' || view === 'baselineComparison') {
            box.hidden = false;
            const cards = node('div');
            cards.className = 'mg-kpis';
            let stats = [];
            if (view === 'alarms') stats = [
                ['未復旧・重大', rows.filter(r => !r.recovered_at_utc && r.severity === 'CRITICAL').length, 'bad'],
                ['未復旧・注意', rows.filter(r => !r.recovered_at_utc && r.severity === 'WARNING').length, 'warn'],
                ['未確認', rows.filter(r => !r.acknowledged_at_utc).length, 'warn'],
                ['復旧済', rows.filter(r => r.recovered_at_utc).length, 'good']
            ];
            if (view === 'maintenanceDue') stats = [
                ['期限超過', rows.filter(r => r.due_status === '期限超過').length, 'bad'],
                ['本日・7日以内', rows.filter(r => ['本日', '7日以内'].includes(r.due_status)).length, 'warn'],
                ['予定内', rows.filter(r => r.due_status === '予定内').length, 'good'],
                ['未設定', rows.filter(r => r.due_status === '未設定').length, '']
            ];
            if (view === 'baselineComparison') stats = [
                ['範囲外', rows.filter(r => r.comparison === '範囲外').length, 'bad'],
                ['範囲内', rows.filter(r => r.comparison === '範囲内').length, 'good'],
                ['判定不可・範囲未設定', rows.filter(r => ['判定不可', '範囲未設定'].includes(r.comparison)).length, '']
            ];
            for (const [name, n, kind] of stats) {
                const c = node('div');
                c.className = 'mg-kpi ' + kind;
                c.append(node('span', name), node('strong', n + '件'));
                cards.append(c);
            }
            box.append(cards);
            box.append(node('p', view === 'baselineComparison' ?
                '取得時点の参考比較（15秒以内・通信正常・VALID）。品目／金型指定時は稼働条件一致が必要。異常判定とは別。' : view === 'maintenanceDue' ?
                '回路・保全区分ごとの最新実績に登録された予定日を表示（JST）。' : '表示中の一覧内件数。異常確認と復旧は別の状態です。'));
        }
        if (view !== 'summaries') return;
        box.hidden = false;
        if (!current()) {
            box.append(node('p', 'ｸﾞﾗﾌ表示には冷却回路を1つ選択してください。'));
            return;
        }
        const chartRows = rows.filter(r => r.connection_id === current()).map(r => ({
            ...r,
            t: parseUtc(r.period_start_utc)
        })).filter(r => Number.isFinite(r.t)).sort((a, b) => a.t - b.t);
        const good = r => Number(r.valid_count) > 0 && ['avg_value', 'min_value', 'max_value'].every(k => finite(r[
            k]));
        const valid = chartRows.filter(good);
        if (!valid.length) {
            box.append(node('p', '表示条件に有効な集計値がありません。'));
            return;
        }
        const ns = 'http://www.w3.org/2000/svg',
            svg = (tag, attrs, text) => {
                const e = document.createElementNS(ns, tag);
                for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v);
                if (text != null) e.textContent = text;
                return e;
            };
        const w = 840,
            h = 248,
            left = 82,
            right = 24,
            top = 25,
            bottom = 40;
        let lo = Math.min(...valid.map(r => Number(r.min_value))),
            hi = Math.max(...valid.map(r => Number(r.max_value)));
        if (lo === hi) {
            const pad = Math.max(Math.abs(lo) * .03, .001);
            lo -= pad;
            hi += pad;
        }
        const start = chartRows[0].t,
            end = chartRows.at(-1).t,
            step = $m('mgUnit').value === 'DAILY' ? 86400000 : 3600000;
        const X = t => left + (end === start ? .5 : (t - start) / (end - start)) * (w - left - right),
            Y = v => top + (hi - Number(v)) / (hi - lo) * (h - top - bottom);
        const g = svg('svg', {
            viewBox: `0 0 ${w} ${h}`,
            role: 'img',
            'aria-label': '長期集計 最小・平均・最大の推移',
            class: 'mg-summary-chart'
        });
        for (let i = 0; i <= 4; i++) {
            const y = top + (h - top - bottom) * i / 4;
            g.append(svg('line', {
                x1: left,
                x2: w - right,
                y1: y,
                y2: y,
                stroke: '#435969'
            }), svg('text', {
                x: left - 8,
                y: y + 4,
                'text-anchor': 'end'
            }, Number((hi - (hi - lo) * i / 4).toPrecision(5)).toString()));
        }
        for (const [k, color] of [
                ['min_value', '#8ab4d8'],
                ['max_value', '#e5bc75'],
                ['avg_value', '#62e0c5']
            ]) {
            let previous = null;
            for (const r of chartRows) {
                if (!good(r)) {
                    previous = null;
                    continue;
                }
                const x = X(r.t),
                    y = Y(r[k]);
                if (previous && r.t - previous.t === step) g.append(svg('line', {
                    x1: previous.x,
                    y1: previous.y,
                    x2: x,
                    y2: y,
                    stroke: color,
                    'stroke-width': k === 'avg_value' ? 2.8 : 1.4
                }));
                const dot = svg('circle', {
                    cx: x,
                    cy: y,
                    r: k === 'avg_value' ? 2.6 : 1.6,
                    fill: color
                });
                dot.append(svg('title', {},
                    `${format('period_start_utc',r.period_start_utc)} / ${labels[k]} ${r[k]} / 有効 ${r.valid_count}`
                    ));
                g.append(dot);
                previous = {
                    x,
                    y,
                    t: r.t
                };
            }
        }
        for (const t of [...new Set([start, end])]) g.append(svg('text', {
            x: X(t),
            y: h - 12,
            'text-anchor': start === end ? 'middle' : t === start ? 'start' : 'end'
        }, format('period_start_utc', new Date(t).toISOString().replace('T', ' ').replace('Z', ''))));
        const legend = node('p', '最小（青）／平均（緑）／最大（黄）　欠測・無効期間は線を接続しません。');
        box.append(node('h3', `${metrics[$m('mgMetric').value]} / ${$m('mgUnit').selectedOptions[0].textContent}`),
            g, legend);
    }
    /** 取得済みの行に対して表示条件を適用する。出力・印刷も同じ表示対象を使用する。 */
    function applyFilter() {
        const view = loadedView,
            query = $m('mgSearch').value.normalize('NFKC').toLowerCase().trim(),
            from = $m('mgFrom').value,
            to = $m('mgTo').value,
            af = $m('mgAlarmFilter').value,
            key = dayKeys[view];
        if (serverViews.has(view)) {
            visibleRows = loadedRows;
            msg(`${page+1}頁 / ${visibleRows.length}件（DB検索・表示頁のみ）`);
        } else if (from && to && from > to) {
            visibleRows = [];
            msg('開始日と終了日を確認してください。');
        } else {
            visibleRows = loadedRows.filter(r => {
                if (query && !Object.entries(r).some(([k, v]) => String(format(k, v)).normalize('NFKC')
                        .toLowerCase().includes(query))) return false;
                if (key && (from || to)) {
                    const raw = r[key],
                        t = parseUtc(raw);
                    const day = key === 'next_due_date' ? raw : Number.isFinite(t) ? dayJst(t) : null;
                    if (!day || from && day < from || to && day > to) return false;
                }
                if (view === 'alarms' && af !== 'all' && !({
                        open: !r.recovered_at_utc,
                        unacked: !r.acknowledged_at_utc,
                        critical: r.severity === 'CRITICAL',
                        recovered: !!r.recovered_at_utc
                    } [af])) return false;
                return true;
            });
            msg(`${visibleRows.length} / ${loadedRows.length} 件表示（取得済み一覧）`);
        }
        table(view, visibleRows);
        showVisual(view, visibleRows);
        $m('mgCsv').disabled = !visibleRows.length || !exportsAllowed.has(view);
        $m('mgPrint').disabled = !visibleRows.length || !exportsAllowed.has(view);
    }

    /** 現在表示している管理一覧をCSVへ出力する。式として解釈される文字列を保護する。 */
    function exportCsv() {
        if (!visibleRows.length || !exportsAllowed.has(loadedView)) return;
        const keys = Object.keys(visibleRows[0]),
            quote = value => {
                let t = String(value ?? '');
                if (typeof value !== 'number' && /^[\s]*[=+@-]/.test(t)) t = "'" + t;
                return '"' + t.replaceAll('"', '""') + '"';
            };
        const csv = [keys.map(k => labels[k] || k), ...visibleRows.map(r => keys.map(k => numericKeys.has(k) &&
            finite(r[k]) ? Number(r[k]) : format(k, r[k])))].map(r => r.map(quote).join(',')).join('\r\n');
        const url = URL.createObjectURL(new Blob(['\ufeff' + csv], {
                type: 'text/csv;charset=utf-8'
            })),
            a = node('a');
        a.href = url;
        a.download = `cwm_${loadedView}.csv`;
        a.click();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    }
    /** 選択した管理機能・回路・期間で一覧を取得する。読取途中の重複要求や古い一覧に対する誤操作を防ぐ。 */
    async function reload() {
        if (loading) return;
        loading = true;
        const view = $m('mgView').value;
        const selected = current();
        if (loadedView && loadedView !== view) {
            page = 0;
            $m('mgFrom').value = '';
            $m('mgTo').value = '';
            $m('mgSearch').value = '';
            $m('mgAlarmFilter').value = 'all';
            $m('mgSide').value = '';
        }
        msg('取得中…');
        $m('mgTable').replaceChildren();
        $m('mgStatus').replaceChildren();
        $m('mgForms').hidden = true;
        $m('mgVisual').hidden = true;
        loadedRows = [];
        visibleRows = [];
        $m('mgCsv').disabled = true;
        $m('mgPrint').disabled = true;
        $m('mgPrev').disabled = $m('mgNext').disabled = true;
        for (const id of ['mgSearch', 'mgFrom', 'mgTo', 'mgAlarmFilter', 'mgSide', 'mgApply', 'mgClear']) $m(id)
            .disabled = true;
        $m('mgView').disabled = true;
        $m('mgConnection').disabled = true;
        $m('mgUnit').disabled = true;
        $m('mgMetric').disabled = true;
        try {
            const d = await api('connections');
            connections = d.rows;
            const select = $m('mgConnection');
            select.replaceChildren(option('', 'すべて'), ...connections.map(r => option(r.id,
                `#${r.id} ${r.source_id} / ${r.circuit_name}${active(r)?'':'（終了・無効）'}`)));
            if (connections.some(r => r.id === selected)) select.value = selected;
            const data = view === 'connections' ? d : await api(view, current(), $m('mgUnit').value);
            $m('mgUnitLabel').hidden = view !== 'summaries';
            const nofilter = ['connections', 'users', 'status', 'logs', 'loginHistory'].includes(view);
            $m('mgConnectionLabel').hidden = nofilter;
            loadedView = view;
            loadedRows = decorate(view, data.rows);
            hasNext = !!data.hasNext;
            $m('mgPage').textContent = serverViews.has(view) ? `${page+1}頁` : '一覧';
            $m('mgPrev').disabled = !serverViews.has(view) || page === 0;
            $m('mgNext').disabled = !serverViews.has(view) || !hasNext;
            $m('mgMetricLabel').hidden = view !== 'summaries';
            // 異常履歴にだけ適用する条件を、回路一覧など関連しない画面では表示しない。
            $m('mgAlarmLabel').hidden = view !== 'alarms';
            $m('mgSideLabel').hidden = view !== 'alarms';
            $m('mgFrom').disabled = $m('mgTo').disabled = !dayKeys[view];
            $m('mgFrom').parentElement.firstChild.textContent = ({
                summaries: '集計日',
                maintenanceDue: '予定日',
                operations: '稼働開始',
                alarms: '異常発生',
                baselines: '有効開始',
                baselineComparison: '測定日',
                maintenances: '実施日'
            } [view] || labels[dayKeys[view]] || '日付') + '・開始日';
            applyFilter();
            showForms(view);
            if (view === 'status') {
                if (data.dbAvailable === false) msg('管理DBは確認不可です。OS診断結果を表示します。');
                for (const h of data.health || []) {
                    $m('mgStatus').append(node('p', `${h.item}: ${h.state} / ${h.detail||''}`));
                }
                const s = data.storage;
                if (s) {
                    const fmt = n => (n / 1073741824).toFixed(1) + ' GiB';
                    $m('mgStatus').append(node('p',
                        `保存先参照: ${s.path} / ${s.filesystem} / 使用可能 ${fmt(s.available)} / 全体 ${fmt(s.total)}（参照容量。下記のﾏｳﾝﾄ照合結果も確認）`
                        ));
                } else $m('mgStatus').append(node('p', '保存先容量を取得できません。'));
                $m('mgStatus').append(node('p', '処理位置・更新日時はDB記録です。ｻｰﾋﾞｽ稼働状態そのものではありません。'));
            }
            if (view === 'baselineComparison' && !current()) msg('冷却回路を選択してください。');
        } catch (e) {
            msg(e.message);
        } finally {
            loading = false;
            for (const id of ['mgSearch', 'mgAlarmFilter', 'mgApply', 'mgClear']) $m(id).disabled = false;
            $m('mgFrom').disabled = $m('mgTo').disabled = !dayKeys[loadedView];
            $m('mgView').disabled = false;
            $m('mgConnection').disabled = false;
            $m('mgUnit').disabled = false;
            $m('mgMetric').disabled = false;
        }
    }
    /** セッション権限と共通マスタを取得し、管理画面の選択肢・イベントを初期化する。 */
    async function init() {
        if (initialized) return reload();
        try {
            const session = await request('api/session');
            role = session.role;
            try {
                masters = await request('api/masters');
            } catch (e) {
                msg('共通ﾏｽﾀ取得不可。');
            }
            const v = $m('mgView');
            v.replaceChildren(...Object.entries(views).filter(([k]) => admin() || !adminViews.has(k)).map(([k,
                t]) => option(k, t)));
            initialized = true;
            await reload();
        } catch (e) {
            msg(e.message);
        }
    }
    document.addEventListener('cwm-tab', e => {
        if (e.detail === 'management') init();
    });
    $m('mgReload').addEventListener('click', async () => {
        if (initialized) {
            try {
                masters = await request('api/masters');
            } catch (e) {
                msg(e.message);
            }
            await reload();
        } else init();
    });
    for (const id of ['mgView', 'mgConnection', 'mgUnit', 'mgMetric']) $m(id).addEventListener('change', () => {
        page = 0;
        reload();
    });
    for (const id of ['mgSearch', 'mgFrom', 'mgTo', 'mgAlarmFilter', 'mgSide']) $m(id).addEventListener('input', () => {
        if (serverViews.has(loadedView)) {
            $m('mgPrev').disabled = $m('mgNext').disabled = $m('mgCsv').disabled = $m('mgPrint').disabled =
                true;
            msg('検索条件変更：検索を押してください。');
        }
    });
    $m('mgApply').onclick = () => {
        page = 0;
        reload();
    };
    $m('mgPrev').onclick = () => {
        if (!loading && page > 0) {
            page--;
            reload();
        }
    };
    $m('mgNext').onclick = () => {
        if (!loading && hasNext) {
            page++;
            reload();
        }
    };
    for (const id of ['mgSearch', 'mgFrom', 'mgTo', 'mgAlarmFilter', 'mgSide']) $m(id).addEventListener('input', () => {
        if (!loading && loadedView && !serverViews.has(loadedView)) applyFilter();
    });
    $m('mgClear').onclick = () => {
        for (const id of ['mgSearch', 'mgFrom', 'mgTo']) $m(id).value = '';
        $m('mgAlarmFilter').value = 'all';
        $m('mgSide').value = '';
        if (!loading && loadedView) {
            page = 0;
            reload();
        }
    };
    $m('mgCsv').onclick = exportCsv;
    $m('mgPrint').onclick = () => {
        if (!exportsAllowed.has(loadedView) || !visibleRows.length) return;
        const old = $m('mgMessage').textContent;
        $m('mgMessage').textContent =
            `${views[loadedView]} / ${$m('mgConnection').selectedOptions[0]?.textContent||'すべて'} / ${$m('mgFrom').value||'指定なし'} ～ ${$m('mgTo').value||'指定なし'} (JST) / 検索 ${$m('mgSearch').value||'なし'} / ${loadedView==='summaries'?metrics[$m('mgMetric').value]+' '+$m('mgUnit').selectedOptions[0].textContent:loadedView==='alarms'?$m('mgAlarmFilter').selectedOptions[0].textContent:''} / ${old}`;
        try {
            window.print();
        } finally {
            $m('mgMessage').textContent = old;
        }
    };
})();
