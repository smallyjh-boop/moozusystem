package cn.iocoder.yudao.module.karaoke.queue;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 发给播放盒的一条指令。commandId 是指令 ID（UUID）：未确认时带同一 ID 重发，播放盒按 ID 幂等；
 * seq 是该会话队列的递增序号，播放盒按 seq 顺序执行、回报"已执行到的 seq"作为确认。
 *
 * @param type ADD / TOP / REMOVE，或播放控制 PLAY / PAUSE / NEXT / REPLAY / VOCAL_ORIGINAL / VOCAL_ACCOMPANIMENT / PITCH_UP / PITCH_DOWN
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class QueueCommand {
    private String commandId;
    private long seq;
    private String type;
    /** ADD 时为新条目 */
    private QueueEntry entry;
    /** TOP / REMOVE 时为目标条目 */
    private String entryId;
}
