package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.app.framework.MiniAppConfigKeys;
import cn.iocoder.yudao.module.app.service.MiniTokenService.MemberPrincipal;
import cn.iocoder.yudao.module.app.wechat.WxMiniClient;
import cn.iocoder.yudao.module.member.controller.admin.vo.MemberOpenReqVO;
import cn.iocoder.yudao.module.member.controller.admin.vo.MemberRespVO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.enums.MemberSource;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountWechatDO;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountMapper;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountWechatMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.store.service.identity.GlobalAccountService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.MEMBER_NOT_REGISTERED;

/**
 * 小程序登录与手机号授权：
 * <pre>
 * uni.login → code → code2Session → openid / unionid
 *   → 全局账号（先按 appId+openid，再按 unionid 找；手机号仍只在全局账号里存密文 + 盲索引）
 *   → 本品牌会员档案（没有则按配置 app.member.autoRegister 自动建档，来源 MINI_APP）
 *   → 签发顾客登录令牌
 * 没有全局账号（新用户）：先签发只带 openid 的令牌（needPhone = true），getPhoneNumber 授权后再建 / 找全局账号并绑定微信身份
 * </pre>
 */
@Service
public class CustomerAuthService {

    @Resource
    private WxMiniClient miniWxClient;
    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private GlobalAccountService globalAccountService;
    @Resource
    private GlobalAccountMapper globalAccountMapper;
    @Resource
    private GlobalAccountWechatMapper globalAccountWechatMapper;
    @Resource
    private BrandMemberService brandMemberService;
    @Resource
    private MoozuConfigService moozuConfigService;

    @Data
    public static class LoginResult {
        private String memberToken;
        private LocalDateTime expiresAtUtc;
        /** 还没有全局账号：需要授权手机号 */
        private boolean needPhone;
        /** 已是本品牌会员 */
        private boolean registered;
        private MemberView member;
    }

    /** 顾客看到的会员信息（脱敏） */
    @Data
    public static class MemberView {
        private Long id;
        private String nickname;
        private String mobileMasked;
        private String levelCode;
        private String levelName;
        private Integer visitCount;
        private Long totalSpend;
        private String spendCurrency;
    }

    public LoginResult login(String code) {
        WxMiniClient.Session s = miniWxClient.code2Session(code);
        String appId = miniWxClient.appId();
        GlobalAccountDO account = globalAccountService.findByWechat(appId, s.openId());
        if (account == null && s.unionId() != null) {
            // 同一开放平台下的其他应用（公众号 / 另一个小程序）已绑过：按 unionid 认人，再把这个 openid 绑上
            GlobalAccountWechatDO byUnion = globalAccountWechatMapper.selectOne(new LambdaQueryWrapperX<GlobalAccountWechatDO>()
                    .eq(GlobalAccountWechatDO::getUnionId, s.unionId()).last("LIMIT 1"));
            if (byUnion != null) {
                account = globalAccountMapper.selectById(byUnion.getAccountId());
                if (account != null) {
                    globalAccountService.bindWechat(account.getId(), appId, s.openId(), s.unionId());
                }
            }
        }
        BrandMemberDO member = account == null ? null : findOrRegister(account, null, null);
        MiniTokenService.Issued issued = miniTokenService.issueMemberToken(appId, s.openId(), s.unionId(),
                account == null ? null : account.getId(), member == null ? null : member.getId());
        LoginResult r = new LoginResult();
        r.setMemberToken(issued.token());
        r.setExpiresAtUtc(issued.expiresAtUtc());
        r.setNeedPhone(account == null);
        r.setRegistered(member != null);
        r.setMember(member == null ? null : view(member.getId()));
        return r;
    }

    /** 手机号授权：getPhoneNumber 的 code → 手机号 → 全局账号（找或建）→ 绑定微信身份 → 本品牌会员（找或按配置建档） */
    public LoginResult bindPhone(MemberPrincipal p, String code) {
        WxMiniClient.Phone phone = miniWxClient.getPhoneNumber(code);
        GlobalAccountDO account = globalAccountService.findOrCreateByMobile(phone.countryCode(), phone.purePhoneNumber());
        globalAccountService.bindWechat(account.getId(), p.appId(), p.openId(), p.unionId());
        BrandMemberDO member = findOrRegister(account, phone.countryCode(), phone.purePhoneNumber());
        miniTokenService.bindIdentity(p.tokenId(), account.getId(), member == null ? null : member.getId());
        LoginResult r = new LoginResult();
        r.setNeedPhone(false);
        r.setRegistered(member != null);
        r.setMember(member == null ? null : view(member.getId()));
        return r;
    }

    public MemberView me(MemberPrincipal p) {
        if (p.memberId() == null) {
            throw exception(MEMBER_NOT_REGISTERED);
        }
        return view(p.memberId());
    }

    public void logout(MemberPrincipal p) {
        miniTokenService.revokeMember(p.tokenId());
    }

    private BrandMemberDO findOrRegister(GlobalAccountDO account, String countryCode, String mobile) {
        String cc = countryCode;
        String m = mobile;
        if (m == null) {
            String normalized = globalAccountService.decryptMobile(account); // 形如 86-13800000000
            int dash = normalized.indexOf('-');
            cc = normalized.substring(0, dash);
            m = normalized.substring(dash + 1);
        }
        BrandMemberDO member = brandMemberService.findByMobile(cc, m);
        if (member != null || !moozuConfigService.getBool(MiniAppConfigKeys.MEMBER_AUTO_REGISTER)) {
            return member;
        }
        MemberOpenReqVO req = new MemberOpenReqVO();
        req.setCountryCallingCode(cc);
        req.setMobile(m);
        req.setSource(MemberSource.MINI_APP.name());
        MemberRespVO created = brandMemberService.open(req, null).getMember();
        return brandMemberService.getMember(created.getId());
    }

    private MemberView view(Long memberId) {
        MemberRespVO r = brandMemberService.detail(memberId);
        MemberView v = new MemberView();
        v.setId(r.getId());
        v.setNickname(r.getNickname());
        v.setMobileMasked(r.getMobileMasked());
        v.setLevelCode(r.getLevelCode());
        v.setLevelName(r.getLevelName());
        v.setVisitCount(r.getVisitCount());
        v.setTotalSpend(r.getTotalSpend());
        v.setSpendCurrency(r.getSpendCurrency());
        return v;
    }

}
