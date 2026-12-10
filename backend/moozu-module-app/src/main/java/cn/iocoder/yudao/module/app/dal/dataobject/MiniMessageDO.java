package cn.iocoder.yudao.module.app.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 订阅消息发送记录（品牌级） */
@TableName("moozu_app_wx_message")
@Data
@EqualsAndHashCode(callSuper = true)
public class MiniMessageDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    public static final String SENT = "SENT";
    public static final String FAILED = "FAILED";
    public static final String NO_QUOTA = "NO_QUOTA";

    private String openId;
    private String templateKey;
    private String templateId;
    private String page;
    private String dataJson;
    private String channel;
    private String status;
    private String error;
    private String bizKey;
    private LocalDateTime sentAtUtc;

}
