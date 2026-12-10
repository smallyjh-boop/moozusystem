package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;


/** 支付 / 团购子商户配置（品牌级）；scopeStoreId = 0 为品牌默认 */
@TableName("moozu_pay_merchant")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayMerchantDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String channel;
    private Long scopeStoreId;
    private String subMchId;
    private String subAppId;
    private String secretCipher;
    private String secretHint;
    private Integer status;
    private String remark;
}
