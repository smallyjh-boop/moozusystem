package cn.iocoder.yudao.module.marketing.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 人群（品牌级） */
@TableName("moozu_mkt_segment")
@Data
@EqualsAndHashCode(callSuper = true)
public class MktSegmentDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String name;
    /** 圈选条件 JSON，见 SegmentConditions */
    private String conditions;
}
