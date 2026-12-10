package cn.iocoder.yudao.module.marketing.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 优惠券模板（品牌级） */
@TableName("moozu_mkt_coupon_template")
@Data
@EqualsAndHashCode(callSuper = true)
public class MktCouponTemplateDO extends TenantBaseDO {

    public static final String CASH = "CASH";
    public static final String DISCOUNT = "DISCOUNT";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String code;
    private String name;
    /** CASH 立减 / DISCOUNT 折扣 */
    private String couponType;
    /** 立减金额或实付万分比 */
    private Long faceValue;
    private Long minSpend;
    /** 折扣券最多抵扣，0 不限 */
    private Long maxDiscount;
    private String currency;
    private Integer validDays;
    /** 适用门店 JSON 数组，空为全品牌 */
    private String storeIds;
    /** 0 不限 */
    private Integer totalQuota;
    private Integer issuedCount;
    /** 0 不限 */
    private Integer perMemberLimit;
    private Boolean claimable;
    /** 积分兑换所需积分，0 不可兑换 */
    private Long exchangePoints;
    /** 0 启用 1 停用 */
    private Integer status;
}
