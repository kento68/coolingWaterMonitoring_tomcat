package dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import model.User;

import util.AppConfig;

/** 運用管理：既存マスタは参照のみ。変更・監査ログは同一トランザクション。 */
public final class ManagementDAO {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    public static final Set<String> METRICS = Set.of("pressure_mpa", "temperature_c", "pipe_temperature_c",
            "flow_rate_ml_min");

    public static final Set<String> STATES = Set.of("RUNNING", "STOPPED", "SETUP", "MAINTENANCE", "UNKNOWN");

    public static final int PAGE_SIZE = 200;

    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private final AppConfig config;

    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 接続設定を保持する。
     */
    public ManagementDAO(AppConfig config) {
        this.config = config;
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * 操作名と共通マスタの権限から許可を判定する。未知の操作は常に拒否し、画面のボタン表示とは独立してサーバーで保護する。
     */
    public static boolean allowed(String action, String role) {
        boolean admin = "管理者".equals(role), approver = "承認者".equals(role);
        return switch (action) {
        case "users", "logs", "loginHistory", "status", "map", "closeMap", "baseline", "closeBaseline" -> admin;
        case "ack", "maintenance" -> admin || approver;
        case "operation", "endOperation", "connections", "alarms", "operations", "baselines", "maintenances",
                "summaries", "baselineComparison", "maintenanceDue" ->
            admin || approver || "作業者".equals(role);
        default -> false;
        };
    }

    /**
     * 設備紐付け・基準比較・保全予定等を参照する。既存ユーザーマスタはSELECT専用とし、未選択回路は対応画面で空一覧または全対象として扱う。
     */
    public List<Map<String, String>> read(String view, Long id, String unit, String metric) throws SQLException {
        if (view.equals("users")) {
            try (var c = config.master()) {
                return rows(c,
                        "SELECT id,userid,department,name,authority,`condition` FROM user_master.users ORDER BY userid LIMIT 1000");
            }
        }
        try (var c = config.measurement()) {
            Object[] args = id == null ? new Object[0] : new Object[] { id };
            return switch (view) {
            case "connections" -> rows(c,
                    "SELECT id,source_id,machine_id,circuit_name,valid_from_utc,valid_to_utc,enabled,remarks FROM equipment_connections ORDER BY valid_to_utc IS NULL DESC,id DESC LIMIT 500");
            case "maintenanceDue" -> rows(c,
                    "SELECT x.connection_id,x.maintenance_type,x.performed_at_utc,x.next_due_date,x.description FROM maintenance_history x WHERE NOT EXISTS (SELECT 1 FROM maintenance_history y WHERE y.connection_id=x.connection_id AND y.maintenance_type=x.maintenance_type AND (y.performed_at_utc>x.performed_at_utc OR (y.performed_at_utc=x.performed_at_utc AND y.id>x.id)))"
                            + (id == null ? "" : " AND x.connection_id=?")
                            + " ORDER BY x.next_due_date IS NULL,x.next_due_date,x.connection_id LIMIT 500",
                    args);
            case "baselineComparison" -> id == null ? List.of()
                    : rows(c,
                            """
                                    SELECT b.id,b.connection_id,b.part_id,b.mold_code,b.metric,b.baseline_value,b.baseline_min,b.baseline_max,
                                           m.collected_at_utc AS sample_at_utc,
                                           CASE WHEN m.communication_ok=1 AND
                                             (b.part_id IS NULL AND b.mold_code IS NULL OR
                                               ((SELECT COUNT(*) FROM operation_history o WHERE o.connection_id=b.connection_id
                                                 AND o.started_at_utc<=m.collected_at_utc AND (o.ended_at_utc IS NULL OR o.ended_at_utc>m.collected_at_utc))=1
                                               AND EXISTS (SELECT 1 FROM operation_history o WHERE o.connection_id=b.connection_id
                                                 AND o.started_at_utc<=m.collected_at_utc AND (o.ended_at_utc IS NULL OR o.ended_at_utc>m.collected_at_utc)
                                                 AND o.operating_state='RUNNING' AND (b.part_id IS NULL OR o.part_id=b.part_id)
                                                 AND (b.mold_code IS NULL OR o.mold_code=b.mold_code))))
                                             THEN CASE b.metric
                                               WHEN 'pressure_mpa' THEN IF(m.pressure_quality='VALID',m.pressure_mpa,NULL)
                                               WHEN 'temperature_c' THEN IF(m.temperature_quality='VALID',m.temperature_c,NULL)
                                               WHEN 'pipe_temperature_c' THEN IF(m.pipe_temperature_quality='VALID',m.pipe_temperature_c,NULL)
                                               WHEN 'flow_rate_ml_min' THEN IF(m.flow_quality='VALID',m.flow_rate_ml_min,NULL)
                                             END END AS current_value
                                    FROM baseline_settings b JOIN equipment_connections c ON c.id=b.connection_id
                                    LEFT JOIN measurement_data m ON m.id=(SELECT md.id FROM measurement_data md
                                      WHERE md.source_id=c.source_id AND md.collected_at_utc>=c.valid_from_utc
                                        AND md.collected_at_utc>=b.valid_from_utc
                                        AND md.collected_at_utc BETWEEN UTC_TIMESTAMP(3)-INTERVAL 15 SECOND AND UTC_TIMESTAMP(3)
                                      ORDER BY md.collected_at_utc DESC,md.id DESC LIMIT 1)
                                    WHERE b.connection_id=? AND c.enabled=1 AND c.valid_from_utc<=UTC_TIMESTAMP(3)
                                      AND (c.valid_to_utc IS NULL OR c.valid_to_utc>UTC_TIMESTAMP(3))
                                      AND b.valid_from_utc<=UTC_TIMESTAMP(3) AND (b.valid_to_utc IS NULL OR b.valid_to_utc>UTC_TIMESTAMP(3))
                                    ORDER BY b.metric,b.id DESC LIMIT 500
                                    """,
                            id);
            case "status" -> rows(c,
                    "SELECT p.processor_name,p.last_measurement_id,p.updated_at_utc,(SELECT MAX(id) FROM measurement_data) AS latest_id FROM processing_checkpoints p ORDER BY p.processor_name");
            default -> throw new IllegalArgumentException("不明な画面です。");
            };
        }
    }

    /**
     * DB側の履歴検索。日付はJST日単位、値は全てバインドする。
     *
     * 補足：DB側ページ検索を使う履歴画面を識別する。一覧上限と画面の次ページ判定を揃える。
     */
    public static boolean paged(String view) {
        return Set.of("alarms", "operations", "baselines", "maintenances", "summaries", "logs", "loginHistory")
                .contains(view);
    }

    /**
     * 履歴を200件と次ページ確認用1件まで取得する。JST日付はUTCの開始以上・翌日未満へ変換し、検索語はLOCATEで文字列として部分一致する。未指定条件はSQLへ追加しない。
     */
    public HistoryPage history(String view, Long id, String unit, String metric, LocalDate from, LocalDate to,
            String search, String alarm, String side, int page) throws SQLException {
        if (!paged(view) || page < 0 || page > 100000 || search.length() > 100
                || (from != null && to != null && from.isAfter(to)))
            throw new IllegalArgumentException();
        // 区分は異常発生時点の履歴から求める。追加SQLを適用する前は未設定を返す。
        if (!Set.of("", "CORE", "CAVITY", "UNSET").contains(side))
            throw new IllegalArgumentException();
        boolean installed = false;
        if ("alarms".equals(view)) {
            try (var connection = config.measurement()) {
                installed = ScadaDAO.hasHistory(connection);
            }
        }
        String sideSql = installed ? ScadaDAO.sideAt("c.id", "x.occurred_at_utc") : "'UNSET'";
        String alias = installed ? "(SELECT p.display_name FROM scada_equipment_display p WHERE p.machine_id=c.machine_id)" : "NULL";
        String select, date, order, fields;
        switch (view) {
        case "alarms" -> {
            select = "SELECT x.id,x.connection_id,c.source_id,x.metric,x.severity,x.occurred_at_utc,x.recovered_at_utc,x.acknowledged_at_utc,x.acknowledged_by,x.measured_value,x.threshold_value,x.detail,c.machine_id,c.circuit_name,"
                    + sideSql + " AS side_code," + alias + " AS machine_name,"
                    + "TIMESTAMPDIFF(SECOND,x.occurred_at_utc,COALESCE(x.recovered_at_utc,UTC_TIMESTAMP(3))) AS duration_seconds"
                    + " FROM alarm_history x JOIN equipment_connections c ON c.id=x.connection_id";
            date = "x.occurred_at_utc";
            order = "x.recovered_at_utc IS NULL DESC,x.occurred_at_utc DESC,x.id DESC";
            fields = "x.id,x.connection_id,c.source_id,x.metric,x.severity,x.detail," + alias;
        }
        case "operations" -> {
            select = "SELECT x.id,x.connection_id,x.part_id,x.mold_code,x.operating_state,x.started_at_utc,x.ended_at_utc,x.operator_id,x.remarks FROM operation_history x";
            date = "x.started_at_utc";
            order = date + " DESC,x.id DESC";
            fields = "x.id,x.connection_id,x.part_id,x.mold_code,x.operating_state,x.remarks";
        }
        case "baselines" -> {
            select = "SELECT x.id,x.connection_id,x.part_id,x.mold_code,x.metric,x.baseline_value,x.baseline_min,x.baseline_max,x.valid_from_utc,x.valid_to_utc,x.created_by,x.remarks FROM baseline_settings x";
            date = "x.valid_from_utc";
            order = date + " DESC,x.id DESC";
            fields = "x.id,x.connection_id,x.part_id,x.mold_code,x.metric,x.remarks";
        }
        case "maintenances" -> {
            select = "SELECT x.id,x.connection_id,x.maintenance_type,x.performed_at_utc,x.performed_by,x.next_due_date,x.description,x.result FROM maintenance_history x";
            date = "x.performed_at_utc";
            order = date + " DESC,x.id DESC";
            fields = "x.id,x.connection_id,x.maintenance_type,x.description,x.result";
        }
        case "summaries" -> {
            select = "SELECT x.connection_id,x.metric,x.summary_type,x.period_start_utc,x.period_end_utc,x.sample_count,x.valid_count,x.min_value,x.max_value,x.avg_value,x.stddev_value,x.updated_at_utc FROM measurement_summary x";
            date = "x.period_start_utc";
            order = date + " DESC,x.connection_id";
            fields = "x.connection_id,x.metric,x.summary_type";
        }
        case "logs" -> {
            select = "SELECT x.id,x.logged_at_utc,x.log_level,x.component,x.event_code,x.user_id,x.message,x.detail FROM system_log x";
            date = "x.logged_at_utc";
            order = date + " DESC,x.id DESC";
            fields = "x.id,x.log_level,x.component,x.event_code,x.user_id,x.message,x.detail";
        }
        case "loginHistory" -> {
            select = "SELECT x.id,x.attempted_at_utc,x.user_id,x.login_id,INET6_NTOA(x.client_ip) AS client_ip,x.result FROM auth_login_history x";
            date = "x.attempted_at_utc";
            order = date + " DESC,x.id DESC";
            fields = "x.id,x.user_id,x.login_id,INET6_NTOA(x.client_ip),x.result";
        }
        default -> throw new IllegalArgumentException();
        }
        var sql = new StringBuilder(select).append(" WHERE 1=1");
        var args = new ArrayList<Object>();
        if (id != null && !Set.of("logs", "loginHistory").contains(view)) {
            sql.append(" AND x.connection_id=?");
            args.add(id);
        }
        if (from != null) {
            sql.append(" AND ").append(date).append(">=?");
            args.add(from.atStartOfDay().minusHours(9));
        }
        if (to != null) {
            sql.append(" AND ").append(date).append("<?");
            args.add(to.plusDays(1).atStartOfDay().minusHours(9));
        }
        if (!search.isBlank()) {
            sql.append(" AND LOCATE(LOWER(?),LOWER(CONCAT_WS(' ',").append(fields).append(")))>0");
            args.add(search);
        }
        if (view.equals("summaries")) {
            sql.append(" AND x.summary_type=? AND x.metric=?");
            args.add(unit);
            args.add(metric);
        }
        if (view.equals("alarms"))
            sql.append(switch (alarm) {
            case "all" -> "";
            case "open" -> " AND x.recovered_at_utc IS NULL";
            case "unacked" -> " AND x.acknowledged_at_utc IS NULL";
            case "critical" -> " AND x.severity='CRITICAL'";
            case "recovered" -> " AND x.recovered_at_utc IS NOT NULL";
            default -> throw new IllegalArgumentException();
            });
        if ("alarms".equals(view) && !side.isEmpty()) {
            sql.append(" AND ").append(sideSql).append("=?");
            args.add(side);
        }
        sql.append(" ORDER BY ").append(order).append(" LIMIT ? OFFSET ?");
        args.add(PAGE_SIZE + 1);
        args.add((long) page * PAGE_SIZE);
        try (var c = config.measurement()) {
            var result = rows(c, sql.toString(), args.toArray());
            if ("alarms".equals(view)) {
                var names = new ScadaDAO(config).machineNames();
                for (var row : result)
                    if (row.get("machine_name") == null || row.get("machine_name").isBlank())
                        row.put("machine_name", names.getOrDefault(row.get("machine_id"), row.get("source_id")));
            }
            boolean more = result.size() > PAGE_SIZE;
            return new HistoryPage(more ? result.subList(0, PAGE_SIZE) : result, more);
        }
    }

    /**
     * 紐付け・稼働・異常確認・基準値・保全の変更を処理する。名前付きロックと行ロックで直列化し、重複・有効期間・権限を確認後、変更とsystem_logを同時コミットする。例外時は全変更を取り消す。
     */
    public void change(String action, Map<String, String> m, User user) throws SQLException {
        require(allowed(action, user.role()), "操作権限がありません。");
        try (var c = config.write()) {
            // 複数の管理画面から同時に有効期間を変更する操作を直列化する。
            require(count(c, "SELECT GET_LOCK('cwm_management_v060',5)") == 1, "設定変更中です。再試行してください。");
            c.setAutoCommit(false);
            try {
                LocalDateTime t;
                Long cid = id(m, "connection", !Set.of("map", "ack").contains(action));
                Map<String, String> mapping = cid == null ? null
                        : lockConnection(c, cid, !Set.of("endOperation", "closeBaseline").contains(action));
                t = now(c);
                switch (action) {
                case "map" -> {
                    String source = text(m, "source", 64, true);
                    long machine = id(m, "machine", true);
                    checkMachine(machine);
                    require(count(c,
                            "SELECT COUNT(*) FROM equipment_connections WHERE source_id=? AND (valid_to_utc IS NULL OR valid_to_utc>?)",
                            source, t) == 0, "同じ収集元に有効・将来の設定があります。先に終了してください。");
                    update(c,
                            "INSERT INTO equipment_connections(source_id,machine_id,circuit_name,valid_from_utc,remarks) VALUES(?,?,?,?,?)",
                            source, machine, text(m, "circuit", 100, true), t, text(m, "remarks", 500, false));
                }
                case "closeMap" -> {
                    require(count(c,
                            "SELECT COUNT(*) FROM operation_history WHERE connection_id=? AND (ended_at_utc IS NULL OR ended_at_utc>?)",
                            cid, t) == 0, "稼働履歴を終了してください。");
                    require(count(c,
                            "SELECT COUNT(*) FROM alarm_history WHERE connection_id=? AND recovered_at_utc IS NULL",
                            cid) == 0, "未復旧の異常があります。");
                    require(update(c,
                            "UPDATE equipment_connections SET valid_to_utc=? WHERE id=? AND valid_from_utc<? AND valid_to_utc IS NULL",
                            t, cid, t) == 1, "設定を終了できません。");
                }
                case "operation" -> {
                    Long part = id(m, "part", false);
                    checkPart(Long.parseLong(mapping.get("machine_id")), part);
                    String state = choice(m, "state", STATES);
                    require(!state.equals("RUNNING") || part != null, "稼働中は品目を指定してください。");
                    require(count(c,
                            "SELECT COUNT(*) FROM operation_history WHERE connection_id=? AND (ended_at_utc IS NULL OR ended_at_utc>?)",
                            cid, t) == 0, "現在の稼働履歴を終了してください。");
                    update(c,
                            "INSERT INTO operation_history(connection_id,part_id,mold_code,operator_id,operating_state,started_at_utc,remarks) VALUES(?,?,?,?,?,?,?)",
                            cid, part, text(m, "mold", 100, false), user.id(), state, t,
                            text(m, "remarks", 500, false));
                }
                case "endOperation" -> require(update(c,
                        "UPDATE operation_history SET ended_at_utc=? WHERE id=? AND connection_id=? AND ended_at_utc IS NULL AND started_at_utc<?",
                        t, id(m, "record", true), cid, t) == 1, "終了できません。再取得してください。");
                case "ack" -> require(update(c,
                        "UPDATE alarm_history SET acknowledged_at_utc=?,acknowledged_by=? WHERE id=? AND acknowledged_at_utc IS NULL",
                        t, user.id(), id(m, "record", true)) == 1, "既に確認済み、または対象なし。");
                case "baseline" -> {
                    Long part = id(m, "part", false);
                    checkPart(Long.parseLong(mapping.get("machine_id")), part);
                    String mold = text(m, "mold", 100, false), metric = choice(m, "metric", METRICS);
                    Double value = number(m, "value", true), lo = number(m, "min", false), hi = number(m, "max", false);
                    require((lo == null || lo <= value) && (hi == null || value <= hi), "基準値と範囲を確認してください。");
                    require(count(c,
                            "SELECT COUNT(*) FROM baseline_settings WHERE connection_id=? AND metric=? AND part_id<=>? AND mold_code<=>? AND (valid_to_utc IS NULL OR valid_to_utc>?)",
                            cid, metric, part, mold, t) == 0, "既存の基準値を終了してください。");
                    update(c,
                            "INSERT INTO baseline_settings(connection_id,part_id,mold_code,metric,baseline_value,baseline_min,baseline_max,valid_from_utc,created_by,remarks) VALUES(?,?,?,?,?,?,?,?,?,?)",
                            cid, part, mold, metric, value, lo, hi, t, user.id(), text(m, "remarks", 500, false));
                }
                case "closeBaseline" -> require(update(c,
                        "UPDATE baseline_settings SET valid_to_utc=? WHERE id=? AND connection_id=? AND valid_to_utc IS NULL AND valid_from_utc<?",
                        t, id(m, "record", true), cid, t) == 1, "終了できません。");
                case "maintenance" -> {
                    String due = text(m, "due", 10, false);
                    java.sql.Date date = null;
                    if (due != null) {
                        try {
                            date = java.sql.Date.valueOf(java.time.LocalDate.parse(due));
                        } catch (RuntimeException e) {
                            throw new IllegalArgumentException("次回予定日が不正です。");
                        }
                    }
                    update(c,
                            "INSERT INTO maintenance_history(connection_id,maintenance_type,performed_at_utc,performed_by,next_due_date,description,result) VALUES(?,?,?,?,?,?,?)",
                            cid, choice(m, "type", Set.of("CLEANING", "INSPECTION", "REPLACEMENT", "OTHER")), t,
                            user.id(), date, text(m, "description", 500, true), text(m, "result", 500, false));
                }
                default -> throw new IllegalArgumentException("不明な操作です。");
                }
                update(c,
                        "INSERT INTO system_log(logged_at_utc,log_level,component,event_code,user_id,message,detail) VALUES(UTC_TIMESTAMP(3),'INFO','web-management',?,?,?,?)",
                        action, user.id(), "Management change",
                        cid == null ? "record=" + m.getOrDefault("record", "") : "connection=" + cid);
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                try (var p = prepare(c, "SELECT RELEASE_LOCK('cwm_management_v060')")) {
                    p.execute();
                }
            }
        }
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * SQL値をPreparedStatementへ順番にバインドする。日時はSqlTimeでUTCミリ秒を維持し、準備中に失敗したStatementも必ず閉じる。
     */
    private static PreparedStatement prepare(Connection c, String sql, Object... args) throws SQLException {
        PreparedStatement p = c.prepareStatement(sql);
        try {
            p.setQueryTimeout(12);
            for (int i = 0; i < args.length; i++)
                util.SqlTime.bind(p, i + 1, args[i]);
            return p;
        } catch (SQLException e) {
            p.close();
            throw e;
        }
    }

    /**
     * 参照結果を列名と文字列の対応表に変換する。SQLのNULLはNULLのまま保持し、画面側で未設定と0を区別できるようにする。
     */
    private static List<Map<String, String>> rows(Connection c, String sql, Object... args) throws SQLException {
        try (var p = prepare(c, sql, args); var r = p.executeQuery()) {
            var result = new ArrayList<Map<String, String>>();
            var meta = r.getMetaData();
            while (r.next()) {
                var row = new LinkedHashMap<String, String>();
                for (int i = 1; i <= meta.getColumnCount(); i++)
                    row.put(meta.getColumnLabel(i), r.getString(i));
                result.add(row);
            }
            return result;
        }
    }

    /**
     * 登録・更新SQLを実行し、更新行数を返す。コミットは呼出元に集約し、業務変更と監査記録を一体で確定する。
     */
    private static int update(Connection c, String sql, Object... args) throws SQLException {
        try (var p = prepare(c, sql, args)) {
            return p.executeUpdate();
        }
    }

    /**
     * 重複や排他条件を調べるSQLの先頭値を返す。対象の有無を確認してから更新するために使う。
     */
    private static long count(Connection c, String sql, Object... args) throws SQLException {
        try (var p = prepare(c, sql, args); var r = p.executeQuery()) {
            r.next();
            return r.getLong(1);
        }
    }

    /**
     * 有効期間の基準をDBのUTC_TIMESTAMP(3)から取得する。ブラウザ時計を登録・終了時刻に使わない。
     */
    private static LocalDateTime now(Connection c) throws SQLException {
        try (var p = prepare(c, "SELECT UTC_TIMESTAMP(3)"); var r = p.executeQuery()) {
            r.next();
            return r.getObject(1, LocalDateTime.class);
        }
    }

    /**
     * 項目ごとの最大長と必須条件を確認する。空白だけは未入力、任意項目の未入力はNULLとし、正規化後の文字だけを登録SQLへ渡す。
     */
    private static String text(Map<String, String> m, String key, int max, boolean required) {
        // ------------------------------------------------------------
        // 処理概要：form入力値をDB登録前に正規化する
        // 目的 ：表記ゆれ、登録エラー、画面表示不具合を防止する
        // 処理内容：前後スペース除去、半角変換、不正文字チェックを行う
        // ------------------------------------------------------------
        String s = util.Inputs.normalize(m.get(key), Math.max(max, 256));
        if (s.length() > max || s.codePoints().anyMatch(Character::isISOControl) || (required && s.isEmpty()))
            throw new IllegalArgumentException(key + " の入力を確認してください。");
        return s.isEmpty() ? null : s;
    }

    /**
     * 正の整数IDだけを許可する。未選択を許す項目はNULLとし、0・負数・範囲外・文字列混入は更新前に拒否する。
     */
    private static Long id(Map<String, String> m, String key, boolean required) {
        String s = text(m, key, 19, required);
        if (s == null)
            return null;
        try {
            long n = Long.parseLong(s);
            if (n > 0)
                return n;
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException(key + " が不正です。");
    }

    /**
     * 任意数値の空欄はNULL、0は数値0として維持する。NaN・Infinityや業務上の範囲外をDBへ渡さない。
     */
    private static Double number(Map<String, String> m, String key, boolean required) {
        String s = text(m, key, 32, required);
        if (s == null)
            return null;
        try {
            double n = Double.parseDouble(s);
            if (Double.isFinite(n) && Math.abs(n) <= 1e9)
                return n;
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException(key + " が不正です。");
    }

    /**
     * 画面選択値が固定の許可集合に含まれることを確認し、改ざんされた選択値を拒否する。
     */
    private static String choice(Map<String, String> m, String key, Set<String> choices) {
        String s = text(m, key, 40, true);
        if (!choices.contains(s))
            throw new IllegalArgumentException(key + " が不正です。");
        return s;
    }

    /**
     * 業務整合性を満たさない場合に入力エラーへ統一する。トランザクション内では呼出元が変更を取り消す。
     */
    private static void require(boolean valid, String message) {
        if (!valid)
            throw new IllegalArgumentException(message);
    }

    /**
     * 対象の設備・冷却回路行をFOR UPDATEでロックする。必要な操作では有効期間と有効フラグを確認し、終了済みの回路へ追加登録しない。
     */
    private Map<String, String> lockConnection(Connection c, long id, boolean active) throws SQLException {
        var r = rows(c,
                "SELECT id,machine_id,source_id,valid_from_utc,valid_to_utc,enabled FROM equipment_connections WHERE id=? FOR UPDATE",
                id);
        require(r.size() == 1, "紐付けが見つかりません。");
        if (active)
            require(count(c,
                    "SELECT COUNT(*) FROM equipment_connections WHERE id=? AND enabled=1 AND valid_from_utc<=UTC_TIMESTAMP(3) AND valid_to_utc IS NULL",
                    id) == 1, "現在有効な紐付けを選択してください。");
        return r.get(0);
    }

    /**
     * 既存設備マスタに設備IDが存在するか参照確認する。マスタの複製・更新は行わない。
     */
    private void checkMachine(long id) throws SQLException {
        try (var c = config.machines()) {
            require(count(c, "SELECT COUNT(*) FROM machines WHERE id=?", id) == 1, "設備ﾏｽﾀに存在しません。");
        }
    }

    /**
     * 品目と設備の工場・区分が一致するか既存マスタで確認する。任意品目の未選択は許可し、不整合な組合せは拒否する。
     */
    private void checkPart(long machine, Long part) throws SQLException {
        if (part == null)
            return;
        try (var m = config.machines(); var p = config.parts()) {
            var ms = rows(m, "SELECT factory,category FROM machines WHERE id=?", machine);
            var ps = rows(p, "SELECT factory,category FROM parts WHERE id=?", part);
            require(ms.size() == 1 && ps.size() == 1
                    && Objects.equals(ms.get(0).get("factory"), ps.get(0).get("factory"))
                    && Objects.equals(ms.get(0).get("category"), ps.get(0).get("category")), "品目と設備の工場・区分が一致しません。");
        }
    }

    // ------------------------------------------------------------
    // 内部データ型
    // ------------------------------------------------------------
    /** rowsは最大200件。hasNextは201件目の存在から判断し、全件COUNTを毎回行わない。 */
    public record HistoryPage(List<Map<String, String>> rows, boolean hasNext) {
    }

}
