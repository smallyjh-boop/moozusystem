package cn.iocoder.yudao.module.karaoke.provider.spi;

import java.util.List;

/** 搜索结果（一页） */
public record SearchPage(long total, List<SongInfo> list) {
}
