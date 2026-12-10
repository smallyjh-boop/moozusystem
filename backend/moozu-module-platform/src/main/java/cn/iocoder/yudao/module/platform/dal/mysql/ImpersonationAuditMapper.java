package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.ImpersonationAuditDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.util.List;

@Mapper
public interface ImpersonationAuditMapper extends BaseMapperX<ImpersonationAuditDO> {

    /** 品牌级：租户拦截器自动带当前品牌 */
    default List<ImpersonationAuditDO> selectListBySession(Long impersonationId) {
        return selectList(new LambdaQueryWrapperX<ImpersonationAuditDO>()
                .eqIfPresent(ImpersonationAuditDO::getImpersonationId, impersonationId)
                .orderByAsc(ImpersonationAuditDO::getOccurredAtUtc).orderByAsc(ImpersonationAuditDO::getId));
    }

}
