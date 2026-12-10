package cn.iocoder.yudao.module.karaoke.provider.spi;

/**
 * 歌曲（各点歌源统一后的字段）。
 *
 * @param songId           点歌源内的歌曲编号（同一点歌源内唯一；跨点歌源要连同 provider 一起看）
 * @param language         zh / en / th …
 * @param initials         歌名拼音首字母（中文）或单词首字母（外文），小写
 * @param hot              热度（点歌源自己的口径，只用于排序）
 * @param hasAccompaniment 是否有伴唱音轨
 * @param scoreable        是否支持打分
 */
public record SongInfo(String provider, String songId, String title, String artist, String language,
                       String initials, String artistInitials, long hot, int durationSec,
                       boolean hasAccompaniment, boolean scoreable) {
}
