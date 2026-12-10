package cn.iocoder.yudao.module.device.service;

import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.zip.CRC32;
import java.nio.charset.StandardCharsets;

/**
 * 设备影子的纯函数规则（单元测试覆盖）。
 *
 * <ul>
 *     <li>以下划线开头的键是云端内部标记（如 _manualUntilMs），不下发、不参与收敛判断</li>
 *     <li>firmware 键：期望 {"firmware":{"version","url","sha256","batchId"}}，与上报的 firmwareVersion 比较版本即可</li>
 *     <li>其他键：期望值与上报值相等</li>
 * </ul>
 */
public final class ShadowLogic {

    public static final String KEY_POWER = "power";
    public static final String KEY_FIRMWARE = "firmware";
    public static final String KEY_FIRMWARE_VERSION = "firmwareVersion";
    public static final String KEY_MANUAL_UNTIL = "_manualUntilMs";

    private ShadowLogic() {
    }

    /** 合并：patch 中值为 null 的键表示删除 */
    public static Map<String, Object> merge(Map<String, Object> base, Map<String, Object> patch) {
        Map<String, Object> out = new LinkedHashMap<>(base == null ? Map.of() : base);
        if (patch != null) {
            patch.forEach((k, v) -> {
                if (v == null) {
                    out.remove(k);
                } else {
                    out.put(k, v);
                }
            });
        }
        return out;
    }

    /** 是否已收敛：上报版本 >= 期望版本，且期望里每个（非内部）键都与上报一致 */
    public static boolean inSync(Map<String, Object> desired, long desiredVersion, Map<String, Object> reported,
                                 long reportedVersion) {
        if (reportedVersion < desiredVersion) {
            return false;
        }
        return keysMatch(desired, reported);
    }

    /** 期望里每个（非内部）键都与上报一致（不看版本：设备可能被手动改了状态） */
    public static boolean keysMatch(Map<String, Object> desired, Map<String, Object> reported) {
        Map<String, Object> r = reported == null ? Map.of() : reported;
        for (Map.Entry<String, Object> e : (desired == null ? Map.<String, Object>of() : desired).entrySet()) {
            String k = e.getKey();
            if (k.startsWith("_")) {
                continue;
            }
            if (KEY_FIRMWARE.equals(k)) {
                Object want = e.getValue() instanceof Map<?, ?> m ? m.get("version") : null;
                if (want != null && !Objects.equals(String.valueOf(want), firmwareVersion(r))) {
                    return false;
                }
                continue;
            }
            if (!Objects.equals(normalize(e.getValue()), normalize(r.get(k)))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 是否需要（重）下发：按实际可下发的内容判断（晚高峰被过滤掉的升级不算未收敛，避免整晚空转重发）
     */
    public static boolean needsDelivery(Map<String, Object> desired, long desiredVersion, Map<String, Object> reported,
                                        long reportedVersion, boolean upgradeBlackout) {
        return !inSync(deliverable(desired, upgradeBlackout), desiredVersion, reported, reportedVersion);
    }

    /** 上报里的固件版本（firmwareVersion 或 firmware.version） */
    public static String firmwareVersion(Map<String, Object> reported) {
        if (reported == null) {
            return null;
        }
        Object v = reported.get(KEY_FIRMWARE_VERSION);
        if (v == null && reported.get(KEY_FIRMWARE) instanceof Map<?, ?> m) {
            v = m.get("version");
        }
        return v == null ? null : String.valueOf(v);
    }

    /** 实际下发给设备的期望状态：去掉内部键；晚高峰去掉升级键 */
    public static Map<String, Object> deliverable(Map<String, Object> desired, boolean upgradeBlackout) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (desired != null) {
            desired.forEach((k, v) -> {
                if (!k.startsWith("_") && !(upgradeBlackout && KEY_FIRMWARE.equals(k))) {
                    out.put(k, v);
                }
            });
        }
        return out;
    }

    /** 门店当地时间是否落在禁止时段 [start, end)（可跨零点，如 18:00–04:00） */
    public static boolean inWindow(LocalTime local, LocalTime start, LocalTime end) {
        if (start.equals(end)) {
            return false;
        }
        if (start.isBefore(end)) {
            return !local.isBefore(start) && local.isBefore(end);
        }
        return !local.isBefore(start) || local.isBefore(end);
    }

    /** 灰度：设备编号 CRC32 mod 100 小于比例即入选（稳定：比例扩大时已入选的设备不变） */
    public static boolean grayPicked(String deviceCode, int percent) {
        if (percent >= 100) {
            return true;
        }
        if (percent <= 0) {
            return false;
        }
        CRC32 crc = new CRC32();
        crc.update(deviceCode.getBytes(StandardCharsets.UTF_8));
        return crc.getValue() % 100 < percent;
    }

    private static Object normalize(Object v) {
        // JSON 数字可能被解析成 Integer / Long / Double，统一比较
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        return v;
    }

}
