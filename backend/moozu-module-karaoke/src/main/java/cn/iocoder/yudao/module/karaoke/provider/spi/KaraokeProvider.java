package cn.iocoder.yudao.module.karaoke.provider.spi;

import java.util.Set;

/**
 * 曲库 / 点歌机适配器 SPI。
 *
 * <p>这是我们自己按供应商写的适配器（进程内 Spring Bean），不是租户插件：每接一家曲库或点歌机，只新写一个实现。
 * 实现类注册为 Spring Bean 后由 {@code KaraokeProviderRegistry} 按 {@link #code()} 发现；包房绑定里存 code + mode。
 *
 * <p>约定（{@code KaraokeProviderContractTest} 对每个实现都要跑一遍）：
 * <ul>
 *     <li>{@link #capabilities()} 未声明的能力，对应方法必须抛 PROVIDER_UNSUPPORTED（或 NOT_IMPLEMENTED），不能静默成功</li>
 *     <li>搜索结果每页不超过 pageSize，按热度降序；songDetail 对搜索结果里的 songId 必须能查到；查不到抛 SONG_NOT_FOUND</li>
 *     <li>playbackControl / queueOperation 只做能力校验和（B 模式下）转发原厂，队列镜像、指令重发由云端统一处理</li>
 *     <li>reportScore 把各家口径换算成 0–100 的整数；非法分数抛 SCORE_INVALID</li>
 *     <li>不得持有门店状态（同一实例服务所有门店），门店差异放在 {@link ProviderContext#config()}</li>
 * </ul>
 */
public interface KaraokeProvider {

    /** 点歌源编码（全局唯一，存进包房绑定），如 MOCK、REDIRECT、QMKG_IOT、KARAFUN、SHIYI_KMI */
    String code();

    /** 显示名 */
    String displayName();

    /** 支持的点歌方式 */
    Set<ProviderMode> modes();

    /** 已实现的能力 */
    Set<Capability> capabilities();

    /** 搜索（歌名 / 歌手 / 拼音首字母） */
    SearchPage search(ProviderContext ctx, SearchQuery query);

    /** 歌曲详情 */
    SongInfo songDetail(ProviderContext ctx, String songId);

    /** 播放控制：播放、暂停、切歌、重唱、原唱/伴唱、升降调 */
    Delivery playbackControl(ProviderContext ctx, PlaybackAction action);

    /** 已点队列操作：加歌、置顶、删除（songId 只有加歌时有值） */
    Delivery queueOperation(ProviderContext ctx, QueueOperation operation, String songId);

    /** 打分回传：返回换算后的 0–100 分 */
    int reportScore(ProviderContext ctx, ScoreReport report);

    /** C 模式：跳转原厂点歌的链接 / 二维码内容 */
    RedirectInfo redirect(ProviderContext ctx);

    /**
     * 可选：曲目媒体地址（播放盒直接播放的 http(s) 地址，可带短期签名）。默认 null = 没有，
     * 播放盒退回本机地址模板 / 占位画面。不得抛异常（取不到就返回 null），点歌不因媒体地址失败而失败。
     */
    default String mediaUrl(ProviderContext ctx, SongInfo song) {
        return null;
    }

}
