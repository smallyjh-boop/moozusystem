package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 门店员工：员工与门店多对多，带岗位和有效期（借调） */
@TableName("moozu_store_staff")
@Data
@EqualsAndHashCode(callSuper = true)
public class StoreStaffDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    /** {@link cn.iocoder.yudao.module.store.enums.StaffRoleEnum} */
    private String staffRole;
    private LocalDateTime validFrom;
    private LocalDateTime validTo;
    /** 0 正常 1 停用 */
    private Integer status;
}
