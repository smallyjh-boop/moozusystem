package cn.iocoder.yudao.module.karaoke.provider.spi;

/** 已点队列操作及其所需能力 */
public enum QueueOperation {
    ADD(Capability.QUEUE_ADD),
    /** 置顶 */
    TOP(Capability.QUEUE_TOP),
    REMOVE(Capability.QUEUE_REMOVE);

    public final Capability capability;

    QueueOperation(Capability capability) {
        this.capability = capability;
    }
}
