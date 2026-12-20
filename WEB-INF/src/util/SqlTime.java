package util;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * UTCのDATETIME(3)をミリ秒付きでSQLへ渡す。 Connector/J 8.2.0はMariaDBの互換バージョン判定により、LocalDateTimeの
 * 小数秒を送信しない場合があるため、日時だけは明示形式の文字列でバインドする。 タイムゾーン変換は呼出元で行い、値は必ずPreparedStatementへ渡す。
 */
public final class SqlTime {

    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS");

    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 共通処理専用のため外部からのインスタンス生成を防ぐ。
     */
    private SqlTime() {
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * 日時はDB定義のミリ秒精度を維持し、数値・日付・null等は従来のバインドを維持する。
     *
     * 補足：UTCに変換済みのLocalDateTimeをDATETIME(3)形式でバインドする。Connector/JとMariaDB間の小数秒欠落を避け、その他の型とNULLは従来のsetObjectへ渡す。
     */
    public static void bind(PreparedStatement statement, int index, Object value) throws SQLException {
        if (value instanceof LocalDateTime time) {
            statement.setString(index, time.format(FORMAT));
        } else {
            statement.setObject(index, value);
        }
    }

}
