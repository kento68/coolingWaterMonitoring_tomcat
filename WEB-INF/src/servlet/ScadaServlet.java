package servlet;

import java.io.IOException;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import dao.ScadaDAO;
import util.AppConfig;
import util.Inputs;

/** 系統図の参照情報と、管理者専用の設備表示設定を提供する。 */
@WebServlet({"/api/scada-circuits", "/api/scada-alarms", "/api/scada-settings"})
public final class ScadaServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private ScadaDAO dao;

    @Override
    public void init() throws ServletException {
        try {
            dao = new ScadaDAO(new AppConfig());
        } catch (IOException ex) {
            throw new ServletException(ex);
        }
    }

    /** 監視用には現行系統だけを返し、正式なアラーム履歴は認証された要求へ返す。 */
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        try {
            if ("/api/scada-circuits".equals(request.getServletPath())) {
                List<Map<String, String>> circuits = dao.circuits();
                List<Map<String, String>> machines;
                try {
                    machines = dao.machines();
                } catch (SQLException ex) {
                    // 共通マスタ停止時にも測定監視と収集元名を使用できる。
                    machines = List.of();
                }
                if (Login.user(request) == null) {
                    var names = new LinkedHashMap<String, String>();
                    for (var row : machines) names.put(row.get("id"), row.get("machine_name"));
                    circuits = circuits.stream().map(row -> {
                        Map<String, String> publicRow = new LinkedHashMap<>();
                        for (String key : List.of("source_id", "side_code", "enabled", "display_order"))
                            publicRow.put(key, row.get(key));
                        publicRow.put("display_name", displayName(row, names, row.get("source_id")));
                        return publicRow;
                    }).toList();
                    machines = List.of();
                }
                response.getWriter().print("{\"circuits\":" + ManagementServlet.json(circuits)
                        + ",\"machines\":" + ManagementServlet.json(machines) + "}");
            } else if ("/api/scada-alarms".equals(request.getServletPath())) {
                String source = input(request, "source", 64);
                int minutes = Integer.parseInt(request.getParameter("minutes"));
                if (source.isEmpty() || !Set.of(5, 15, 60, 120).contains(minutes))
                    throw new IllegalArgumentException();
                var records = dao.alarms(source, minutes);
                var names = dao.machineNames();
                for (var record : records)
                    record.put("machine_name", displayName(record, names, source));
                response.getWriter().print(ManagementServlet.json(records));
            } else {
                response.sendError(405);
            }
        } catch (IllegalArgumentException ex) {
            Login.fail(response, 400, "検索条件を確認してください。");
        } catch (SQLException ex) {
            Login.fail(response, 503, "設備情報を取得できません。");
        }
    }

    /** 登録前に管理者権限、CSRF、区分・桁数・入力形式を検査する。 */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        request.setCharacterEncoding("UTF-8");
        var user = Login.user(request);
        if (!"/api/scada-settings".equals(request.getServletPath()) || user == null
                || !"管理者".equals(user.role())
                || !java.util.Objects.equals(request.getSession(false).getAttribute("csrfToken"),
                        request.getParameter("csrf")) || request.getParameter("csrf") == null) {
            Login.fail(response, 403, "管理者認証と認証トークンが必要です。");
            return;
        }
        try {
            long id = Long.parseLong(input(request, "connection", 19));
            String side = input(request, "side", 6);
            int order = Integer.parseInt(input(request, "order", 6));
            String enabled = input(request, "enabled", 1);
            if (id <= 0 || !Set.of("CORE", "CAVITY", "UNSET").contains(side)
                    || order < 0 || !Set.of("0", "1").contains(enabled))
                throw new IllegalArgumentException();
            dao.save(id, side, input(request, "name", 100), input(request, "location", 100), order,
                    "1".equals(enabled), input(request, "remarks", 240), user.id());
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().print("{\"ok\":true}");
        } catch (IllegalArgumentException ex) {
            Login.fail(response, 400, "設備設定の入力内容を確認してください。");
        } catch (SQLException ex) {
            Login.fail(response, 503, "保存できません。追加SQLの適用状況を確認してください。");
        }
    }

    /** 名称上書きと共通マスタを優先し、取得できないときは収集元名を表示する。 */
    private static String displayName(Map<String, String> row, Map<String, String> names, String fallback) {
        String override = row.get("display_name");
        String master = names.get(row.get("machine_id"));
        return override != null && !override.isBlank() ? override : master == null || master.isBlank() ? fallback : master;
    }

    /** 全角ASCIIと空白を整え、制御文字・画面表示に不適切な記号は共通処理で拒否する。 */
    private static String input(HttpServletRequest request, String key, int max) {
        String value = Inputs.normalize(request.getParameter(key)).replaceAll(" +", " ");
        if (value.length() > max)
            throw new IllegalArgumentException();
        return value;
    }
}
