package cn.iocoder.yudao.module.store.service.identity;

import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;

/**
 * 平台级全局身份：同一个人（手机号）跨品牌只有一个全局账号，在各品牌内各有独立档案
 */
public interface GlobalAccountService {

    /** 按手机号查找或创建（并发安全，靠盲索引唯一键兜底） */
    GlobalAccountDO findOrCreateByMobile(String countryCallingCode, String mobile);

    GlobalAccountDO findByMobile(String countryCallingCode, String mobile);

    /** 绑定微信身份（幂等） */
    void bindWechat(Long accountId, String appId, String openId, String unionId);

    /** 按微信身份查全局账号；找不到返回 null */
    GlobalAccountDO findByWechat(String appId, String openId);

    /** 关联到某品牌内的会员或员工（幂等） */
    void linkIdentity(Long accountId, Long tenantId, int userType, Long userId);

    String decryptMobile(GlobalAccountDO account);

}
