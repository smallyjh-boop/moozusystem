package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 预订锁行（门店级，每店一行） */
@TableName("moozu_svc_reservation_lock")
@Data
@EqualsAndHashCode(callSuper = true)
public class ReservationLockDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long lockSeq;
}
