package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalTime;

/** 门店，品牌级（门店本身属于品牌；门店下的数据才是门店级） */
@TableName("moozu_store")
@Data
@EqualsAndHashCode(callSuper = true)
public class StoreDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long legalEntityId;
    private String code;
    private String name;
    /** 0 营业 1 停业 */
    private Integer status;
    private String countryCode;
    /** IANA 时区 */
    private String timezone;
    /** ISO 4217 币种 */
    private String currency;
    private String locale;
    /** 营业日切换时间（门店本地时间） */
    private LocalTime businessDayCutover;
    /** 包房配额，null 不限 */
    private Integer roomQuota;
    /** 绑定的房费规则编号，空则用默认按小时计价 */
    private String roomPricingRuleId;
    private String address;
    private String contactPhone;
}
