package cn.iocoder.yudao.module.member.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberVisitDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface BrandMemberVisitMapper extends BaseMapperX<BrandMemberVisitDO> {

    default BrandMemberVisitDO selectByBillId(Long billId) {
        return selectOne(BrandMemberVisitDO::getBillId, billId);
    }

    default List<BrandMemberVisitDO> selectListByMember(Long memberId) {
        return selectList(new LambdaQueryWrapperX<BrandMemberVisitDO>()
                .eq(BrandMemberVisitDO::getMemberId, memberId).orderByDesc(BrandMemberVisitDO::getId));
    }

}
