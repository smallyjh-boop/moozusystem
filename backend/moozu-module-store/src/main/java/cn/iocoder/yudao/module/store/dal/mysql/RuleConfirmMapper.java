package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.RuleConfirmDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 规则确认记录（租户拦截器自动加 tenant_id；门店范围由调用方按当前门店过滤） */
@Mapper
public interface RuleConfirmMapper extends BaseMapperX<RuleConfirmDO> {

    /** 品牌确认 + 指定门店的确认（storeId 为空时只有品牌确认），最新在前，最多 200 条 */
    default List<RuleConfirmDO> selectVisibleList(Long storeId) {
        LambdaQueryWrapperX<RuleConfirmDO> q = new LambdaQueryWrapperX<>();
        if (storeId == null) {
            q.eq(RuleConfirmDO::getConfirmLevel, RuleConfirmDO.LEVEL_BRAND);
        } else {
            q.and(w -> w.eq(RuleConfirmDO::getConfirmLevel, RuleConfirmDO.LEVEL_BRAND)
                    .or().eq(RuleConfirmDO::getScopeStoreId, storeId));
        }
        q.orderByDesc(RuleConfirmDO::getConfirmedAtUtc).orderByDesc(RuleConfirmDO::getId).last("LIMIT 200");
        return selectList(q);
    }

    /** 某范围最近一次确认 */
    default RuleConfirmDO selectLatest(String level, Long storeId) {
        LambdaQueryWrapperX<RuleConfirmDO> q = new LambdaQueryWrapperX<>();
        q.eq(RuleConfirmDO::getConfirmLevel, level);
        if (storeId != null) {
            q.eq(RuleConfirmDO::getScopeStoreId, storeId);
        }
        q.orderByDesc(RuleConfirmDO::getConfirmedAtUtc).orderByDesc(RuleConfirmDO::getId).last("LIMIT 1");
        return selectOne(q);
    }

}
