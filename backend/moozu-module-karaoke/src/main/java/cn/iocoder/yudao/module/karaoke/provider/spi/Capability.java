package cn.iocoder.yudao.module.karaoke.provider.spi;

/**
 * 点歌源能力。适配器用 {@link KaraokeProvider#capabilities} 声明，未声明的能力调用时返回明确错误（PROVIDER_UNSUPPORTED）。
 */
public enum Capability {
    SEARCH,
    SONG_DETAIL,
    PLAY,
    PAUSE,
    NEXT,
    REPLAY,
    /** 原唱 / 伴唱切换 */
    ACCOMPANIMENT,
    /** 升降调 */
    PITCH,
    QUEUE_ADD,
    QUEUE_TOP,
    QUEUE_REMOVE,
    /** 打分回传 */
    SCORE,
    /** 跳转原厂点歌（C 模式） */
    REDIRECT
}
