package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/** 技师提成存档（门店级，每个钟一条，下钟时写入） */
@TableName("moozu_clock_commission")
@Data
@EqualsAndHashCode(callSuper = true)
public class ClockCommissionDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long orderId;
    private Long technicianId;
    private Long itemId;
    private LocalDate businessDate;
    private Boolean requested;
    private String technicianLevel;
    private Long itemAmount;
    private Long commissionAmount;
    private String currency;
    private String ruleId;
    private Long ruleVersion;
    /** 计价过程（JSON） */
    private String detail;
}
