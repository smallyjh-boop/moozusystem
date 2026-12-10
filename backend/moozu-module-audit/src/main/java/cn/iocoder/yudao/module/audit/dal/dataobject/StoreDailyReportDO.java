package cn.iocoder.yudao.module.audit.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 门店营业日报汇总（门店级，每店每营业日一行） */
@TableName("moozu_report_store_daily")
@Data
@EqualsAndHashCode(callSuper = true)
public class StoreDailyReportDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private LocalDate businessDate;
    private String currency;
    private Long revenue;
    private Long paidAmount;
    private Integer paidBillCount;
    private Integer unpaidBillCount;
    private Integer sessionCount;
    private Integer cancelledSessionCount;
    private Integer guestCount;
    private Long avgBill;
    private Long discountAmount;
    private Long voidAmount;
    private Integer giftCount;
    private Integer memberBillCount;
    private Long memberRevenue;
    private Integer memberCount;
    private Integer roomCount;
    private Long roomOccupiedMinutes;
    private Integer roomUtilizationBps;
    private Integer clockCount;
    private Long clockRevenue;
    private Long commissionAmount;
    private Integer songCount;
    private Integer anomalyCount;
    private Integer anomalyHighCount;
    private Integer authCount;
    private Integer authDeniedCount;
    private Integer cancelOverrideCount;
    /** 计入本营业日的已结账退款（按 report.daily.refundMode 归属；NONE 时为当天发生的退款，只单列） */
    private Long refundAmount;
    /** 净营业额 = 营收 − 冲减的退款（NONE 时等于营收） */
    private Long netRevenue;
    /** 生成时的退款口径：REFUND_DAY / ORIGINAL_DAY / NONE */
    private String refundMode;
    private LocalDateTime dayStartUtc;
    private LocalDateTime dayEndUtc;
    private Integer generation;
    private LocalDateTime generatedAtUtc;

}
