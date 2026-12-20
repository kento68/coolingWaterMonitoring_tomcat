// 実測値・既存閾値を組み合わせて系統図を表示する。正式な履歴と参考診断を別に扱う。
'use strict';
(() => {
    const labels = { CORE: 'コア側', CAVITY: 'キャビ側', UNSET: '未設定' };
    const caption = ['圧力', 'センサ温度', '配管表面温度', '流量'];
    const models = ['GP-M010T', 'GP-M010T', 'FI-T15', 'FD-XS8 / FD-XA1'];
    const get = (key, fallback) => {
        try { return localStorage.getItem('cwm.' + key) ?? fallback; } catch { return fallback; }
    };
    const set = (key, value) => {
        try { localStorage.setItem('cwm.' + key, value); } catch { /* 保存不可でも画面は使用する。 */ }
    };
    const bySource = source => catalog.circuits.find(c => c.source_id === source);
    const machine = circuit => catalog.machines.find(m => m.id === circuit?.machine_id);
    const title = source => {
        const circuit = bySource(source);
        const name = circuit?.display_name || machine(circuit)?.machine_name || source;
        return name ? name + ' ／ ' + (labels[circuit?.side_code] || labels.UNSET) : '収集元未登録';
    };
    let catalog = { circuits: [], machines: [] };
    let tourTimer;
    let toured = new Set();
    let alarmRequest = 0;
    let lastAlarmKey = '';
    let lastAlarmAt = 0;
    let alarms = null;
    let alarmSource = null;
    let lastSample = '';
    let previousHealthy = null;
    let recoveredUntil = 0;
    let listSignature = '';
    let detailSignature = '';
    const sensorNodes = caption.map((name, i) => {
        const node = el('button', 'scada-sensor');
        node.type = 'button';
        node.dataset.position = i;
        node.setAttribute('aria-label', name + 'の測定値詳細');
        node.setAttribute('aria-haspopup', 'dialog');
        node.onclick = () => openChartDetail(i);
        const value = el('span', 'sensor-reading', '―');
        value.style.setProperty('--reading-length', '1');
        const readingLine = el('strong');
        readingLine.append(value);
        node.append(el('span', '', name), el('small', '', models[i]), readingLine);
        $('scadaSensors').append(node);
        return { node, value };
    });

    const schematic = document.querySelector('.scada-schematic');
    const supplies = $('scadaSupplyUnit');
    const moldingMachine = $('scadaMoldingMachine');
    const viewBox = schematic.querySelector('svg').viewBox.baseVal;
    // 配管との接続点と機器幅はindex.jspのSVG座標に合わせる。余白には機器ラベルと枠線を含める。
    const supplyPort = 166, supplyWidth = 114, moldingPort = 576, moldingWidth = 140, gutter = 12;
    const widestScale = Math.min((supplyPort - gutter) / supplyWidth,
        (viewBox.width - moldingPort - gutter) / moldingWidth);
    const anchors = [[359, 89], [359, 89], [376, 264], [501, 102]];
    const unscaledLabels = schematic.querySelectorAll('.scada-instruments text, .flow-label');
    // SVGとHTMLを同じ表示領域から座標換算し、カードの中心を対応センサーへ結ぶ。
    const layout = new ResizeObserver(() => {
        const rect = schematic.getBoundingClientRect();
        if (!rect.width || !rect.height) return;
        // 本文が狭くなっても、接続点を維持して機器とラベルがSVGの左右から切れない倍率に制限する。
        const scale = Math.min(rect.height * viewBox.width / (rect.width * viewBox.height), widestScale);
        supplies.setAttribute('transform', `translate(${supplyPort} 105) scale(${scale} 1) translate(${-supplyWidth} 0)`);
        moldingMachine.setAttribute('transform', `translate(${moldingPort} 135) scale(${scale} 1)`);
        for (const label of unscaledLabels) {
            const x = Number(label.getAttribute('x'));
            label.setAttribute('transform', 'translate(' + x + ' 0) scale(' + scale + ' 1) translate(' + -x + ' 0)');
        }
        sensorNodes.forEach(({ node }, i) => {
            const box = node.getBoundingClientRect();
            const [x, y] = anchors[i];
            const startX = (box.left + box.width / 2 - rect.left) * viewBox.width / rect.width;
            const startY = ((i === 2 ? box.top : box.bottom) - rect.top) * viewBox.height / rect.height;
            const elbow = (startY + y) / 2;
            $('scadaLeader' + i).setAttribute('d', 'M' + startX + ' ' + startY + ' V' + elbow + ' H' + x + ' V' + y);
        });
    });
    layout.observe(schematic);
    for (const { node } of sensorNodes) layout.observe(node);

    /** 最新値を使用できる条件を揃え、古い値・通信異常は系統図の現在値に使用しない。 */
    function render() {
        const sample = current?.latest;
        const age = sampleAge(current);
        const fresh = !!sample && !failed && age >= -5000 && age <= systemProfile.staleSeconds * 1000;
        const healthy = fresh && sample.communication;
        const state = series.map((_, i) => healthy ? level(sample, i) : 'unknown');
        const combined = state.includes('critical') ? 'critical' : state.includes('warning') ? 'warning'
            : state.every(v => v === 'normal') ? 'normal' : 'unknown';
        const label = { critical: '重大', warning: '注意', normal: '正常', unknown: '判定不可' };
        const diagram = $('scadaDiagram');
        const water = healthy && permitted(sample, 1, false);
        const coldInput = $('scadaCold');
        const cold = water && coldInput.value !== '' && coldInput.checkValidity()
            && sample.values[1] < Number(coldInput.value);
        diagram.dataset.state = !healthy ? 'unknown' : ['critical', 'warning'].includes(combined) ? combined
            : !water ? 'unknown' : cold ? 'cold' : 'normal';
        const flowing = healthy && permitted(sample, 3, false) && sample.values[3] > 0;
        diagram.dataset.flow = String(flowing);
        if (flowing) diagram.style.setProperty('--pipe-speed', Math.max(.3, 3 / Math.sqrt(1 + sample.values[3] / 100)) + 's');
        $('scadaDiagnosis').dataset.state = combined;
        setDisplayText($('scadaDiagnosis'), '現在値の参考判定 ／ ' + label[combined]);
        setDisplayText($('scadaIdentity'), title(current?.source));
        for (let i = 0; i < sensorNodes.length; i++) {
            const { node, value } = sensorNodes[i];
            node.dataset.state = state[i];
            const reading = healthy && permitted(sample, i, true) ? number(sample, i) : '―';
            const readingLine = reading + ' ' + series[i].unit;
            // 表示文字数に応じてCSSが1行の文字サイズを調整する。
            value.style.setProperty('--reading-length', String(readingLine.length));
            setDisplayText(value, readingLine);
        }
        if (document.body.classList.contains('scada-show')) {
            // 1秒更新ではカードの内容だけを差分反映し、通常監視と同じ位置に表示する。
            updateStableChildren($('scadaDigitalMeters'),
                series.map((metric, index) => measurementCard(metric, index, sample, fresh, false)));
        }
        if (lastSample !== current?.source) {
            lastSample = current?.source;
            previousHealthy = null;
            recoveredUntil = 0;
        }
        if (healthy && previousHealthy === false) recoveredUntil = Date.now() + 15000;
        previousHealthy = healthy;
        const rows = current?.rows || [];
        const interval = rows.length >= 2 ? (Date.parse(rows[0].time) - Date.parse(rows[1].time)) / 1000 : null;
        const [status, tone] = acquisitionState(sample, fresh, failed);
        pill($('scadaTransmission'), status + ' ／ 最終取得 ' + time(sample?.time)
            + ' ／ 実測間隔 ' + (interval === null ? '―' : interval.toFixed(1) + '秒')
            + (interval > systemProfile.gapSeconds ? ' ／ 欠損疑い' : '') + (healthy && recoveredUntil > Date.now() ? ' ／ 復旧直後' : ''), tone);
        setDisplayText($('scadaTrend'), healthy ? referenceTrend(rows) : '参考診断 ／ 現在値を確認できません。');
        if ($('scadaDetails').open) {
            renderStatistics(rows, healthy ? sample : null);
            loadAlarms();
        }
    }

    /** 値の変化を参考表示する。欠測をつながず、正式アラームや現在値の判定は変更しない。 */
    function referenceTrend(rows) {
        const warnings = [];
        for (let i = 0; i < series.length; i++) {
            const points = rows.slice(0, 11);
            if (points.length < 11 || points.some((point, index) => !permitted(point, i, false)
                || (index && Date.parse(points[index - 1].time) - Date.parse(point.time) > systemProfile.gapSeconds * 1000))) continue;
            const v = points.map(point => point.values[i]);
            const delta = v[0] - v[1];
            const baseline = Math.max(10 ** -series[i].digits, average(v.slice(2).map((value, j) => Math.abs(value - v[j + 1]))));
            if (Math.abs(delta) > 5 * baseline) warnings.push(caption[i] + ' 急変');
            const directed = v.slice(1).map((value, j) => v[j] - value);
            const [lower, upper] = [limits[i][1], limits[i][2]];
            if ((upper !== null && directed.every(d => d > 0) && v[0] > v[10] + 5 * baseline)
                || (lower !== null && directed.every(d => d < 0) && v[0] < v[10] - 5 * baseline))
                warnings.push(caption[i] + ' 閾値方向へ連続変化');
        }
        return warnings.length ? '参考診断 ／ ' + warnings.join('、') : '参考診断 ／ 急変・連続変化の表示なし';
    }

    /** 有効値だけで期間統計を算出し、正常上下限が揃う場合だけ範囲内割合を計算する。 */
    function renderStatistics(rows, sample) {
        const summary = series.map((m, i) => {
            const valid = rows.filter(row => permitted(row, i, false)).map(row => row.values[i]);
            const avg = average(valid);
            const min = valid.length ? Math.min(...valid) : null;
            const max = valid.length ? Math.max(...valid) : null;
            const deviation = valid.length ? Math.sqrt(average(valid.map(v => (v - avg) ** 2))) : null;
            const [criticalLow, low, high, criticalHigh] = limits[i];
            const hasRange = low !== null && high !== null;
            const ratio = hasRange && valid.length ? valid.filter(v => v >= low && v <= high).length * 100 / valid.length : null;
            return { name: m.name, i, avg, min, max, deviation, ratio, count: valid.length, low, high, criticalLow,
                criticalHigh, now: permitted(sample, i, false) ? sample.values[i] : null };
        });
        const signature = JSON.stringify([summary, current?.truncated, $('scadaMin').value, $('scadaTarget').value]);
        if (signature === detailSignature) return;
        detailSignature = signature;
        const rowsOut = summary.map(s => {
            const f = v => fmt(v, s.i);
            const meter = el('meter');
            const hasScale = s.low !== null && s.high !== null && s.now !== null;
            if (hasScale) {
                meter.min = s.criticalLow ?? s.low - (s.high - s.low);
                meter.max = s.criticalHigh ?? s.high + (s.high - s.low);
                meter.low = s.low;
                meter.high = s.high;
                meter.optimum = (s.low + s.high) / 2;
                meter.value = s.now;
            }
            const status = s.ratio === null || !current || current.truncated || $('scadaMin').value === '' || $('scadaTarget').value === '' || !$('scadaMin').checkValidity()
                || !$('scadaTarget').checkValidity() || s.count < Number($('scadaMin').value) ? '判定不可'
                : s.ratio >= Number($('scadaTarget').value) ? '安定' : '要確認';
            return [s.name, f(s.now), [s.low, s.high].map(f).join(' ～ '), [s.criticalLow, s.criticalHigh].map(f).join(' ～ '),
                hasScale ? meter : '―', f(s.avg), f(s.min), f(s.max), f(s.deviation),
                f(s.count ? s.max - s.min : null), s.ratio === null ? '―' : s.ratio.toFixed(1) + '%', s.count, status];
        });
        table($('scadaStatistics'), ['測定項目', '現在値', '注意下限～上限', '重大下限～上限', '位置', '平均',
            '最小', '最大', '標準偏差', '変動幅', '範囲内', '有効件数', '安定度'], rowsOut);
    }

    /** 表示用の文字列をテキストとして挿入する。マスタ文字列をHTMLとして扱わない。 */
    function table(target, headings, values) {
        const table = el('table'), th = el('thead'), body = el('tbody'), head = el('tr');
        head.append(...headings.map(label => el('th', '', label)));
        th.append(head);
        for (const value of values) {
            const row = el('tr');
            for (const item of value) {
                const cell = el('td');
                cell.append(item instanceof Node ? item : document.createTextNode(String(item ?? '―')));
                row.append(cell);
            }
            body.append(row);
        }
        table.append(th, body);
        updateStableChildren(target, [table]);
    }

    /** 選択中の系統・期間に対応した正式履歴を取得する。古い検索応答は破棄する。 */
    async function loadAlarms() {
        if (!signedIn || !current?.source) {
            setDisplayText($('scadaAlarms'), '正式な異常履歴はログイン後に表示します。');
            return;
        }
        const query = new URLSearchParams({ source: current.source, minutes: $('period').value }).toString();
        if (lastAlarmKey === query && Date.now() - lastAlarmAt < 10000) return;
        lastAlarmKey = query;
        lastAlarmAt = Date.now();
        const request = ++alarmRequest;
        try {
            const data = await api('api/scada-alarms?' + query);
            if (request !== alarmRequest || new URLSearchParams({ source: current?.source, minutes: $('period').value }).toString() !== query) return;
            alarms = data;
            alarmSource = current.source;
            const capped = data.length > 500;
            const total = data.slice(0, 500).reduce((sum, row) => sum + Number(row.overlap_seconds), 0);
            $('scadaAlarms').replaceChildren(el('p', '', '正式アラーム ／ ' + (capped ? '500件以上' : data.length + '件')
                + ' ／ 期間内の継続合計 ' + total + '秒（項目別・重複を含む）'), el('div'));
            table($('scadaAlarms').lastChild, ['成形機・区分', '項目', '重大度', '発生（JST）', '発生値', '継続秒', '復旧（JST）', '確認'],
                data.slice(0, 500).map(a => [(a.machine_name || current.source) + ' ／ ' + (labels[a.side_code] || labels.UNSET), a.metric, a.severity,
                    utc(a.occurred_at_utc), a.measured_value, a.duration_seconds, a.recovered_at_utc ? utc(a.recovered_at_utc) : '未復旧', a.acknowledged_at_utc ? '確認済' : '未確認']));
        } catch {
            if (request === alarmRequest) setDisplayText($('scadaAlarms'), '正式アラーム履歴を取得できません。');
        }
    }

    function utc(value) {
        return value ? time(value.replace(' ', 'T') + 'Z') : '―';
    }

    /** 共通マスタの固定IDを維持し、選択値は引き続き既存の収集元IDで送信する。 */
    async function loadCatalog() {
        try {
            const response = await fetch('api/scada-circuits', { signal: AbortSignal.timeout(8000) });
            if (!response.ok) throw Error();
            catalog = await response.json();
            for (const option of $('source').options)
                if (option.value) option.text = title(option.value);
            for (const option of $('compareSource').options)
                if (option.value) option.text = title(option.value);
            render();
            if ($("scadaForm")) fillConnections();
        } catch { /* 未取得時は監視に収集元IDを表示する。 */ }
    }

    function fillConnections() {
        const selector = $('scadaConnection');
        const selected = selector.value;
        const signature = JSON.stringify(catalog.circuits);
        if (signature === listSignature) return;
        listSignature = signature;
        selector.replaceChildren(...catalog.circuits.map(c => {
            const m = machine(c);
            const identity = [m?.factory, m?.category, m?.machine_code, '設備ID ' + c.machine_id].filter(Boolean).join(' / ');
            return new Option(identity + ' ／ ' + title(c.source_id) + ' ／ ' + c.source_id, c.id);
        }));
        if (catalog.circuits.some(c => c.id === selected)) selector.value = selected;
        fillForm();
    }

    function fillForm() {
        const form = $('scadaForm');
        const c = catalog.circuits.find(row => row.id === form.elements.connection.value);
        if (!c) return;
        form.elements.side.value = c.side_code || 'UNSET';
        form.elements.name.value = c.display_name || '';
        form.elements.location.value = c.location_name || '';
        form.elements.order.value = c.display_order || '0';
        form.elements.enabled.value = c.enabled === '0' ? '0' : '1';
        form.elements.remarks.value = c.remarks || '';
    }

    if ($('scadaForm')) {
        $('scadaConnection').onchange = fillForm;
        $('scadaForm').onsubmit = async event => {
            event.preventDefault();
            const form = event.currentTarget;
            const submit = form.querySelector('[type=submit]');
            const params = new URLSearchParams(new FormData(form));
            for (const name of ['name', 'location', 'remarks']) {
                const value = params.get(name).replace(/[！-～]/g, ch => String.fromCharCode(ch.charCodeAt(0) - 65248))
                    .replace(/[　 ]+/g, ' ').trim();
                if (/[<>"'`\\;&|\x00-\x1f\x7f]/u.test(value)) {
                    setDisplayText($('scadaSaveStatus'), '使用できない記号があります。');
                    return;
                }
                params.set(name, value);
            }
            params.set('csrf', $('csrf').value);
            submit.disabled = true;
            try {
                const response = await fetch('api/scada-settings', { method: 'POST', body: params });
                if (!response.ok) throw Error((await response.json()).error);
                setDisplayText($('scadaSaveStatus'), '設備設定を保存しました。');
                await loadCatalog();
            } catch (ex) {
                setDisplayText($('scadaSaveStatus'), ex.message || '保存できませんでした。');
            } finally { submit.disabled = false; }
        };
    }

    function stopTour() {
        clearInterval(tourTimer);
        tourTimer = null;
        toured = new Set();
        $('scadaTour').textContent = '巡回開始';
    }

    /** 異常中の系統を優先し、収集元の有効状態と選択肢を毎回確認して巡回する。 */
    function stepTour() {
        const options = [...$('source').options].map(o => o.value).filter(Boolean)
            .filter(source => bySource(source)?.enabled !== '0')
            .sort((a, b) => Number(bySource(a)?.display_order || 0) - Number(bySource(b)?.display_order || 0));
        if (options.length < 2) return;
        // 現在の重大異常は一巡につき追加1回表示する。その後は次の設備へ進む。
        const critical = $('scadaDiagnosis').dataset.state === 'critical' || (alarmSource === $('source').value && alarms?.some(row => !row.recovered_at_utc && row.severity === 'CRITICAL'));
        if (critical && $('source').dataset.prioritySeen !== $('source').value) {
            $('source').dataset.prioritySeen = $('source').value;
            return;
        }
        $('source').dataset.prioritySeen = '';
        alarms = null;
        toured.add($('source').value);
        if (options.every(source => toured.has(source))) toured.clear();
        const criticalNext = options.find(source => source !== $('source').value && !toured.has(source)
            && Number(bySource(source)?.active_critical || 0) > 0);
        const ordered = options.slice(options.indexOf($('source').value) + 1)
            .concat(options.slice(0, options.indexOf($('source').value) + 1));
        $('source').value = criticalNext || ordered.find(source => !toured.has(source)) || ordered[0];
        change();
    }

    $('scadaShow').onclick = async () => {
        document.body.classList.add('scada-show');
        $('scadaExit').hidden = false;
        $('scadaTourControls').hidden = false;
        render();
        try { await document.documentElement.requestFullscreen(); } catch { /* 画面内モードも使用可能。 */ }
    };
    function exitShow() {
        document.body.classList.remove('scada-show');
        $('scadaExit').hidden = true;
        $('scadaTourControls').hidden = true;
        stopTour();
    }
    $('scadaExit').onclick = () => {
        exitShow();
        if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    };
    document.addEventListener('fullscreenchange', () => {
        if (!document.fullscreenElement && document.body.classList.contains('scada-show')) exitShow();
    });
    $('scadaTour').onclick = () => {
        if (tourTimer) { stopTour(); return; }
        if (!$('scadaTourSeconds').reportValidity()) return;
        tourTimer = setInterval(stepTour, Number($('scadaTourSeconds').value) * 1000);
        $('scadaTour').textContent = '巡回停止';
    };

    const theme = $('scadaTheme'), blink = $('scadaBlink');
    theme.checked = get('light', 'false') === 'true';
    blink.checked = get('blink', 'false') === 'true';
    function preferences() {
        document.documentElement.dataset.scadaTheme = theme.checked ? 'light' : 'dark';
        document.documentElement.dataset.scadaBlink = String(blink.checked);
        set('light', theme.checked);
        set('blink', blink.checked);
    }
    theme.onchange = blink.onchange = preferences;
    preferences();
    for (const [id, fallback] of [['scadaMin', 30], ['scadaTarget', 95]]) {
        const input = $(id);
        input.value = get(id, fallback);
        input.onchange = () => {
            if (input.checkValidity() && input.value !== '') set(id, input.value);
            render();
        };
    }
    const coldInput = $('scadaCold');
    coldInput.value = get('cold', '');
    coldInput.onchange = () => {
        if (coldInput.checkValidity()) set('cold', coldInput.value);
        render();
    };
    $('scadaCompare').onclick = () => {
        const selected = bySource($('source').value);
        const otherSide = { CORE: 'CAVITY', CAVITY: 'CORE' }[selected?.side_code];
        const matches = catalog.circuits.filter(c => c.machine_id === selected?.machine_id && c.side_code === otherSide
            && c.enabled !== '0');
        if (!otherSide || matches.length !== 1 || ![...$('compareSource').options].some(o => o.value === matches[0].source_id)) {
            setDisplayText($('compareMessage'), '反対側の有効な監視系統を1件に特定できません。比較収集元を選択してください。');
            return;
        }
        $('compareSource').value = matches[0].source_id;
        $('compareOffset').value = '0';
        $('compareEnd').value = '';
        compare();
    };
    // 詳細展開前の高さを保持し、下の詳細を開いたときに系統図が縮まないようにする。
    const stage = document.querySelector('.scada-stage');
    const detailRows = document.querySelector('.monitor-diagnostics');
    new ResizeObserver(([entry]) => {
        if (entry.contentRect.height > 0 && !detailRows.querySelector('details[open]')
                && !document.body.classList.contains('scada-show')) {
            $('monitor').style.setProperty('--cwm-closed-stage-height', entry.contentRect.height + 'px');
        }
    }).observe(stage);
    $('scadaDetails').ontoggle = render;
    document.addEventListener('cwm-data', () => { if (activeTab === 'monitor') render(); });
    document.addEventListener('cwm-tab', event => {
        if (['management', 'overview', 'analysis'].includes(event.detail)) loadCatalog();
    });
    window.cwmScadaTitle = title;
    window.cwmScadaCircuit = bySource;
    // 自動取得を止めても、鮮度期限を超えた値は現在値から外す。
    setInterval(() => {
        if (activeTab === 'monitor' && current?.latest && sampleAge(current) > systemProfile.staleSeconds * 1000)
            render();
    }, 1000);
    loadCatalog();
})();
