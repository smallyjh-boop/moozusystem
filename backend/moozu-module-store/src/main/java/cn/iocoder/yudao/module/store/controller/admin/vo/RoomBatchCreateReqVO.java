package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/** 包房批量新增：一次事务，任一房号冲突（与已有包房或本批内部）整体失败，一间都不建 */
@Data
public class RoomBatchCreateReqVO {
    @NotEmpty(message = "至少一间包房")
    @Valid
    private List<RoomSaveReqVO> rooms;
}
