package dao;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import util.AppConfig;

/** 認証前の担当者一覧。既存共通マスタを参照し、PIN・所属等の不要な情報は取得しない。 */
public final class LoginOptions {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    static final String SQL = "SELECT userid,name FROM user_master.users "
            + "WHERE `condition`=? AND authority IN (?,?,?) " + "ORDER BY userid LIMIT 1001";

    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 共通処理専用のため外部からのインスタンス生成を防ぐ。
     */
    private LoginOptions() {
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * ログインJSPの担当者選択肢を取得する。接続は本メソッド内で閉じ、認証用PINや所属は検索しない。
     */
    public static List<Choice> load() throws IOException, SQLException {
        try (Connection connection = new AppConfig().master()) {
            return read(connection);
        }
    }

    /**
     * 有効かつ作業者・承認者・管理者のユーザーだけをID順に取得する。1001件目、ID欠落・重複は一覧の誤表示を避けるためSQLExceptionとする。氏名NULLは表示用の空文字とする。
     */
    static List<Choice> read(Connection connection) throws SQLException {
        List<Choice> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try (PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setQueryTimeout(8);
            statement.setString(1, "有効");
            statement.setString(2, "作業者");
            statement.setString(3, "承認者");
            statement.setString(4, "管理者");
            try (ResultSet rows = statement.executeQuery()) {
                int count = 0;
                while (rows.next()) {
                    if (++count > 1000)
                        throw new SQLException("Login choice limit exceeded");
                    String id = rows.getString("userid");
                    if (id == null || id.isBlank() || id.length() > 10 || !seen.add(id)) {
                        throw new SQLException("Invalid or duplicate login ID");
                    }
                    String name = rows.getString("name");
                    result.add(new Choice(id, name == null ? "" : name));
                }
            }
        }
        return List.copyOf(result);
    }

    // ------------------------------------------------------------
    // 内部データ型
    // ------------------------------------------------------------
    /** 認証前に公開する選択肢。useridと氏名のみで、PIN・所属・権限情報は含めない。 */
    public record Choice(String userid, String name) {
    }

}
