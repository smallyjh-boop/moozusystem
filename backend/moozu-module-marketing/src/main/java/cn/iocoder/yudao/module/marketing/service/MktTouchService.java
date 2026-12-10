package cn.iocoder.yudao.module.marketing.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktTouchDO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktUnsubscribeDO;
import cn.iocoder.yudao.module.marketing.dal.mysql.MktTouchMapper;
import cn.iocoder.yudao.module.marketing.dal.mysql.MktUnsubscribeMapper;
import cn.iocoder.yudao.module.marketing.framework.MarketingConfigKeys;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.member.service.MobileMasker;
import cn.iocoder.yudao.module.platform.api.entitlement.EntitlementApi;
import cn.iocoder.yudao.module.platform.api.entitlement.QuotaKey;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountWechatDO;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountMapper;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountWechatMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.store.service.identity.GlobalAccountService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.CHANNEL_INVALID;

/**
 * 触达：退订、频控、联系方式解析、经通道发送、记录（只存脱敏收件人与内容）。
 * 频控与退订只拦消息，不拦券（券仍发到会员账户，见活动执行）。
 */
@Slf4j
@Service
public class MktTouchService {

    public static final Set<String> CHANNELS = Set.of(TouchChannel.SMS, TouchChannel.WECOM, TouchChannel.MINI_APP);

    @Resource
    private MktTouchMapper mktTouchMapper;
    @Resource
    private MktUnsubscribeMapper mktUnsubscribeMapper;
    @Resource
    private ObjectProvider<TouchChannel> touchChannelProvider;
    @Resource
    private BrandMemberService memberService;
    @Resource
    private GlobalAccountMapper globalAccountMapper;
    @Resource
    private GlobalAccountWechatMapper globalAccountWechatMapper;
    @Resource
    private GlobalAccountService globalAccountService;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private ObjectProvider<EntitlementApi> entitlementApiProvider;

    /** 联系方式：真实地址只在内存里传给通道，记录里只有脱敏值 */
    public record Contact(String address, String masked) {
    }

    // ==================== 退订 ====================

    public static void validateChannel(String channel, boolean allowAll) {
        if (!(CHANNELS.contains(channel) || (allowAll && MktUnsubscribeDO.ALL.equals(channel)))) {
            throw exception(CHANNEL_INVALID, channel);
        }
    }

    /** 退订（幂等） */
    public void unsubscribe(Long memberId, String channel, String reason, LocalDateTime nowUtc) {
        validateChannel(channel, true);
        memberService.validateMember(memberId);
        if (mktUnsubscribeMapper.selectByMemberAndChannel(memberId, channel) != null) {
            return;
        }
        MktUnsubscribeDO row = new MktUnsubscribeDO();
        row.setMemberId(memberId);
        row.setChannel(channel);
        row.setReason(StrUtil.maxLength(reason, 250));
        row.setCreatedAtUtc(nowUtc);
        try {
            mktUnsubscribeMapper.insert(row);
        } catch (DuplicateKeyException ignored) {
            // 并发退订，已存在即可
        }
    }

    /** 恢复订阅（幂等） */
    public void resubscribe(Long memberId, String channel) {
        validateChannel(channel, true);
        MktUnsubscribeDO row = mktUnsubscribeMapper.selectByMemberAndChannel(memberId, channel);
        if (row != null) {
            mktUnsubscribeMapper.deleteById(row.getId());
        }
    }

    public List<MktUnsubscribeDO> listUnsubscribes(Long memberId) {
        return mktUnsubscribeMapper.selectListByMember(memberId);
    }

    public boolean isUnsubscribed(Long memberId, String channel) {
        return mktUnsubscribeMapper.selectListByMember(memberId).stream()
                .anyMatch(u -> MktUnsubscribeDO.ALL.equals(u.getChannel()) || u.getChannel().equals(channel));
    }

    /** 配置 marketing.unsubscribe.blockCoupon：退订的会员是否也不发券（默认 false，只拦消息） */
    public boolean unsubscribeBlocksCoupon() {
        return moozuConfigService.getBool(MarketingConfigKeys.UNSUBSCRIBE_BLOCKS_COUPON);
    }

    /** 活动执行时是否因退订跳过发券 */
    public static boolean skipCouponForUnsubscribed(boolean unsubscribed, boolean blockCoupon) {
        return unsubscribed && blockCoupon;
    }

    // ==================== 频控 ====================

    /** 窗口内已发消息数是否已达上限（marketing.freq.maxTouches = 0 不限） */
    public boolean frequencyCapped(Long memberId, LocalDateTime nowUtc) {
        int max = moozuConfigService.getInt(MarketingConfigKeys.FREQ_MAX_TOUCHES);
        if (max == 0) {
            return false;
        }
        int days = moozuConfigService.getInt(MarketingConfigKeys.FREQ_WINDOW_DAYS);
        return mktTouchMapper.countSentSince(memberId, nowUtc.minusDays(days)) >= max;
    }

    // ==================== 发送 ====================

    /** 解析联系方式：短信用全局账号手机号；企业微信 / 小程序用已绑定的微信身份（openid）。没有返回 null */
    public Contact contact(BrandMemberDO member, String channel) {
        GlobalAccountDO account = globalAccountMapper.selectById(member.getAccountId());
        if (account == null) {
            return null;
        }
        if (TouchChannel.SMS.equals(channel)) {
            String normalized = globalAccountService.decryptMobile(account); // 规范化形式：区号-号码
            return new Contact(normalized, MobileMasker.mask(normalized));
        }
        GlobalAccountWechatDO wechat = globalAccountWechatMapper.selectOne(new LambdaQueryWrapperX<GlobalAccountWechatDO>()
                .eq(GlobalAccountWechatDO::getAccountId, account.getId()).last("LIMIT 1"));
        if (wechat == null) {
            return null;
        }
        String openId = wechat.getOpenId();
        return new Contact(openId, openId.substring(0, Math.min(4, openId.length())) + "***");
    }

    /** 经通道发送（记录已写为 SENDING），回写结果。短信按条计量（套餐短信配额，超额不阻断） */
    public MktTouchDO send(MktTouchDO touch, Contact contact) {
        TouchChannel ch = touchChannelProvider.orderedStream().filter(c -> c.channels().contains(touch.getChannel()))
                .findFirst().orElse(null);
        TouchChannel.Result result;
        if (ch == null) {
            result = TouchChannel.Result.fail("通道未配置：" + touch.getChannel());
        } else {
            try {
                result = ch.send(touch.getChannel(), contact.address(), touch.getContent());
            } catch (RuntimeException e) {
                log.warn("[send][通道 {} 异常]", touch.getChannel(), e);
                result = TouchChannel.Result.fail(StrUtil.maxLength(e.getMessage(), 200));
            }
        }
        String status = result.success() ? MktTouchDO.SENT : MktTouchDO.FAILED;
        mktTouchMapper.finishSend(touch.getId(), status, result.providerMsgId(), StrUtil.maxLength(result.failReason(), 250));
        if (result.success() && TouchChannel.SMS.equals(touch.getChannel())) {
            EntitlementApi api = entitlementApiProvider.getIfAvailable();
            if (api != null) {
                api.consume(QuotaKey.SMS, 1);
            }
        }
        touch.setStatus(status);
        touch.setProviderMsgId(result.providerMsgId());
        touch.setFailReason(result.failReason());
        return touch;
    }

    public List<MktTouchDO> listByCampaign(Long campaignId) {
        return mktTouchMapper.selectListByCampaign(campaignId);
    }

    public List<MktTouchDO> listByMember(Long memberId) {
        return mktTouchMapper.selectListByMember(memberId);
    }

    /** 消息内容：占位符 {nickname} {couponName} {couponValue} {expireDate} */
    public static String render(String template, String nickname, String couponName, String couponValue, String expireDate) {
        String t = StrUtil.blankToDefault(template, "");
        return StrUtil.maxLength(t.replace("{nickname}", StrUtil.blankToDefault(nickname, "会员"))
                .replace("{couponName}", StrUtil.nullToEmpty(couponName))
                .replace("{couponValue}", StrUtil.nullToEmpty(couponValue))
                .replace("{expireDate}", StrUtil.nullToEmpty(expireDate)), 990);
    }

}
