package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 点单菜单分类（品牌级） */
@TableName("moozu_svc_category")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcCategoryDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String name;
    private Integer sort;
    /** 0 启用 1 停用 */
    private Integer status;
}
