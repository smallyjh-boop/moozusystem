package cn.iocoder.yudao.module.trade.service.guard;

/**
 * 敏感操作守卫（扩展点，防飞单"经理授权"）：交易模块只上报"发生了什么"，由实现方（防飞单模块 moozu-module-audit）
 * 判断是否属于敏感操作、是否需要授权、授权是否有效（授权码 / 远程审批 / 操作人本身有权限），并写审计。
 *
 * 调用时机：都在调用方事务内（已持有账单行锁），授权码的"只能用一次"与业务写入同一事务提交或回滚。
 * 没有实现时（单独测试交易模块）：明细变更不拦截；越权类操作退回"操作人是否持有越权权限"。
 *
 * 交易模块不依赖实现方；钟房等模块也可调用（如退钟）。
 */
public interface SensitiveOperationGuard {

    /** 敏感操作类型（与授权码绑定的操作类型一致） */
    enum OpType {
        /** 手工折扣（负数调整）超过阈值 */
        DISCOUNT,
        /** 赠送（零价商品 / 服务） */
        GIFT,
        /** 冲销明细（退单）超过阈值 */
        VOID_ITEM,
        /** 免单（负数调整抵掉整张账单） */
        FREE_BILL,
        /** 改价（商品实际单价与标价不一致，由点单 / 收银模块调用 {@link #authorizeOverride}） */
        PRICE_CHANGE,
        /** 误开台超时（或有明细）取消 */
        SESSION_CANCEL,
        /** 上钟超过宽限期退钟 */
        CLOCK_REFUND
    }

    /**
     * 账单明细变更（加单 / 冲销）。
     *
     * @param voiding      true = 冲销
     * @param amount       本次写入的金额（加单 = 数量 × 单价；冲销 = 被冲销明细的金额，正数）
     * @param voidedItemId 冲销时被冲销的明细
     */
    record ItemChange(boolean voiding, Long sessionId, Long billId, String itemType, String name, int quantity,
                      long unitPrice, long amount, Long voidedItemId) {
    }

    /**
     * 已由业务方判定"需要越权"的操作（误开台超时取消、超时退钟、改价等）。
     *
     * @param operatorHasPermission 操作人本身是否持有该操作的越权权限（如 trade:session:cancel-override）
     * @param refType               业务对象类型（SESSION / CLOCK_ORDER / ITEM …），授权码可绑定到具体对象
     */
    record OverrideRequest(OpType opType, Long sessionId, Long billId, String refType, Long refId, long amount,
                           Long operatorUserId, boolean operatorHasPermission, String reason) {
    }

    /**
     * 明细变更前调用：不是敏感操作直接返回；是敏感操作且没有有效授权时抛业务异常（整个事务回滚）。
     */
    void beforeItemChange(ItemChange change);

    /**
     * 越权操作授权：操作人有权限 → 返回操作人；否则尝试请求携带的授权码 / 远程审批（有效则消费并返回授权人）。
     *
     * @return 授权人用户编号；没有任何授权凭证时返回 null（调用方按"需要授权"报错）
     * @throws cn.iocoder.yudao.framework.common.exception.ServiceException 携带了凭证但无效（过期、已用、类型或金额不符）
     */
    Long authorizeOverride(OverrideRequest request);

    /** 当前请求是否携带了授权凭证（授权码 / 远程审批单）：用于"没有凭证时保持原有报错顺序" */
    default boolean hasCredential() {
        return false;
    }

}
