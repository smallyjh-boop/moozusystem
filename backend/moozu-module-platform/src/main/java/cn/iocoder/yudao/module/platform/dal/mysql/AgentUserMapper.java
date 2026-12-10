package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.AgentUserDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AgentUserMapper extends BaseMapperX<AgentUserDO> {

    default AgentUserDO selectByUserId(Long userId) {
        return selectOne(AgentUserDO::getUserId, userId);
    }

}
