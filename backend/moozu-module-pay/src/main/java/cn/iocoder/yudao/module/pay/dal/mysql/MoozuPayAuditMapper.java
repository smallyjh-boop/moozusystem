package cn.iocoder.yudao.module.pay.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 收银审计（品牌级，只追加） */
@Mapper
public interface MoozuPayAuditMapper extends BaseMapperX<MoozuPayAuditDO> {

    default List<MoozuPayAuditDO> selectListByStore(Long occurredStoreId, String action) {
        return selectList(new LambdaQueryWrapperX<MoozuPayAuditDO>()
                .eqIfPresent(MoozuPayAuditDO::getOccurredStoreId, occurredStoreId)
                .eqIfPresent(MoozuPayAuditDO::getAction, action)
                .orderByDesc(MoozuPayAuditDO::getCreatedAtUtc));
    }

}
