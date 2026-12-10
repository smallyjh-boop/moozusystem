package cn.iocoder.yudao.module.store.service.identity;

import cn.iocoder.yudao.module.store.dal.dataobject.AccountLinkDO;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountWechatDO;
import cn.iocoder.yudao.module.store.dal.mysql.AccountLinkMapper;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountMapper;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountWechatMapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.MOBILE_INVALID;

@Service
public class GlobalAccountServiceImpl implements GlobalAccountService {

    @Resource
    private GlobalAccountMapper accountMapper;
    @Resource
    private GlobalAccountWechatMapper wechatMapper;
    @Resource
    private AccountLinkMapper linkMapper;
    @Resource
    private MobileCrypto mobileCrypto;

    @Override
    public GlobalAccountDO findOrCreateByMobile(String countryCallingCode, String mobile) {
        String normalized = normalize(countryCallingCode, mobile);
        String blindIndex = mobileCrypto.blindIndex(normalized);
        GlobalAccountDO account = accountMapper.selectByBlindIndex(blindIndex);
        if (account != null) {
            return account;
        }
        account = new GlobalAccountDO();
        account.setMobileCipher(mobileCrypto.encrypt(normalized));
        account.setMobileBlindIndex(blindIndex);
        account.setCountryCallingCode(normalized.substring(0, normalized.indexOf('-')));
        account.setStatus(0);
        try {
            accountMapper.insert(account);
            return account;
        } catch (DuplicateKeyException e) {
            // 并发注册：另一个请求已创建
            return accountMapper.selectByBlindIndex(blindIndex);
        }
    }

    @Override
    public GlobalAccountDO findByMobile(String countryCallingCode, String mobile) {
        return accountMapper.selectByBlindIndex(mobileCrypto.blindIndex(normalize(countryCallingCode, mobile)));
    }

    @Override
    public void bindWechat(Long accountId, String appId, String openId, String unionId) {
        GlobalAccountWechatDO exists = wechatMapper.selectOne(new LambdaQueryWrapperX<GlobalAccountWechatDO>()
                .eq(GlobalAccountWechatDO::getAppId, appId).eq(GlobalAccountWechatDO::getOpenId, openId));
        if (exists != null) {
            return;
        }
        GlobalAccountWechatDO wechat = new GlobalAccountWechatDO();
        wechat.setAccountId(accountId);
        wechat.setAppId(appId);
        wechat.setOpenId(openId);
        wechat.setUnionId(unionId);
        try {
            wechatMapper.insert(wechat);
        } catch (DuplicateKeyException ignored) {
            // 并发绑定，已存在即可
        }
    }

    @Override
    public GlobalAccountDO findByWechat(String appId, String openId) {
        GlobalAccountWechatDO wechat = wechatMapper.selectOne(new LambdaQueryWrapperX<GlobalAccountWechatDO>()
                .eq(GlobalAccountWechatDO::getAppId, appId).eq(GlobalAccountWechatDO::getOpenId, openId));
        return wechat == null ? null : accountMapper.selectById(wechat.getAccountId());
    }

    @Override
    public void linkIdentity(Long accountId, Long tenantId, int userType, Long userId) {
        AccountLinkDO exists = linkMapper.selectOne(new LambdaQueryWrapperX<AccountLinkDO>()
                .eq(AccountLinkDO::getLinkTenantId, tenantId)
                .eq(AccountLinkDO::getUserType, userType)
                .eq(AccountLinkDO::getUserId, userId));
        if (exists != null) {
            return;
        }
        AccountLinkDO link = new AccountLinkDO();
        link.setAccountId(accountId);
        link.setLinkTenantId(tenantId);
        link.setUserType(userType);
        link.setUserId(userId);
        try {
            linkMapper.insert(link);
        } catch (DuplicateKeyException ignored) {
            // 并发关联，已存在即可
        }
    }

    @Override
    public String decryptMobile(GlobalAccountDO account) {
        return mobileCrypto.decrypt(account.getMobileCipher());
    }

    private static String normalize(String countryCallingCode, String mobile) {
        try {
            return MobileCrypto.normalize(countryCallingCode, mobile);
        } catch (IllegalArgumentException e) {
            throw exception(MOBILE_INVALID);
        }
    }

}
