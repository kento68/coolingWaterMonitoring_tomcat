package servlet;

import java.io.IOException;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import dao.MeasurementDAO;

import model.Sample;

import static dao.MeasurementDAO.COLS;
import static dao.MeasurementDAO.MAX_ROWS;
import static dao.MeasurementDAO.latest;
import static dao.MeasurementDAO.rows;
import static dao.MeasurementDAO.sources;

/**
 * 測定データ参照Servlet。 Rev.A1の既存テーブルをSELECTのみで参照し、DB時刻はUTCとして扱う。
 */
@WebServlet(urlPatterns = { "/api/realtime", "/api/measurements", "/api/export", "/api/overview" }, loadOnStartup = 1)
public final class MonitorServlet extends HttpServlet {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    /** Tomcat9のServletとして使用するシリアルバージョン。 */
    private static final long serialVersionUID = 1L;

    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private final MeasurementDAO dao = new MeasurementDAO();

    private int staleSeconds;
    private int gapSeconds;

    // ------------------------------------------------------------
    // リクエスト処理・公開メソッド
    // ------------------------------------------------------------
    /**
     * 設定とDAOを初期化する。起動時にはDB接続を行わない。
     *
     * 補足：測定参照DAOを初期化する。起動時のDB全件読込みや機器通信を行わない。
     */
    @Override
    public void init() throws ServletException {
        dao.init();
        // 公開監視も既存の外部設定と同じ鮮度・欠測間隔で判定する。
        try {
            var config = new util.AppConfig();
            staleSeconds = SystemProfileServlet.seconds(config, "profile.stale.seconds", 15);
            gapSeconds = SystemProfileServlet.seconds(config, "profile.gap.seconds", 3);
        } catch (IOException ex) {
            throw new ServletException("CWM monitor profile unavailable", ex);
        }
    }

    /**
     * 画面または参照APIのGET要求を処理する。入力条件を確認して結果を返す。
     *
     * 補足：監視・比較・全設備・CSVの参照要求を処理する。表示期間を120分以内へ制限し、10001件目は切捨ての検知に使う。DB障害時は503を返して画面に過去値を明示させる。
     */
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        boolean realtime = "/api/realtime".equals(req.getServletPath());
        // 公開APIは現在起点の監視に限定し、過去比較の条件を受け付けない。
        if (realtime && !Set.of("source", "minutes").containsAll(req.getParameterMap().keySet())) {
            Login.fail(resp, 400, "監視条件が不正です。");
            return;
        }
        String source;
        int minutes = 15;
        try {
            source = util.Inputs.normalize(req.getParameter("source"));
        } catch (IllegalArgumentException e) {
            Login.fail(resp, 400, e.getMessage());
            return;
        }
        try {
            if (req.getParameter("minutes") != null)
                minutes = Integer.parseInt(req.getParameter("minutes"));
            if (!Set.of(5, 15, 60, 120).contains(minutes) || source != null && source.length() > 64)
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            resp.setStatus(400);
            resp.setContentType("application/json");
            resp.getWriter().print("{\"error\":\"Invalid request\"}");
            return;
        }
        int offset = 0;
        try {
            if (req.getParameter("offset") != null)
                offset = Integer.parseInt(req.getParameter("offset"));
            if (offset < 0 || offset > 527040)
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            Login.fail(resp, 400, "Invalid offset");
            return;
        }
        Instant now = Instant.now().minusSeconds(offset * 60L);
        // 任意比較日時はJST入力。表示期間は最大120分に制限し、生ﾃﾞｰﾀ取得量を抑える。
        if (req.getParameter("end") != null && !req.getParameter("end").isBlank()) {
            try {
                now = HistoryServlet.utc(req.getParameter("end")).toInstant(ZoneOffset.UTC);
            } catch (IllegalArgumentException | java.time.DateTimeException e) {
                Login.fail(resp, 400, "比較日時が不正です。");
                return;
            }
        }
        Instant start = now.minusSeconds(minutes * 60L);
        try (Connection c = dao.connect()) {
            List<String> sources = sources(c);
            if (req.getServletPath().equals("/api/overview")) {
                StringJoiner j = new StringJoiner(",", "[", "]");
                for (String src : sources) {
                    j.add("{\"source\":" + q(src) + ",\"machineId\":" + q(dao.machineId(c, src)) + ",\"latest\":"
                            + json(latest(c, src)) + "}");
                }
                resp.setContentType("application/json");
                resp.getWriter().print("{\"serverTime\":" + q(Instant.now().toString()) + ",\"items\":" + j + "}");
                return;
            }
            if (source == null || source.isEmpty())
                source = sources.isEmpty() ? null : sources.get(0);
            if (source != null && !sources.contains(source)) {
                resp.setStatus(404);
                resp.setContentType("application/json");
                resp.getWriter().print("{\"error\":\"Source not found\"}");
                return;
            }
            Sample latest = latest(c, source);
            List<Sample> rows = rows(c, source, start, now);
            boolean truncated = rows.size() > MAX_ROWS;
            if (truncated)
                rows.remove(rows.size() - 1);
            if (req.getServletPath().equals("/api/export")) {
                if (truncated) {
                    Login.fail(resp, 422, "出力上限10,000件です。期間を絞ってください。");
                    return;
                }
                export(resp, rows);
                return;
            }
            StringJoiner j = new StringJoiner(",", "[", "]");
            for (Sample s : rows)
                j.add(realtime ? realtimeJson(s) : json(s));
            resp.setContentType("application/json");
            resp.getWriter()
                    .print("{\"serverTime\":" + q(now.toString()) + ",\"start\":" + q(start.toString())
                            + ",\"sources\":" + strings(sources) + ",\"source\":" + q(source) + ",\"latest\":"
                            + (realtime ? realtimeJson(latest) : json(latest)) + ",\"truncated\":" + truncated + ",\"rows\":" + j
                            + (realtime ? ",\"staleSeconds\":" + staleSeconds + ",\"gapSeconds\":" + gapSeconds : "")
                            + "}");
        } catch (SQLException e) {
            getServletContext()
                    .log("CWM database read failure: SQLState=" + e.getSQLState() + " code=" + e.getErrorCode());
            if (!resp.isCommitted()) {
                resp.resetBuffer();
                resp.setStatus(503);
                resp.setContentType("application/json");
                resp.getWriter().print("{\"error\":\"Database unavailable\"}");
            }
        }
    }

    /**
     * JSON文字列として安全に返すため、引用符と制御文字をエスケープする。
     *
     * 補足：NULL・引用符・改行・制御文字をJSON文字列として安全に表現する。HTML用のエスケープとは使い分ける。
     */
    public static String q(String s) {
        if (s == null)
            return "null";
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray())
            switch (ch) {
            case '"' -> b.append("\\\"");
            case '\\' -> b.append("\\\\");
            case '\n' -> b.append("\\n");
            case '\r' -> b.append("\\r");
            case '\t' -> b.append("\\t");
            default -> {
                if (ch < 32)
                    b.append(String.format("\\u%04x", (int) ch));
                else
                    b.append(ch);
            }
            }
        return b.append('"').toString();
    }

    // CSVの数式注入を防ぐ。数値項目は数値のまま出力する。
    /**
     * 文字列列をCSVの引用符規則で保護する。表計算で数式として実行される先頭文字には保護文字を付ける。
     */
    public static String csv(String s) {
        if (s == null)
            return "";
        String stripped = s.stripLeading();
        if (!stripped.isEmpty() && "=+-@".indexOf(stripped.charAt(0)) >= 0 || s.startsWith("\t") || s.startsWith("\r"))
            s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * 文字列一覧をJSON配列へ変換する。
     *
     * 補足：収集元や品質の文字列一覧をJSON配列へ変換する。各要素にはqのJSONエスケープを適用する。
     */
    private static String strings(Collection<String> a) {
        StringJoiner j = new StringJoiner(",", "[", "]");
        for (String s : a)
            j.add(q(s));
        return j.toString();
    }

    /**
     * 測定値と品質情報をJSONへ変換し、NULLと実測0を区別する。
     *
     * 補足：測定ID・UTC時刻・4測定値・通信・4品質・診断原文をJSONへ変換する。欠測のNULLと有効な数値0を維持する。
     */
    private static String realtimeJson(Sample sample) {
        // 公開グラフの描画・鮮度判定に必要な項目だけを明示する。
        if (sample == null)
            return "null";
        return "{\"time\":" + q(sample.time().toString()) + ",\"values\":" + Arrays.toString(sample.values())
                + ",\"communication\":" + sample.communication() + ",\"quality\":"
                + strings(Arrays.asList(sample.quality())) + "}";
    }

    /** 認証済み画面では測定IDと診断原文を含む既存形式を返す。 */
    private static String json(Sample s) {
        if (s == null)
            return "null";
        return "{\"id\":" + q(s.id()) + ",\"source\":" + q(s.source()) + ",\"sampleId\":" + q(s.sampleId())
                + ",\"time\":" + q(s.time().toString()) + ",\"values\":" + Arrays.toString(s.values())
                + ",\"communication\":" + s.communication() + ",\"quality\":" + strings(Arrays.asList(s.quality()))
                + ",\"detail\":" + q(s.detail()) + "}";
    }

    /**
     * 取得済み測定値をCSVへ出力する。
     *
     * 補足：取得済み測定値をUTF-8 BOM付きCSVへ出力する。値と品質を別列にし、欠測を正常な0へ書き換えない。
     */
    private static void export(HttpServletResponse resp, List<Sample> rows) throws IOException {
        resp.setContentType("text/csv;charset=UTF-8");
        resp.setHeader("Content-Disposition", "attachment; filename=\"cooling_water.csv\"");
        PrintWriter w = resp.getWriter();
        w.print('\ufeff');
        w.println(COLS);
        for (Sample s : rows) {
            StringJoiner j = new StringJoiner(",");
            j.add(s.id()).add(csv(s.source())).add(s.sampleId()).add(csv(s.time().toString()));
            for (Double v : s.values())
                j.add(v == null ? "" : v.toString());
            j.add(s.communication() ? "1" : "0");
            for (String v : s.quality())
                j.add(csv(v));
            j.add(csv(s.detail()));
            w.println(j);
        }
    }

}
