package cn.iocoder.yudao.module.clock.service;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 轮钟排队策略（配置 clock.rotation.strategy）。纯函数：输入空闲技师，输出派钟顺序。
 */
public enum RotationStrategy {

    /** 按排队时间（上次下钟 / 签到 / 休息回来的时间）先后，先到先派 */
    FIFO_BY_LAST_END,
    /** 今日（营业日）钟数少者优先；钟数相同再按排队时间 */
    LEAST_CLOCKS_TODAY;

    /** 队列里的一名空闲技师 */
    public record Candidate(Long technicianId, String techNo, LocalDateTime queueAt) {}

    /**
     * 排序。排队时间为空（理论上不会）排最后；最终按工号兜底，保证顺序确定。
     *
     * @param clocksToday 技师今日钟数（仅 LEAST_CLOCKS_TODAY 使用）
     */
    public List<Candidate> order(List<Candidate> idle, Map<Long, Integer> clocksToday) {
        Comparator<Candidate> byQueue = Comparator.comparing(Candidate::queueAt,
                Comparator.nullsLast(Comparator.naturalOrder()));
        Comparator<Candidate> cmp = switch (this) {
            case FIFO_BY_LAST_END -> byQueue;
            case LEAST_CLOCKS_TODAY -> Comparator.<Candidate>comparingInt(c -> clocksToday.getOrDefault(c.technicianId(), 0))
                    .thenComparing(byQueue);
        };
        return idle.stream().sorted(cmp.thenComparing(Candidate::techNo, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

}
