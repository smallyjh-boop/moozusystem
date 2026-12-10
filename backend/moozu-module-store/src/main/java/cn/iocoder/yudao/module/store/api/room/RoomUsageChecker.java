package cn.iocoder.yudao.module.store.api.room;

/**
 * 包房占用检查（门店模块 → 交易 / 钟房的扩展点；没有实现时视为未占用）。
 *
 * 删除包房前逐个调用：返回非空表示该包房正在使用，不能删除。
 * 调用时已在门店上下文中，并持有该包房的行锁（SELECT ... FOR UPDATE）；交易开台 / 转台写占用段前对包房行加共享锁，
 * 二者串行，所以"查到没有会话 → 删除"之间不会插进新的开台。
 */
public interface RoomUsageChecker {

    /**
     * @param roomId 包房
     * @return 占用原因（中文，如"有进行中的开台会话"），未占用返回 null
     */
    String roomInUseReason(Long roomId);

}
