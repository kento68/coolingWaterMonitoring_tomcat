package servlet;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Arrays;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import dao.ThresholdDAO;

import util.AppConfig;
import util.Inputs;

/** 稼働中の閾値を本番DBに履歴付きで保存する。 */
@WebServlet(urlPatterns = { "/api/thresholds", "/api/realtime-thresholds" })
public final class ThresholdServlet extends HttpServlet {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    /** Tomcat9のServletとして使用するシリアルバージョン。 */
    private static final long serialVersionUID = 1L;

    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private ThresholdDAO dao;

    // ------------------------------------------------------------
    // リクエスト処理・公開メソッド
    // ------------------------------------------------------------
    /**
     * 閾値DAOの接続設定を準備する。DB接続は要求の処理時に取得する。
     */
    @Override
    public void init() throws ServletException {
        try {
            dao = new ThresholdDAO(new AppConfig());
        } catch (IOException e) {
            throw new ServletException(e);
        }
    }

    /**
     * 画面または参照APIのGET要求を処理する。入力条件を確認して結果を返す。
     *
     * 補足：選択収集元の現行閾値と紐付け有無を返す。重複設定やDB接続異常は503とし、未設定と区別する。
     */
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            var value = dao.read(source(req));
            resp.setContentType("application/json;charset=UTF-8");
            resp.getWriter()
                    .print("{\"limits\":" + Arrays.deepToString(value.limits()) + ",\"detection\":"
                            + Arrays.toString(value.detection()) + ",\"recovery\":" + Arrays.toString(value.recovery())
                            + ",\"mapped\":" + value.mapped() + "}");
        } catch (IllegalArgumentException ex) {
            Login.fail(resp, 400, ex.getMessage());
        } catch (SQLException ex) {
            Login.fail(resp, 503, "閾値DBに接続できないか、設定が重複しています。");
        }
    }

    /**
     * POST要求の入力値と認証情報を確認し、許可された処理だけを実行する。
     *
     * 補足：管理者権限とCSRFを検査し、16境界と8継続時間を確認して保存する。成功時はDBから再取得した内容を返して画面と保存値を揃える。
     */
    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // 公開URLは参照専用。認証済みであっても保存先は既存の設定APIに限定する。
        if (!"/api/thresholds".equals(req.getServletPath())) {
            resp.sendError(405);
            return;
        }
        req.setCharacterEncoding("UTF-8");
        // 画面操作を偽装されても管理者以外は変更できない。
        if (Login.user(req) == null || !"管理者".equals(Login.user(req).role())) {
            Login.fail(resp, 403, "管理者のみ変更できます。");
            return;
        }
        Object token = req.getSession().getAttribute("csrfToken");
        if (token == null || !token.equals(req.getParameter("csrf"))) {
            Login.fail(resp, 403, "認証ﾄｰｸﾝが一致しません。");
            return;
        }
        try {
            String source = source(req);
            String[] values = new String[16];
            for (int i = 0; i < 16; i++)
                values[i] = req.getParameter("v" + i);
            Double[][] limits = validate(values);
            int[] detection = new int[4], recovery = new int[4];
            for (int i = 0; i < 4; i++) {
                detection[i] = seconds(req.getParameter("d" + i));
                recovery[i] = seconds(req.getParameter("r" + i));
            }
            dao.save(source, limits, detection, recovery, Login.user(req).id());
            doGet(req, resp);
        } catch (IllegalArgumentException ex) {
            Login.fail(resp, 400, ex.getMessage());
        } catch (SQLException ex) {
            Login.fail(resp, 503, "閾値DBに接続できないか、設定が重複しています。");
        }
    }

    /**
     * 空欄は判定なし。有限小数と大小関係をｻｰﾊﾞでも確認する。
     *
     * 補足：4項目×4境界を正規化し、空欄は判定なしのNULLとする。有限数値・大小順・範囲をサーバーでも検査し、画面チェックの回避を防ぐ。
     */
    public static Double[][] validate(String[] values) {
        if (values.length != 16)
            throw new IllegalArgumentException("設定件数が不正です。");
        Double[][] limits = new Double[4][4];
        for (int i = 0; i < 4; i++) {
            Double previous = null;
            for (int k = 0; k < 4; k++) {
                String value = Inputs.normalize(values[i * 4 + k]);
                if (value.isEmpty())
                    continue;
                if (!value.matches("-?[0-9]+(\\.[0-9]+)?"))
                    throw new IllegalArgumentException("半角の整数または小数で入力してください。");
                double number = Double.parseDouble(value);
                if (!Double.isFinite(number) || Math.abs(number) > 1e9 || previous != null && number <= previous)
                    throw new IllegalArgumentException("閾値の範囲・大小関係を確認してください。");
                limits[i][k] = number;
                previous = number;
            }
        }
        return limits;
    }

    /**
     * 検出・復旧の継続秒を0～3600の整数に制限する。空欄・小数・負値・範囲外を暗黙の0にしない。
     */
    public static int seconds(String raw) {
        String v = Inputs.normalize(raw);
        if (!v.matches("[0-9]{1,5}"))
            throw new IllegalArgumentException("継続時間は0～3600秒の整数で指定してください。");
        int n = Integer.parseInt(v);
        if (n > 3600)
            throw new IllegalArgumentException("継続時間は0～3600秒で指定してください。");
        return n;
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * 選択収集元を正規化し、必須と最大64文字を確認する。未選択のまま他の収集元へ保存しない。
     */
    private String source(HttpServletRequest req) {
        String source = Inputs.normalize(req.getParameter("source"));
        if (source.isEmpty() || source.length() > 64)
            throw new IllegalArgumentException("収集元を選択してください。");
        return source;
    }

}
