package cn.iocoder.yudao.module.trade.api;

/**
 * 顾客会话令牌解析（全系统唯一的顾客会话令牌：扫包房码换取的 room-token）。
 * <p>
 * 放在交易模块是因为令牌绑定的是开台会话，而包房服务（moozu-module-service）、顾客侧 app-api（moozu-module-app）都依赖交易模块；
 * 实现在 moozu-module-app（MiniTokenService），包房服务通过本接口鉴权顾客请求，不反向依赖 app 模块。
 * <p>
 * 约定：调用方已在请求租户上下文中（tenant-id 请求头）；令牌无效 / 过期 / 吊销 / 会话已结束时抛 ServiceException（错误码 1_114_000_xxx）。
 */
public interface CustomerRoomTokenApi {

    /** 请求头名 */
    String HEADER = "room-token";

    /**
     * 校验并解析顾客会话令牌。
     *
     * @return 令牌所属门店、包房、开台会话（会话仍在消费中或结账中）
     */
    CustomerRoomSession resolve(String roomToken);

    /**
     * @param tokenId   令牌编号（顾客端写操作的经办标识）
     * @param memberId  扫码时已登录的会员（可空）
     * @param openId    扫码顾客的小程序 openid（可空）
     */
    record CustomerRoomSession(Long tenantId, Long storeId, Long tokenId, Long roomId, Long sessionId, Long memberId,
                               String openId) {
    }

}
