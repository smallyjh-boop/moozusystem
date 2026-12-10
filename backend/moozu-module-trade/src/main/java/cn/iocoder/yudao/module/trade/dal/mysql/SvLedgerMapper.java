package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvLedgerDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface SvLedgerMapper extends BaseMapperX<SvLedgerDO> {

    default SvLedgerDO selectByIdempotencyKey(String key) {
        return selectOne(SvLedgerDO::getIdempotencyKey, key);
    }

    /** 每个账户的流水合计（对账用）；租户条件由拦截器追加 */
    // 别名加双引号：PostgreSQL 会把未加引号的别名折成小写（MySQL 也接受带引号的别名）
    @Select("SELECT account_id AS \"accountId\", SUM(principal_delta) AS \"principalSum\", SUM(bonus_delta) AS \"bonusSum\", "
            + "COUNT(*) AS \"entries\" FROM moozu_sv_ledger WHERE deleted = 0 GROUP BY account_id")
    List<Map<String, Object>> sumByAccount();

}
