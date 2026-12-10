package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 经营主体（法人 / 商户号），品牌级 */
@TableName("moozu_legal_entity")
@Data
@EqualsAndHashCode(callSuper = true)
public class LegalEntityDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String name;
    /** 1 企业 2 个体工商户 3 境外主体 */
    private Integer entityType;
    private String creditCode;
    private String countryCode;
    private String merchantNo;
    private Integer status;
}
