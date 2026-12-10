package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 挂账单位（品牌级） */
@TableName("moozu_svc_corp_customer")
@Data
@EqualsAndHashCode(callSuper = true)
public class CorpCustomerDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String code;
    private String name;
    private Long creditLimit;
    private Long usedAmount;
    private String currency;
    private Integer termDays;
    private String contactName;
    private Long contactAccountId;
    /** 0 正常 1 停用 */
    private Integer status;
    private String remark;
}
