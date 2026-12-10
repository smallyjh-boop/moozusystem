package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 打印任务（门店级） */
@TableName("moozu_pay_print_job")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayPrintJobDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String templateType;
    private Long refId;
    private Long deviceId;
    private String msgId;
    private String status;
    private String content;
    private Integer sendCount;
    private String resultDetail;
    private LocalDateTime createdAtUtc;
    private LocalDateTime doneAtUtc;
}
