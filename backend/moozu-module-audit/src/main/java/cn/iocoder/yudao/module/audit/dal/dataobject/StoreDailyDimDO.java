package cn.iocoder.yudao.module.audit.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/** 门店营业日报分维度明细（门店级） */
@TableName("moozu_report_store_daily_dim")
@Data
@EqualsAndHashCode(callSuper = true)
public class StoreDailyDimDO extends StoreBaseDO {

    public static final String PAY_METHOD = "PAY_METHOD";
    public static final String CATEGORY = "CATEGORY";
    public static final String ROOM = "ROOM";
    public static final String TECHNICIAN = "TECHNICIAN";
    public static final String MEMBER_LEVEL = "MEMBER_LEVEL";
    public static final String ANOMALY_TYPE = "ANOMALY_TYPE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private LocalDate businessDate;
    private String dimType;
    private String dimCode;
    private String dimName;
    private Long amount;
    private Integer qty;
    private Long minutes;
    private Long extraAmount;
    private Integer ratioBps;

}
