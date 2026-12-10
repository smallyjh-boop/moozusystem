package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 卡次数流水（品牌级，只追加） */
@TableName("moozu_member_card_ledger")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberCardLedgerDO extends TenantBaseDO {

    public static final String PURCHASE = "PURCHASE";
    public static final String IMPORT = "IMPORT";
    public static final String REDEEM = "REDEEM";
    public static final String RELEASE = "RELEASE";
    public static final String REFUND = "REFUND";
    public static final String EXPIRE = "EXPIRE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long cardId;
    private Long balanceId;
    private Long memberId;
    private String entryType;
    private Integer timesDelta;
    private Integer remainingAfter;
    private Long occurredStoreId;
    private Long billId;
    private Long billItemId;
    private Long amount;
    private String note;
    private String idempotencyKey;
    private LocalDateTime createdAtUtc;
}
