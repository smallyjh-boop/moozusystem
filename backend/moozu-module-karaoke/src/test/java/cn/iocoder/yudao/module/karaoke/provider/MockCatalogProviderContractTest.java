package cn.iocoder.yudao.module.karaoke.provider;

import cn.iocoder.yudao.module.karaoke.provider.mock.MockCatalogProvider;
import cn.iocoder.yudao.module.karaoke.provider.spi.*;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 模拟曲库：通过适配器契约 + 搜索细节（拼音首字母、歌手、语言、罗马音） */
class MockCatalogProviderContractTest extends KaraokeProviderContractTest {

    private static final MockCatalogProvider PROVIDER = new MockCatalogProvider();
    private static final ProviderContext CTX = new ProviderContext(1L, 2L, 3L, ProviderMode.A_PLAYER_BOX, Map.of());

    @Override
    protected KaraokeProvider provider() {
        return PROVIDER;
    }

    @Test
    void catalogHasHundredsOfSongsInThreeLanguages() {
        assertTrue(PROVIDER.size() >= 300, "曲目数 " + PROVIDER.size());
        for (String lang : new String[]{"zh", "en", "th"}) {
            assertTrue(PROVIDER.search(CTX, new SearchQuery("", lang, 1, 50)).total() >= 50, lang);
        }
    }

    @Test
    void searchByPinyinInitialsCaseInsensitive() {
        SearchPage page = PROVIDER.search(CTX, new SearchQuery("YL", null, 1, 50));
        assertTrue(page.total() > 0);
        page.list().forEach(s -> assertTrue(s.initials().startsWith("yl") || s.artistInitials().startsWith("yl")
                || s.title().toLowerCase().contains("yl"), s.toString()));
        SearchPage zh = PROVIDER.search(CTX, new SearchQuery("ylds", "zh", 1, 50));
        zh.list().forEach(s -> assertTrue(s.initials().startsWith("ylds") || s.artistInitials().startsWith("ylds")));
    }

    @Test
    void searchByTitleArtistAndRomanization() {
        SongInfo any = PROVIDER.search(CTX, new SearchQuery("", "zh", 1, 1)).list().getFirst();
        assertTrue(PROVIDER.search(CTX, new SearchQuery(any.title(), null, 1, 50)).list().contains(any));
        assertTrue(PROVIDER.search(CTX, new SearchQuery(any.artist(), null, 1, 50)).total() > 0);
        SearchPage thai = PROVIDER.search(CTX, new SearchQuery("thale", "th", 1, 10));
        assertTrue(thai.total() > 0, "泰文按罗马音搜索");
        thai.list().forEach(s -> assertEquals("th", s.language()));
        SearchPage en = PROVIDER.search(CTX, new SearchQuery("midnight", "en", 1, 10));
        en.list().forEach(s -> assertTrue(s.title().toLowerCase().contains("midnight") || s.initials().startsWith("midnight")));
    }

    @Test
    void mockGivesDurationButNoMediaUrl() {
        SongInfo any = PROVIDER.search(CTX, new SearchQuery("", null, 1, 1)).list().getFirst();
        assertTrue(any.durationSec() > 0, "模拟曲库给出时长");
        assertNull(PROVIDER.mediaUrl(CTX, any), "模拟曲库没有真实媒体");
    }

    @Test
    void noMatchReturnsEmpty() {
        assertEquals(0, PROVIDER.search(CTX, new SearchQuery("zzzzzzzz", null, 1, 10)).total());
    }

}
