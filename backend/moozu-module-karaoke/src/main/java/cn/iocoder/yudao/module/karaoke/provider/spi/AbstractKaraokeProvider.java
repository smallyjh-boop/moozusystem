package cn.iocoder.yudao.module.karaoke.provider.spi;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.*;

/**
 * 适配器基类：所有能力默认"不支持"（抛 PROVIDER_UNSUPPORTED），子类只覆盖自己实现了的方法。
 * 覆盖的方法开头调用 {@link #require(Capability)}，保证"未声明的能力不会静默成功"。
 */
public abstract class AbstractKaraokeProvider implements KaraokeProvider {

    protected void require(Capability capability) {
        if (!capabilities().contains(capability)) {
            throw exception(PROVIDER_UNSUPPORTED, code(), capability);
        }
    }

    @Override
    public SearchPage search(ProviderContext ctx, SearchQuery query) {
        throw exception(PROVIDER_UNSUPPORTED, code(), Capability.SEARCH);
    }

    @Override
    public SongInfo songDetail(ProviderContext ctx, String songId) {
        throw exception(PROVIDER_UNSUPPORTED, code(), Capability.SONG_DETAIL);
    }

    @Override
    public Delivery playbackControl(ProviderContext ctx, PlaybackAction action) {
        throw exception(PROVIDER_UNSUPPORTED, code(), action.capability);
    }

    @Override
    public Delivery queueOperation(ProviderContext ctx, QueueOperation operation, String songId) {
        throw exception(PROVIDER_UNSUPPORTED, code(), operation.capability);
    }

    @Override
    public int reportScore(ProviderContext ctx, ScoreReport report) {
        throw exception(PROVIDER_UNSUPPORTED, code(), Capability.SCORE);
    }

    @Override
    public RedirectInfo redirect(ProviderContext ctx) {
        throw exception(PROVIDER_UNSUPPORTED, code(), Capability.REDIRECT);
    }

    /** 0–100 分直接取整；其他口径的适配器覆盖换算 */
    protected int normalizeScore(double raw) {
        if (Double.isNaN(raw) || raw < 0 || raw > 100) {
            throw exception(SCORE_INVALID, raw);
        }
        return (int) Math.round(raw);
    }

}
