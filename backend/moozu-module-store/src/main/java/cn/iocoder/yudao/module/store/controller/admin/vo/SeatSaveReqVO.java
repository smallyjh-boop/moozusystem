package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 客位新增 / 修改：新增时 roomId 必填（客位号自动取该包房最大号 + 1），修改时 id 必填、只改名称 */
@Data
public class SeatSaveReqVO {
    private Long id;
    private Long roomId;
    @Size(max = 32, message = "客位名称最长 32 字")
    private String name;
}
