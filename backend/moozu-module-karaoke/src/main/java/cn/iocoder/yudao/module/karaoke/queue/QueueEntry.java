package cn.iocoder.yudao.module.karaoke.queue;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 已点队列中的一首（一次点唱）。entryId 由云端分配（字符串，避免前端 / 播放盒的长整数精度问题），
 * 同一首歌点两次是两个 entry；置顶、删除、打分都按 entryId。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class QueueEntry {
    private String entryId;
    private String provider;
    private String songId;
    private String title;
    private String artist;
    /** 点歌的员工 / 顾客（后台用户编号；扫码顾客令牌做好后改为顾客身份） */
    private Long requestedBy;
    /** 会员（可空） */
    private Long memberId;
    /**
     * 曲目媒体地址（可空，由曲库适配器 {@code KaraokeProvider#mediaUrl} 提供）：播放盒优先用它，
     * 没有再用本机设置的地址模板，再没有就显示占位画面。老播放盒忽略此字段。
     */
    private String mediaUrl;
    /** 曲目时长（秒，可空）：占位播放按它计时；老播放盒忽略此字段 */
    private Integer durationSec;

    public QueueEntry(String entryId, String provider, String songId, String title, String artist,
                      Long requestedBy, Long memberId) {
        this(entryId, provider, songId, title, artist, requestedBy, memberId, null, null);
    }
}
