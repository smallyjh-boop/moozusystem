package cn.iocoder.yudao.module.edge.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.edge.dal.dataobject.EdgeCommandLogDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface EdgeCommandLogMapper extends BaseMapperX<EdgeCommandLogDO> {

    default EdgeCommandLogDO selectByIdempotencyKey(String key) {
        return selectOne(EdgeCommandLogDO::getIdempotencyKey, key);
    }

    default List<EdgeCommandLogDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapper<EdgeCommandLogDO>()
                .eq(EdgeCommandLogDO::getBusinessDate, businessDate)
                .orderByAsc(EdgeCommandLogDO::getGatewayId).orderByAsc(EdgeCommandLogDO::getSeq));
    }

}
