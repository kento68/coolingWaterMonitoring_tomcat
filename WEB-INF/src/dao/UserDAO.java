package dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

import model.User;

import util.AppConfig;

/** PINを取得せず、既存DB側の認証処理を呼び出す。 */
public final class UserDAO {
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
    public UserDAO(AppConfig config) {
        this.config = config;
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * 既存user_master.coolingwater_authenticateへIDと文字列PINを渡して照合する。先頭0を維持し、ユーザーテーブルからPINをSELECTしない。
     */
    public User authenticate(String userid, String pin) throws SQLException {
        try (Connection c = config.authentication();
                PreparedStatement s = c.prepareStatement("CALL user_master.coolingwater_authenticate(?,?)")) {
            s.setQueryTimeout(8);
            s.setString(1, userid);
            s.setString(2, pin);
            try (ResultSet r = s.executeQuery()) {
                return read(r);
            }
        }
    }

    /**
     * 認証済みの共通マスタIDを再参照して、有効状態と現在権限を返す。ユーザー無効化・権限変更をセッションへ反映するために使う。
     */
    public User current(int id) throws SQLException {
        try (Connection c = config.master();
                PreparedStatement s = c.prepareStatement(
                        "SELECT id,userid,name,department,authority FROM user_master.users WHERE id=? AND `condition`='有効'")) {
            s.setInt(1, id);
            s.setQueryTimeout(8);
            try (ResultSet r = s.executeQuery()) {
                return read(r);
            }
        }
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * 認証CALLまたは再確認SELECTからユーザーを組み立てる。該当なし・未対応権限はNULLを返し、PINをモデルへ載せない。
     */
    private User read(ResultSet rs) throws SQLException {
        if (!rs.next())
            return null;
        String role = rs.getString("authority");
        if (role == null || !Set.of("作業者", "承認者", "管理者").contains(role))
            return null;
        return new User(rs.getInt("id"), rs.getString("userid"), rs.getString("name"), rs.getString("department"),
                role);
    }

}
