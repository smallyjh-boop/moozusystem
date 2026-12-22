package cn.iocoder.yudao.module.app.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/** 本店顾客 Wi-Fi（门店级，每店一行）：印在包房贴纸上。密码只存密文，只有打印权限的人能取，不经任何顾客接口下发 */
@TableName("moozu_app_guest_wifi")
@Data
@EqualsAndHashCode(callSuper = true)
public class StoreGuestWifiDO extends StoreBaseDO {

    public static final String WPA = "WPA";
    public static final String OPEN = "OPEN";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    /** 名称；空 = 不印 Wi-Fi */
    private String ssid;
    /** WPA（含 WPA2 / WPA3）/ OPEN 无密码 */
    private String security;
    @ToString.Exclude
    private String passwordCipher;
    /** 隐藏网络（手机搜不到名称） */
    private Boolean hidden;
    /** 每次内容变化 +1，用来判断已打印的贴纸是否过时 */
    private Integer revision;

}
