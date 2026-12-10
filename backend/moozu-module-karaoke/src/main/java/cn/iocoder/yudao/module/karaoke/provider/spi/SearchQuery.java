package cn.iocoder.yudao.module.karaoke.provider.spi;

/**
 * 搜索条件：keyword 同时匹配歌名、歌手、拼音首字母（大小写不敏感）；language 为空表示不限。
 */
public record SearchQuery(String keyword, String language, int pageNo, int pageSize) {

    public static final int MAX_PAGE_SIZE = 50;

    public SearchQuery {
        pageNo = Math.max(1, pageNo);
        pageSize = Math.min(MAX_PAGE_SIZE, Math.max(1, pageSize));
    }

}
