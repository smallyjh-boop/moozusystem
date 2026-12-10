package cn.iocoder.yudao.module.app.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniSubscribeDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 订阅消息授权额度（品牌级） */
@Mapper
public interface MiniSubscribeMapper extends BaseMapperX<MiniSubscribeDO> {

    default MiniSubscribeDO selectByOpenIdAndKey(String openId, String templateKey) {
        return selectOne(new LambdaQueryWrapperX<MiniSubscribeDO>()
                .eq(MiniSubscribeDO::getOpenId, openId)
                .eq(MiniSubscribeDO::getTemplateKey, templateKey));
    }

    @Update("UPDATE moozu_app_wx_subscribe SET quota = LEAST(quota + 1, 50) WHERE id = #{id}")
    int increase(@Param("id") Long id);

    /** 扣一次额度（条件更新，并发只扣到 0） */
    @Update("UPDATE moozu_app_wx_subscribe SET quota = quota - 1 WHERE id = #{id} AND quota > 0")
    int consume(@Param("id") Long id);

}
