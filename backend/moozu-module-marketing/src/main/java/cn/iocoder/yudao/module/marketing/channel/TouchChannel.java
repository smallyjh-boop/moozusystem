package cn.iocoder.yudao.module.marketing.channel;

/**
 * 触达通道（外部依赖统一接口）：短信、企业微信、小程序订阅消息。
 * 真实实现（短信服务商、企业微信 API、微信订阅消息）待接入账号后实现；本期只有模拟通道 {@link MockTouchChannel}。
 */
public interface TouchChannel {

    String SMS = "SMS";
    String WECOM = "WECOM";
    String MINI_APP = "MINI_APP";

    /** 本实现服务的通道编码（SMS / WECOM / MINI_APP） */
    java.util.Set<String> channels();

    /**
     * 发送（同步，失败不抛异常而是返回失败结果）。
     *
     * @param address 收件地址：短信为规范化手机号（86-138...），企业微信 / 小程序为 openid
     */
    Result send(String channel, String address, String content);

    record Result(boolean success, String providerMsgId, String failReason) {
        public static Result ok(String msgId) {
            return new Result(true, msgId, null);
        }

        public static Result fail(String reason) {
            return new Result(false, null, reason);
        }
    }

}
