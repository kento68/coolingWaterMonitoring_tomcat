package servlet;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import dao.ManagementDAO;

import model.User;

import util.AppConfig;
import util.PiHealth;

/** 管理機能API。全更新にCSRF・ロール確認を適用。 */
@WebServlet("/api/management")
public final class ManagementServlet extends HttpServlet {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    /** Tomcat9のServletとして使用するシリアルバージョン。 */
    private static final long serialVersionUID = 1L;

    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private ManagementDAO dao;

    // ------------------------------------------------------------
    // リクエスト処理・公開メソッド
    // ------------------------------------------------------------
    /**
     * 管理DAOの設定を読み、接続処理は要求時まで遅延する。
     */
    @Override
    public void init() throws ServletException {
        try {
            dao = new ManagementDAO(new AppConfig());
        } catch (IOException e) {
            throw new ServletException(e);
        }
    }

    /**
     * 機能別の参照権限とページ・日付・検索条件を検査し、管理一覧を返す。OS状態表示は測定DBの参照可否と分けて扱う。
     */
    @Override
    protected void doGet(HttpServletRequest r, HttpServletResponse s) throws IOException {
        String view = r.getParameter("view");
        User u = Login.user(r);
        if (u == null || view == null || !ManagementDAO.allowed(view, u.role())) {
            Login.fail(s, 403, "参照権限がありません。");
            return;
        }
        // DB停止中でも固定サービス・マウントの診断を返す。管理者認証は維持する。
        if (view.equals("status")) {
            status(s);
            return;
        }
        try {
            String raw = r.getParameter("connection");
            Long id = raw == null || raw.isBlank() ? null : Long.valueOf(raw);
            if (id != null && id <= 0)
                throw new IllegalArgumentException();
            String unit = Objects.toString(r.getParameter("unit"), "DAILY");
            if (!Set.of("DAILY", "HOURLY").contains(unit))
                throw new IllegalArgumentException();
            String metric = Objects.toString(r.getParameter("metric"), "pressure_mpa");
            if (!ManagementDAO.METRICS.contains(metric))
                throw new IllegalArgumentException();
            int page = Integer.parseInt(Objects.toString(r.getParameter("page"), "0"));
            boolean paged = ManagementDAO.paged(view);
            boolean more = false;
            List<Map<String, String>> data;
            if (paged) {
                var result = dao.history(view, id, unit, metric, date(r, "from"), date(r, "to"),
                        util.Inputs.normalize(r.getParameter("q")), Objects.toString(r.getParameter("alarm"), "all"),
                        util.Inputs.normalize(r.getParameter("side")), page);
                data = result.rows();
                more = result.hasNext();
            } else
                data = dao.read(view, id, unit, metric);
            String storage = "null", health = "[]";
            s.setContentType("application/json;charset=UTF-8");
            s.getWriter().print("{\"rows\":" + json(data) + ",\"storage\":" + storage + ",\"health\":" + health
                    + ",\"paged\":" + paged + ",\"hasNext\":" + more + "}");
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            Login.fail(s, 400, "検索条件が不正です。");
        } catch (SQLException e) {
            Login.fail(s, 503, "管理DBを参照できません。");
        }
    }

    /**
     * 操作権限とセッションCSRFを検査後、単一値の入力だけをDAOへ渡す。入力不整合は400、DB障害は503として変更成功と区別する。
     */
    @Override
    protected void doPost(HttpServletRequest r, HttpServletResponse s) throws IOException {
        r.setCharacterEncoding("UTF-8");
        User u = Login.user(r);
        String action = r.getParameter("action");
        if (u == null || action == null || !ManagementDAO.allowed(action, u.role())) {
            Login.fail(s, 403, "操作権限がありません。");
            return;
        }
        Object csrf = r.getSession().getAttribute("csrfToken");
        if (csrf == null || !csrf.equals(r.getParameter("csrf"))) {
            Login.fail(s, 403, "認証ﾄｰｸﾝが一致しません。");
            return;
        }
        try {
            Map<String, String> m = new HashMap<>();
            r.getParameterMap().forEach((k, v) -> {
                if (v.length == 1)
                    m.put(k, v[0]);
            });
            dao.change(action, m, u);
            s.setContentType("application/json;charset=UTF-8");
            s.getWriter().print("{\"ok\":true}");
        } catch (IllegalArgumentException e) {
            Login.fail(s, 400, e.getMessage());
        } catch (SQLException e) {
            Login.fail(s, 503, "DB処理に失敗しました。再取得して状態を確認してください。");
        }
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * DB列名の一覧をUTF-8 JSON用の配列へ変換する。NULLはNULL、文字列はエスケープして返す。
     */
    static String json(List<Map<String, String>> data) {
        var a = new StringJoiner(",", "[", "]");
        for (var row : data) {
            var b = new StringJoiner(",", "{", "}");
            row.forEach((k, v) -> b.add(MonitorServlet.q(k) + ":" + MonitorServlet.q(v)));
            a.add(b.toString());
        }
        return a.toString();
    }

    /**
     * 接続失敗を正常とせず、DBとOSの参照結果を分離する。
     *
     * 補足：DB処理位置と固定サービス・マウントの状態をまとめる。DBが読めない場合も、その状態を明示してOS診断の結果を返す。
     */
    private void status(HttpServletResponse response) throws IOException {
        List<Map<String, String>> data = List.of();
        boolean available = true;
        try {
            data = dao.read("status", null, "DAILY", "pressure_mpa");
        } catch (SQLException ex) {
            available = false;
        }
        String storage = "null";
        Path root = Path.of("/media/kakuichi/raspberrypihdd");
        try {
            FileStore fs = Files.getFileStore(root);
            storage = "{\"path\":" + MonitorServlet.q(root.toString()) + ",\"filesystem\":"
                    + MonitorServlet.q(fs.name()) + ",\"total\":" + fs.getTotalSpace() + ",\"available\":"
                    + fs.getUsableSpace() + "}";
        } catch (IOException | SecurityException ignored) {
            /* 未取得を正常としない。 */}
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().print("{\"rows\":" + json(data) + ",\"dbAvailable\":" + available + ",\"health\":"
                + json(PiHealth.read()) + ",\"storage\":" + storage + ",\"paged\":false,\"hasNext\":false}");
    }

    /**
     * 任意の日付検索値をISO日付へ変換する。空欄は条件なしとし、不正日付は検索前に拒否する。
     */
    private static LocalDate date(HttpServletRequest r, String key) {
        String v = r.getParameter(key);
        if (v == null || v.isBlank())
            return null;
        LocalDate d = LocalDate.parse(v);
        if (d.getYear() < 2000 || d.getYear() > 2099)
            throw new IllegalArgumentException();
        return d;
    }

}
