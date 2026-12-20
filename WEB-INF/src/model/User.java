package model;

import java.io.Serializable;

/**
 * 共通ユーザーマスタの認証結果をセッションへ保持するモデル。PINは保持しない。
 * 
 * @param id         user_master.users.id（内部ID）
 * @param userid     user_master.users.userid（担当者選択用ID）
 * @param name       認証後の画面表示に使う氏名
 * @param department 共通マスタの所属。認証前の担当者一覧では公開しない。
 * @param role       authorityに対応する作業者・承認者・管理者のいずれか
 */
public record User(int id, String userid, String name, String department, String role) implements Serializable {
    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * JSPのEL参照用に共通マスタの内部IDを返す。
     */
    public int getId() {
        return id;
    }

    /**
     * JSPのEL参照用にログイン選択に使う共通ユーザーIDを返す。
     */
    public String getUserid() {
        return userid;
    }

    /**
     * JSPの表示用氏名を返す。表示先でHTMLエスケープを行う。
     */
    public String getName() {
        return name;
    }

    /**
     * 共通マスタの所属を返す。認証前の担当者一覧には公開しない。
     */
    public String getDepartment() {
        return department;
    }

    /**
     * 既存JSPとの互換用に、authority名で権限を返す。権限の正当性はDAO側で確認済みとする。
     */
    public String getAuthority() {
        return role;
    }

}
