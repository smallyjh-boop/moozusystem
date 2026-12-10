package cn.iocoder.yudao.module.marketing.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 充值送记录（品牌级） */
@Mapper
public interface MktRechargeGrantMapper extends BaseMapperX<MktRechargeGrantDO> {

    default MktRechargeGrantDO selectByIdempotencyKey(String key) {
        return selectOne(MktRechargeGrantDO::getIdempotencyKey, key);
    }

    default List<MktRechargeGrantDO> selectListByCampaign(Long campaignId) {
        return selectList(MktRechargeGrantDO::getCampaignId, campaignId);
    }

}
