package cn.iocoder.yudao.module.store.isolation;

import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import cn.iocoder.yudao.framework.store.core.web.StoreAccessChecker;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.*;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 架构规则（ArchUnit，进 CI）：
 * <ol>
 *     <li>moozu-module-* 不得直接依赖芋道模块的 dal 包（DO、Mapper），只能通过芋道模块的 api 包</li>
 *     <li>门店级接口：直接使用 StoreBaseDO 实体的 Controller 必须标 @StoreRequired；
 *     替代规则——品牌级管理接口（按参数 storeId 操作某家门店）可以不标，但必须依赖 StoreAccessChecker 校验可访问门店，
 *     并在 Service 里用 StoreUtils.execute(storeId, ...) 切换门店上下文</li>
 *     <li>StoreBaseDO 子类不得再声明 storeId 字段（会遮蔽基类上 insertStrategy/updateStrategy = NEVER 的配置，绕过门店上下文）</li>
 *     <li>moozu-module-* 不得直接改写租户 / 门店上下文（TenantContextHolder / StoreContextHolder 的 set / clear），
 *     只能用 TenantUtils / StoreUtils / @TenantIgnore / @StoreIgnore（这些都在隔离白名单里登记）</li>
 * </ol>
 *
 * 导入范围：backend/moozu-module-* 和 moozu-framework-* 的 target/classes（新模块编译后自动纳入）。
 */
class StoreIsolationArchTest {

    private static JavaClasses moozuModuleClasses;
    private static Set<String> moozuModulePackages;

    @BeforeAll
    static void importClasses() {
        Path backend = locateBackendRoot();
        List<Path> moduleOutputs;
        try (Stream<Path> dirs = Files.list(backend)) {
            moduleOutputs = dirs.filter(d -> d.getFileName().toString().startsWith("moozu-module-"))
                    .map(d -> d.resolve("target/classes"))
                    .filter(Files::isDirectory)
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        moozuModuleClasses = new ClassFileImporter().importPaths(moduleOutputs);
        // moozu 模块占用的 cn.iocoder.yudao.module.<x> 包名
        Pattern modulePkg = Pattern.compile("^cn\\.iocoder\\.yudao\\.module\\.(\\w+)");
        moozuModulePackages = moozuModuleClasses.stream()
                .map(c -> modulePkg.matcher(c.getPackageName()))
                .filter(Matcher::find)
                .map(m -> m.group(1))
                .collect(Collectors.toSet());
    }

    static Path locateBackendRoot() {
        for (Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath(); p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("yudao-server")) && Files.isDirectory(p.resolve("moozu-framework-store"))) {
                return p;
            }
        }
        throw new IllegalStateException("找不到 backend 根目录");
    }

    @Test
    void importedMoozuClasses() {
        assertFalse(moozuModuleClasses.isEmpty(), "没有导入到 moozu-module-* 的类，规则会空转");
        assertFalse(moozuModuleClasses.stream().noneMatch(c -> c.isAssignableTo(StoreBaseDO.class)), "没有找到 StoreBaseDO 子类");
    }

    // ========== 1. 只通过 api 包依赖芋道模块 ==========

    @Test
    void moozuModulesDoNotDependOnYudaoModuleDal() {
        DescribedPredicate<JavaClass> yudaoDal = new DescribedPredicate<>("芋道模块的 dal 包（cn.iocoder.yudao.module.<芋道模块>.dal..）") {
            @Override
            public boolean test(JavaClass c) {
                Matcher m = Pattern.compile("^cn\\.iocoder\\.yudao\\.module\\.(\\w+)\\.dal(\\.|$)").matcher(c.getPackageName());
                return m.find() && !moozuModulePackages.contains(m.group(1));
            }
        };
        ArchRule rule = noClasses().should().dependOnClassesThat(yudaoDal)
                .because("moozu 模块只能通过芋道模块的 api 包访问其数据（api 层负责租户语义），不能直接用 DO / Mapper");
        rule.check(moozuModuleClasses);
    }

    // ========== 2. 门店级 Controller ==========

    @Test
    void controllersUsingStoreEntitiesRequireStoreContext() {
        ArchCondition<JavaClass> condition = new ArchCondition<>("标注 @StoreRequired，或依赖 StoreAccessChecker 显式校验门店") {
            @Override
            public void check(JavaClass controller, ConditionEvents events) {
                Set<String> storeEntities = referencedStoreEntities(controller);
                if (storeEntities.isEmpty()) {
                    return;
                }
                boolean storeRequired = controller.isAnnotatedWith(StoreRequired.class)
                        || controller.getMethods().stream().filter(m -> m.getModifiers().contains(JavaModifier.PUBLIC))
                        .allMatch(m -> m.isAnnotatedWith(StoreRequired.class));
                boolean checksAccess = controller.getDirectDependenciesFromSelf().stream()
                        .anyMatch(d -> d.getTargetClass().isAssignableTo(StoreAccessChecker.class));
                if (!storeRequired && !checksAccess) {
                    events.add(SimpleConditionEvent.violated(controller, controller.getName()
                            + " 使用了门店级实体 " + storeEntities + "，但既没有 @StoreRequired，也没有依赖 StoreAccessChecker 校验门店"));
                }
            }
        };
        classes().that().areAnnotatedWith(RestController.class).should(condition).allowEmptyShould(true)
                .check(moozuModuleClasses);
    }

    /** Controller 直接引用（字段、方法签名含泛型参数、方法体）的 StoreBaseDO 子类 */
    static Set<String> referencedStoreEntities(JavaClass controller) {
        Set<JavaClass> involved = new HashSet<>();
        controller.getDirectDependenciesFromSelf().forEach(d -> involved.add(d.getTargetClass()));
        for (JavaMethod method : controller.getMethods()) {
            involved.addAll(method.getReturnType().getAllInvolvedRawTypes());
            method.getParameterTypes().forEach(t -> involved.addAll(t.getAllInvolvedRawTypes()));
        }
        return involved.stream()
                .filter(c -> !c.getName().equals(StoreBaseDO.class.getName()) && c.isAssignableTo(StoreBaseDO.class))
                .map(JavaClass::getSimpleName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    // ========== 3. StoreBaseDO 子类不得声明 storeId ==========

    @Test
    void storeEntitiesDoNotRedeclareStoreId() {
        ArchCondition<JavaClass> condition = new ArchCondition<>("不声明 storeId 字段（store_id 只能由门店上下文写入）") {
            @Override
            public void check(JavaClass entity, ConditionEvents events) {
                for (JavaClass c = entity; c != null && !c.getName().equals(StoreBaseDO.class.getName());
                     c = c.getRawSuperclass().orElse(null)) {
                    for (JavaField field : c.getFields()) {
                        if (field.getName().equalsIgnoreCase("storeId") || field.getName().equalsIgnoreCase("store_id")) {
                            events.add(SimpleConditionEvent.violated(entity, c.getName() + "." + field.getName()
                                    + " 遮蔽了 StoreBaseDO.storeId 的 FieldStrategy.NEVER，可能写入错误门店"));
                        }
                    }
                }
            }
        };
        classes().that().areAssignableTo(StoreBaseDO.class).and().doNotHaveFullyQualifiedName(StoreBaseDO.class.getName())
                .should(condition).check(moozuModuleClasses);
    }

    // ========== 4. 不直接改写隔离上下文 ==========

    @Test
    void moozuModulesDoNotMutateIsolationContextDirectly() {
        ArchRule rule = noClasses().should().callMethodWhere(new DescribedPredicate<>("改写 TenantContextHolder / StoreContextHolder") {
            @Override
            public boolean test(JavaMethodCall call) {
                String owner = call.getTargetOwner().getName();
                String name = call.getName();
                return (owner.equals(TenantContextHolder.class.getName()) || owner.equals(StoreContextHolder.class.getName()))
                        && (name.startsWith("set") || name.equals("clear"));
            }
        }).because("切换租户 / 门店上下文只能用 TenantUtils / StoreUtils / @TenantIgnore / @StoreIgnore（会自动恢复，且在白名单登记）");
        rule.check(moozuModuleClasses);
    }

    // ========== 5. 不手写 tenant_id（芋道 TenantBaseDO.tenantId 会覆盖上下文） ==========

    @Test
    void moozuModulesDoNotSetTenantIdOnEntities() {
        ArchRule rule = noClasses().should().callMethodWhere(new DescribedPredicate<>("调用 TenantBaseDO 子类的 setTenantId") {
            @Override
            public boolean test(JavaMethodCall call) {
                return call.getName().equals("setTenantId")
                        && call.getTargetOwner().isAssignableTo(cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO.class);
            }
        }).because("实体上显式设置的 tenantId 会进入 INSERT / UPDATE，越过租户上下文（芋道原有行为，见 CrossTenantStoreIsolationTest）");
        rule.check(moozuModuleClasses);
    }

    @Test
    void requestVosDoNotCarryTenantId() {
        ArchCondition<JavaClass> condition = new ArchCondition<>("不声明 tenantId 字段") {
            @Override
            public void check(JavaClass vo, ConditionEvents events) {
                for (JavaClass c = vo; c != null && c.getPackageName().startsWith("cn.iocoder.yudao.module");
                     c = c.getRawSuperclass().orElse(null)) {
                    for (JavaField f : c.getFields()) {
                        if (f.getName().equalsIgnoreCase("tenantId")) {
                            events.add(SimpleConditionEvent.violated(vo, c.getName() + ".tenantId：VO 经 BeanUtils 拷贝到 DO 后，"
                                    + "客户端就能指定租户"));
                        }
                    }
                }
            }
        };
        classes().that().haveSimpleNameEndingWith("VO").or().resideInAPackage("..vo..")
                .should(condition).allowEmptyShould(true).check(moozuModuleClasses);
    }

}
