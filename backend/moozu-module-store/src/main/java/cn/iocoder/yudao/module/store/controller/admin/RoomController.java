package cn.iocoder.yudao.module.store.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.store.controller.admin.vo.FloorSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.RoomBatchCreateReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.RoomSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.SeatSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomSeatDO;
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

@Tag(name = "管理后台 - 楼层 / 包房 / 客位（门店级，需 store-id 请求头）")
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

    @PostMapping("/floor-create")
    @Operation(summary = "新增楼层（楼层号门店内唯一，负数为地下层）")
    @PreAuthorize("@ss.hasPermission('store:floor:create')")
    public CommonResult<Long> floorCreate(@Valid @RequestBody FloorSaveReqVO reqVO) {
        return success(roomService.createFloor(reqVO));
    }

    @PutMapping("/floor-update")
    @Operation(summary = "修改楼层")
    @PreAuthorize("@ss.hasPermission('store:floor:update')")
    public CommonResult<Boolean> floorUpdate(@Valid @RequestBody FloorSaveReqVO reqVO) {
        roomService.updateFloor(reqVO);
        return success(true);
    }

    @DeleteMapping("/floor-delete")
    @Operation(summary = "删除楼层：楼层下还有包房时拒绝")
    @PreAuthorize("@ss.hasPermission('store:floor:delete')")
    public CommonResult<Boolean> floorDelete(@RequestParam("id") Long id) {
        roomService.deleteFloor(id);
        return success(true);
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

    @PostMapping("/batch-create")
    @Operation(summary = "批量新增包房：一次事务，房号冲突整体失败（一间都不建），一次最多 200 间")
    @PreAuthorize("@ss.hasPermission('store:room:create')")
    public CommonResult<List<Long>> batchCreate(@Valid @RequestBody RoomBatchCreateReqVO reqVO) {
        return success(roomService.batchCreateRooms(reqVO.getRooms()));
    }

    @PutMapping("/update")
    @Operation(summary = "修改包房：seatCount 与现有客位数不同时增减客位（减少从最大号删起，在用的客位不能删）")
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

    @GetMapping("/seat-list")
    @Operation(summary = "客位列表（不传 roomId 返回本店全部客位）")
    @PreAuthorize("@ss.hasPermission('store:room:query')")
    public CommonResult<List<RoomSeatDO>> seatList(@RequestParam(value = "roomId", required = false) Long roomId) {
        return success(roomService.getSeatList(roomId));
    }

    @PostMapping("/seat-create")
    @Operation(summary = "新增客位：客位号取该包房最大号 + 1，每间最多 20 个")
    @PreAuthorize("@ss.hasPermission('store:seat:create')")
    public CommonResult<Long> seatCreate(@Valid @RequestBody SeatSaveReqVO reqVO) {
        return success(roomService.createSeat(reqVO));
    }

    @PutMapping("/seat-update")
    @Operation(summary = "修改客位名称")
    @PreAuthorize("@ss.hasPermission('store:seat:update')")
    public CommonResult<Boolean> seatUpdate(@Valid @RequestBody SeatSaveReqVO reqVO) {
        roomService.updateSeat(reqVO);
        return success(true);
    }

    @DeleteMapping("/seat-delete")
    @Operation(summary = "删除客位：有进行中的钟、或包房正在开台时拒绝")
    @PreAuthorize("@ss.hasPermission('store:seat:delete')")
    public CommonResult<Boolean> seatDelete(@RequestParam("id") Long id) {
        roomService.deleteSeat(id);
        return success(true);
    }

}
