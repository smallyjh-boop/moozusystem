package cn.iocoder.yudao.module.karaoke.queue;

import java.util.Iterator;

/**
 * 队列状态机（纯函数）：云端镜像和播放盒用同一套规则执行指令，
 * 云端镜像 = 播放盒最近回报的快照 + 依次重放尚未确认（seq 大于回报 seq）的指令。
 *
 * 对不存在的条目做置顶 / 删除是空操作（播放盒那边可能已经唱完或删掉了），保证重放不报错。
 * 模拟播放盒（backend/scripts/e2e/karaoke_player_box.py）里有同样的实现，改这里要同步改那边。
 */
public final class QueueReducer {

    public static final String ADD = "ADD";
    public static final String TOP = "TOP";
    public static final String REMOVE = "REMOVE";

    private QueueReducer() {
    }

    public static QueueState apply(QueueState state, QueueCommand cmd) {
        QueueState s = state.copy();
        switch (cmd.getType()) {
            case ADD -> {
                if (cmd.getEntry() != null && !s.containsEntry(cmd.getEntry().getEntryId())) {
                    s.getItems().add(cmd.getEntry());
                    if (s.getNowPlaying() == null && s.getItems().size() == 1) {
                        // 空房间点第一首直接开唱
                        s.setNowPlaying(s.getItems().removeFirst());
                        s.setPaused(false);
                    }
                }
            }
            case TOP -> {
                QueueEntry found = take(s, cmd.getEntryId());
                if (found != null) {
                    s.getItems().addFirst(found);
                }
            }
            case REMOVE -> take(s, cmd.getEntryId());
            case "NEXT" -> next(s);
            case "PLAY" -> {
                if (s.getNowPlaying() == null) {
                    next(s);
                }
                s.setPaused(false);
            }
            case "PAUSE" -> s.setPaused(s.getNowPlaying() != null);
            case "REPLAY" -> s.setPaused(false);
            case "VOCAL_ORIGINAL" -> s.setVocal(QueueState.VOCAL_ORIGINAL);
            case "VOCAL_ACCOMPANIMENT" -> s.setVocal(QueueState.VOCAL_ACCOMPANIMENT);
            case "PITCH_UP" -> s.setPitch(Math.min(QueueState.PITCH_LIMIT, s.getPitch() + 1));
            case "PITCH_DOWN" -> s.setPitch(Math.max(-QueueState.PITCH_LIMIT, s.getPitch() - 1));
            default -> throw new IllegalArgumentException("未知指令类型：" + cmd.getType());
        }
        return s;
    }

    /** 切歌：下一首开唱，升降调归零；队列空则停止 */
    private static void next(QueueState s) {
        s.setNowPlaying(s.getItems().isEmpty() ? null : s.getItems().removeFirst());
        s.setPaused(false);
        s.setPitch(0);
    }

    private static QueueEntry take(QueueState s, String entryId) {
        for (Iterator<QueueEntry> it = s.getItems().iterator(); it.hasNext(); ) {
            QueueEntry e = it.next();
            if (e.getEntryId().equals(entryId)) {
                it.remove();
                return e;
            }
        }
        return null;
    }

}
