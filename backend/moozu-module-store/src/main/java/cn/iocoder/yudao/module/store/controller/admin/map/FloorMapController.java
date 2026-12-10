package cn.iocoder.yudao.module.store.controller.admin.map;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.store.controller.admin.map.vo.FloorMapVOs;
import cn.iocoder.yudao.module.store.dal.dataobject.FloorMapLocatorDO;
import cn.iocoder.yudao.module.store.service.map.FloorMapService;
import cn.iocoder.yudao.module.store.service.map.PublishedFloorMap;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 楼层地图（门店级，需 store-id 请求头）：草稿 / 发布 / 员工版与顾客版 / 定位码。
 * TODO 顾客小程序走 app-api（只开放顾客版与定位码解析，按会员所在包房高亮）。
 */
@Tag(name = "管理后台 - 楼层地图")
@RestController
@RequestMapping("/store/floor-map")
@Validated
@StoreRequired
public class FloorMapController {

    @Resource
    private FloorMapService floorMapService;

    @GetMapping("/floor-list")
    @Operation(summary = "各楼层地图概况（草稿修订号、最新发布版本）")
    @PreAuthorize("@ss.hasPermission('store:floor-map:query')")
    public CommonResult<List<FloorMapVOs.FloorSummary>> floorList() {
        return success(floorMapService.listFloors());
    }

    @GetMapping("/draft")
    @Operation(summary = "楼层地图草稿（没有则返回 null）")
    @PreAuthorize("@ss.hasPermission('store:floor-map:query')")
    public CommonResult<FloorMapVOs.DraftResp> draft(@RequestParam("floorId") Long floorId) {
        return success(floorMapService.getDraft(floorId));
    }

    @PutMapping("/save-draft")
    @Operation(summary = "保存草稿（返回新修订号）")
    @PreAuthorize("@ss.hasPermission('store:floor-map:update')")
    public CommonResult<Integer> saveDraft(@Valid @RequestBody FloorMapVOs.SaveDraftReq req) {
        return success(floorMapService.saveDraft(req));
    }

    @PostMapping("/generate-draft")
    @Operation(summary = "按楼层与包房自动生成方格地图草稿（开店向导）")
    @PreAuthorize("@ss.hasPermission('store:floor-map:update')")
    public CommonResult<List<Long>> generateDraft(@RequestBody FloorMapVOs.GenerateReq req) {
        return success(floorMapService.generateDraft(req.getFloorId(), req.isOverwrite()));
    }

    @PostMapping("/publish")
    @Operation(summary = "发布：校验包房、版本号 +1、生成员工版与顾客版")
    @PreAuthorize("@ss.hasPermission('store:floor-map:publish')")
    public CommonResult<FloorMapVOs.PublishResp> publish(@RequestParam("floorId") Long floorId) {
        return success(floorMapService.publish(floorId));
    }

    @GetMapping("/published")
    @Operation(summary = "某楼层最新已发布地图（audience = STAFF 员工版 / CUSTOMER 顾客版）")
    @PreAuthorize("@ss.hasPermission('store:floor-map:query')")
    public CommonResult<PublishedFloorMap> published(
            @RequestParam("floorId") Long floorId,
            @RequestParam(value = "audience", defaultValue = "STAFF") @Pattern(regexp = "STAFF|CUSTOMER") String audience) {
        return success(floorMapService.getPublished(floorId, audience));
    }

    @GetMapping("/published-list")
    @Operation(summary = "门店所有楼层的最新已发布地图")
    @PreAuthorize("@ss.hasPermission('store:floor-map:query')")
    public CommonResult<List<PublishedFloorMap>> publishedList(
            @RequestParam(value = "audience", defaultValue = "STAFF") @Pattern(regexp = "STAFF|CUSTOMER") String audience) {
        return success(floorMapService.listPublished(audience));
    }

    // ==================== 定位码 ====================

    @GetMapping("/locator/list")
    @Operation(summary = "定位码列表")
    @PreAuthorize("@ss.hasPermission('store:floor-map:query')")
    public CommonResult<List<FloorMapLocatorDO>> locatorList(@RequestParam(value = "floorId", required = false) Long floorId) {
        return success(floorMapService.listLocators(floorId));
    }

    @PostMapping("/locator/save")
    @Operation(summary = "新增 / 修改定位码（下次发布时写进地图 JSON）")
    @PreAuthorize("@ss.hasPermission('store:floor-map:update')")
    public CommonResult<Long> locatorSave(@Valid @RequestBody FloorMapVOs.LocatorSaveReq req) {
        return success(floorMapService.saveLocator(req));
    }

    @DeleteMapping("/locator/delete")
    @Operation(summary = "删除定位码")
    @PreAuthorize("@ss.hasPermission('store:floor-map:update')")
    public CommonResult<Boolean> locatorDelete(@RequestParam("id") Long id) {
        floorMapService.deleteLocator(id);
        return success(true);
    }

    @GetMapping("/locator/resolve")
    @Operation(summary = "扫定位码：定位码 + 所在楼层顾客版地图（你在这里）")
    @PreAuthorize("@ss.hasPermission('store:floor-map:query')")
    public CommonResult<Map<String, Object>> locatorResolve(@RequestParam("code") String code) {
        return success(floorMapService.resolveLocator(code));
    }

}
