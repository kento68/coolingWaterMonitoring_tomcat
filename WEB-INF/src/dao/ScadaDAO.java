package dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import util.AppConfig;

/** 安定した設備ID・接続IDで、監視表示設定と既存アラーム履歴を関連付ける。 */
public final class ScadaDAO {
    private final AppConfig config;

    public ScadaDAO(AppConfig config) {
        this.config = config;
    }

    /** 現行の接続だけを一覧に採用する。区分履歴のない既存系統は未設定のまま返す。 */
    public List<Map<String, String>> circuits() throws SQLException {
        try (Connection connection = config.measurement()) {
            try {
                return rows(connection, """
                        SELECT c.id,c.machine_id,c.source_id,c.circuit_name,p.display_name,p.location_name,
                               p.display_order,p.enabled,p.remarks,
                               (SELECT COUNT(*) FROM alarm_history a WHERE a.connection_id=c.id AND a.recovered_at_utc IS NULL) AS active_alarms,
                               (SELECT COUNT(*) FROM alarm_history a WHERE a.connection_id=c.id AND a.recovered_at_utc IS NULL
                                    AND a.severity='CRITICAL') AS active_critical,COALESCE((SELECT s.side_code FROM scada_circuit_side s
                                   WHERE s.connection_id=c.id AND s.effective_from_utc<=UTC_TIMESTAMP(3)
                                   ORDER BY s.effective_from_utc DESC LIMIT 1),'UNSET') AS side_code
                        FROM equipment_connections c LEFT JOIN scada_equipment_display p ON p.machine_id=c.machine_id
                        WHERE c.enabled=1 AND c.valid_from_utc<=UTC_TIMESTAMP(3)
                              AND (c.valid_to_utc IS NULL OR c.valid_to_utc>UTC_TIMESTAMP(3))
                        ORDER BY COALESCE(p.display_order,0),c.machine_id,c.id
                        """);
            } catch (SQLException ex) {
                // 追加SQLを適用する前でも、既存の設備紐付けを使って監視できる。
                if (ex.getErrorCode() != 1146)
                    throw ex;
                return rows(connection, """
                        SELECT id,machine_id,source_id,circuit_name,'UNSET' AS side_code
                        FROM equipment_connections WHERE enabled=1 AND valid_from_utc<=UTC_TIMESTAMP(3)
                              AND (valid_to_utc IS NULL OR valid_to_utc>UTC_TIMESTAMP(3))
                        ORDER BY machine_id,id
                        """);
            }
        }
    }

    /** 共通マスタは既存の参照接続を使い、設備コード・工場・区分・名称を表示に補う。 */
    public List<Map<String, String>> machines() throws SQLException {
        try (Connection connection = config.machines()) {
            return rows(connection, """
                    SELECT id,machine_code,machine_name,factory,category
                    FROM factory_molding_specs.machines ORDER BY id
                    """);
        }
    }

    /** 帳票期間と重なる所属を表示する。期間の途中で変更された区分を一方にまとめない。 */
    public String reportIdentity(String source, Long connectionId, java.time.LocalDateTime from,
            java.time.LocalDateTime to) throws SQLException {
        var names = machineNames();
        try (var connection = config.measurement()) {
            boolean installed = hasHistory(connection);
            String sides = installed ? sideAt("c.id", "GREATEST(c.valid_from_utc,?)") : "'UNSET'";
            String changed = installed ? """
                    EXISTS(SELECT 1 FROM scada_circuit_side s WHERE s.connection_id=c.id
                           AND s.effective_from_utc>GREATEST(c.valid_from_utc,?)
                           AND s.effective_from_utc<LEAST(COALESCE(c.valid_to_utc,?),?))
                    """ : "0";
            String name = installed ? "(SELECT p.display_name FROM scada_equipment_display p WHERE p.machine_id=c.machine_id)" : "NULL";
            String sql = "SELECT c.machine_id," + sides + " AS side_code," + changed + " AS changed," + name
                    + " AS display_name FROM equipment_connections c WHERE "
                    + (connectionId == null ? "c.source_id=?" : "c.id=?")
                    + " AND c.valid_from_utc<? AND (c.valid_to_utc IS NULL OR c.valid_to_utc>?)"
                    + " ORDER BY c.valid_from_utc";
            Object id = connectionId == null ? source : connectionId;
            var profiles = installed ? rows(connection, sql, from, from, to, to, id, to, from)
                    : rows(connection, sql, id, to, from);
            var descriptions = new java.util.LinkedHashSet<String>();
            for (var profile : profiles) {
                String display = profile.get("display_name");
                if (display == null || display.isBlank())
                    display = names.getOrDefault(profile.get("machine_id"), "設備 #" + profile.get("machine_id"));
                String side = "1".equals(profile.get("changed")) ? "期間内に区分変更あり"
                        : switch (profile.get("side_code")) {
                            case "CORE" -> "コア側";
                            case "CAVITY" -> "キャビ側";
                            default -> "未設定";
                        };
                descriptions.add(display + " / " + side);
            }
            return String.join("、", descriptions);
        }
    }

    /** 共通マスタから設備名称を取得する。障害時は収集元IDへフォールバックする。 */
    public Map<String, String> machineNames() {
        Map<String, String> names = new LinkedHashMap<>();
        try {
            for (var machine : machines())
                names.put(machine.get("id"), machine.get("machine_name"));
        } catch (SQLException ex) {
            // 測定履歴は共通マスタの障害中も取得する。
        }
        return names;
    }

    /** 追加SQLの適用前は、区分設定なしとして既存機能を継続する。 */
    public static boolean hasHistory(Connection connection) throws SQLException {
        try (var result = connection.getMetaData().getTables(connection.getCatalog(), null, "scada_circuit_side", null)) {
            while (result.next())
                if ("scada_circuit_side".equalsIgnoreCase(result.getString("TABLE_NAME")))
                    return true;
            return false;
        }
    }

    /** 発生時刻以前の最後の区分を採用する。引数は呼出元の固定SQL式に限定する。 */
    public static String sideAt(String connection, String time) {
        return "COALESCE((SELECT s.side_code FROM scada_circuit_side s WHERE s.connection_id=" + connection
                + " AND s.effective_from_utc<=" + time + " ORDER BY s.effective_from_utc DESC LIMIT 1),'UNSET')";
    }

    /** アラーム履歴から期間と重なる異常を取得する。復旧前はDB時刻までの継続秒を表示する。 */
    public List<Map<String, String>> alarms(String source, int minutes) throws SQLException {
        try (Connection connection = config.measurement()) {
            boolean installed = hasHistory(connection);
            String metadata = installed ? sideAt("c.id", "a.occurred_at_utc") : "'UNSET'";
            String name = installed ? "(SELECT p.display_name FROM scada_equipment_display p WHERE p.machine_id=c.machine_id)" : "NULL";
            return rows(connection, """
                    SELECT a.id,c.machine_id,c.circuit_name,a.metric,a.severity,a.measured_value,
                           %s AS side_code,%s AS display_name,
                           a.occurred_at_utc,a.recovered_at_utc,a.acknowledged_at_utc,
                           TIMESTAMPDIFF(SECOND,a.occurred_at_utc,COALESCE(a.recovered_at_utc,UTC_TIMESTAMP(3))) AS duration_seconds,
                           TIMESTAMPDIFF(SECOND,GREATEST(a.occurred_at_utc,UTC_TIMESTAMP(3)-INTERVAL ? MINUTE),
                               LEAST(COALESCE(a.recovered_at_utc,UTC_TIMESTAMP(3)),UTC_TIMESTAMP(3))) AS overlap_seconds
                    FROM alarm_history a JOIN equipment_connections c ON c.id=a.connection_id
                    WHERE c.source_id=? AND a.occurred_at_utc<=UTC_TIMESTAMP(3)
                      AND COALESCE(a.recovered_at_utc,UTC_TIMESTAMP(3))>=UTC_TIMESTAMP(3)-INTERVAL ? MINUTE
                    ORDER BY a.occurred_at_utc DESC,a.id DESC LIMIT 501
                    """.formatted(metadata, name), minutes, source, minutes);
        }
    }

    /** 接続をロックして区分の変更を時刻付きで追記する。測定データや過去の区分を更新しない。 */
    public void save(long id, String side, String name, String location, int order, boolean enabled,
            String remarks, int user) throws SQLException {
        try (Connection connection = config.write()) {
            connection.setAutoCommit(false);
            try {
                var match = rows(connection, """
                        SELECT machine_id FROM equipment_connections WHERE id=? AND enabled=1
                        AND valid_from_utc<=UTC_TIMESTAMP(3)
                        AND (valid_to_utc IS NULL OR valid_to_utc>UTC_TIMESTAMP(3)) FOR UPDATE
                        """, id);
                if (match.isEmpty())
                    throw new IllegalArgumentException("有効な監視系統を選択してください。");
                execute(connection, """
                        INSERT INTO scada_equipment_display(machine_id,display_name,location_name,display_order,enabled,remarks,updated_by,updated_at_utc)
                        VALUES(?,?,?,?,?,?,?,UTC_TIMESTAMP(3))
                        ON DUPLICATE KEY UPDATE display_name=VALUES(display_name),location_name=VALUES(location_name),
                          display_order=VALUES(display_order),enabled=VALUES(enabled),remarks=VALUES(remarks),
                          updated_by=VALUES(updated_by),updated_at_utc=VALUES(updated_at_utc)
                        """, Long.valueOf(match.get(0).get("machine_id")), name, location, order, enabled, remarks, user);
                execute(connection, """
                        INSERT INTO scada_circuit_side(connection_id,effective_from_utc,side_code,updated_by)
                        VALUES(?,UTC_TIMESTAMP(3),?,?)
                        """, id, side, user);
                connection.commit();
            } catch (SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    /** 固定SQLへ条件値をバインドする。ユーザー入力をSQL文へ連結しない。 */
    private static PreparedStatement statement(Connection connection, String sql, Object... args) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            statement.setQueryTimeout(8);
            for (int i = 0; i < args.length; i++)
                statement.setObject(i + 1, args[i]);
            return statement;
        } catch (SQLException ex) {
            statement.close();
            throw ex;
        }
    }

    private static void execute(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = statement(connection, sql, args)) {
            statement.executeUpdate();
        }
    }

    private static List<Map<String, String>> rows(Connection connection, String sql, Object... args) throws SQLException {
        List<Map<String, String>> list = new ArrayList<>();
        try (var statement = statement(connection, sql, args); var result = statement.executeQuery()) {
            var meta = result.getMetaData();
            while (result.next()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 1; i <= meta.getColumnCount(); i++)
                    row.put(meta.getColumnLabel(i), result.getString(i));
                list.add(row);
            }
        }
        return list;
    }
}
