package cn.iocoder.yudao.module.karaoke.queue;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 队列状态机：云端镜像与播放盒共用的规则（Python 模拟播放盒有同样实现） */
class QueueReducerTest {

    private long seq;

    private QueueCommand add(String id) {
        return new QueueCommand(UUID.randomUUID().toString(), ++seq, QueueReducer.ADD,
                new QueueEntry(id, "MOCK", "S" + id, "歌" + id, "歌手", 1L, null), null);
    }

    private QueueCommand op(String type, String entryId) {
        return new QueueCommand(UUID.randomUUID().toString(), ++seq, type, null, entryId);
    }

    private static List<String> ids(QueueState s) {
        List<String> r = new ArrayList<>();
        if (s.getNowPlaying() != null) {
            r.add(s.getNowPlaying().getEntryId());
        }
        s.getItems().forEach(e -> r.add(e.getEntryId()));
        return r;
    }

    private QueueState run(QueueState s, QueueCommand... cmds) {
        for (QueueCommand c : cmds) {
            s = QueueReducer.apply(s, c);
        }
        return s;
    }

    @Test
    void firstSongStartsPlayingRestQueue() {
        QueueState s = run(new QueueState(), add("a"), add("b"), add("c"));
        assertEquals("a", s.getNowPlaying().getEntryId());
        assertEquals(List.of("a", "b", "c"), ids(s));
    }

    @Test
    void topRemoveNext() {
        QueueState s = run(new QueueState(), add("a"), add("b"), add("c"), add("d"));
        s = run(s, op("TOP", "d"));
        assertEquals(List.of("a", "d", "b", "c"), ids(s));
        s = run(s, op("REMOVE", "b"));
        assertEquals(List.of("a", "d", "c"), ids(s));
        s = run(s, op("PITCH_UP", null), op("NEXT", null));
        assertEquals(List.of("d", "c"), ids(s));
        assertEquals(0, s.getPitch(), "切歌后升降调归零");
        s = run(s, op("NEXT", null), op("NEXT", null));
        assertNull(s.getNowPlaying());
        s = run(s, op("PLAY", null));
        assertNull(s.getNowPlaying(), "空队列播放仍为空");
    }

    @Test
    void replayIsIdempotentAndMissingEntriesAreNoops() {
        QueueCommand a = add("a");
        QueueState s = run(new QueueState(), a, a, add("b"));
        assertEquals(List.of("a", "b"), ids(s), "同一条目重复 ADD 不重复");
        QueueState before = s.copy();
        s = run(s, op("TOP", "zz"), op("REMOVE", "zz"), op("TOP", "a"));
        assertEquals(ids(before), ids(s), "不存在 / 正在播放的条目置顶删除为空操作");
    }

    @Test
    void controlsAndPitchLimit() {
        QueueState s = run(new QueueState(), add("a"), op("PAUSE", null), op("VOCAL_ORIGINAL", null));
        assertTrue(s.isPaused());
        assertEquals(QueueState.VOCAL_ORIGINAL, s.getVocal());
        for (int i = 0; i < 10; i++) {
            s = run(s, op("PITCH_UP", null));
        }
        assertEquals(QueueState.PITCH_LIMIT, s.getPitch());
        s = run(s, op("REPLAY", null), op("VOCAL_ACCOMPANIMENT", null));
        assertFalse(s.isPaused());
        assertEquals(QueueState.VOCAL_ACCOMPANIMENT, s.getVocal());
        assertThrows(IllegalArgumentException.class, () -> QueueReducer.apply(new QueueState(), op("BOGUS", null)));
    }

    @Test
    void applyDoesNotMutateInput() {
        QueueState s = run(new QueueState(), add("a"), add("b"));
        String json = JsonUtils.toJsonString(s);
        QueueReducer.apply(s, op("REMOVE", "b"));
        assertEquals(json, JsonUtils.toJsonString(s));
    }

    @Test
    void mirrorEqualsSnapshotPlusUnackedReplay() {
        // 播放盒执行到 seq=2 回报快照；云端镜像 = 快照 + 重放 seq 3..4，应与全量执行一致
        QueueCommand c1 = add("a"), c2 = add("b"), c3 = add("c"), c4 = op("TOP", "c");
        QueueState full = run(new QueueState(), c1, c2, c3, c4);
        QueueState snapshot = run(new QueueState(), c1, c2);
        QueueState roundTrip = JsonUtils.parseObject(JsonUtils.toJsonString(snapshot), QueueState.class);
        assertEquals(ids(full), ids(run(roundTrip, c3, c4)));
    }

    @Test
    void mediaFieldsRoundTripAndOldJsonStillParses() {
        QueueEntry e = new QueueEntry("e1", "MOCK", "S1", "歌", "歌手", 1L, null, "https://cdn.example.com/s1.mp4", 215);
        QueueEntry back = JsonUtils.parseObject(JsonUtils.toJsonString(e), QueueEntry.class);
        assertEquals(e, back);
        QueueEntry old = JsonUtils.parseObject("{\"entryId\":\"e2\",\"provider\":\"MOCK\",\"songId\":\"S2\"}", QueueEntry.class);
        assertNull(old.getMediaUrl());
        assertNull(old.getDurationSec());
        // 新播放盒回报带额外未知字段也能解析（云端向前兼容）
        QueueState st = JsonUtils.parseObject("{\"nowPlaying\":{\"entryId\":\"e3\",\"durationSec\":200,\"future\":1},"
                + "\"items\":[],\"paused\":false,\"vocal\":\"ACCOMPANIMENT\",\"pitch\":0}", QueueState.class);
        assertEquals(200, st.getNowPlaying().getDurationSec());
    }

}
