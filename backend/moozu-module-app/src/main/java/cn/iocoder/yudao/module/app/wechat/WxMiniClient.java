package cn.iocoder.yudao.module.app.wechat;

import java.util.Map;

/**
 * 微信小程序服务端接口（统一接口）。实现：{@link MockWxMiniClient}（默认，本地开发 / 测试）、
 * {@link HttpWxMiniClient}（moozu.app.wechat.mode=REAL，调微信官方接口）。
 */
public interface WxMiniClient {

    /** 当前实现：MOCK / WECHAT */
    String channel();

    String appId();

    /** 登录凭证校验：wx.login 的 code → openid / unionid（auth.code2Session） */
    Session code2Session(String code);

    /** 手机号授权：getPhoneNumber 的 code → 手机号（wxa/business/getuserphonenumber） */
    Phone getPhoneNumber(String code);

    /** 不限数量小程序码（wxa/getwxacodeunlimit）：scene ≤ 32 字符；返回 PNG 字节 */
    byte[] getUnlimitedQrCode(String scene, String page, int width);

    /** 发送订阅消息（message/subscribe/send）；失败抛异常 */
    void sendSubscribeMessage(String openId, String templateId, String page, Map<String, String> data);

    record Session(String openId, String unionId) {
    }

    record Phone(String countryCode, String purePhoneNumber) {
    }

}
