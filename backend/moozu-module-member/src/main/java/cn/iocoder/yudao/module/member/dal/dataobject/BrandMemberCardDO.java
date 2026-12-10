package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 会员持有的次卡 / 套餐卡（品牌级） */
@TableName("moozu_member_card")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberCardDO extends TenantBaseDO {

    public static final String ACTIVE = "ACTIVE";
    public static final String USED_UP = "USED_UP";
    public static final String REFUNDED = "REFUNDED";
    public static final String EXPIRED = "EXPIRED";
    public static final String SOURCE_PURCHASE = "PURCHASE";
    public static final String SOURCE_IMPORT = "IMPORT";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    private Long cardTypeId;
    private String cardName;
    private String status;
    private String source;
    private Long saleStoreId;
    private Long pricePaid;
    private String currency;
    private String payMethod;
    private String payRef;
    private Long refundAmount;
    private String storeIds;
    private LocalDateTime expiresAtUtc;
    private LocalDateTime createdAtUtc;
    private LocalDateTime closedAtUtc;
    private String idempotencyKey;
}
