package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.SessionCancelAuditDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface SessionCancelAuditMapper extends BaseMapperX<SessionCancelAuditDO> {

    default SessionCancelAuditDO selectByIdempotencyKey(String key) {
        return selectOne(SessionCancelAuditDO::getIdempotencyKey, key);
    }

    default List<SessionCancelAuditDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<SessionCancelAuditDO>()
                .eq(SessionCancelAuditDO::getBusinessDate, businessDate)
                .orderByAsc(SessionCancelAuditDO::getCancelledAtUtc));
    }

}
