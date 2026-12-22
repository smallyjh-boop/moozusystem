package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.framework.DeviceCrypto;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.framework.GuestBaseUrls;
import cn.iocoder.yudao.module.device.framework.GuestOfflinePassCrypto;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * 断网码（包房桌贴码，I2）：手机只有店内 Wi-Fi、没有手机信号时扫。云端用设备主密钥派生同一把网关设备密钥，直接算出每间房的码，
 * 与网关本地 {@code GET /local/guest/stickers} 导出的完全一致，不需要连网关。门店级：调用方须在门店上下文内，且已校验包房属于本店。
 *
 * <p>码里含包房密钥：只给有打印权限的人，不写日志。
 */
@Service
public class GatewayStickerService {

    /** 能不能印断网码；不能印时页面按原因提示 */
    public enum State {
        /** 可以印 */
        READY,
        /** 门店没有登记网关 */
        NO_GATEWAY,
        /** 登记过网关但都已吊销 */
        REVOKED,
        /** 网关还没上报店内访问地址（没上线过，或上报的不是私网地址） */
        NO_ADDRESS,
        /** 云端没配设备主密钥 */
        NOT_CONFIGURED
    }

    /**
     * @param gatewayCode   签码的网关（一店多台取最近在线，与断网点单凭证相同）；不能印时可能为 null
     * @param secretVersion 该网关当前密钥版本：贴纸记下它，轮换后就知道要重打
     * @param baseUrl       网关店内地址（私网）
     * @param gatewayCount  未吊销的网关台数
     */
    public record Gateway(State state, String gatewayCode, Integer secretVersion, String baseUrl, int gatewayCount) {
    }

    /** 已印在贴纸上的断网码现在还能不能用 */
    public enum PrintedState {
        VALID, KEY_CHANGED, ADDRESS_CHANGED, REVOKED
    }

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceProperties deviceProperties;

    public Gateway current() {
        if (StrUtil.isBlank(deviceProperties.getMasterKey())) {
            return new Gateway(State.NOT_CONFIGURED, null, null, null, 0);
        }
        List<DeviceDO> active = deviceMapper.selectActiveByType(DeviceType.GATEWAY.name());
        DeviceDO gw = GatewayGuestPassService.pickGateway(active);
        if (gw == null) {
            boolean everRegistered = deviceMapper.selectCount(new LambdaQueryWrapperX<DeviceDO>()
                    .eq(DeviceDO::getDeviceType, DeviceType.GATEWAY.name())) > 0;
            return new Gateway(everRegistered ? State.REVOKED : State.NO_GATEWAY, null, null, null, 0);
        }
        String url = GuestBaseUrls.normalize(gw.getGuestBaseUrl());
        return new Gateway(url == null ? State.NO_ADDRESS : State.READY, gw.getDeviceCode(), gw.getSecretVersion(), url,
                active.size());
    }

    /** 某间包房的断网码地址：http://网关/guest/#room=包房&k=包房密钥（放在 # 后面，不进网关访问日志）；不能印返回 null */
    public String stickerUrl(Gateway gateway, Long roomId) {
        if (gateway == null || gateway.state() != State.READY || roomId == null) {
            return null;
        }
        String secret = DeviceCrypto.deriveSecret(deviceProperties.getMasterKey(), TenantContextHolder.getRequiredTenantId(),
                StoreContextHolder.getRequiredStoreId(), gateway.gatewayCode(), gateway.secretVersion());
        return gateway.baseUrl() + "/guest/#room=" + roomId + "&k=" + GuestOfflinePassCrypto.stickerKey(secret, roomId);
    }

    /** 贴纸上印的那台网关：吊销 / 密钥轮换 / 店内地址变了，断网码就失效。网关暂时没上报地址不算变 */
    public PrintedState checkPrinted(String gatewayCode, Integer secretVersion, String baseUrl) {
        DeviceDO gw = deviceMapper.selectByCode(gatewayCode);
        if (gw == null || gw.isRevoked()) {
            return PrintedState.REVOKED;
        }
        if (!Objects.equals(gw.getSecretVersion(), secretVersion)) {
            return PrintedState.KEY_CHANGED;
        }
        String now = GuestBaseUrls.normalize(gw.getGuestBaseUrl());
        return now != null && !now.equals(baseUrl) ? PrintedState.ADDRESS_CHANGED : PrintedState.VALID;
    }

}
