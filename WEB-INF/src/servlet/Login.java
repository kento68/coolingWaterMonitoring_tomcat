package servlet;

import java.io.IOException;
import java.sql.SQLException;
import java.util.StringJoiner;
import java.util.UUID;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import dao.AuthDAO;
import dao.LoginOptions;
import dao.UserDAO;

import model.User;

import util.AppConfig;

/** 共通マスタのCALLで担当者認証する。PINは文字列のまま照合し、セッションや応答へ保存しない。 */
@WebServlet(urlPatterns = { "/Login", "/Logout", "/api/session" })
public final class Login extends HttpServlet {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    /** Tomcat9のServletとして使用するシリアルバージョン。 */
    private static final long serialVersionUID = 1L;

    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private UserDAO users;

    private AuthDAO auth;

    // ------------------------------------------------------------
    // リクエスト処理・公開メソッド
    // ------------------------------------------------------------
    /**
     * 認証DAOと試行制限DAOを初期化する。接続先や資格情報を例外応答へ含めない。
     */
    @Override
    public void init() throws ServletException {
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            AppConfig c = new AppConfig();
            users = new UserDAO(c);
            auth = new AuthDAO(c);
        } catch (Exception e) {
            throw new ServletException("CWM authentication setup failed");
        }
    }

    /**
     * 認証画面の表示と、認証済み利用者・CSRFトークンの取得を処理する。
     *
     * 補足：Loginは担当者選択画面、api/sessionは認証済みユーザーとCSRFを返す。ログイン済みLoginアクセスは監視画面へ戻す。
     */
    @Override
    protected void doGet(HttpServletRequest r, HttpServletResponse s) throws IOException, ServletException {
        if ("/Login".equals(r.getServletPath())) {
            if (user(r) != null) {
                s.sendRedirect(r.getContextPath() + "/");
            } else if (jsonRequested(r)) {
                choices(r, s);
            } else {
                page(r, s, "");
            }
            return;
        }
        if (!"/api/session".equals(r.getServletPath())) {
            s.sendError(405);
            return;
        }
        User u = user(r);
        if (u == null) {
            fail(s, 401, "ﾛｸﾞｲﾝが必要です。");
            return;
        }
        s.setContentType("application/json;charset=UTF-8");
        s.getWriter()
                .print("{\"userid\":" + MonitorServlet.q(u.userid()) + ",\"name\":" + MonitorServlet.q(u.name())
                        + ",\"department\":" + MonitorServlet.q(u.department()) + ",\"role\":"
                        + MonitorServlet.q(u.role()) + ",\"csrf\":" + MonitorServlet.q(token(r)) + "}");
    }

    /**
     * UTF-8入力を正規化し、CSRF・試行制限・共通マスタ認証の順に確認する。
     *
     * 補足：UTF-8入力の正規化、HTTPS、CSRF、PIN長、試行制限、共通マスタCALLを確認する。成功時は旧セッションを破棄して再発行し、ログアウト時も認証情報を残さない。
     */
    @Override
    protected void doPost(HttpServletRequest r, HttpServletResponse s) throws IOException, ServletException {
        r.setCharacterEncoding("UTF-8");
        if (!secureOrLocal(r)) {
            fail(s, 403, "認証はHTTPSで接続してください。");
            return;
        }
        String csrf = token(r);
        if (csrf == null || !csrf.equals(r.getParameter("csrf"))) {
            Login.fail(s, 403, "認証画面を開き直してください。");
            return;
        }
        if ("/Logout".equals(r.getServletPath())) {
            r.getSession().invalidate();
            s.sendRedirect(r.getContextPath() + "/");
            return;
        }
        if (!"/Login".equals(r.getServletPath())) {
            s.sendError(405);
            return;
        }
        String id, pin, ip = r.getRemoteAddr();
        // 表記ゆれを防ぎ、PINをrequest属性やログへ残さない。
        try {
            id = util.Inputs.normalize(r.getParameter("name"));
            // 数値へ変換しないため、001等の先頭ゼロが失われない。
            pin = util.Inputs.normalize(r.getParameter("pass"));
        } catch (IllegalArgumentException ex) {
            s.setStatus(400);
            page(r, s, "IDまたはPINを確認してください。");
            return;
        }
        if (!id.matches("[A-Za-z0-9]{1,10}") || (pin.length() != 3 && pin.length() != 4)) {
            s.setStatus(400);
            page(r, s, "IDまたはPINを確認してください。");
            return;
        }
        try {
            if (!auth.reserve(id, ip)) {
                auth.record(id, ip, null, "RATE_LIMITED");
                s.setStatus(429);
                page(r, s, "時間をおいて再試行してください。");
                return;
            }
            User u;
            try {
                u = users.authenticate(id, pin);
            } catch (SQLException e) {
                auth.record(id, ip, null, "MASTER_UNAVAILABLE");
                throw e;
            }
            auth.record(id, ip, u == null ? null : u.id(), u == null ? "INVALID_CREDENTIALS" : "SUCCESS");
            if (u == null) {
                s.setStatus(401);
                page(r, s, "IDまたはPINを確認してください。");
                return;
            }
            r.getSession().invalidate();
            HttpSession session = r.getSession(true);
            session.setAttribute("loginUser", u);
            session.setAttribute("csrfToken", UUID.randomUUID().toString());
            session.setAttribute("verifiedAt", System.currentTimeMillis());
            if (jsonRequested(r))
                s.setStatus(HttpServletResponse.SC_NO_CONTENT);
            else
                s.sendRedirect(r.getContextPath() + "/");
        } catch (SQLException e) {
            // 認証ID・PIN・接続先を記録せず、障害調査に必要なSQL分類だけを残す。
            getServletContext().log("CWM authentication failure: SQLState=" + e.getSQLState() + " code=" + e.getErrorCode());
            s.setStatus(503);
            page(r, s, e.getErrorCode() == 1305 ? "認証用DB手続きが未設定です。管理者へ連絡してください。"
                    : "認証ｼｽﾃﾑに接続できません。");
        }
    }

    /**
     * 既存セッションに保存された認証済みUserを返す。未認証要求で取得のためだけに新規セッションを作らない。
     */
    public static User user(HttpServletRequest r) {
        HttpSession s = r.getSession(false);
        return s == null ? null : (User) s.getAttribute("loginUser");
    }

    /**
     * API向けのエラーをHTTPステータスとUTF-8 JSONで返す。メッセージはJSON文脈でエスケープし、内部例外やPINを渡さない。
     */
    public static void fail(HttpServletResponse r, int status, String message) throws IOException {
        r.setStatus(status);
        r.setContentType("application/json;charset=UTF-8");
        r.getWriter().print("{\"error\":" + MonitorServlet.q(message) + "}");
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * 認証はHTTPSに限定し、ローカル端末の開発環境だけHTTPを許可する。
     */
    private static boolean secureOrLocal(HttpServletRequest request) {
        return request.isSecure() || java.util.Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1")
                .contains(request.getRemoteAddr());
    }

    /** ダイアログからの呼び出しを識別する。従来のLoginフォームも同じ認証処理を使う。 */
    private static boolean jsonRequested(HttpServletRequest request) {
        return "application/json".equals(request.getHeader("Accept"));
    }

    /** 担当者選択用のIDと氏名を返し、PIN送信用のCSRFを発行する。 */
    private void choices(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!secureOrLocal(request)) {
            fail(response, 403, "認証はHTTPSで接続してください。");
            return;
        }
        try {
            StringJoiner usersJson = new StringJoiner(",", "[", "]");
            for (LoginOptions.Choice choice : LoginOptions.load()) {
                usersJson.add("{\"userid\":" + MonitorServlet.q(choice.userid()) + ",\"name\":"
                        + MonitorServlet.q(choice.name()) + "}");
            }
            ensureToken(request);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().print("{\"csrf\":" + MonitorServlet.q(token(request))
                    + ",\"users\":" + usersJson + "}");
        } catch (Exception ex) {
            getServletContext().log("CWM login choices unavailable: " + ex.getClass().getSimpleName());
            fail(response, 503, "担当者一覧を取得できません。開き直してください。");
        }
    }

    /** 既存セッションの認証トークンを取得する。 */
    private static String token(HttpServletRequest r) {
        HttpSession s = r.getSession(false);
        return s == null ? null : (String) s.getAttribute("csrfToken");
    }

    /**
     * 同じセッションの並行取得でCSRFトークンを二重発行しない。
     *
     * 補足：同じセッションへの並行要求でもトークンを一度だけ発行する。画面のhiddenと更新APIの検査に同じ値を使う。
     */
    private static void ensureToken(HttpServletRequest request) {
        HttpSession session = request.getSession();
        synchronized (session) {
            if (session.getAttribute("csrfToken") == null)
                session.setAttribute("csrfToken", UUID.randomUUID().toString());
        }
    }

    /**
     * 認証画面へforwardし、表示用メッセージだけをrequest属性に渡す。PINは値属性や再表示用属性へ設定しない。
     */
    private void page(HttpServletRequest r, HttpServletResponse s, String message)
            throws IOException, ServletException {
        if (jsonRequested(r)) {
            Login.fail(s, s.getStatus(), message);
            return;
        }
        ensureToken(r);
        // 認証失敗時もPINは再表示せず、選択した担当者と安全な案内だけを返す。
        r.setAttribute("message", message);
        r.getRequestDispatcher("/WEB-INF/view/login.jsp").forward(r, s);
    }

}
