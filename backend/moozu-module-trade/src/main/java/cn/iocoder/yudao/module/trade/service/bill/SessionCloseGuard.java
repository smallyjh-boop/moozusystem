package cn.iocoder.yudao.module.trade.service.bill;

import java.util.List;

/**
 * 会话关闭前的守卫（扩展点）：开始结账、误开台取消之前调用，任何一个守卫抛业务异常即中止（整个事务回滚）。
 *
 * 调用时机：已在事务内对账单头做了条件更新（持有账单行锁），所以与"对同一账单加锁后再写"的操作（加单、钟房派钟 / 下钟）互斥。
 * 例：钟房模块检查会话（含并入的会话）是否还有未下钟的技师。
 *
 * 实现必须只读、无外部 IO。
 */
public interface SessionCloseGuard {

    enum Action { SETTLE, CANCEL }

    /**
     * @param sessionIds 会话本身 + 并入它的会话
     */
    void beforeClose(List<Long> sessionIds, Action action);

}
