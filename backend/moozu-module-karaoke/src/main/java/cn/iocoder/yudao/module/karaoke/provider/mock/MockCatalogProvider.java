package cn.iocoder.yudao.module.karaoke.provider.mock;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.karaoke.provider.spi.*;
import lombok.Data;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.SONG_NOT_FOUND;

/**
 * 模拟曲库（A 模式）：内置约 500 首虚构的中 / 英 / 泰文曲目（资源文件 karaoke/mock-catalog.json），
 * 支持按歌名、歌手、拼音首字母（外文为单词首字母，泰文按罗马音）搜索，按热度降序。
 *
 * 用于开发、测试和演示；对接真实曲库（全民K歌 IOT、KaraFun）前，前端和播放盒都按它联调。
 */
@Component
public class MockCatalogProvider extends AbstractKaraokeProvider {

    public static final String CODE = "MOCK";
    static final String RESOURCE = "karaoke/mock-catalog.json";

    private static final Set<Capability> CAPABILITIES = Collections.unmodifiableSet(EnumSet.of(
            Capability.SEARCH, Capability.SONG_DETAIL, Capability.PLAY, Capability.PAUSE, Capability.NEXT,
            Capability.REPLAY, Capability.ACCOMPANIMENT, Capability.PITCH, Capability.QUEUE_ADD,
            Capability.QUEUE_TOP, Capability.QUEUE_REMOVE, Capability.SCORE));

    @Data
    static class CatalogFile {
        private String catalog;
        private int version;
        private List<Row> songs;
    }

    @Data
    static class Row {
        private String songId;
        private String title;
        private String artist;
        private String language;
        private String initials;
        private String artistInitials;
        private String romanization;
        private long hot;
        private int durationSec;
        private boolean hasAccompaniment;
        private boolean scoreable;
    }

    private final List<Row> rows;
    private final Map<String, Row> byId = new HashMap<>();

    public MockCatalogProvider() {
        CatalogFile file;
        try (InputStream in = MockCatalogProvider.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("找不到模拟曲库资源 " + RESOURCE);
            }
            file = JsonUtils.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8), CatalogFile.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Row> sorted = new ArrayList<>(file.getSongs());
        sorted.sort(Comparator.comparingLong(Row::getHot).reversed().thenComparing(Row::getSongId));
        this.rows = List.copyOf(sorted);
        rows.forEach(r -> byId.put(r.getSongId(), r));
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String displayName() {
        return "模拟曲库";
    }

    @Override
    public Set<ProviderMode> modes() {
        return EnumSet.of(ProviderMode.A_PLAYER_BOX);
    }

    @Override
    public Set<Capability> capabilities() {
        return CAPABILITIES;
    }

    public int size() {
        return rows.size();
    }

    @Override
    public SearchPage search(ProviderContext ctx, SearchQuery query) {
        require(Capability.SEARCH);
        String kw = StrUtil.trimToEmpty(query.keyword()).toLowerCase(Locale.ROOT);
        String compactKw = kw.replace(" ", "");
        List<Row> matched = rows.stream()
                .filter(r -> StrUtil.isBlank(query.language()) || query.language().equalsIgnoreCase(r.getLanguage()))
                .filter(r -> kw.isEmpty() || matches(r, kw, compactKw))
                .toList();
        int from = Math.min(matched.size(), (query.pageNo() - 1) * query.pageSize());
        int to = Math.min(matched.size(), from + query.pageSize());
        return new SearchPage(matched.size(), matched.subList(from, to).stream().map(this::toSong).toList());
    }

    private static boolean matches(Row r, String kw, String compactKw) {
        return r.getTitle().toLowerCase(Locale.ROOT).contains(kw)
                || r.getArtist().toLowerCase(Locale.ROOT).contains(kw)
                || r.getInitials().startsWith(compactKw)
                || r.getArtistInitials().startsWith(compactKw)
                || (r.getRomanization() != null && r.getRomanization().contains(kw));
    }

    @Override
    public SongInfo songDetail(ProviderContext ctx, String songId) {
        require(Capability.SONG_DETAIL);
        Row row = songId == null ? null : byId.get(songId);
        if (row == null) {
            throw exception(SONG_NOT_FOUND, songId);
        }
        return toSong(row);
    }

    @Override
    public Delivery playbackControl(ProviderContext ctx, PlaybackAction action) {
        require(action.capability);
        return Delivery.PLAYER_BOX;
    }

    @Override
    public Delivery queueOperation(ProviderContext ctx, QueueOperation operation, String songId) {
        require(operation.capability);
        if (operation == QueueOperation.ADD) {
            songDetail(ctx, songId);
        }
        return Delivery.PLAYER_BOX;
    }

    @Override
    public int reportScore(ProviderContext ctx, ScoreReport report) {
        require(Capability.SCORE);
        return normalizeScore(report.rawScore());
    }

    private SongInfo toSong(Row r) {
        return new SongInfo(CODE, r.getSongId(), r.getTitle(), r.getArtist(), r.getLanguage(), r.getInitials(),
                r.getArtistInitials(), r.getHot(), r.getDurationSec(), r.isHasAccompaniment(), r.isScoreable());
    }

}
