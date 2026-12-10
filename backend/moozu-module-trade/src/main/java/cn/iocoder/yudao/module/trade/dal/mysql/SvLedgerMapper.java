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

    /** 每个账户的流水合计（对账用）；租户条件由拦截器追加。别名用小写下划线（PostgreSQL 会把未加引号的别名转小写） */
    @Select("SELECT account_id, SUM(principal_delta) AS principal_sum, SUM(bonus_delta) AS bonus_sum, "
            + "COUNT(*) AS entries FROM moozu_sv_ledger WHERE deleted = 0 GROUP BY account_id")
    List<Map<String, Object>> sumByAccount();

}
