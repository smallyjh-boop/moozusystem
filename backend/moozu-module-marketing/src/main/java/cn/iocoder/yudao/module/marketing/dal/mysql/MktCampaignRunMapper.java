package cn.iocoder.yudao.module.marketing.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 活动执行批次（品牌级） */
@Mapper
public interface MktCampaignRunMapper extends BaseMapperX<MktCampaignRunDO> {

    default MktCampaignRunDO selectByKey(Long campaignId, String runKey) {
        return selectOne(MktCampaignRunDO::getCampaignId, campaignId, MktCampaignRunDO::getRunKey, runKey);
    }

    default List<MktCampaignRunDO> selectListByCampaign(Long campaignId) {
        return selectList(new LambdaQueryWrapperX<MktCampaignRunDO>().eq(MktCampaignRunDO::getCampaignId, campaignId)
                .orderByDesc(MktCampaignRunDO::getId));
    }

}
