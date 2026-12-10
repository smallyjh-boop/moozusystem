package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 全局账号的微信身份：一个账号可映射多个 appid 下的 openid（平台小程序、品牌自有小程序） */
@TableName("moozu_global_account_wechat")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class GlobalAccountWechatDO extends BaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long accountId;
    private String appId;
    private String openId;
    private String unionId;
}
