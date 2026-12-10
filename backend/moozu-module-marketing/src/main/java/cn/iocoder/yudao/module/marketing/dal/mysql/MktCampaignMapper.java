package cn.iocoder.yudao.module.marketing.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 营销活动（品牌级） */
@Mapper
public interface MktCampaignMapper extends BaseMapperX<MktCampaignDO> {

    default List<MktCampaignDO> selectListByStatus(String status) {
        return selectList(new LambdaQueryWrapperX<MktCampaignDO>().eq(MktCampaignDO::getStatus, status)
                .orderByAsc(MktCampaignDO::getId));
    }

    default List<MktCampaignDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<MktCampaignDO>().orderByDesc(MktCampaignDO::getId));
    }

}
