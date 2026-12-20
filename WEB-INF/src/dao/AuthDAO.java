package dao;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Locale;

import util.AppConfig;

/** ログイン試行枠を先に確保し、並行要求・再起動でも制限を維持する。 */
public final class AuthDAO {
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
    public AuthDAO(AppConfig config) {
        this.config = config;
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * auth_rate_limitsの全体・接続元・アカウント枠を同一トランザクションで予約する。上限到達時は全変更をロールバックしてfalseを返す。成功したログインも試行枠に含め、並行要求による制限回避を防ぐ。
     */
    public boolean reserve(String id, String ip) throws SQLException {
        try (Connection c = config.write()) {
            c.setAutoCommit(false);
            try {
                String[] scopes = { "GLOBAL", "CLIENT", "ACCOUNT" };
                byte[][] keys = { key("global"), key(ip), key(id.toUpperCase(Locale.ROOT)) };
                int[] caps = { 100, 5, 5 };
                for (int i = 0; i < scopes.length; i++) {
                    // IGNOREの重複行共有ロックからUPDATEへ昇格すると並行要求がデッドロックする。
                    // 全要求でGLOBAL→CLIENT→ACCOUNTの順に最初から排他ロックを取得する。
                    try (PreparedStatement s = c.prepareStatement(
                            "INSERT INTO auth_rate_limits(scope,scope_key,window_started_at_utc,updated_at_utc) VALUES(?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE scope_key=VALUES(scope_key)")) {
                        s.setString(1, scopes[i]);
                        s.setBytes(2, keys[i]);
                        s.executeUpdate();
                    }
                    try (PreparedStatement s = c.prepareStatement(
                            "UPDATE auth_rate_limits SET failed_count=0,blocked_until_utc=NULL,window_started_at_utc=UTC_TIMESTAMP(3),updated_at_utc=UTC_TIMESTAMP(3) WHERE scope=? AND scope_key=? AND window_started_at_utc<=UTC_TIMESTAMP(3)-INTERVAL 5 MINUTE")) {
                        s.setString(1, scopes[i]);
                        s.setBytes(2, keys[i]);
                        s.executeUpdate();
                    }
                    try (PreparedStatement s = c.prepareStatement(
                            "UPDATE auth_rate_limits SET failed_count=failed_count+1,updated_at_utc=UTC_TIMESTAMP(3) WHERE scope=? AND scope_key=? AND failed_count<?")) {
                        s.setString(1, scopes[i]);
                        s.setBytes(2, keys[i]);
                        s.setInt(3, caps[i]);
                        if (s.executeUpdate() != 1) {
                            c.rollback();
                            return false;
                        }
                    }
                }
                c.commit();
                return true;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * auth_login_historyへ成功・不正・制限・マスタ接続異常を追記する。ユーザーID未確定時はuser_idをNULLにし、PINを監査データへ渡さない。
     */
    public void record(String id, String ip, Integer uid, String result) throws SQLException {
        try (Connection c = config.write();
                PreparedStatement s = c.prepareStatement(
                        "INSERT INTO auth_login_history(attempted_at_utc,user_id,login_id,client_ip,result) VALUES(UTC_TIMESTAMP(3),?,?,INET6_ATON(?),?)")) {
            if (uid == null)
                s.setNull(1, Types.INTEGER);
            else
                s.setInt(1, uid);
            s.setString(2, id);
            s.setString(3, ip);
            s.setString(4, result);
            s.executeUpdate();
        }
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * ログインID・接続元の試行枠キーをSHA-256で固定長化する。PINはハッシュ入力にも含めない。
     */
    private static byte[] key(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

}
