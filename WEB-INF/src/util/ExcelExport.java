package util;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 依存追加を避け、測定履歴だけの単純なOOXML帳票を作成する。文字列は数式にしない。 */
public final class ExcelExport {
    // ------------------------------------------------------------
    // コンストラクタ
    // ------------------------------------------------------------
    /**
     * 共通処理専用のため外部からのインスタンス生成を防ぐ。
     */
    private ExcelExport() {
    }

    // ------------------------------------------------------------
    // 公開メソッド
    // ------------------------------------------------------------
    /**
     * 出力先、列見出し、最大10,000行の取得済み測定値を受け取る。
     *
     * 補足：取得済みデータからオフラインで開けるXLSXを生成する。固定のシート名だけを許可し、文字列を式ではなくinlineStrで書く。出力ストリームは処理終了時に閉じる。
     */
    public static void write(OutputStream output, String[] headers, List<List<Object>> rows) throws IOException {
        write(output, headers, rows, "測定履歴_JST");
    }

    /**
     * 取得済みデータからオフラインで開けるXLSXを生成する。固定のシート名だけを許可し、文字列を式ではなくinlineStrで書く。出力ストリームは処理終了時に閉じる。
     */
    public static void write(OutputStream output, String[] headers, List<List<Object>> rows, String sheetName)
            throws IOException {
        if (!Set.of("測定履歴_JST", "測定集計_JST").contains(sheetName))
            throw new IllegalArgumentException();
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            entry(zip, "[Content_Types].xml",
                    "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/></Types>");
            entry(zip, "_rels/.rels",
                    "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
            entry(zip, "xl/workbook.xml",
                    "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\""
                            + sheetName + "\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            entry(zip, "xl/_rels/workbook.xml.rels",
                    "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
            StringBuilder sheet = new StringBuilder(
                    "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>");
            appendRow(sheet, new ArrayList<Object>(Arrays.asList(headers)));
            for (var row : rows)
                appendRow(sheet, row);
            sheet.append("</sheetData></worksheet>");
            entry(zip, "xl/worksheets/sheet1.xml", sheet.toString());
        }
    }

    // ------------------------------------------------------------
    // 内部処理
    // ------------------------------------------------------------
    /**
     * XLSXを構成する固定名のXMLファイルをZIPへ格納し、エントリを閉じる。利用者入力をZIP内パスへ使わない。
     */
    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    /**
     * 有限な数値だけを数値セルへ、それ以外はエスケープ済み文字列セルへ書く。NULLは空セル相当とし、XMLで許可されない制御文字を除く。
     */
    private static void appendRow(StringBuilder sheet, List<Object> row) {
        sheet.append("<row>");
        for (Object v : row) {
            if (v instanceof Number && Double.isFinite(((Number) v).doubleValue()))
                sheet.append("<c><v>").append(v).append("</v></c>");
            else
                sheet.append("<c t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        .append(Inputs.html(v).replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", ""))
                        .append("</t></is></c>");
        }
        sheet.append("</row>");
    }

}
