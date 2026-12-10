package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 收银班次（门店级） */
@TableName("moozu_pay_shift")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayShiftDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long cashierUserId;
    private String cashierName;
    private String status;
    private LocalDate businessDate;
    private String currency;
    private Long openingFloat;
    private Long expectedCash;
    private Long countedCash;
    private Long cashDiff;
    private String diffReason;
    private String summaryJson;
    private LocalDateTime openedAtUtc;
    private LocalDateTime closedAtUtc;
}
