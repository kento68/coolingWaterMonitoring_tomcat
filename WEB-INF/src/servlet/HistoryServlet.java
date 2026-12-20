package servlet;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;

import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import util.AppConfig;
import util.Inputs;

/** 測定履歴をDB側で絞り込み、50件ずつ返す。日時はJST入力・UTC検索。 */
@WebServlet({ "/api/history", "/api/history-export" })
public final class HistoryServlet extends HttpServlet {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    /** Tomcat9のServletとして使用するシリアルバージョン。 */
    private static final long serialVersionUID = 1L;

    private static final String[] VALUES = { "pressure_mpa", "temperature_c", "pipe_temperature_c",
            "flow_rate_ml_min" };

    private static final String[] QUALITY = { "pressure_quality", "temperature_quality", "pipe_temperature_quality",
            "flow_quality" };

    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

    // ------------------------------------------------------------
    // リクエスト処理・公開メソッド
    // ------------------------------------------------------------
    /**
     * 画面または参照APIのGET要求を処理する。入力条件を確認して結果を返す。
     *
     * 補足：履歴検索はDB側50件ページ、出力は最大10000件で処理する。開始以上・終了未満、品質・並び順を検証し、CSVとExcelに検索条件を引き継ぐ。
     */
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            String source = Inputs.normalize(req.getParameter("source"));
            if (source.isEmpty() || source.length() > 64)
                throw new IllegalArgumentException("収集元を選択してください。");
            LocalDateTime from = utc(req.getParameter("from")), to = utc(req.getParameter("to"));
            if (!to.isAfter(from) || Duration.between(from, to).compareTo(Duration.ofDays(366)) > 0)
                throw new IllegalArgumentException("期間は開始＜終了、最大366日です。");
            String quality = Inputs.normalize(req.getParameter("quality"));
            String sort = Inputs.normalize(req.getParameter("sort"));
            if (!Set.of("all", "valid", "review", "comm").contains(quality) || !Set.of("asc", "desc").contains(sort))
                throw new IllegalArgumentException("検索条件が不正です。");
            int page = Integer.parseInt(Inputs.normalize(req.getParameter("page")));
            if (page < 0 || page > 20000)
                throw new IllegalArgumentException("ﾍﾟｰｼﾞ範囲外です。");
            boolean export = req.getServletPath().endsWith("-export");
            int limit = export ? 10000 : 50;
            // 全項目有効は通信正常・品質VALID・NULLなし。NULLは0扱いしない。
            String valid = "communication_ok=1";
            for (int i = 0; i < 4; i++)
                valid += " AND " + QUALITY[i] + "='VALID' AND " + VALUES[i] + " IS NOT NULL";
            String where = " WHERE source_id=? AND collected_at_utc>=? AND collected_at_utc<?";
            if (quality.equals("valid"))
                where += " AND (" + valid + ")";
            if (quality.equals("review"))
                where += " AND NOT (" + valid + ")";
            if (quality.equals("comm"))
                where += " AND communication_ok=0";
            String side = Inputs.normalize(req.getParameter("side"));
            if (!Set.of("", "CORE", "CAVITY", "UNSET").contains(side))
                throw new IllegalArgumentException();
            // 並び順は許可リストで固定し、測定時点に有効な紐付けを使用する。
            var config = new AppConfig();
            var names = new dao.ScadaDAO(config).machineNames();
            boolean filtered = !side.isEmpty();
            List<List<Object>> output = new ArrayList<>();
            List<String> json = new ArrayList<>();
            try (Connection c = config.measurement()) {
                boolean installed = dao.ScadaDAO.hasHistory(c);
                String sideSql = installed ? dao.ScadaDAO.sideAt("c.id", "m.collected_at_utc") : "'UNSET'";
                String equipment = installed ? "(SELECT p.display_name FROM scada_equipment_display p WHERE p.machine_id=c.machine_id)" : "NULL";
                String sql = "SELECT m." + dao.MeasurementDAO.COLS.replace(",", ",m.")
                        + ",c.machine_id," + sideSql + " AS side_code," + equipment + " AS display_name"
                        + " FROM measurement_data m LEFT JOIN equipment_connections c ON c.id=(SELECT x.id"
                        + " FROM equipment_connections x WHERE x.source_id=m.source_id"
                        + " AND x.valid_from_utc<=m.collected_at_utc"
                        + " AND (x.valid_to_utc IS NULL OR x.valid_to_utc>m.collected_at_utc)"
                        + " ORDER BY x.valid_from_utc DESC,x.id DESC LIMIT 1)"
                        + where.replace("WHERE source_id", "WHERE m.source_id")
                        + (filtered ? " AND " + sideSql + "=?" : "")
                        + " ORDER BY m.collected_at_utc " + sort + ",m.id " + sort + " LIMIT ? OFFSET ?";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setQueryTimeout(8);
                    ps.setString(1, source);
                    util.SqlTime.bind(ps, 2, from);
                    util.SqlTime.bind(ps, 3, to);
                    int parameter = 4;
                    if (filtered)
                        ps.setString(parameter++, side);
                    ps.setInt(parameter++, limit + 1);
                    ps.setInt(parameter, export ? 0 : page * 50);
                    try (ResultSet r = ps.executeQuery()) {
                        while (r.next()) {
                            List<Object> row = new ArrayList<>();
                            String time = r.getObject("collected_at_utc", LocalDateTime.class).atOffset(ZoneOffset.UTC)
                                    .atZoneSameInstant(JST).toLocalDateTime().toString();
                            row.add(r.getString("id"));
                            row.add(source);
                            row.add(r.getString("source_sample_id"));
                            row.add(time);
                            StringJoiner values = new StringJoiner(",", "[", "]"),
                                    qualities = new StringJoiner(",", "[", "]");
                            for (String column : VALUES) {
                                double v = r.getDouble(column);
                                Double value = r.wasNull() || !Double.isFinite(v) ? null : v;
                                row.add(value);
                                values.add(value == null ? "null" : value.toString());
                            }
                            row.add(r.getBoolean("communication_ok") ? "1" : "0");
                            for (String column : QUALITY) {
                                String q = r.getString(column);
                                row.add(q);
                                qualities.add(MonitorServlet.q(q));
                            }
                            row.add(r.getString("detail"));
                            String machineId = r.getString("machine_id");
                            String name = r.getString("display_name");
                            if (name == null || name.isBlank())
                                name = names.getOrDefault(machineId, source);
                            String rowSide = r.getString("side_code");
                            row.add(machineId);
                            row.add(name);
                            row.add(rowSide);
                            output.add(row);
                            json.add("{\"time\":" + MonitorServlet.q(time + "+09:00") + ",\"values\":" + values
                                    + ",\"quality\":" + qualities + ",\"communication\":" + r.getBoolean("communication_ok")
                                    + ",\"detail\":" + MonitorServlet.q(r.getString("detail"))
                                    + ",\"machineName\":" + MonitorServlet.q(name) + ",\"side\":" + MonitorServlet.q(rowSide) + "}");
                        }
                    }
                }
            }
            boolean more = output.size() > limit;
            if (more) {
                output.remove(limit);
                json.remove(limit);
            }
            if (export) {
                // 上限超過は切り捨てﾌｧｲﾙを返さず、期間を狭めるよう通知する。
                if (more) {
                    Login.fail(resp, 422, "出力上限10,000件です。期間・品質条件を絞ってください。");
                    return;
                }
                String[] headers = (dao.MeasurementDAO.COLS.replace("collected_at_utc", "collected_at_jst")
                        + ",machine_id,machine_name,circuit_side").split(",");
                if ("xlsx".equals(req.getParameter("format"))) {
                    resp.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
                    resp.setHeader("Content-Disposition", "attachment; filename=cooling_history.xlsx");
                    util.ExcelExport.write(resp.getOutputStream(), headers, output);
                } else {
                    resp.setContentType("text/csv;charset=UTF-8");
                    resp.setHeader("Content-Disposition", "attachment; filename=cooling_history.csv");
                    var writer = resp.getWriter();
                    writer.print('\ufeff');
                    writer.println(String.join(",", headers));
                    for (var row : output) {
                        StringJoiner line = new StringJoiner(",");
                        for (Object cell : row)
                            line.add(cell instanceof Double ? cell.toString()
                                    : MonitorServlet.csv(cell == null ? null : cell.toString()));
                        writer.println(line);
                    }
                }
            } else {
                resp.setContentType("application/json;charset=UTF-8");
                resp.getWriter().print(
                        "{\"page\":" + page + ",\"more\":" + more + ",\"rows\":[" + String.join(",", json) + "]}");
            }
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            Login.fail(resp, 400, "収集元・日時・検索条件を確認してください。");
        } catch (SQLException e) {
            Login.fail(resp, 503, "測定DBへ接続できません。期間が長い場合は絞り込んでください。");
        }
    }

    /**
     * 日時を厳密に解釈する。空欄や不正な日付を現在日時で補完しない。
     *
     * 補足：datetime-localのJST文字列をUTCのLocalDateTimeへ変換する。タイムゾーンを持たない画面入力をサーバーの既定時差で解釈しない。
     */
    public static LocalDateTime utc(String value) {
        return LocalDateTime.parse(Inputs.normalize(value)).atZone(JST).withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
    }

}
