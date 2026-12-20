package dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import util.AppConfig;

/** 設備・品番共通ﾏｽﾀ。既存ﾃｰﾌﾞﾙへの更新は行わない。 */
public final class MasterDAO {
    // ------------------------------------------------------------
    // 処理で共有するフィールド
    // ------------------------------------------------------------
    private final AppConfig config;

    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 接続設定を保持する。
     */
    public MasterDAO(AppConfig config) {
        this.config = config;
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * 既存の設備・品番マスタを参照専用で取得する。
     *
     * 補足：設備・品番の既存共通マスタを別接続で参照する。各一覧は10000件までとし、上限超過を完全な一覧として表示しない。
     */
    public Map<String, List<Map<String, String>>> findAll() throws SQLException {
        try (Connection machines = config.machines(); Connection parts = config.parts()) {
            Map<String, List<Map<String, String>>> result = new LinkedHashMap<>();
            result.put("machines", find(machines,
                    "SELECT id,factory,category,machine_code,asplas_machine_code,manufacturer,machine_name,model,clamping_force_ton FROM factory_molding_specs.machines ORDER BY factory,category,machine_code LIMIT 10001"));
            result.put("parts", find(parts,
                    "SELECT id,factory,category,partnumber,productname,cycle,cavity_count FROM factory_part_master.parts ORDER BY factory,category,partnumber LIMIT 10001"));
            return result;
        }
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * マスタ検索結果を列名と値の組で返し、取得件数を制限する。
     *
     * 補足：指定された固定SELECTだけを実行し、列名をキーとする一覧を返す。利用者入力をSQL文へ連結しない。
     */
    private List<Map<String, String>> find(Connection con, String sql) throws SQLException {
        List<Map<String, String>> rows = new ArrayList<>();
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setQueryTimeout(8);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                while (rs.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++)
                        row.put(meta.getColumnLabel(i), rs.getString(i));
                    rows.add(row);
                    if (rows.size() > 10000)
                        throw new SQLException("Master limit exceeded");
                }
            }
        }
        return rows;
    }

}
