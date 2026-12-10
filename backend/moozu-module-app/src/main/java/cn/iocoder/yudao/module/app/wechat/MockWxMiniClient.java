package cn.iocoder.yudao.module.app.wechat;

import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.framework.MiniCodes;
import lombok.extern.slf4j.Slf4j;

import java.util.Base64;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.WX_LOGIN_FAILED;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.WX_PHONE_FAILED;

/**
 * 模拟小程序服务端（默认）。规则固定、可预测，端到端和前端 H5 冒烟靠它驱动：
 * <ul>
 *     <li>code2Session：任意非空 code（≤128 字符）→ openid = "mock-o-" + sha256(code) 前 24 位；
 *     code 以 "u:" 开头时冒号后面当作"同一个人"的标识，openid / unionid 都由它决定（模拟同一用户多次登录）</li>
 *     <li>getPhoneNumber：code 形如 "phone:13800000001"（可带 "phone:+66-812345678"）→ 该手机号；
 *     其它 code 按摘要生成 139 开头的号码</li>
 *     <li>小程序码：返回 1×1 PNG 占位图</li>
 *     <li>订阅消息：不发，调用方照常记录（channel = MOCK）</li>
 * </ul>
 */
@Slf4j
public class MockWxMiniClient implements WxMiniClient {

    /** 1×1 透明 PNG */
    private static final byte[] PLACEHOLDER_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==");

    private final MiniAppProperties properties;

    public MockWxMiniClient(MiniAppProperties properties) {
        this.properties = properties;
    }

    @Override
    public String channel() {
        return "MOCK";
    }

    @Override
    public String appId() {
        return properties.getWechat().getAppId();
    }

    @Override
    public Session code2Session(String code) {
        if (code == null || code.isBlank() || code.length() > 128 || code.startsWith("invalid")) {
            throw exception(WX_LOGIN_FAILED, "invalid code（模拟）");
        }
        String person = code.startsWith("u:") ? code.substring(2) : code;
        String h = MiniCodes.sha256("mock-person|" + person);
        return new Session("mock-o-" + h.substring(0, 24), "mock-u-" + h.substring(24, 48));
    }

    @Override
    public Phone getPhoneNumber(String code) {
        if (code == null || code.isBlank() || code.startsWith("invalid")) {
            throw exception(WX_PHONE_FAILED, "invalid code（模拟）");
        }
        if (code.startsWith("phone:")) {
            String v = code.substring(6);
            if (v.startsWith("+")) {
                int dash = v.indexOf('-');
                if (dash < 0) {
                    throw exception(WX_PHONE_FAILED, "格式 phone:+国家码-号码");
                }
                return new Phone(v.substring(1, dash), v.substring(dash + 1));
            }
            return new Phone("86", v);
        }
        String digits = String.valueOf(Math.floorMod(MiniCodes.sha256("mock-phone|" + code).hashCode(), 100_000_000));
        return new Phone("86", "139" + "0".repeat(8 - digits.length()) + digits);
    }

    @Override
    public byte[] getUnlimitedQrCode(String scene, String page, int width) {
        return PLACEHOLDER_PNG.clone();
    }

    @Override
    public void sendSubscribeMessage(String openId, String templateId, String page, Map<String, String> data) {
        log.info("[模拟订阅消息] openid={} template={} page={} data={}", openId, templateId, page, data);
    }

}
