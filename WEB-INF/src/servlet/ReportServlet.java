package servlet;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;

import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import util.AppConfig;
import util.Inputs;

/** 既存測定ﾃｰﾌﾞﾙだけから日・月・年集計を作る。元ﾃﾞｰﾀ全件をﾌﾞﾗｳｻﾞへ送らない。 */
@WebServlet("/api/report")
public final class ReportServlet extends HttpServlet {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    /** Tomcat9のServletとして使用するシリアルバージョン。 */
    private static final long serialVersionUID = 1L;

    private static final String[] VALUES = { "pressure_mpa", "temperature_c", "pipe_temperature_c",
            "flow_rate_ml_min" };

    private static final String[] QUALITY = { "pressure_quality", "temperature_quality", "pipe_temperature_quality",
            "flow_quality" };

    // ------------------------------------------------------------
    // リクエスト処理・公開メソッド
    // ------------------------------------------------------------
    /**
     * 画面または参照APIのGET要求を処理する。入力条件を確認して結果を返す。
     *
     * 補足：生測定または日別集計から日・月・年帳票を作る。通信正常・VALIDの値だけを集計し、UTC/JST境界と母/標本標準偏差を区別する。出力元・期間をExcelへ記録する。
     */
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        try {
            String source = Inputs.normalize(req.getParameter("source")),
                    unit = Inputs.normalize(req.getParameter("unit"));
            LocalDateTime from = HistoryServlet.utc(req.getParameter("from")),
                    to = HistoryServlet.utc(req.getParameter("to"));
            String mode = Objects.toString(req.getParameter("mode"), "raw");
            if (!Set.of("raw", "summary").contains(mode))
                throw new IllegalArgumentException();
            boolean summary = "summary".equals(mode);
            if ((!summary && (source.isEmpty() || source.length() > 64)) || !to.isAfter(from)
                    || Duration.between(from, to).compareTo(Duration.ofDays(366)) > 0)
                throw new IllegalArgumentException();
            String pattern = switch (unit) {
            case "day" -> "%Y-%m-%d";
            case "month" -> "%Y-%m";
            case "year" -> "%Y";
            default -> throw new IllegalArgumentException();
            };
            StringBuilder sql = new StringBuilder("SELECT DATE_FORMAT(DATE_ADD(collected_at_utc,INTERVAL 9 HOUR),'"
                    + pattern + "') AS bucket,COUNT(*) AS total");
            for (int i = 0; i < 4; i++) {
                String value = "CASE WHEN communication_ok=1 AND " + QUALITY[i] + "='VALID' THEN " + VALUES[i]
                        + " ELSE NULL END";
                for (String op : List.of("COUNT", "AVG", "MIN", "MAX", "STDDEV_SAMP"))
                    sql.append(',').append(op).append('(').append(value).append(") AS ").append(op).append(i);
            }
            sql.append(
                    " FROM coolingwatermonitoring.measurement_data WHERE source_id=? AND collected_at_utc>=? AND collected_at_utc<? GROUP BY bucket ORDER BY bucket LIMIT 367");
            List<List<Object>> rows = new ArrayList<>();
            if (summary)
                rows = dao.SummaryReport.read(new AppConfig(), Long.parseLong(req.getParameter("connection")), unit,
                        from, to);
            else
                try (Connection c = new AppConfig().measurement();
                        PreparedStatement ps = c.prepareStatement(sql.toString())) {
                    ps.setQueryTimeout(8);
                    ps.setString(1, source);
                    util.SqlTime.bind(ps, 2, from);
                    util.SqlTime.bind(ps, 3, to);
                    try (ResultSet r = ps.executeQuery()) {
                        while (r.next())
                            for (int i = 0; i < 4; i++) {
                                List<Object> row = new ArrayList<>();
                                row.add(r.getString("bucket"));
                                row.add(VALUES[i]);
                                row.add(r.getLong("total"));
                                row.add(r.getLong("COUNT" + i));
                                row.add(r.getLong("total") - r.getLong("COUNT" + i));
                                for (String op : List.of("AVG", "MIN", "MAX", "STDDEV_SAMP")) {
                                    double v = r.getDouble(op + i);
                                    row.add(r.wasNull() || !Double.isFinite(v) ? null : v);
                                }
                                rows.add(row);
                            }
                    }
                }
            boolean excel = "xlsx".equals(req.getParameter("format"));
            boolean metadata = "1".equals(req.getParameter("metadata"));
            String identity = "";
            if (excel || metadata)
                identity = new dao.ScadaDAO(new AppConfig()).reportIdentity(source,
                        summary ? Long.valueOf(req.getParameter("connection")) : null, from, to);
            if (excel) {
                var output = new ArrayList<List<Object>>();
                for (var row : rows) {
                    var r = new ArrayList<Object>();
                    r.add(summary ? "冷却回路 #" + req.getParameter("connection") : "収集元 " + source);
                    r.add(identity);
                    r.add(from.plusHours(9).toString());
                    r.add(to.plusHours(9).toString());
                    r.addAll(row);
                    output.add(r);
                }
                resp.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
                resp.setHeader("Content-Disposition", "attachment; filename=cooling_report.xlsx");
                util.ExcelExport.write(
                        resp.getOutputStream(), new String[] { "集計元", "設備・監視区分", "開始(JST)", "終了(JST・含まず)", "期間(JST)", "測定項目",
                                "全件数", "有効件数", "除外件数", "平均", "最小", "最大", summary ? "標準偏差(母)" : "標準偏差(n-1)" },
                        output, "測定集計_JST");
                return;
            }
            resp.setContentType("application/json;charset=UTF-8");
            StringJoiner json = new StringJoiner(",", "[", "]");
            for (var row : rows) {
                StringJoiner cells = new StringJoiner(",", "[", "]");
                for (Object cell : row)
                    cells.add(cell == null ? "null"
                            : cell instanceof Number number
                                    ? (Double.isFinite(number.doubleValue()) ? cell.toString() : "null")
                                    : MonitorServlet.q(cell.toString()));
                json.add(cells.toString());
            }
            resp.getWriter().print(metadata ? "{\"equipment\":" + MonitorServlet.q(identity) + ",\"rows\":" + json + "}" : json.toString());
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            Login.fail(resp, 400, "帳票の収集元・集計単位・期間（最大366日）を確認してください。");
        } catch (SQLException e) {
            Login.fail(resp, 503, "集計できません。DB接続を確認するか、対象期間を短くしてください。");
        }
    }

}
