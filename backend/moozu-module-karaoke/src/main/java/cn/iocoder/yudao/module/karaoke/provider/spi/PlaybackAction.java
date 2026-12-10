package cn.iocoder.yudao.module.karaoke.provider.spi;

/** 播放控制动作及其所需能力 */
public enum PlaybackAction {
    PLAY(Capability.PLAY),
    PAUSE(Capability.PAUSE),
    /** 切歌 */
    NEXT(Capability.NEXT),
    /** 重唱 */
    REPLAY(Capability.REPLAY),
    /** 原唱 */
    VOCAL_ORIGINAL(Capability.ACCOMPANIMENT),
    /** 伴唱 */
    VOCAL_ACCOMPANIMENT(Capability.ACCOMPANIMENT),
    PITCH_UP(Capability.PITCH),
    PITCH_DOWN(Capability.PITCH);

    public final Capability capability;

    PlaybackAction(Capability capability) {
        this.capability = capability;
    }
}
