package dao;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import javax.servlet.ServletException;

import model.Sample;

import util.AppConfig;

/** Rev.A1 測定ﾃﾞｰﾀの読取処理。UTCを維持する。 */
public final class MeasurementDAO {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    private static final String TABLE = "coolingwatermonitoring.measurement_data";

    public static final String COLS = "id,source_id,source_sample_id,collected_at_utc,pressure_mpa,temperature_c,pipe_temperature_c,flow_rate_ml_min,communication_ok,pressure_quality,temperature_quality,pipe_temperature_quality,flow_quality,detail";

    private static final String[] VALUES = { "pressure_mpa", "temperature_c", "pipe_temperature_c",
            "flow_rate_ml_min" };

    private static final String[] QUALITY = { "pressure_quality", "temperature_quality", "pipe_temperature_quality",
            "flow_quality" };

    public static final int MAX_ROWS = 10000;

    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private AppConfig config;

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * 設定とDAOを初期化する。起動時にはDB接続を行わない。
     *
     * 補足：設定とJDBCドライバを用意する。Tomcat起動時にはDBへ接続せず、接続障害をアプリ全体の起動失敗へ波及させない。
     */
    public void init() throws ServletException {
        try {
            config = new AppConfig();
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (IOException | ClassNotFoundException e) {
            throw new ServletException("CWM config or MariaDB driver unavailable", e);
        }
    }

    /**
     * 外部設定を使って読み取り専用のDB接続を取得する。
     *
     * 補足：測定参照用の接続を取得する。返された接続は呼出元のtry-with-resourcesで必ず閉じる。
     */
    public Connection connect() throws SQLException {
        return config.measurement();
    }

    /**
     * measurement_dataから収集元を重複なしで取得する。
     *
     * 補足：測定記録または現在有効な設備紐付けに存在する収集元を返す。まだ測定がない登録済み回路も選択できるようにする。
     */
    public static List<String> sources(Connection c) throws SQLException {
        List<String> list = new ArrayList<>();
        try (var p = stmt(c, "SELECT source_id FROM " + TABLE
                + " UNION SELECT source_id FROM equipment_connections WHERE enabled=1 AND valid_from_utc<=UTC_TIMESTAMP(3) AND (valid_to_utc IS NULL OR valid_to_utc>UTC_TIMESTAMP(3)) ORDER BY source_id LIMIT 501");
                var r = p.executeQuery()) {
            while (r.next())
                list.add(r.getString(1));
            if (list.size() > 500)
                throw new SQLException("Source limit exceeded");
        }
        return list;
    }

    /**
     * 指定収集元の最新測定値を時刻とIDの降順で取得する。
     *
     * 補足：収集元の最新行を時刻降順・ID降順で1件取得する。同時刻の行もIDで順序を固定し、該当なしはNULLを返す。
     */
    public static Sample latest(Connection c, String source) throws SQLException {
        if (source == null)
            return null;
        try (var p = stmt(c, "SELECT " + COLS + " FROM " + TABLE
                + " WHERE source_id=? ORDER BY collected_at_utc DESC,id DESC LIMIT 1")) {
            p.setString(1, source);
            try (var r = p.executeQuery()) {
                return r.next() ? read(r) : null;
            }
        }
    }

    /**
     * 指定収集元とUTC期間に一致する測定行を上限付きで取得する。
     *
     * 補足：収集元とUTC期間で絞り、最大10000件と打切り検知用1件まで取得する。全期間の無制限読込みや欠測の0補完は行わない。
     */
    public static List<Sample> rows(Connection c, String source, Instant start, Instant end) throws SQLException {
        List<Sample> list = new ArrayList<>();
        if (source == null)
            return list;
        try (var p = stmt(c, "SELECT " + COLS + " FROM " + TABLE
                + " WHERE source_id=? AND collected_at_utc>=? AND collected_at_utc<=? ORDER BY collected_at_utc DESC,id DESC LIMIT "
                + (MAX_ROWS + 1))) {
            p.setString(1, source);
            util.SqlTime.bind(p, 2, LocalDateTime.ofInstant(start, ZoneOffset.UTC));
            util.SqlTime.bind(p, 3, LocalDateTime.ofInstant(end, ZoneOffset.UTC));
            try (var r = p.executeQuery()) {
                while (r.next())
                    list.add(read(r));
            }
        }
        return list;
    }

    /**
     * 外部設定から収集元に対応する共通設備IDを参照する。
     *
     * 補足：現在有効な収集元と設備の紐付けを参照する。該当なしはNULL、複数の有効設定は正常な単一設備として扱わない。
     */
    public String machineId(Connection c, String source) throws SQLException {
        try (PreparedStatement p = stmt(c,
                "SELECT machine_id FROM equipment_connections WHERE source_id=? AND enabled=1 AND valid_from_utc<=UTC_TIMESTAMP(3) AND (valid_to_utc IS NULL OR valid_to_utc>UTC_TIMESTAMP(3)) LIMIT 2")) {
            p.setString(1, source);
            try (ResultSet r = p.executeQuery()) {
                if (!r.next())
                    return null;
                String id = r.getString(1);
                return r.next() ? null : id;
            }
        }
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * DB行を測定モデルへ変換する。NULL値とUTCの測定時刻を維持する。
     *
     * 補足：measurement_dataの1行を測定モデルへ変換する。数値NULLと非有限値は欠測、時刻はUTCのInstantとして保持する。
     */
    private static Sample read(ResultSet r) throws SQLException {
        Double[] values = new Double[4];
        String[] quality = new String[4];
        for (int i = 0; i < 4; i++) {
            double v = r.getDouble(VALUES[i]);
            values[i] = r.wasNull() || !Double.isFinite(v) ? null : v;
            quality[i] = r.getString(QUALITY[i]);
        }
        LocalDateTime t = r.getObject("collected_at_utc", LocalDateTime.class);
        return new Sample(r.getString("id"), r.getString("source_id"), r.getString("source_sample_id"),
                t.toInstant(ZoneOffset.UTC), values, r.getBoolean("communication_ok"), quality, r.getString("detail"));
    }

    /**
     * SQL文を準備し、長時間のDB処理を防ぐタイムアウトを設定する。
     *
     * 補足：測定SELECTへ実行タイムアウトを設定する。長期間の検索やDB応答停止で要求が占有され続けることを防ぐ。
     */
    private static PreparedStatement stmt(Connection c, String sql) throws SQLException {
        PreparedStatement p = c.prepareStatement(sql);
        p.setQueryTimeout(8);
        return p;
    }

}
