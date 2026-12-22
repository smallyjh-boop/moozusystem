package cn.iocoder.yudao.module.edge.service;

import cn.iocoder.yudao.module.trade.service.reconcile.ReconcileCheck;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/** 每日对账扩展检查：断网收银重放中金额不一致、或现金没能入账的命令（店长核实前对账不平） */
@Component
public class EdgeOfflineReconcileCheck implements ReconcileCheck {

    @Resource
    private EdgeSyncService edgeSyncService;

    @Override
    public void check(LocalDate businessDate, List<String> mismatches) {
        for (EdgeSyncService.ReplayIssue i : edgeSyncService.replayIssues(businessDate)) {
            if (i.cash() > 0) {
                mismatches.add(String.format("断网现金未入账 %d（会话 %s）：%s", i.cash(), i.sessionId(), i.msg()));
            } else if (!i.rejected()) {
                mismatches.add(String.format("断网重放金额不一致（会话 %s，%s）：%s", i.sessionId(), i.commandType(), i.msg()));
            }
        }
    }

}
