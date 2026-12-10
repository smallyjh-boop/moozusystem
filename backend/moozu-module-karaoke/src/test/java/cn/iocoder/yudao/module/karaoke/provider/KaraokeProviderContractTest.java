package cn.iocoder.yudao.module.karaoke.provider;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.karaoke.provider.spi.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.*;

import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 适配器契约测试：任何 {@link KaraokeProvider} 实现都要写一个子类跑通这一组测试。
 * 接新曲库 / 点歌机时，先让这组测试对新适配器通过（未实现的能力也必须"明确报错"）。
 */
public abstract class KaraokeProviderContractTest {

    protected abstract KaraokeProvider provider();

    /** 调用上下文；需要配置的适配器（如跳转）覆盖 */
    protected ProviderContext context() {
        KaraokeProvider p = provider();
        ProviderMode mode = p.modes().stream().sorted().findFirst().orElseThrow();
        return new ProviderContext(1L, 2L, 3L, mode, Map.of());
    }

    private boolean has(Capability c) {
        return provider().capabilities().contains(c);
    }

    @Test
    void declaresIdentityAndModes() {
        KaraokeProvider p = provider();
        assertNotNull(p.code());
        assertTrue(p.code().matches("[A-Z][A-Z0-9_]{1,31}"), "code 必须是大写字母数字下划线（存进包房绑定）：" + p.code());
        assertFalse(p.displayName() == null || p.displayName().isBlank(), "缺少显示名");
        assertFalse(p.modes().isEmpty(), "至少支持一种点歌方式");
        if (has(Capability.REDIRECT)) {
            assertTrue(p.modes().contains(ProviderMode.C_REDIRECT), "有跳转能力的适配器必须支持 C 模式");
        }
        if (p.modes().equals(EnumSet.of(ProviderMode.C_REDIRECT))) {
            assertFalse(has(Capability.QUEUE_ADD), "纯跳转模式不接管队列");
        }
    }

    @Test
    void undeclaredCapabilitiesFailExplicitly() {
        List<String> silent = new ArrayList<>();
        for (Capability c : Capability.values()) {
            if (has(c)) {
                continue;
            }
            for (Executable call : invocations(c)) {
                ServiceException e = assertThrows(ServiceException.class, call, "未声明的能力必须报错：" + c);
                if (e.getCode() != PROVIDER_UNSUPPORTED.getCode() && e.getCode() != PROVIDER_NOT_IMPLEMENTED.getCode()) {
                    silent.add(c + " 返回了非能力类错误码 " + e.getCode());
                }
            }
        }
        assertTrue(silent.isEmpty(), String.join("\n", silent));
    }

    @Test
    void searchPagesAndOrdersByHot() {
        assumeTrue(has(Capability.SEARCH));
        SearchPage first = provider().search(context(), new SearchQuery("", null, 1, 10));
        assertTrue(first.total() >= first.list().size());
        assertTrue(first.list().size() <= 10);
        assertFalse(first.list().isEmpty(), "空关键字应返回热门歌曲");
        List<Long> hots = first.list().stream().map(SongInfo::hot).toList();
        List<Long> sorted = new ArrayList<>(hots);
        sorted.sort(Comparator.reverseOrder());
        assertEquals(sorted, hots, "按热度降序");
        first.list().forEach(s -> {
            assertEquals(provider().code(), s.provider());
            assertFalse(s.songId().isBlank());
            assertFalse(s.title().isBlank());
        });
        if (first.total() > 10) {
            SearchPage second = provider().search(context(), new SearchQuery("", null, 2, 10));
            Set<String> ids = new HashSet<>();
            first.list().forEach(s -> ids.add(s.songId()));
            second.list().forEach(s -> assertFalse(ids.contains(s.songId()), "翻页不重复"));
        }
        SearchPage huge = provider().search(context(), new SearchQuery("", null, 1, 10_000));
        assertTrue(huge.list().size() <= SearchQuery.MAX_PAGE_SIZE, "每页上限");
    }

    @Test
    void songDetailMatchesSearchAndUnknownFails() {
        assumeTrue(has(Capability.SONG_DETAIL) && has(Capability.SEARCH));
        SongInfo s = provider().search(context(), new SearchQuery("", null, 1, 1)).list().getFirst();
        assertEquals(s, provider().songDetail(context(), s.songId()));
        ServiceException e = assertThrows(ServiceException.class,
                () -> provider().songDetail(context(), "__no_such_song__"));
        assertEquals(SONG_NOT_FOUND.getCode(), e.getCode());
    }

    @Test
    void declaredControlsAndQueueOpsReturnDelivery() {
        ProviderContext ctx = context();
        Delivery expected = ctx.mode() == ProviderMode.B_VENDOR_ADAPTER ? Delivery.VENDOR : Delivery.PLAYER_BOX;
        for (PlaybackAction a : PlaybackAction.values()) {
            if (has(a.capability)) {
                assertEquals(expected, provider().playbackControl(ctx, a), a.name());
            }
        }
        for (QueueOperation op : QueueOperation.values()) {
            if (has(op.capability)) {
                assertEquals(expected, provider().queueOperation(ctx, op, op == QueueOperation.ADD ? anySongId() : null),
                        op.name());
            }
        }
        if (has(Capability.QUEUE_ADD) && has(Capability.SONG_DETAIL)) {
            ServiceException e = assertThrows(ServiceException.class,
                    () -> provider().queueOperation(ctx, QueueOperation.ADD, "__no_such_song__"));
            assertEquals(SONG_NOT_FOUND.getCode(), e.getCode(), "加不存在的歌必须报错");
        }
    }

    @Test
    void scoreNormalizedTo0To100() {
        assumeTrue(has(Capability.SCORE));
        ProviderContext ctx = context();
        for (double raw : new double[]{0, 59.5, 100}) {
            int score = provider().reportScore(ctx, new ScoreReport("e1", anySongId(), raw));
            assertTrue(score >= 0 && score <= 100, "换算后 0–100：" + score);
        }
        for (double raw : new double[]{-1, 100.5, Double.NaN}) {
            ServiceException e = assertThrows(ServiceException.class,
                    () -> provider().reportScore(ctx, new ScoreReport("e1", anySongId(), raw)));
            assertEquals(SCORE_INVALID.getCode(), e.getCode());
        }
    }

    @Test
    void redirectReturnsHttpsLink() {
        assumeTrue(has(Capability.REDIRECT));
        RedirectInfo info = provider().redirect(context());
        assertEquals(provider().code(), info.provider());
        assertTrue(info.url().startsWith("https://"), info.url());
        assertFalse(info.qrContent() == null || info.qrContent().isBlank());
    }

    @Test
    void mediaUrlIsOptionalAndHttp() {
        // 可选能力：没有返回 null；有则必须是 http(s) 地址；不得抛异常
        SongInfo song = has(Capability.SEARCH) && has(Capability.SONG_DETAIL)
                ? provider().search(context(), new SearchQuery("", null, 1, 1)).list().getFirst()
                : new SongInfo(provider().code(), "S1", "歌", "歌手", "zh", "g", "gs", 1, 200, true, true);
        String url = assertDoesNotThrow(() -> provider().mediaUrl(context(), song));
        assertTrue(url == null || url.startsWith("http://") || url.startsWith("https://"), String.valueOf(url));
        if (has(Capability.SONG_DETAIL)) {
            assertTrue(song.durationSec() >= 0, "时长不能为负");
        }
    }

    private String anySongId() {
        if (has(Capability.SEARCH)) {
            return provider().search(context(), new SearchQuery("", null, 1, 1)).list().getFirst().songId();
        }
        return "S1";
    }

    private List<Executable> invocations(Capability c) {
        KaraokeProvider p = provider();
        ProviderContext ctx = context();
        List<Executable> calls = new ArrayList<>();
        switch (c) {
            case SEARCH -> calls.add(() -> p.search(ctx, new SearchQuery("a", null, 1, 10)));
            case SONG_DETAIL -> calls.add(() -> p.songDetail(ctx, "S1"));
            case SCORE -> calls.add(() -> p.reportScore(ctx, new ScoreReport("e1", "S1", 80)));
            case REDIRECT -> calls.add(() -> p.redirect(ctx));
            case QUEUE_ADD -> calls.add(() -> p.queueOperation(ctx, QueueOperation.ADD, "S1"));
            case QUEUE_TOP -> calls.add(() -> p.queueOperation(ctx, QueueOperation.TOP, null));
            case QUEUE_REMOVE -> calls.add(() -> p.queueOperation(ctx, QueueOperation.REMOVE, null));
            default -> {
                for (PlaybackAction a : PlaybackAction.values()) {
                    if (a.capability == c) {
                        calls.add(() -> p.playbackControl(ctx, a));
                    }
                }
            }
        }
        assertFalse(calls.isEmpty(), "契约测试没覆盖能力 " + c);
        return calls;
    }

}
