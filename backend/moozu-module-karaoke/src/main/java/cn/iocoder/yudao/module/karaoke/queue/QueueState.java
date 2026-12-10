package cn.iocoder.yudao.module.karaoke.queue;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 包房播放状态 + 已点队列（播放盒与云端镜像用同一结构，JSON 存在 moozu_karaoke_queue）。
 */
@Data
public class QueueState {

    public static final String VOCAL_ORIGINAL = "ORIGINAL";
    public static final String VOCAL_ACCOMPANIMENT = "ACCOMPANIMENT";
    public static final int PITCH_LIMIT = 5;

    /** 正在播放（可空） */
    private QueueEntry nowPlaying;
    /** 待播队列（第 0 个为下一首） */
    private List<QueueEntry> items = new ArrayList<>();
    private boolean paused;
    /** ORIGINAL 原唱 / ACCOMPANIMENT 伴唱 */
    private String vocal = VOCAL_ACCOMPANIMENT;
    /** 升降调，-5 ~ +5 */
    private int pitch;

    public QueueState copy() {
        QueueState s = new QueueState();
        s.nowPlaying = nowPlaying;
        s.items = new ArrayList<>(items == null ? List.of() : items);
        s.paused = paused;
        s.vocal = vocal;
        s.pitch = pitch;
        return s;
    }

    public boolean containsEntry(String entryId) {
        return items.stream().anyMatch(e -> e.getEntryId().equals(entryId))
                || (nowPlaying != null && nowPlaying.getEntryId().equals(entryId));
    }

    public boolean isQueued(String entryId) {
        return items.stream().anyMatch(e -> e.getEntryId().equals(entryId));
    }

}
