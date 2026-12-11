package cn.iocoder.yudao.module.trade.service.guard;

/**
 * 门店租约守卫（扩展点，门店网关模块 moozu-module-edge 实现）：给"不带 store-id 请求头、由令牌决定门店"的顾客直连写入用，
 * 例如顾客扫码点单 / 呼叫（包房服务）、顾客扫码确认加钟（钟房）。员工写接口由 edge 的拦截器按路径前缀统一守卫，不走这里。
 *
 * 调用方必须已进入目标门店上下文（StoreContextHolder）。没有实现时（单独测试业务模块）不拦截。
 * 业务模块不依赖实现方。
 */
public interface StoreLeaseWriteGuard {

    /**
     * 顾客直连云端的写入前检查：门店网关持有租约且已离线（心跳不新鲜）时抛业务异常"门店离线营业中，请到前台"；
     * 经网关转发 / 网关离线重放的写入放行。
     */
    void checkCustomerWrite();

    /**
     * 门店网关是否已离线（持有租约且心跳不新鲜，判断口径同 {@link #checkCustomerWrite()}）。
     * 顾客扫包房码时用来决定是否签发包房级断网点单凭证（G2）；没有实现时视为不离线。
     */
    default boolean isGatewayOffline() {
        return false;
    }

}
