package cn.iocoder.yudao.module.marketing.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 营销退订（品牌级） */
@Mapper
public interface MktUnsubscribeMapper extends BaseMapperX<MktUnsubscribeDO> {

    default List<MktUnsubscribeDO> selectListByMember(Long memberId) {
        return selectList(MktUnsubscribeDO::getMemberId, memberId);
    }

    default MktUnsubscribeDO selectByMemberAndChannel(Long memberId, String channel) {
        return selectOne(MktUnsubscribeDO::getMemberId, memberId, MktUnsubscribeDO::getChannel, channel);
    }

}
