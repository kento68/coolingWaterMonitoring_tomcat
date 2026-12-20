package servlet;

import java.io.IOException;
import java.util.StringJoiner;

import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import util.AppConfig;

/**
 * 収集仕様の表示用設定を提供する。 文書の改訂番号と実稼働状態は区別し、接続情報・認証情報は応答に含めない。
 */
@WebServlet("/api/system-profile")
public final class SystemProfileServlet extends HttpServlet {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    /** Tomcat9のServletとして使用するシリアルバージョン。 */
    private static final long serialVersionUID = 1L;

    // ------------------------------------------------------------
    // リクエスト処理・公開メソッド
    // ------------------------------------------------------------
    /**
     * 仕様の補足情報を返す。機器の現在状態を正常と推定しない。
     *
     * 補足：資料の改訂・収集周期・転送周期・鮮度/欠測間隔を返す。これは機器の現時点の稼働証明ではなく、接続先・認証情報も公開しない。
     */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        AppConfig config = new AppConfig();
        StringJoiner json = new StringJoiner(",", "{", "}");
        json.add("\"revision\":" + MonitorServlet.q(config.get("profile.revision", "Rev.09（2026-12-12）")));
        json.add("\"collectionSeconds\":" + seconds(config, "profile.collection.seconds", 1));
        json.add("\"syncSeconds\":" + seconds(config, "profile.sync.seconds", 5));
        json.add("\"staleSeconds\":" + seconds(config, "profile.stale.seconds", 15));
        json.add("\"gapSeconds\":" + seconds(config, "profile.gap.seconds", 3));
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().print(json.toString());
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * 設定値は範囲内の整数だけを採用し、不正な設定で画面全体を停止させない。
     *
     * 補足：外部指定された秒数を1～3600の整数へ制限する。設定不正時は既定値へ戻し、仕様情報の取得だけで画面を停止させない。
     */
    static int seconds(AppConfig config, String key, int fallback) {
        try {
            int value = Integer.parseInt(config.get(key, Integer.toString(fallback)));
            return value >= 1 && value <= 3600 ? value : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

}
