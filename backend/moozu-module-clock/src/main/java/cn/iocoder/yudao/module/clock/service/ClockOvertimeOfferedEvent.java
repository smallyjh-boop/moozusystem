package cn.iocoder.yudao.module.clock.service;

/**
 * 系统发起了超时转加钟邀请（E4）：事务提交后同步发布。顾客侧模块（moozu-module-app）监听后用一次性令牌生成加钟确认码、
 * 给本会话授权过订阅的顾客发"是否加钟"订阅消息。令牌只在内存中传递，库里只有摘要。
 */
public record ClockOvertimeOfferedEvent(Long tenantId, Long storeId, Long extensionId, Long orderId, Long sessionId,
                                        String token) {

    @Override
    public String toString() {
        return "ClockOvertimeOfferedEvent{extensionId=" + extensionId + ", orderId=" + orderId + "}";
    }

}
