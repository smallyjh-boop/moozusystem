package cn.iocoder.yudao.module.marketing.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 触达记录（品牌级） */
@Mapper
public interface MktTouchMapper extends BaseMapperX<MktTouchDO> {

    default MktTouchDO selectByDedup(Long campaignId, Long memberId, String dedupKey) {
        return selectOne(MktTouchDO::getCampaignId, campaignId, MktTouchDO::getMemberId, memberId,
                MktTouchDO::getDedupKey, dedupKey);
    }

    /** 频控：窗口内实际发出（SENT / SENDING）的消息数 */
    default Long countSentSince(Long memberId, LocalDateTime sinceUtc) {
        return selectCount(new LambdaQueryWrapperX<MktTouchDO>().eq(MktTouchDO::getMemberId, memberId)
                .in(MktTouchDO::getStatus, MktTouchDO.SENT, MktTouchDO.SENDING)
                .ge(MktTouchDO::getTouchedAtUtc, sinceUtc));
    }

    /** 归因候选：窗口内触达过、尚未转化（最近的在前） */
    default List<MktTouchDO> selectAttributable(Long memberId, LocalDateTime sinceUtc, LocalDateTime untilUtc) {
        return selectList(new LambdaQueryWrapperX<MktTouchDO>().eq(MktTouchDO::getMemberId, memberId)
                .isNull(MktTouchDO::getConvertedBillId)
                .in(MktTouchDO::getStatus, MktTouchDO.SENT, MktTouchDO.COUPON_ONLY)
                .between(MktTouchDO::getTouchedAtUtc, sinceUtc, untilUtc)
                .orderByDesc(MktTouchDO::getTouchedAtUtc).last("LIMIT 1"));
    }

    default List<MktTouchDO> selectListByCampaign(Long campaignId) {
        return selectList(new LambdaQueryWrapperX<MktTouchDO>().eq(MktTouchDO::getCampaignId, campaignId)
                .orderByDesc(MktTouchDO::getId));
    }

    default List<MktTouchDO> selectListByMember(Long memberId) {
        return selectList(new LambdaQueryWrapperX<MktTouchDO>().eq(MktTouchDO::getMemberId, memberId)
                .orderByDesc(MktTouchDO::getId).last("LIMIT 200"));
    }

    @Update("UPDATE moozu_mkt_touch SET status = #{status}, provider_msg_id = #{msgId}, fail_reason = #{reason} "
            + "WHERE id = #{id} AND status = 'SENDING'")
    int finishSend(@Param("id") Long id, @Param("status") String status, @Param("msgId") String msgId,
                   @Param("reason") String reason);

    /** 到店转化（每条触达只归因一次） */
    @Update("UPDATE moozu_mkt_touch SET converted_bill_id = #{billId}, converted_store = #{storeId}, "
            + "converted_amount = #{amount}, converted_at_utc = #{now} WHERE id = #{id} AND converted_bill_id IS NULL")
    int convert(@Param("id") Long id, @Param("billId") Long billId, @Param("storeId") Long storeId,
                @Param("amount") long amount, @Param("now") LocalDateTime nowUtc);

}
