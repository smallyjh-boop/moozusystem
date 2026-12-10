package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.PlatformBillItemDO;
import org.apache.ibatis.annotations.Mapper;
import java.util.List;

@Mapper
public interface PlatformBillItemMapper extends BaseMapperX<PlatformBillItemDO> {

    default List<PlatformBillItemDO> selectListByBill(Long billId) {
        return selectList(PlatformBillItemDO::getBillId, billId);
    }

}
