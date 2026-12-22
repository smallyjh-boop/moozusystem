package cn.iocoder.yudao.module.edge.service;

import java.time.LocalDate;

/**
 * 离线命令重放后有需要店长核实的结果（应收不一致、现金多收、命令被拒绝），见 {@link EdgeSyncService#replayIssues}。
 * 在上传请求线程内同步发布，处于门店上下文。
 */
public record EdgeReplayIssueEvent(LocalDate businessDate) {
}
