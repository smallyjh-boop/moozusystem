package cn.iocoder.yudao.module.app.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 包房贴纸最近一次打印的内容版本（门店级，每房一行）：自动判断贴纸是否过时。不存任何码或密钥 */
@TableName("moozu_app_room_sticker")
@Data
@EqualsAndHashCode(callSuper = true)
public class RoomStickerPrintDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long roomId;
    /** 印的包房码（moozu_app_scene.id） */
    private Long sceneId;
    /** 印的包房号 */
    private String roomNo;
    /** 断网码的网关、密钥版本、店内地址；没印断网码时为空 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String gatewayCode;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer gatewaySecretVersion;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String gatewayUrl;
    /** 印的 Wi-Fi 版本；0 = 没印 Wi-Fi */
    private Integer wifiRevision;
    private LocalDateTime printedAtUtc;

}
