package cn.iocoder.yudao.module.store.controller.admin.map;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.store.controller.admin.map.vo.RoomStatusVOs;
import cn.iocoder.yudao.module.store.service.map.RoomStatusService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@Tag(name = "管理后台 - 房态（门店级，需 store-id 请求头）")
@RestController
@RequestMapping("/store/room-status")
@Validated
@StoreRequired
public class RoomStatusController {

    @Resource
    private RoomStatusService roomStatusService;

    @GetMapping("/list")
    @Operation(summary = "房态聚合：所有包房的基础状态 + 叠加标记 + 当前会话、开台时长、应收预估")
    @PreAuthorize("@ss.hasPermission('store:room-status:query')")
    public CommonResult<RoomStatusVOs.StoreRoomStatus> list() {
        return success(roomStatusService.list());
    }

}
