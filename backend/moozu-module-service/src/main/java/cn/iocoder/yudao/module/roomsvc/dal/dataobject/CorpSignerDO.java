package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 挂账签单人（品牌级） */
@TableName("moozu_svc_corp_signer")
@Data
@EqualsAndHashCode(callSuper = true)
public class CorpSignerDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long customerId;
    private String name;
    private Long accountId;
    /** 0 有效 1 停用 */
    private Integer status;
}
