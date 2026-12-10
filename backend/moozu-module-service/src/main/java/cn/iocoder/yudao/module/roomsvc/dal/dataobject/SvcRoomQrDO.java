package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 包房二维码版本（门店级） */
@TableName("moozu_svc_room_qr")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcRoomQrDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long roomId;
    private Integer qrVersion;
    private LocalDateTime rotatedAtUtc;
}
