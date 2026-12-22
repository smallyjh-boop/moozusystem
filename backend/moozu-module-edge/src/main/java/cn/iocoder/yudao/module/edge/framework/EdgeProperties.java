package cn.iocoder.yudao.module.edge.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 门店网关配置（moozu.edge.*） */
@Component
@ConfigurationProperties(prefix = "moozu.edge")
@Data
public class EdgeProperties {

    /** 租约有效期（毫秒）。网关每 ttl/3 续约一次；超过 ttl 未续约，云端收回租约 */
    private long leaseTtlMs = 30_000;

    /**
     * 网关签名共享密钥（POC 简化方案，所有网关共用）。为空则拒绝所有网关请求（失败关闭）。
     * 正式方案：一机一证（网关出厂/激活时签发设备证书，mTLS 双向认证，可吊销），不再用共享密钥。
     */
    private String sharedSecret;

    /** 网关签名时间戳允许的偏差（毫秒）；网关用"云端锚点 + 单调时钟"估算时间 */
    private long signatureSkewMs = 300_000;

    /**
     * 受租约守卫的接口前缀（这些前缀下的 POST 都是门店写命令）：交易、钟房营业（派钟 / 上钟 / 下钟 / 加钟 / 退钟 / 排钟、
     * 技师端报钟）、包房服务点单与呼叫。门店租约在网关时，这些写入只能经网关（在线转发或离线重放）。
     * 目录配置（服务项目、技师档案、菜单）不在其中：断网时网关只读缓存。
     */
    private List<String> guardedPathPrefixes = new ArrayList<>(List.of(
            "/admin-api/trade/",
            "/admin-api/clock/order/", "/admin-api/clock/extension/", "/admin-api/clock/rotation/",
            "/admin-api/clock/tech/", "/admin-api/clock/customer/",
            "/admin-api/service/order/", "/admin-api/service/call/"));

    /**
     * 顾客直连写入（扫码点单 / 呼叫 / 扫码确认加钟，不带 store-id、由令牌定门店）的守卫：网关持有租约且最近一次心跳
     * 距今超过该值（毫秒）即视为网关已断网、门店离线营业中，拒绝写入。应大于网关心跳间隔。
     * 网关在线时顾客照常 4G 直连云端（网关定期从云端拉取未结会话的明细做镜像）；0 = 网关持有租约期间一律拒绝。
     */
    private long customerWriteFreshMs = 15_000;

    /**
     * 员工直连云端写入（收银后台开台、点单、结账等，见 {@link #guardedPathPrefixes}）的守卫：
     * 0 = 网关持有租约期间一律拒绝，员工操作必须经网关；
     * 大于 0 = 网关最近一次心跳在该毫秒数以内（门店在线）时放行，网关断网后照样拒绝。
     * 默认 25 秒：网关每 10 秒心跳一次，容忍丢一次；应小于租约有效期。
     * 网关已定期镜像全部未结会话（/edge/sync/snapshot），放行后云端后台开的台断网也能结账；
     * 断网到云端发现之间写入的内容网关不知道，重放时按店内实收入账并登记差异。应大于网关心跳间隔。
     */
    private long staffWriteFreshMs = 25_000;

}
