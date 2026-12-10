package cn.iocoder.yudao.module.store.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 房型
 */
@Getter
@AllArgsConstructor
public enum RoomTypeEnum {

    KTV_SMALL("K歌小包", 0),
    KTV_MEDIUM("K歌中包", 0),
    KTV_LARGE("K歌大包", 0),
    KTV_VIP("K歌豪华包", 0),
    SPA("足疗房", 2),
    KTV_SPA("K歌+足疗房", 2);

    private final String label;
    /** 默认客位（床位）数 */
    private final int defaultSeatCount;

    /** 解析房型，不合法时抛业务异常 */
    public static RoomTypeEnum parse(String value) {
        for (RoomTypeEnum type : values()) {
            if (type.name().equals(value)) {
                return type;
            }
        }
        throw cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception(
                ErrorCodeConstants.ROOM_TYPE_INVALID, value);
    }

}
