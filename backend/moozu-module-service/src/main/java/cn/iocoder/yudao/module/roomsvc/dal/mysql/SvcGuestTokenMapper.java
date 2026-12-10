package cn.iocoder.yudao.module.roomsvc.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 顾客会话令牌（门店级） */
@Mapper
public interface SvcGuestTokenMapper extends BaseMapperX<SvcGuestTokenDO> {

    /** 按令牌摘要查（顾客请求不带门店）：调用方必须在 StoreUtils.executeIgnore 下调用，仍受租户隔离与行级安全 */
    default SvcGuestTokenDO selectByTokenHashAcrossStores(String tokenHash) {
        return selectOne(SvcGuestTokenDO::getTokenHash, tokenHash);
    }

}
