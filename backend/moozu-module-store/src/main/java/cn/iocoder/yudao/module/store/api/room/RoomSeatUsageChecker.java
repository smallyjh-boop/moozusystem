package cn.iocoder.yudao.module.store.api.room;

/**
 * 客位占用检查（门店模块 → 钟房 / 交易的扩展点，由 moozu-module-clock 实现；没有实现时视为未占用）。
 *
 * 删除客位（单删或修改包房时减少客位数）前逐个调用：返回非空表示该客位正在使用，不能删除。
 * 调用时已在门店上下文中，并持有该客位的行锁（SELECT ... FOR UPDATE），实现方派钟时也锁同一行，二者串行。
 */
public interface RoomSeatUsageChecker {

    /**
     * @param roomId 客位所在包房
     * @param seatId 客位
     * @return 占用原因（中文，如"有进行中的钟"），未占用返回 null
     */
    String seatInUseReason(Long roomId, Long seatId);

}
