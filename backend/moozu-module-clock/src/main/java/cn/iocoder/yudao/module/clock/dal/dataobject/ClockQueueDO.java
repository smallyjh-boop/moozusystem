package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 轮钟队列锁行（门店级，每店一行）：派钟先锁这一行，同一门店的派钟串行 */
@TableName("moozu_clock_queue")
@Data
@EqualsAndHashCode(callSuper = true)
public class ClockQueueDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long dispatchSeq;
}
