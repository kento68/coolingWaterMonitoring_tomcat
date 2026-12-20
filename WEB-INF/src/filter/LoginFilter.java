package filter;

import java.io.IOException;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.annotation.WebFilter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import dao.UserDAO;

import model.User;

import servlet.Login;

import util.AppConfig;

/** リアルタイム監視に必要なGETだけを公開し、その他の参照・更新を認証で保護する。権限変更・無効化も定期的に再確認する。 */
@WebFilter("/*")
public final class LoginFilter implements Filter {
    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private UserDAO users;

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * JNDI/外部JSONを使う参照DAOを準備する。この初期化ではDB接続を行わない。
     */
    @Override
    public void init(FilterConfig c) throws ServletException {
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            users = new UserDAO(new AppConfig());
        } catch (Exception e) {
            throw new ServletException("CWM configuration unavailable");
        }
    }

    /**
     * 認証の有効状態を再確認し、ゲストは許可リストにある監視GETだけを実行できる。
     */
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest r = (HttpServletRequest) request;
        HttpServletResponse s = (HttpServletResponse) response;
        s.setHeader("X-Content-Type-Options", "nosniff");
        s.setHeader("X-Frame-Options", "DENY");
        s.setHeader("Cache-Control", "no-store");
        String path = r.getServletPath();
        // Eclipseの設定ファイルは生成Tomcatフォルダにのみ配置し、HTTPでは公開しない。
        if (path.startsWith("/.")) {
            s.sendError(404);
            return;
        }
        if (path.equals("/Login") || path.equals("/Logout") || path.startsWith("/css/") || path.startsWith("/js/")) {
            chain.doFilter(request, response);
            return;
        }
        User u = Login.user(r);
        HttpSession session = r.getSession(false);
        if (u != null) {
            Object stamp = session.getAttribute("verifiedAt");
            // 更新要求は毎回、参照要求は60秒毎に権限を再確認。
            if (!"GET".equals(r.getMethod()) || !(stamp instanceof Long)
                    || System.currentTimeMillis() - (Long) stamp >= 60000) {
                try {
                    User current = users.current(u.id());
                    if (current == null || !current.userid().equals(u.userid())) {
                        session.invalidate();
                        u = null;
                    } else {
                        session.setAttribute("loginUser", current);
                        session.setAttribute("verifiedAt", System.currentTimeMillis());
                        u = current;
                    }
                } catch (java.sql.SQLException e) {
                    session.invalidate();
                    u = null;
                }
            }
        }

        // 許可するのは完全一致の参照パスだけ。管理APIや更新メソッドを公開対象に含めない。
        boolean publicRead = "GET".equals(r.getMethod()) && r.getPathInfo() == null
                && java.util.Set.of("", "/", "/index.jsp", "/api/realtime", "/api/realtime-thresholds", "/api/scada-circuits").contains(path);
        if (u != null || publicRead) {
            chain.doFilter(request, response);
            return;
        }
        if (path.startsWith("/api/"))
            Login.fail(s, 401, "ﾛｸﾞｲﾝが必要です。");
        else
            s.sendRedirect(r.getContextPath() + "/");
    }

}
