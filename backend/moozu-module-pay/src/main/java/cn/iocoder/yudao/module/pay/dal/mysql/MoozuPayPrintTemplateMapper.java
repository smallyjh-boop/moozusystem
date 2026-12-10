package cn.iocoder.yudao.module.pay.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface MoozuPayPrintTemplateMapper extends BaseMapperX<MoozuPayPrintTemplateDO> {

    default MoozuPayPrintTemplateDO selectByType(String type) {
        return selectOne(MoozuPayPrintTemplateDO::getTemplateType, type);
    }

}
