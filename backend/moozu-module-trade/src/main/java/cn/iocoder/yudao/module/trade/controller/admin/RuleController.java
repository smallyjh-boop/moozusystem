package cn.iocoder.yudao.module.trade.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.trade.dal.dataobject.RuleSetDO;
import cn.iocoder.yudao.module.trade.service.rule.RuleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 计价规则（品牌级）：发布规则版本（JSON：决策表 + CEL 表达式），门店在"修改门店"里绑定房费规则编号。
 */
@Tag(name = "管理后台 - 计价规则")
@RestController
@RequestMapping("/trade/rule")
@Validated
public class RuleController {

    @Resource
    private RuleService ruleService;

    @PostMapping(value = "/publish", consumes = "application/json")
    @Operation(summary = "发布规则版本（请求体为完整的规则版本 JSON；已发布版本不可修改）")
    @PreAuthorize("@ss.hasPermission('trade:rule:publish')")
    public CommonResult<RuleSetDO> publish(@RequestBody String contentJson) {
        return success(ruleService.publish(contentJson));
    }

    @GetMapping("/list")
    @Operation(summary = "已发布的规则版本")
    @PreAuthorize("@ss.hasPermission('trade:rule:query')")
    public CommonResult<List<RuleSetDO>> list(@RequestParam(value = "ruleId", required = false) String ruleId) {
        return success(ruleService.list(ruleId));
    }

}
