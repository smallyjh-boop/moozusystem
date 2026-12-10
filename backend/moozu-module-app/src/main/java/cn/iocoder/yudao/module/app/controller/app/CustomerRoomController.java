package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniSceneDO;
import cn.iocoder.yudao.module.app.service.CustomerQueryService;
import cn.iocoder.yudao.module.app.service.CustomerRoomService;
import cn.iocoder.yudao.module.app.service.MiniSceneService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.store.service.map.PublishedFloorMap;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客 - 扫码进包房、包房信息、顾客版地图、扫码解析、加钟预览 / 确认（/app-api/customer/*，必须带 tenant-id 头）。
 * 会话令牌在请求头 room-token；会话、包房、门店一律取自令牌，不收客户端传的编号。
 */
@Tag(name = "顾客 - 包房（扫码进入）")
@RestController
@RequestMapping("/customer")
@Validated
@PermitAll
public class CustomerRoomController {

    @Resource
    private CustomerRoomService customerRoomService;
    @Resource
    private CustomerQueryService customerQueryService;
    @Resource
    private MiniSceneService miniSceneService;
    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private ClockOrderService clockOrderService;

    @Data
    public static class EnterReq {
        @NotBlank @Size(max = 32) private String scene;
    }

    @Data
    public static class ExtReq {
        @NotBlank @Size(max = 128) private String extToken;
    }

    @Data
    public static class SceneResult {
        private String sceneType;
        /** CLOCK_EXT：加钟一次性令牌（从码里解出）与预览 */
        private String extToken;
        private ClockOrderService.ExtensionPreview extension;
    }

    @PostMapping("/room/enter")
    @Operation(summary = "扫包房码进入：scene → 顾客会话令牌（只能操作本包房当前会话；带 member-token 时关联会员）")
    public CommonResult<CustomerRoomService.EnterResult> enter(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken,
            @Valid @RequestBody EnterReq req) {
        return success(customerRoomService.enter(req.getScene(), miniTokenService.optionalMember(memberToken)));
    }

    @GetMapping("/room/info")
    @Operation(summary = "当前包房信息（会话结束后令牌失效）")
    public CommonResult<CustomerRoomService.RoomInfo> info(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        return success(customerRoomService.info(miniTokenService.requireRoom(roomToken)));
    }

    @GetMapping("/floor-map/list")
    @Operation(summary = "门店所有楼层的顾客版地图（不含员工元素和包房状态）")
    public CommonResult<List<PublishedFloorMap>> floorMaps(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        return success(customerQueryService.floorMaps(miniTokenService.requireRoom(roomToken)));
    }

    @GetMapping("/floor-map/locator/resolve")
    @Operation(summary = "定位码解析（走廊二维码）：位置、朝向、所在楼层顾客版地图")
    public CommonResult<CustomerQueryService.LocatorView> locator(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @RequestParam("code") @Size(max = 64) String code) {
        return success(customerQueryService.resolveLocator(miniTokenService.requireRoom(roomToken), code));
    }

    @GetMapping("/scene/resolve")
    @Operation(summary = "扫码解析：返回码类型；加钟确认码同时返回加钟预览（不需要会话令牌）")
    public CommonResult<SceneResult> resolve(@RequestParam("scene") @Size(max = 32) String scene) {
        MiniSceneService.Resolved r = miniSceneService.resolve(scene);
        SceneResult result = new SceneResult();
        result.setSceneType(r.sceneType());
        if (MiniSceneDO.TYPE_CLOCK_EXT.equals(r.sceneType())) {
            result.setExtToken(r.secret());
            result.setExtension(clockOrderService.previewByToken(r.secret()));
        }
        return success(result);
    }

    @PostMapping("/clock/extension/preview")
    @Operation(summary = "加钟预览：项目、加几个钟、金额、技师工号、有效期（不消耗令牌）")
    public CommonResult<ClockOrderService.ExtensionPreview> preview(@Valid @RequestBody ExtReq req) {
        return success(clockOrderService.previewByToken(req.getExtToken()));
    }

    @PostMapping("/clock/extension/confirm")
    @Operation(summary = "顾客确认加钟（凭一次性令牌；与 /admin-api/clock/customer/extension/confirm 相同）")
    public CommonResult<ClockOrderService.ConfirmResult> confirm(@Valid @RequestBody ExtReq req) {
        return success(clockOrderService.confirmByToken(req.getExtToken()));
    }

}
