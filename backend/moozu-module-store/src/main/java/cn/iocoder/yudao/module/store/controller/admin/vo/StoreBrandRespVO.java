package cn.iocoder.yudao.module.store.controller.admin.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.time.LocalTime;

/** 品牌门店列表项：门店基本信息 + 经营主体名称 + 包房 / 客位统计（只含当前用户可访问的门店） */
@Data
public class StoreBrandRespVO {
    private Long id;
    private Long legalEntityId;
    private String legalEntityName;
    private String code;
    private String name;
    /** 0 营业 1 停业 */
    private Integer status;
    private String countryCode;
    private String timezone;
    private String currency;
    private LocalTime businessDayCutover;
    private Integer roomQuota;
    private String address;
    private String contactPhone;
    private LocalDateTime createTime;
    /** 包房数（含停用） */
    private Long roomCount;
    /** 停用包房数 */
    private Long disabledRoomCount;
    /** 客位数 */
    private Long seatCount;
}
