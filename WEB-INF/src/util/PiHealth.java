package util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 固定されたサービス・マウントのみを読み取り。sudoや任意コマンド実行は禁止。 */
public final class PiHealth {
    // ------------------------------------------------------------
    // 定数
    // ------------------------------------------------------------
    private static final String HDD = "/media/kakuichi/raspberrypihdd";

    private static final String UUID_PATH = "/dev/disk/by-uuid/d18fb58f-7074-4ba6-aea4-21d3c832d376";

    private static final Map<String, String> MOUNTS = new LinkedHashMap<>();

    private static final List<String> UNITS = List.of("mariadb.service", "tomcat.service",
            "cooling-master-tunnel.service", "cooling-water-collector.service", "cooling-water-mysql-sync.service",
            "cooling-water-alarm.service", "cooling-water-summary.service", "cooling-water-backup.timer",
            "cooling-storage-monitor.timer");

    // ------------------------------------------------------------
    // クラス初期化
    // ------------------------------------------------------------
    static {
        MOUNTS.put(HDD, "/");
        MOUNTS.put("/var/lib/mysql", "/mysql");
        MOUNTS.put("/opt/tomcat/logs", "/logs/tomcat");
        MOUNTS.put("/opt/coolingWaterMonitoring/data", "/coolingWaterMonitoring/sqlite");
    }

    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 共通処理専用のため外部からのインスタンス生成を防ぐ。
     */
    private PiHealth() {
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * 固定のマウントUUIDと固定サービスだけを読取診断する。Windowsや権限不足は確認不可とし、sudo・サービス変更・利用者指定コマンドを実行しない。子プロセスは3秒で打ち切る。
     */
    public static List<Map<String, String>> read() {
        var result = new ArrayList<Map<String, String>>();
        try {
            var lines = Files.readAllLines(Path.of("/proc/self/mountinfo"));
            for (var entry : MOUNTS.entrySet()) {
                String mount = entry.getKey();
                String state = "未マウント", detail = "想定した保存先がありません";
                for (String line : lines) {
                    String[] sides = line.split(" - ", 2);
                    if (sides.length != 2)
                        continue;
                    String[] left = sides[0].split(" "), right = sides[1].split(" ");
                    if (left.length < 6 || right.length < 2 || !left[4].equals(mount))
                        continue;
                    try {
                        boolean ok = left[3].equals(entry.getValue()) && right[0].equals("ext4")
                                && Files.isSameFile(Path.of(right[1]), Path.of(UUID_PATH));
                        state = ok ? "一致" : "不一致";
                        detail = "mount root=" + left[3] + " / " + right[0];
                    } catch (IOException | SecurityException e) {
                        state = "確認不可";
                        detail = "UUID照合不可";
                    }
                    break;
                }
                result.add(row(mount, state, detail));
            }
        } catch (IOException | SecurityException e) {
            for (String mount : MOUNTS.keySet())
                result.add(row(mount, "確認不可", "mountinfo参照不可"));
        }
        Process process = null;
        Map<String, String> states = new HashMap<>();
        try {
            var cmd = new ArrayList<>(List.of("/usr/bin/systemctl", "show", "--no-pager",
                    "--property=Id,LoadState,ActiveState,SubState"));
            cmd.addAll(UNITS);
            process = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (process.waitFor(3, TimeUnit.SECONDS)) {
                String output = new String(process.getInputStream().readNBytes(16384),
                        java.nio.charset.StandardCharsets.UTF_8);
                for (String block : output.split("\\R\\s*\\R")) {
                    var fields = new HashMap<String, String>();
                    for (String line : block.split("\\R")) {
                        int i = line.indexOf('=');
                        if (i > 0)
                            fields.put(line.substring(0, i), line.substring(i + 1));
                    }
                    if (fields.containsKey("Id"))
                        states.put(fields.get("Id"),
                                fields.getOrDefault("LoadState", "unknown") + " / "
                                        + fields.getOrDefault("ActiveState", "unknown") + " / "
                                        + fields.getOrDefault("SubState", "unknown"));
                }
            }
        } catch (IOException | SecurityException e) {
            /* 状態不明として返す */} catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (process != null && process.isAlive())
                process.destroyForcibly();
        }
        for (String unit : UNITS)
            result.add(row(unit, states.getOrDefault(unit, "確認不可"), "systemd参照（稼働品質の保証ではない）"));
        return result;
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * 状態項目・結果・補足を画面用の固定キーへまとめる。測定品質とOS状態を混同しない。
     */
    private static Map<String, String> row(String item, String state, String detail) {
        return Map.of("item", item, "state", state, "detail", detail);
    }

}
