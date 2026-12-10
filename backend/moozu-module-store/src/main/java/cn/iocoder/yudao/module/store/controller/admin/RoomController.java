package cn.iocoder.yudao.module.store.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.store.controller.admin.vo.RoomSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import cn.iocoder.yudao.module.store.service.room.RoomService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@Tag(name = "管理后台 - 包房（门店级，需 store-id 请求头）")
@RestController
@RequestMapping("/store/room")
@Validated
@StoreRequired
public class RoomController {

    @Resource
    private RoomService roomService;

    @GetMapping("/floor-list")
    @Operation(summary = "楼层列表")
    @PreAuthorize("@ss.hasPermission('store:room:query')")
    public CommonResult<List<StoreFloorDO>> floorList() {
        return success(roomService.getFloorList());
    }

    @GetMapping("/list")
    @Operation(summary = "包房列表")
    @PreAuthorize("@ss.hasPermission('store:room:query')")
    public CommonResult<List<RoomDO>> list(@RequestParam(value = "floorId", required = false) Long floorId) {
        return success(roomService.getRoomList(floorId));
    }

    @PostMapping("/create")
    @Operation(summary = "新增包房")
    @PreAuthorize("@ss.hasPermission('store:room:create')")
    public CommonResult<Long> create(@Valid @RequestBody RoomSaveReqVO reqVO) {
        return success(roomService.createRoom(reqVO));
    }

    @PutMapping("/update")
    @Operation(summary = "修改包房")
    @PreAuthorize("@ss.hasPermission('store:room:update')")
    public CommonResult<Boolean> update(@Valid @RequestBody RoomSaveReqVO reqVO) {
        roomService.updateRoom(reqVO);
        return success(true);
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除包房")
    @PreAuthorize("@ss.hasPermission('store:room:delete')")
    public CommonResult<Boolean> delete(@RequestParam("id") Long id) {
        roomService.deleteRoom(id);
        return success(true);
    }

}
