package cn.iocoder.yudao.module.karaoke.provider.spi;

/**
 * 打分回传。
 *
 * @param entryId  已点队列条目编号（云端分配，一次点唱一个）
 * @param rawScore 播放盒 / 原厂给出的原始分（各家口径不同，由适配器换算成 0–100）
 */
public record ScoreReport(String entryId, String songId, double rawScore) {
}
