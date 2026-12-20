package dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;

import util.AppConfig;

/** 稼働中の閾値を履歴付きで保存。設備未紐付けの場合は登録しない。 */
public final class ThresholdDAO {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    private static final String[] METRIC = { "pressure_mpa", "temperature_c", "pipe_temperature_c",
            "flow_rate_ml_min" };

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
    public ThresholdDAO(AppConfig c) {
        config = c;
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * 収集元の4測定項目について現行閾値と検出・復旧秒を返す。空欄閾値はNULLのまま返し、設備未紐付けはmapped=falseとする。
     */
    public Settings read(String source) throws SQLException {
        try (Connection c = config.measurement()) {
            LocalDateTime t = now(c);
            Long id = mapping(c, source, t, false);
            Double[][] values = new Double[4][4];
            int[] detection = new int[4], recovery = new int[4];
            if (id != null)
                for (int i = 0; i < 4; i++) {
                    Setting x = setting(c, id, METRIC[i], t);
                    if (x != null) {
                        if (x.enabled())
                            values[i] = x.values();
                        detection[i] = x.detection();
                        recovery[i] = x.recovery();
                    }
                }
            return new Settings(values, detection, recovery, id != null);
        }
    }

    /**
     * 旧設定の有効終了と新設定の追加、監査ログを同一トランザクションで確定する。ロック待ち後の紐付けも再確認し、保存失敗時に旧設定を失わない。
     */
    public void save(String source, Double[][] values, int[] detection, int[] recovery, int user) throws SQLException {
        try (Connection c = config.write()) {
            c.setAutoCommit(false);
            try {
                LocalDateTime t = now(c);
                Long id = mapping(c, source, t, true);
                if (id == null)
                    throw new IllegalArgumentException("設備・冷却回路の紐付けが必要です。");
                // ロック待ち中の時刻変更に備えて再確認する。
                t = now(c);
                if (!id.equals(mapping(c, source, t, true)))
                    throw new IllegalArgumentException("設備設定が変更されました。再読込してください。");
                for (int i = 0; i < 4; i++) {
                    try (PreparedStatement q = c.prepareStatement(
                            "SELECT COUNT(*) FROM threshold_settings WHERE connection_id=? AND metric=? AND operating_state='RUNNING' AND valid_from_utc>?")) {
                        q.setLong(1, id);
                        q.setString(2, METRIC[i]);
                        util.SqlTime.bind(q, 3, t);
                        try (ResultSet r = q.executeQuery()) {
                            r.next();
                            if (r.getInt(1) > 0)
                                throw new IllegalArgumentException("将来の設定が登録されています。管理者に確認してください。");
                        }
                    }
                    Setting old = setting(c, id, METRIC[i], t);
                    if (old != null) {
                        if (!t.isAfter(old.from()))
                            throw new IllegalArgumentException("時間をおいて再試行してください。");
                        try (PreparedStatement q = c
                                .prepareStatement("UPDATE threshold_settings SET valid_to_utc=? WHERE id=?")) {
                            util.SqlTime.bind(q, 1, t);
                            q.setLong(2, old.id());
                            q.executeUpdate();
                        }
                    }
                    try (PreparedStatement q = c.prepareStatement(
                            "INSERT INTO threshold_settings(connection_id,metric,operating_state,critical_lower,warning_lower,warning_upper,critical_upper,detection_seconds,recovery_seconds,enabled,valid_from_utc,updated_by) VALUES(?,?,'RUNNING',?,?,?,?,?,?,?,?,?)")) {
                        q.setLong(1, id);
                        q.setString(2, METRIC[i]);
                        boolean enabled = false;
                        for (int k = 0; k < 4; k++) {
                            Double v = values[i][k];
                            if (v == null)
                                q.setNull(3 + k, Types.DOUBLE);
                            else {
                                q.setDouble(3 + k, v);
                                enabled = true;
                            }
                        }
                        q.setInt(7, detection[i]);
                        q.setInt(8, recovery[i]);
                        q.setBoolean(9, enabled);
                        util.SqlTime.bind(q, 10, t);
                        q.setInt(11, user);
                        q.executeUpdate();
                    }
                }
                try (PreparedStatement log = c.prepareStatement(
                        "INSERT INTO system_log(logged_at_utc,log_level,component,event_code,user_id,message,detail) VALUES(UTC_TIMESTAMP(3),'INFO','web-management','threshold_save',?,'Threshold settings changed',?)")) {
                    log.setInt(1, user);
                    log.setString(2, "connection=" + id);
                    log.executeUpdate();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * 収集時刻に有効な設備紐付けを取得する。保存要求では行ロックを使い、複数設定が同時に有効な場合は処理を止める。
     */
    private Long mapping(Connection c, String source, LocalDateTime now, boolean lock) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(
                "SELECT id FROM equipment_connections WHERE source_id=? AND enabled=1 AND valid_from_utc<=? AND (valid_to_utc IS NULL OR valid_to_utc>?) LIMIT 2"
                        + (lock ? " FOR UPDATE" : ""))) {
            s.setString(1, source);
            util.SqlTime.bind(s, 2, now);
            util.SqlTime.bind(s, 3, now);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next())
                    return null;
                long id = r.getLong(1);
                if (r.next())
                    throw new SQLException("Overlapping mappings");
                return id;
            }
        }
    }

    /**
     * 閾値の有効期間をDBのUTC時刻に統一する。クライアントから過去・未来の改訂時刻を指定させない。
     */
    private LocalDateTime now(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT UTC_TIMESTAMP(3)")) {
            r.next();
            return r.getObject(1, LocalDateTime.class);
        }
    }

    /**
     * 回路・測定項目・RUNNING・有効期間で現行閾値を検索する。履歴の重複は任意の1件で代用せず、設定異常として検出する。
     */
    private Setting setting(Connection c, long id, String metric, LocalDateTime time) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(
                "SELECT id,critical_lower,warning_lower,warning_upper,critical_upper,enabled,detection_seconds,recovery_seconds,valid_from_utc FROM threshold_settings WHERE connection_id=? AND metric=? AND operating_state='RUNNING' AND valid_from_utc<=? AND (valid_to_utc IS NULL OR valid_to_utc>?) LIMIT 2")) {
            s.setLong(1, id);
            s.setString(2, metric);
            util.SqlTime.bind(s, 3, time);
            util.SqlTime.bind(s, 4, time);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next())
                    return null;
                Double[] v = new Double[4];
                for (int k = 0; k < 4; k++) {
                    double x = r.getDouble(k + 2);
                    v[k] = r.wasNull() ? null : x;
                }
                Setting t = new Setting(r.getLong(1), v, r.getBoolean(6), r.getInt(7), r.getInt(8),
                        r.getObject(9, LocalDateTime.class));
                if (r.next())
                    throw new SQLException("Overlapping thresholds");
                return t;
            }
        }
    }

    // ------------------------------------------------------------
    // 内部データ型
    // ------------------------------------------------------------
    /** 閾値1項目のDB行。valuesは重大下限・注意下限・注意上限・重大上限の順。 */
    private record Setting(long id, Double[] values, boolean enabled, int detection, int recovery, LocalDateTime from) {
    }

    /** 4測定項目の設定と検出/復旧秒。mapped=falseは設備紐付け未完了を表す。 */
    public record Settings(Double[][] limits, int[] detection, int[] recovery, boolean mapped) {
    }

}
