package servlet;

import java.io.IOException;
import java.sql.SQLException;
import java.util.StringJoiner;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import dao.MasterDAO;

import util.AppConfig;

/** 共通ﾏｽﾀ参照API。 */
@WebServlet("/api/masters")
public final class MasterServlet extends HttpServlet {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    /** Tomcat9のServletとして使用するシリアルバージョン。 */
    private static final long serialVersionUID = 1L;

    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private MasterDAO masterDAO;

    // ------------------------------------------------------------
    // リクエスト処理・公開メソッド
    // ------------------------------------------------------------
    /**
     * 設定とDAOを初期化する。起動時にはDB接続を行わない。
     *
     * 補足：共通マスタの参照DAOを準備する。共通DBへの登録・更新・削除処理は持たない。
     */
    @Override
    public void init() throws ServletException {
        try {
            masterDAO = new MasterDAO(new AppConfig());
        } catch (IOException e) {
            throw new ServletException(e);
        }
    }

    /**
     * 画面または参照APIのGET要求を処理する。入力条件を確認して結果を返す。
     *
     * 補足：既存設備・品番マスタを返す。DBの検索失敗を空マスタとして偽装せず、503で接続異常を通知する。
     */
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            var data = masterDAO.findAll();
            StringJoiner groups = new StringJoiner(",", "{", "}");
            for (var entry : data.entrySet()) {
                StringJoiner rows = new StringJoiner(",", "[", "]");
                for (var row : entry.getValue()) {
                    StringJoiner fields = new StringJoiner(",", "{", "}");
                    row.forEach((key, value) -> fields.add(MonitorServlet.q(key) + ":" + MonitorServlet.q(value)));
                    rows.add(fields.toString());
                }
                groups.add(MonitorServlet.q(entry.getKey()) + ":" + rows);
            }
            resp.setContentType("application/json;charset=UTF-8");
            resp.getWriter().print(groups.toString());
        } catch (SQLException e) {
            Login.fail(resp, 503, "Master unavailable");
        }
    }

}
