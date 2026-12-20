package dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import util.AppConfig;

/** 日別集計を回路単位で再結合。母分散を件数で加重する。欠測日は補完しない。 */
public final class SummaryReport {
    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 共通処理専用のため外部からのインスタンス生成を防ぐ。
     */
    private SummaryReport() {
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * UTCで渡された開始・終了がJSTの0時境界かを確認する。日集計の一部だけを月・年帳票へ混ぜないための条件である。
     */
    public static boolean wholeDays(LocalDateTime from, LocalDateTime to) {
        return from.plusHours(9).toLocalTime().equals(LocalTime.MIDNIGHT)
                && to.plusHours(9).toLocalTime().equals(LocalTime.MIDNIGHT);
    }

    /**
     * 指定回路のDAILY集計をJST日・月・年へ再結合する。欠測日は生成せず、母分散を件数で加重して平均の単純平均による誤差を防ぐ。
     */
    public static List<List<Object>> read(AppConfig config, long id, String unit, LocalDateTime from, LocalDateTime to)
            throws SQLException {
        if (id <= 0 || !wholeDays(from, to) || !Set.of("day", "month", "year").contains(unit))
            throw new IllegalArgumentException();
        var grouped = new LinkedHashMap<Key, Stats>();
        String sql = "SELECT metric,period_start_utc,sample_count,valid_count,avg_value,min_value,max_value,stddev_value FROM measurement_summary WHERE connection_id=? AND summary_type='DAILY' AND period_start_utc>=? AND period_end_utc<=? ORDER BY period_start_utc,metric";
        try (Connection c = config.measurement(); PreparedStatement p = c.prepareStatement(sql)) {
            p.setQueryTimeout(8);
            p.setLong(1, id);
            util.SqlTime.bind(p, 2, from);
            util.SqlTime.bind(p, 3, to);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    var day = r.getObject(2, LocalDateTime.class).plusHours(9).toLocalDate();
                    String bucket = switch (unit) {
                    case "day" -> day.toString();
                    case "month" -> YearMonth.from(day).toString();
                    default -> Integer.toString(day.getYear());
                    };
                    String metric = r.getString(1);
                    if (!ManagementDAO.METRICS.contains(metric))
                        continue;
                    grouped.computeIfAbsent(new Key(bucket, metric), k -> new Stats()).add(r.getLong(3), r.getLong(4),
                            r.getObject(5, Double.class), r.getObject(6, Double.class), r.getObject(7, Double.class),
                            r.getObject(8, Double.class));
                }
            }
        }
        var out = new ArrayList<List<Object>>();
        for (var e : grouped.entrySet()) {
            var k = e.getKey();
            var s = e.getValue();
            out.add(Arrays.asList(k.period(), k.metric(), s.total, s.valid, s.total - s.valid,
                    s.valid == 0 ? null : s.mean, s.valid == 0 ? null : s.min, s.valid == 0 ? null : s.max, s.sd()));
        }
        return out;
    }

    // ------------------------------------------------------------
    // 内部データ型
    // ------------------------------------------------------------
    /** 日別集計を件数で加重統合する状態。欠測の全件数と有効件数を分けて保持する。 */
    public static final class Stats {
        /** 全件数と有効件数。欠測を除いた件数を別に保持する。 */
        public long total, valid;
        /** 有効値の平均、偏差平方和M2、最小、最大。M2から母標準偏差を再計算する。 */
        public double mean, m2, min, max;

        /**
         * 日別の全件数・有効件数・平均・母標準偏差を加重統合する。有効0件は全件数だけを加算し、不正件数・非有限値・合成時の数値溢れは状態更新前に拒否する。
         */
        public void add(long count, long n, Double avg, Double low, Double high, Double sd) {
            if (count < 0 || n < 0 || n > count)
                throw new IllegalArgumentException("Invalid count");
            long combinedTotal = Math.addExact(total, count);
            if (n == 0) {
                total = combinedTotal;
                return;
            }
            if (avg == null || low == null || high == null || sd == null || !Double.isFinite(avg)
                    || !Double.isFinite(low) || !Double.isFinite(high) || !Double.isFinite(sd) || sd < 0 || low > high)
                throw new IllegalArgumentException("Invalid summary");
            // SQL/Pythonの浮動小数点丸めを考慮し、相対1e-9の許容差を超える不整合だけを拒否する。
            double tolerance = Math.max(1.0, Math.max(Math.abs(low), Math.abs(high))) * 1e-9;
            if (avg < low - tolerance || avg > high + tolerance)
                throw new IllegalArgumentException("Average outside summary range");
            // DBの異常値や合成時のオーバーフローをJSONのInfinity/NaNとして返さない。
            double addedM2 = sd * sd * n;
            if (!Double.isFinite(addedM2))
                throw new IllegalArgumentException("Summary variance overflow");
            if (valid == 0) {
                total = combinedTotal;
                valid = n;
                mean = avg;
                m2 = addedM2;
                min = low;
                max = high;
                return;
            }
            long combined = Math.addExact(valid, n);
            double delta = avg - mean;
            double combinedM2 = m2 + addedM2 + delta * delta * ((double) valid * n / combined);
            double combinedMean = mean + delta * ((double) n / combined);
            if (!Double.isFinite(combinedM2) || !Double.isFinite(combinedMean))
                throw new IllegalArgumentException("Combined summary overflow");
            // 全検査が済んだ後だけ状態を更新し、失敗時に部分集計を残さない。
            total = combinedTotal;
            m2 = combinedM2;
            mean = combinedMean;
            valid = combined;
            min = Math.min(min, low);
            max = Math.max(max, high);
        }

        /**
         * 合成したM2を有効件数で割って母標準偏差を返す。有効件数0は算出不能のNULLとし、正常な0とは区別する。
         */
        public Double sd() {
            return valid == 0 ? null : Math.sqrt(Math.max(0, m2 / valid));
        }
    }

    /** JSTの集計期間と測定項目を組み合わせたキー。異なる項目の統計を混ぜない。 */
    private record Key(String period, String metric) {
    }

}
