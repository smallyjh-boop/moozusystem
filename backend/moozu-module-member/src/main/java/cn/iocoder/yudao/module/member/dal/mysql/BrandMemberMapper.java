package cn.iocoder.yudao.module.member.dal.mysql;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.Collection;

/** 品牌会员（品牌级，租户拦截器自动带 tenant_id） */
@Mapper
public interface BrandMemberMapper extends BaseMapperX<BrandMemberDO> {

    default BrandMemberDO selectByAccountId(Long accountId) {
        return selectOne(BrandMemberDO::getAccountId, accountId);
    }

    /**
     * 分页：accountId 非空时精确匹配（手机号盲索引查到的全局账号）；ids 非空时限定在其中（按标签筛出的会员）；
     * nicknameLike 非空时昵称包含匹配（调用方已转义 LIKE 通配符）。
     */
    default PageResult<BrandMemberDO> selectPage(PageParam page, Long accountId, Collection<Long> ids,
                                                 String levelCode, Integer status, String nicknameLike) {
        return selectPage(page, new LambdaQueryWrapperX<BrandMemberDO>()
                .eqIfPresent(BrandMemberDO::getAccountId, accountId)
                .likeIfPresent(BrandMemberDO::getNickname, nicknameLike)
                .inIfPresent(BrandMemberDO::getId, ids)
                .eqIfPresent(BrandMemberDO::getLevelCode, levelCode)
                .eqIfPresent(BrandMemberDO::getStatus, status)
                .orderByDesc(BrandMemberDO::getId));
    }

    /**
     * 到店累加（在结账事务内调用，同时锁住会员行，串行化同一会员的统计更新）。
     * 累计消费只累加与 spend_currency 相同币种的金额；首次消费确定币种。
     */
    @Update("UPDATE moozu_member SET visit_count = visit_count + 1, "
            + "total_spend = CASE WHEN spend_currency IS NULL OR spend_currency = #{currency} THEN total_spend + #{amount} ELSE total_spend END, "
            + "spend_currency = COALESCE(spend_currency, #{currency}), "
            + "last_visit_date = CASE WHEN last_visit_date IS NULL OR last_visit_date < #{date} THEN #{date} ELSE last_visit_date END "
            + "WHERE id = #{id}")
    int addVisit(@Param("id") Long id, @Param("amount") long amount, @Param("currency") String currency,
                 @Param("date") LocalDate businessDate);

    @Update("UPDATE moozu_member SET favorite_store_id = #{storeId} WHERE id = #{id}")
    int updateFavoriteStore(@Param("id") Long id, @Param("storeId") Long storeId);

    @Update("UPDATE moozu_member SET level_code = #{levelCode} WHERE id = #{id}")
    int updateLevel(@Param("id") Long id, @Param("levelCode") String levelCode);

}
