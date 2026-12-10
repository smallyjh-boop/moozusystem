package cn.iocoder.yudao.module.trade.service.sv;

import cn.iocoder.yudao.module.member.api.MemberOpeningBalanceWriter;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/** 会员导入的储值期初流水（实现会员模块的扩展点）：写 OPENING 流水，余额 = 流水合计，对账照常平衡 */
@Component
public class TradeMemberOpeningBalanceWriter implements MemberOpeningBalanceWriter {

    @Resource
    private StoredValueService storedValueService;

    @Override
    public Long writeOpeningInTransaction(Long memberId, long principal, long bonus, String idempotencyKey) {
        return storedValueService.creditInTransaction(memberId, principal, bonus, StoredValueService.ENTRY_OPENING,
                "MEMBER_IMPORT", null, idempotencyKey).getId();
    }

}
