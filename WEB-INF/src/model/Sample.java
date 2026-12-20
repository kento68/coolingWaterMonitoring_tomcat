package model;

import java.time.Instant;

/**
 * measurement_dataの1行を監視・履歴・帳票へ受け渡す測定モデル。
 * 
 * @param id            DB上の測定ID。ブラウザの整数精度を超える値も保持するため文字列とする。
 * @param source        収集元ID（source_id）
 * @param sampleId      収集側の採番ID（source_sample_id）。転送の重複を識別する。
 * @param time          収集時刻（collected_at_utc）。表示時だけJSTへ変換する。
 * @param values        圧力・センサ温度・配管表面温度・流量の順。NULLは欠測、0は実数0。
 * @param communication 収集時の通信正常フラグ。現在のPLC応答を保証しない。
 * @param quality       valuesと同じ順の品質。VALID以外を正常判定へ混ぜない。
 * @param detail        収集時の診断原文。HTMLとして解釈せず画面で安全に表示する。
 */
public record Sample(String id, String source, String sampleId, Instant time, Double[] values, boolean communication,
        String[] quality, String detail) {
}
