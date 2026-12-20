package util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

import javax.naming.InitialContext;
import javax.naming.NamingException;
import javax.sql.DataSource;

import com.mysql.cj.xdevapi.DbDoc;
import com.mysql.cj.xdevapi.JsonNumber;
import com.mysql.cj.xdevapi.JsonParser;
import com.mysql.cj.xdevapi.JsonString;

/** PiのWAR外JSONと既存WindowsのJNDIに対応。接続先とDB権限は個別に管理する。 */
public final class AppConfig {
    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private final DbDoc local, master;

    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 明示JSON、既定JSON、Windows JNDIの順で接続方式を決める。明示したJSONが壊れている場合は別DBへ黙って切り替えず、初期化を止める。
     */
    public AppConfig() throws IOException {
        String explicit = System.getProperty("cwm.config", System.getenv("CWM_CONFIG"));
        String file = explicit == null ? "/etc/coolingWaterMonitoring/database.json" : explicit;
        // Windowsの既存運用はJNDI。明示JSONが不正なときは黙って接続先を切り替えない。
        if (explicit == null && !Files.isRegularFile(Path.of(file))) {
            local = null;
            master = null;
            return;
        }
        try {
            DbDoc root = JsonParser.parseDoc(Files.readString(Path.of(file)));
            local = (DbDoc) root.get("local");
            master = (DbDoc) root.get("master");
            validate(local);
            validate(master);
            if (!"coolingwatermonitoring".equals(str(local, "database")))
                throw new IllegalArgumentException();
        } catch (Exception e) {
            throw new IOException("CWM database configuration invalid or unavailable");
        }
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * cwm接頭辞のシステムプロパティを取得し、未指定時だけ既定値を返す。画面用仕様値の上書きに使う。
     */
    public String get(String key, String fallback) {
        return System.getProperty("cwm." + key, fallback);
    }

    /**
     * 冷却水測定DBの読取用接続を返す。閉鎖責任は呼出元にある。
     */
    public Connection measurement() throws SQLException {
        return connect(local, "coolingwatermonitoring", true);
    }

    /**
     * 管理設定・監査等の保存用接続を返す。測定原データの変更を許可する意味ではなく、SQLとDB権限で保存先を制限する。
     */
    public Connection write() throws SQLException {
        return connect(local, "coolingwatermonitoring", false);
    }

    /**
     * 共通ユーザーマスタの参照専用接続を返す。PIN列の直接参照は行わない。
     */
    public Connection master() throws SQLException {
        return connect(master, "user_master", true);
    }

    // CALLはJDBCのreadOnly判定を避ける。DB側権限はSELECT/EXECUTEのみ。
    /**
     * 既存認証PROCEDUREのCALL用接続を返す。JDBCのreadOnly検査によるCALL拒否を避け、DB側のSELECT/EXECUTE権限で保護する。
     */
    public Connection authentication() throws SQLException {
        return connect(master, "user_master", false);
    }

    /**
     * 既存設備マスタの参照専用接続を返す。
     */
    public Connection machines() throws SQLException {
        return connect(master, "factory_molding_specs", true);
    }

    /**
     * 既存品番マスタの参照専用接続を返す。
     */
    public Connection parts() throws SQLException {
        return connect(master, "factory_part_master", true);
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * JSONの文字列設定を取得する。必要な型がない場合は構成エラーとして呼出元で扱う。
     */
    private static String str(DbDoc d, String key) {
        return ((JsonString) d.get(key)).getString();
    }

    /**
     * JSONの接続先をloopbackと有効ポートへ制限し、未設定の資格情報を拒否する。固定ポートに決め打ちせず、検証済み外部設定のポートを使用する。
     */
    private static void validate(DbDoc d) {
        int configuredPort = ((JsonNumber) d.get("port")).getBigDecimal().intValueExact();
        if (!"127.0.0.1".equals(str(d, "host")) || configuredPort < 1 || configuredPort > 65535
                || str(d, "username").isBlank()
                || (str(d, "password").isBlank() || "REPLACE_LOCALLY".equals(str(d, "password"))))
            throw new IllegalArgumentException();
    }

    /**
     * Windowsは用途別JNDI、Piは外部JSONのlocalhostへ接続する。接続・読取タイムアウトとUTCを設定し、readOnly設定に失敗した接続も閉じる。
     */
    private Connection connect(DbDoc d, String schema, boolean readOnly) throws SQLException {
        if (d == null)
            return jndi(switch (schema) {
            case "user_master" -> "jdbc/users";
            case "factory_molding_specs" -> "jdbc/machines";
            case "factory_part_master" -> "jdbc/parts";
            default -> "jdbc/jsp";
            }, readOnly);
        int port = ((JsonNumber) d.get("port")).getBigDecimal().intValueExact();
        Properties props = new Properties();
        props.setProperty("user", str(d, "username"));
        props.setProperty("password", str(d, "password"));
        props.setProperty("connectTimeout", "3000");
        props.setProperty("socketTimeout", "10000");
        props.setProperty("connectionTimeZone", "UTC");
        props.setProperty("forceConnectionTimeZoneToSession", "true");
        props.setProperty("sslMode", "DISABLED"); // loopback; master通信はSSHで暗号化
        props.setProperty("characterEncoding", "UTF-8");
        Connection c = DriverManager.getConnection("jdbc:mysql://127.0.0.1:" + port + "/" + schema, props);
        try {
            c.setReadOnly(readOnly);
            return c;
        } catch (SQLException e) {
            c.close();
            throw e;
        }
    }

    /**
     * 既存社内アプリと同じJNDI接続。実資格情報はサーバー側にだけ設定する。
     *
     * 補足：Tomcatが管理する用途別DataSourceから接続を取得する。NamingContextとSQL接続を別々に解放し、接続先・資格情報を例外文へ出さない。
     */
    private Connection jndi(String name, boolean readOnly) throws SQLException {
        InitialContext context = null;
        try {
            context = new InitialContext();
            Connection c = ((DataSource) context.lookup("java:comp/env/" + name)).getConnection();
            try {
                c.setReadOnly(readOnly);
                return c;
            } catch (SQLException ex) {
                c.close();
                throw ex;
            }
        } catch (NamingException ex) {
            throw new SQLException("CWM datasource unavailable: " + name, "08001");
        } finally {
            if (context != null)
                try {
                    context.close();
                } catch (NamingException ignored) {
                    /* 接続はDAOが返却する。 */}
        }
    }

}
