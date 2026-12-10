package cn.iocoder.yudao.module.trade.service.fee;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

/**
 * 房费计算（占位实现）：按房型每小时单价 × 分钟数，四舍五入到最小货币单位。
 *
 * 正式实现将替换为规则引擎（CEL + 决策表，见 rules-poc/），按时段、日期类型、低消、规则版本计价。
 */
@Component
@ConfigurationProperties(prefix = "moozu.trade.room-fee")
@Data
public class RoomFeeCalculator {

    /** 房型 → 每小时单价（最小货币单位）；未配置的房型用 defaultPerHour */
    private Map<String, Long> perHour = new HashMap<>();
    private long defaultPerHour = 10000;

    public long perHour(String roomType) {
        return perHour.getOrDefault(roomType, defaultPerHour);
    }

    /** 分钟向下取整（不足 1 分钟不计），金额四舍五入 */
    public long fee(String roomType, LocalDateTime start, LocalDateTime end) {
        long minutes = Math.max(0, Duration.between(start, end).toMinutes());
        BigInteger[] qr = BigInteger.valueOf(perHour(roomType)).multiply(BigInteger.valueOf(minutes))
                .divideAndRemainder(BigInteger.valueOf(60));
        BigInteger result = qr[1].multiply(BigInteger.TWO).compareTo(BigInteger.valueOf(60)) >= 0
                ? qr[0].add(BigInteger.ONE) : qr[0];
        return result.longValueExact();
    }

    public static long minutes(LocalDateTime start, LocalDateTime end) {
        return Math.max(0, Duration.between(start, end).toMinutes());
    }

}
