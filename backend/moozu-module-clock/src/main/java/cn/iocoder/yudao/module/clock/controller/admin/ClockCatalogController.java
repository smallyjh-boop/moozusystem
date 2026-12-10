package cn.iocoder.yudao.module.clock.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.clock.dal.dataobject.ServiceItemDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.service.ServiceItemService;
import cn.iocoder.yudao.module.clock.service.TechnicianService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 钟房基础资料（品牌级，不需要 store-id）：服务项目、技师档案与技能。
 */
@Tag(name = "管理后台 - 钟房基础资料（服务项目、技师档案）")
@RestController
@RequestMapping("/clock")
@Validated
public class ClockCatalogController {

    @Resource
    private ServiceItemService itemService;
    @Resource
    private TechnicianService technicianService;

    @Data
    public static class ItemSaveReq {
        private Long id;
        @NotBlank @Size(max = 32) private String code;
        @NotBlank @Size(max = 64) private String name;
        @NotBlank @Size(max = 32) private String category;
        @NotNull @Min(1) @Max(1440) private Integer durationMinutes;
        @NotNull @PositiveOrZero private Long price;
        @NotBlank @Size(min = 3, max = 3) private String currency;
        @Size(max = 64) private String commissionRuleId;
        @Min(0) @Max(1) private Integer status;
        private Integer sort;
    }

    @Data
    public static class TechnicianSaveReq {
        private Long id;
        @NotNull private Long userId;
        @NotBlank @Size(max = 32) private String techNo;
        @NotBlank @Size(max = 64) private String name;
        @NotBlank @Size(max = 32) private String level;
        @Min(0) @Max(1) private Integer status;
        /** 可做的服务项目 */
        private List<Long> skillItemIds;
    }

    @PostMapping("/item/save")
    @Operation(summary = "新增 / 修改服务项目（时长、价格、类别、提成规则）")
    @PreAuthorize("@ss.hasPermission('clock:item:save')")
    public CommonResult<ServiceItemDO> saveItem(@Valid @RequestBody ItemSaveReq req) {
        ServiceItemDO item = new ServiceItemDO();
        item.setId(req.getId());
        item.setCode(req.getCode().trim());
        item.setName(req.getName().trim());
        item.setCategory(req.getCategory());
        item.setDurationMinutes(req.getDurationMinutes());
        item.setPrice(req.getPrice());
        item.setCurrency(req.getCurrency());
        item.setCommissionRuleId(req.getCommissionRuleId());
        item.setStatus(req.getStatus());
        item.setSort(req.getSort());
        return success(itemService.save(item));
    }

    @GetMapping("/item/list")
    @Operation(summary = "服务项目列表")
    @PreAuthorize("@ss.hasPermission('clock:item:query')")
    public CommonResult<List<ServiceItemDO>> listItems() {
        return success(itemService.list());
    }

    @PostMapping("/technician/save")
    @Operation(summary = "新增 / 修改技师档案（关联后台用户、工号、等级、技能）")
    @PreAuthorize("@ss.hasPermission('clock:technician:save')")
    public CommonResult<TechnicianService.TechnicianView> saveTechnician(@Valid @RequestBody TechnicianSaveReq req) {
        TechnicianDO t = new TechnicianDO();
        t.setId(req.getId());
        t.setUserId(req.getUserId());
        t.setTechNo(req.getTechNo().trim());
        t.setName(req.getName().trim());
        t.setLevel(req.getLevel().trim());
        t.setStatus(req.getStatus());
        return success(technicianService.save(t, req.getSkillItemIds()));
    }

    @GetMapping("/technician/list")
    @Operation(summary = "技师档案列表（含技能）；在店工作状态见钟房看板")
    @PreAuthorize("@ss.hasPermission('clock:technician:query')")
    public CommonResult<List<TechnicianService.TechnicianView>> listTechnicians() {
        return success(technicianService.list());
    }

    @GetMapping("/technician/get")
    @Operation(summary = "技师档案详情")
    @PreAuthorize("@ss.hasPermission('clock:technician:query')")
    public CommonResult<TechnicianService.TechnicianView> getTechnician(@RequestParam("id") Long id) {
        return success(technicianService.get(id));
    }

}
