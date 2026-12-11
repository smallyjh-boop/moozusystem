package cn.iocoder.yudao.module.edge.framework;

import cn.iocoder.yudao.module.edge.service.StoreLeaseService;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.guard.StoreLeaseWriteGuard;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.edge.enums.EdgeErrorCodes.STORE_LEASE_HELD_BY_GATEWAY;

/**
 * 顾客直连写入的门店租约守卫（实现交易扩展点 {@link StoreLeaseWriteGuard}）：顾客扫码点单 / 呼叫、扫码确认加钟。
 *
 * <ul>
 *   <li>经网关转发 / 离线重放（写入来源已标记 GATEWAY / GATEWAY_OFFLINE）：放行</li>
 *   <li>网关持有租约、且最近一次心跳超过 {@link EdgeProperties#getCustomerWriteFreshMs()}：网关已断网、门店离线营业中 → 拒绝</li>
 *   <li>网关在线（心跳新鲜）：放行——顾客照常 4G 直连云端，网关定期从云端拉取未结会话的明细做镜像</li>
 * </ul>
 * 已知不足：网关断网到云端发现（≤ 新鲜窗口）之间写入的顾客点单，网关离线结账时不知道，重放结账会标记"应收不一致"进离线日报。
 */
@Component
public class EdgeCustomerWriteGuard implements StoreLeaseWriteGuard {

    @Resource
    private StoreLeaseService leaseService;
    @Resource
    private EdgeProperties properties;

    @Override
    public void checkCustomerWrite() {
        String origin = TradeOrigin.get();
        if (TradeOrigin.GATEWAY.equals(origin) || TradeOrigin.GATEWAY_OFFLINE.equals(origin)) {
            return;
        }
        if (leaseService.isGatewayOffline(properties.getCustomerWriteFreshMs())) {
            throw exception(STORE_LEASE_HELD_BY_GATEWAY);
        }
    }

    @Override
    public boolean isGatewayOffline() {
        return leaseService.isGatewayOffline(properties.getCustomerWriteFreshMs());
    }

}
