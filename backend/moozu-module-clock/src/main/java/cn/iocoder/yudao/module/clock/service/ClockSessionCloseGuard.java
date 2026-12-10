package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.trade.service.bill.SessionCloseGuard;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.CLOCK_UNFINISHED;

/**
 * 结账 / 误开台取消前检查：会话（含并入的会话）还有已派或上钟中的钟 → 拦下，提示"有未下钟的技师"。
 * 交易模块在持有账单行锁后调用，派钟 / 下钟也先锁同一账单行，所以检查结果在事务内不会被改变。
 */
@Component
public class ClockSessionCloseGuard implements SessionCloseGuard {

    @Resource
    private ClockOrderMapper orderMapper;
    @Resource
    private TechnicianService technicianService;

    @Override
    public void beforeClose(List<Long> sessionIds, Action action) {
        List<ClockOrderDO> active = orderMapper.selectActiveListBySessionIds(sessionIds);
        if (active.isEmpty()) {
            return;
        }
        Map<Long, TechnicianDO> techs = technicianService.mapByIds(
                active.stream().map(ClockOrderDO::getTechnicianId).distinct().toList());
        String names = active.stream()
                .map(o -> {
                    TechnicianDO t = techs.get(o.getTechnicianId());
                    return (t != null ? t.getTechNo() + " 号" : "技师") + " " + o.getItemName()
                            + (ClockOrderDO.DISPATCHED.equals(o.getStatus()) ? "（待上钟）" : "（上钟中）");
                })
                .collect(Collectors.joining("、"));
        throw exception(CLOCK_UNFINISHED, names);
    }

}
