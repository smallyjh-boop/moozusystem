package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 门店菜单设置（门店级）：没有记录 = 上架、未售罄、品牌价 */
@TableName("moozu_svc_store_sku")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcStoreSkuDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long skuId;
    private Boolean onShelf;
    private Boolean soldOut;
    /** 门店价，为空用品牌价 */
    private Long priceOverride;
}
