package util;

/** form・検索条件の正規化。SQLの値は別途PreparedStatementへ渡す。 */
public final class Inputs {
    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 共通処理専用のため外部からのインスタンス生成を防ぐ。
     */
    private Inputs() {
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    // ------------------------------------------------------------
    // 処理概要：form入力値を利用前に正規化する
    // 目的 ：表記ゆれ、登録ｴﾗｰ、画面表示不具合を防止する
    // 処理内容：全角ASCII・空白変換、trim、不正文字ﾁｪｯｸ
    // ------------------------------------------------------------
    /**
     * 登録・検索前に全角ASCIIと空白を半角へ変換し、前後/連続空白を整理する。NULLは空文字、不正文字・制御文字・長さ超過は例外として登録を止める。
     */
    public static String normalize(String raw) {
        return normalize(raw, 256);
    }

    /**
     * 備考等の既存桁数を維持しつつ、項目ごとの上限で入力を制限する。
     *
     * 補足：登録・検索前に全角ASCIIと空白を半角へ変換し、前後/連続空白を整理する。NULLは空文字、不正文字・制御文字・長さ超過は例外として登録を止める。
     */
    public static String normalize(String raw, int maxLength) {
        if (raw == null)
            return "";
        if (maxLength < 1 || maxLength > 4096 || raw.length() > maxLength)
            throw new IllegalArgumentException("入力が長すぎます。");
        StringBuilder out = new StringBuilder();
        for (char c : raw.toCharArray()) {
            // ExcelやWebから貼り付けたNBSP等も含め、文字間の空白は半角スペースへ統一する。
            if (Character.getType(c) == Character.SPACE_SEPARATOR)
                c = ' ';
            else if (c >= '\uff01' && c <= '\uff5e')
                c -= 0xfee0;
            if (Character.isISOControl(c) || Character.isSurrogate(c) || Character.getType(c) == Character.FORMAT
                    || Character.getType(c) == Character.LINE_SEPARATOR
                    || Character.getType(c) == Character.PARAGRAPH_SEPARATOR || "<>\"'`\\;&|".indexOf(c) >= 0)
                throw new IllegalArgumentException("使用できない文字が含まれています。");
            out.append(c);
        }
        return out.toString().trim().replaceAll(" +", " ");
    }

    /**
     * JSP表示時は入力制限とは別にHTML文脈でｴｽｹｰﾌﾟする。
     *
     * 補足：JSPのHTML本文・属性で使う表示文字列をエスケープする。入力検査の有無にかかわらず表示時にも保護し、NULLは空文字にする。
     */
    public static String html(Object raw) {
        return raw == null ? ""
                : raw.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
                        .replace("'", "&#39;");
    }

}
