package cn.iocoder.yudao.module.infra.dal.mysql.file;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.infra.controller.admin.file.vo.file.FilePageReqVO;
import cn.iocoder.yudao.module.infra.dal.dataobject.file.FileDO;
import cn.iocoder.yudao.module.infra.service.file.FileTenantPathUtils;
import org.apache.ibatis.annotations.Mapper;

/**
 * 文件操作 Mapper
 *
 * @author 芋道源码
 */
@Mapper
public interface FileMapper extends BaseMapperX<FileDO> {

    default PageResult<FileDO> selectPage(FilePageReqVO reqVO) {
        return selectPage(reqVO, (Long) null);
    }

    /**
     * moozu 补丁：tenantId 非空时只查该租户的文件（按存储路径前缀，见 FileTenantPathUtils）
     */
    default PageResult<FileDO> selectPage(FilePageReqVO reqVO, Long tenantId) {
        LambdaQueryWrapperX<FileDO> query = new LambdaQueryWrapperX<>();
        if (tenantId != null) {
            query.and(w -> w.likeRight(FileDO::getPath, FileTenantPathUtils.privatePrefix(tenantId))
                    .or().likeRight(FileDO::getPath, FileTenantPathUtils.publicPrefix(tenantId)));
        }
        return selectPage(reqVO, query
                .likeIfPresent(FileDO::getPath, reqVO.getPath())
                .likeIfPresent(FileDO::getType, reqVO.getType())
                .betweenIfPresent(FileDO::getCreateTime, reqVO.getCreateTime())
                .orderByDesc(FileDO::getId));
    }

    default FileDO selectLatestByConfigIdAndPath(Long configId, String path) {
        return selectLastOne(new LambdaQueryWrapperX<FileDO>()
                .eq(FileDO::getConfigId, configId)
                .eq(FileDO::getPath, path)
                .orderByAsc(FileDO::getId));
    }

}
