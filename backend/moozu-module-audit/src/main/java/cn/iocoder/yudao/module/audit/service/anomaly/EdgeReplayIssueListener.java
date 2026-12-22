package cn.iocoder.yudao.module.audit.service.anomaly;

import cn.iocoder.yudao.module.edge.service.EdgeReplayIssueEvent;
import jakarta.annotation.Resource;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 断网重放一完成就把需要核实的结果登记成异常事件：日终核对可能在恢复联网之前已跑过，不能只等日终 */
@Component
public class EdgeReplayIssueListener {

    @Resource
    private AnomalyDetectionService anomalyDetectionService;

    @EventListener
    public void onReplayIssue(EdgeReplayIssueEvent event) {
        anomalyDetectionService.checkOfflineReplay(event.businessDate());
    }

}
