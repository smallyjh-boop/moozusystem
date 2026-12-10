package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.FloorMapDO;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 门店级：store_id 条件由拦截器自动拼接 */
@Mapper
public interface FloorMapMapper extends BaseMapperX<FloorMapDO> {

    default FloorMapDO selectDraft(Long floorId) {
        return selectOne(new LambdaQueryWrapperX<FloorMapDO>()
                .eq(FloorMapDO::getFloorId, floorId).eq(FloorMapDO::getStatus, FloorMapDO.STATUS_DRAFT));
    }

    /** 所有草稿的摘要（不取大字段） */
    default List<FloorMapDO> selectDraftHeads() {
        return selectList(new LambdaQueryWrapperX<FloorMapDO>()
                .select(FloorMapDO::getId, FloorMapDO::getFloorId, FloorMapDO::getVersion, FloorMapDO::getRevision,
                        FloorMapDO::getStatus, FloorMapDO::getUpdateTime)
                .eq(FloorMapDO::getStatus, FloorMapDO.STATUS_DRAFT));
    }

    /** 某楼层最新已发布版本 */
    default FloorMapDO selectLatestPublished(Long floorId) {
        // 先取摘要找最大版本，再按主键取整行（避免把历史版本的大字段全读出来）
        return selectList(new LambdaQueryWrapperX<FloorMapDO>()
                .select(FloorMapDO::getId, FloorMapDO::getVersion)
                .eq(FloorMapDO::getFloorId, floorId).eq(FloorMapDO::getStatus, FloorMapDO.STATUS_PUBLISHED)
                .isNull(FloorMapDO::getRetiredAtUtc)
                .orderByDesc(FloorMapDO::getVersion))
                .stream().findFirst().map(head -> selectById(head.getId())).orElse(null);
    }

    /** 所有已发布版本的摘要（不取大字段），用于找每层最新版本 */
    default List<FloorMapDO> selectPublishedHeads() {
        return selectList(new LambdaQueryWrapperX<FloorMapDO>()
                .select(FloorMapDO::getId, FloorMapDO::getFloorId, FloorMapDO::getVersion, FloorMapDO::getStatus,
                        FloorMapDO::getPublishedAtUtc)
                .eq(FloorMapDO::getStatus, FloorMapDO.STATUS_PUBLISHED)
                .isNull(FloorMapDO::getRetiredAtUtc));
    }

    /** 删除楼层时：已发布版本标记失效（不删，只作历史保留；失效后不再对外提供），返回标记行数 */
    default int retirePublishedByFloor(Long floorId, java.time.LocalDateTime nowUtc) {
        FloorMapDO update = new FloorMapDO();
        update.setRetiredAtUtc(nowUtc);
        return update(update, new LambdaUpdateWrapper<FloorMapDO>()
                .eq(FloorMapDO::getFloorId, floorId)
                .eq(FloorMapDO::getStatus, FloorMapDO.STATUS_PUBLISHED)
                .isNull(FloorMapDO::getRetiredAtUtc));
    }

    /** 删除楼层时：逻辑删除该楼层的草稿 */
    default int deleteDraftByFloor(Long floorId) {
        return delete(new LambdaQueryWrapperX<FloorMapDO>()
                .eq(FloorMapDO::getFloorId, floorId).eq(FloorMapDO::getStatus, FloorMapDO.STATUS_DRAFT));
    }

    /** 乐观锁更新草稿：只有修订号仍为 expectedRevision 时成功 */
    default int updateDraftIfRevision(FloorMapDO draft, int expectedRevision) {
        return update(draft, new LambdaUpdateWrapper<FloorMapDO>()
                .eq(FloorMapDO::getId, draft.getId())
                .eq(FloorMapDO::getStatus, FloorMapDO.STATUS_DRAFT)
                .eq(FloorMapDO::getRevision, expectedRevision));
    }

}
