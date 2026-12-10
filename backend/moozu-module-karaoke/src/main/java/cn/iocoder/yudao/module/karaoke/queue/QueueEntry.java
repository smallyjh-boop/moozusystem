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
}
