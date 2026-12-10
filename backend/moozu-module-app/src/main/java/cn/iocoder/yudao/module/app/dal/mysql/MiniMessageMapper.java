package cn.iocoder.yudao.module.app.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniMessageDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 订阅消息发送记录（品牌级） */
@Mapper
public interface MiniMessageMapper extends BaseMapperX<MiniMessageDO> {

    default MiniMessageDO selectByBizKey(String bizKey) {
        return selectOne(MiniMessageDO::getBizKey, bizKey);
    }

    default List<MiniMessageDO> selectRecent(String openId, String templateKey) {
        return selectList(new LambdaQueryWrapperX<MiniMessageDO>()
                .eqIfPresent(MiniMessageDO::getOpenId, openId)
                .eqIfPresent(MiniMessageDO::getTemplateKey, templateKey)
                .orderByDesc(MiniMessageDO::getId)
                .last("LIMIT 200"));
    }

}
