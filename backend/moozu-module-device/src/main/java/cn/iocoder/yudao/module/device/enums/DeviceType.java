package cn.iocoder.yudao.module.device.enums;

/** 设备类型 */
public enum DeviceType {

    /** 门店网关（Go，本地 SQLite、租约与离线、代管继电器 / 打印机） */
    GATEWAY,
    /** 包房继电器（通电控制，防飞单） */
    RELAY,
    /** 包房播放盒（点歌队列以本地为准） */
    PLAYER_BOX,
    /** 打印机（ESC/POS） */
    PRINTER;

    public static DeviceType parse(String s) {
        for (DeviceType t : values()) {
            if (t.name().equals(s)) {
                return t;
            }
        }
        return null;
    }

}
