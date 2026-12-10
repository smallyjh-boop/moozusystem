package cn.iocoder.yudao.module.karaoke.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 包房点歌源绑定（门店级） */
@TableName("moozu_karaoke_room_binding")
@Data
@EqualsAndHashCode(callSuper = true)
public class KaraokeRoomBindingDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long roomId;
    /** ProviderMode 名称 */
    private String mode;
    private String providerCode;
    /** 点歌源配置 JSON（字符串键值） */
    private String providerConfig;
}
