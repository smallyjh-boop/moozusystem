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

/** 打印任务（门店级） */
@Mapper
public interface MoozuPayPrintJobMapper extends BaseMapperX<MoozuPayPrintJobDO> {

    default MoozuPayPrintJobDO selectByMsgId(String msgId) {
        return selectOne(MoozuPayPrintJobDO::getMsgId, msgId);
    }

    default List<MoozuPayPrintJobDO> selectListByRefId(Long refId) {
        return selectList(MoozuPayPrintJobDO::getRefId, refId);
    }

    @Update("UPDATE moozu_pay_print_job SET status = #{status}, result_detail = #{detail}, done_at_utc = #{now} "
            + "WHERE msg_id = #{msgId} AND status = 'SENT'")
    int markDone(@Param("msgId") String msgId, @Param("status") String status, @Param("detail") String detail,
                 @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_pay_print_job SET send_count = send_count + 1, status = 'SENT' WHERE id = #{id} AND status IN ('SENT', 'FAILED')")
    int markResent(@Param("id") Long id);

}
