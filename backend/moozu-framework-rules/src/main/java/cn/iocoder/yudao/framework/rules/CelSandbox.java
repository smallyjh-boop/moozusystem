package cn.iocoder.yudao.framework.rules;

import dev.cel.checker.CelStandardDeclarations;
import dev.cel.common.CelAbstractSyntaxTree;
import dev.cel.common.CelErrorCode;
import dev.cel.common.CelOptions;
import dev.cel.common.CelValidationException;
import dev.cel.common.CelValidationResult;
import dev.cel.common.ast.CelExpr;
import dev.cel.common.navigation.CelNavigableAst;
import dev.cel.common.types.CelType;
import dev.cel.common.types.SimpleType;
import dev.cel.compiler.CelCompiler;
import dev.cel.compiler.CelCompilerBuilder;
import dev.cel.compiler.CelCompilerFactory;
import dev.cel.parser.CelStandardMacro;
import dev.cel.runtime.CelEvaluationException;
import dev.cel.runtime.CelRuntime;
import dev.cel.runtime.CelRuntimeFactory;
import dev.cel.runtime.CelStandardFunctions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * CEL 沙箱（cel-java）。安全措施（与 Go 版 sandbox.go 逐条对应）：
 * 1. 表达式长度上限 MAX_EXPR_LENGTH，否则 TOO_COMPLEX；
 * 2. 解析后遍历 AST，函数名必须在 ALLOWED_FUNCTIONS 白名单（运算符 + size），否则 FORBIDDEN_FUNCTION；
 * 3. 编译期标准库只声明白名单函数（纵深防御，matches/timestamp/string 等根本不可见）；
 * 4. 推导式（all/exists/map/filter 宏）嵌套深度 <= MAX_COMPREHENSION_NESTING，否则 TOO_COMPLEX。
 *    这是两边完全相同的静态规则；下面第 5 条的运行期上限两边语义不同（见 README"坑"），只作兜底；
 * 4'. 结果类型必须是 int；
 * 5. 运行期：cel-java 没有 cel-go 那样的 cost limit，对应机制是 comprehensionMaxIterations（推导式迭代预算），
 *    超出抛 ITERATION_BUDGET_EXCEEDED，映射为 COST_LIMIT；
 * 6. int64 溢出报错（CEL 规范行为），映射为 OVERFLOW。
 */
public final class CelSandbox {
    public static final int MAX_EXPR_LENGTH = 1000;
    public static final int MAX_COMPREHENSION_ITERATIONS = 1000;
    public static final int MAX_COMPREHENSION_NESTING = 1;

    /** 解析后 AST 中允许出现的函数名（宏展开后的推导式内部也只用到这些）。 */
    public static final Set<String> ALLOWED_FUNCTIONS = Set.of(
            "_+_", "_-_", "_*_", "_/_", "_%_", "-_",
            "_==_", "_!=_", "_<_", "_<=_", "_>_", "_>=_",
            "!_", "_&&_", "_||_", "_?_:_", "@in", "_[_]", "size", "@not_strictly_false");

    private static final CelOptions OPTIONS = CelOptions.current()
            .comprehensionMaxIterations(MAX_COMPREHENSION_ITERATIONS)
            .errorOnIntWrap(true)
            .build();

    private static final CelStandardDeclarations DECLS = CelStandardDeclarations.newBuilder()
            .includeFunctions(
                    CelStandardDeclarations.StandardFunction.ADD,
                    CelStandardDeclarations.StandardFunction.SUBTRACT,
                    CelStandardDeclarations.StandardFunction.MULTIPLY,
                    CelStandardDeclarations.StandardFunction.DIVIDE,
                    CelStandardDeclarations.StandardFunction.MODULO,
                    CelStandardDeclarations.StandardFunction.NEGATE,
                    CelStandardDeclarations.StandardFunction.EQUALS,
                    CelStandardDeclarations.StandardFunction.NOT_EQUALS,
                    CelStandardDeclarations.StandardFunction.LESS,
                    CelStandardDeclarations.StandardFunction.LESS_EQUALS,
                    CelStandardDeclarations.StandardFunction.GREATER,
                    CelStandardDeclarations.StandardFunction.GREATER_EQUALS,
                    CelStandardDeclarations.StandardFunction.LOGICAL_NOT,
                    CelStandardDeclarations.StandardFunction.LOGICAL_AND,
                    CelStandardDeclarations.StandardFunction.LOGICAL_OR,
                    CelStandardDeclarations.StandardFunction.CONDITIONAL,
                    CelStandardDeclarations.StandardFunction.IN,
                    CelStandardDeclarations.StandardFunction.INDEX,
                    CelStandardDeclarations.StandardFunction.SIZE,
                    CelStandardDeclarations.StandardFunction.NOT_STRICTLY_FALSE)
            .build();

    private static final CelStandardFunctions FUNCS = CelStandardFunctions.newBuilder()
            .includeFunctions(
                    CelStandardFunctions.StandardFunction.ADD,
                    CelStandardFunctions.StandardFunction.SUBTRACT,
                    CelStandardFunctions.StandardFunction.MULTIPLY,
                    CelStandardFunctions.StandardFunction.DIVIDE,
                    CelStandardFunctions.StandardFunction.MODULO,
                    CelStandardFunctions.StandardFunction.NEGATE,
                    CelStandardFunctions.StandardFunction.EQUALS,
                    CelStandardFunctions.StandardFunction.NOT_EQUALS,
                    CelStandardFunctions.StandardFunction.LESS,
                    CelStandardFunctions.StandardFunction.LESS_EQUALS,
                    CelStandardFunctions.StandardFunction.GREATER,
                    CelStandardFunctions.StandardFunction.GREATER_EQUALS,
                    CelStandardFunctions.StandardFunction.LOGICAL_NOT,
                    CelStandardFunctions.StandardFunction.IN,
                    CelStandardFunctions.StandardFunction.INDEX,
                    CelStandardFunctions.StandardFunction.SIZE,
                    CelStandardFunctions.StandardFunction.NOT_STRICTLY_FALSE)
            .build();

    private static final CelRuntime RUNTIME = CelRuntimeFactory.standardCelRuntimeBuilder()
            .setOptions(OPTIONS)
            .setStandardEnvironmentEnabled(false)
            .setStandardFunctions(FUNCS)
            .build();

    /** 计价表达式可见的变量。 */
    public static final Map<String, CelType> ROOM_VARS = vars(
            "totalMinutes", SimpleType.INT, "isMember", SimpleType.BOOL, "memberLevel", SimpleType.STRING,
            "goodsAmount", SimpleType.INT, "roomFee", SimpleType.INT);

    /** 提成表达式可见的变量。 */
    public static final Map<String, CelType> COMMISSION_VARS = vars(
            "itemPrice", SimpleType.INT, "coefficientBps", SimpleType.INT, "requested", SimpleType.BOOL,
            "technicianLevel", SimpleType.STRING, "itemCode", SimpleType.STRING);

    /**
     * 积分表达式可见的变量（仅 Java 云端使用，Go 网关不实现 POINTS：积分在结账入云后计算）。
     * amount 账单应收、svAmount 其中储值支付部分、cashAmount = amount - svAmount、coefficientBps 等级系数、
     * birthdayMonth 结账营业日是否在会员生日月。
     */
    public static final Map<String, CelType> POINTS_VARS = vars(
            "amount", SimpleType.INT, "svAmount", SimpleType.INT, "cashAmount", SimpleType.INT,
            "isMember", SimpleType.BOOL, "memberLevel", SimpleType.STRING, "coefficientBps", SimpleType.INT,
            "birthdayMonth", SimpleType.BOOL);

    private static Map<String, CelType> vars(Object... kv) {
        Map<String, CelType> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], (CelType) kv[i + 1]);
        }
        return m;
    }

    /** 编译好的表达式。 */
    public static final class Compiled {
        private final CelRuntime.Program program;

        private Compiled(CelRuntime.Program program) {
            this.program = program;
        }

        public long evalInt(Map<String, Object> activation) {
            Object out;
            try {
                out = program.eval(activation);
            } catch (CelEvaluationException e) {
                throw mapEvalError(e);
            }
            if (!(out instanceof Long l)) {
                throw new RuleException("INVALID_RESULT", "expression did not return int: " + out);
            }
            return l;
        }
    }

    private CelSandbox() {}

    public static Compiled compile(String expr, Map<String, CelType> variables) {
        return compile(expr, variables, true);
    }

    /**
     * staticGuard=false 仅供单元测试验证运行期兜底（迭代预算）是否生效。
     * 静态规则（长度 <= 1000、推导式不嵌套、变量全是标量）保证：迭代总数 <= 列表字面量元素数 <= 500，
     * 因此通过静态规则的表达式永远触达不了 Java 迭代预算 / Go cost limit，两边结果一致。
     */
    static Compiled compile(String expr, Map<String, CelType> variables, boolean staticGuard) {
        if (staticGuard && expr.length() > MAX_EXPR_LENGTH) {
            throw new RuleException("TOO_COMPLEX", "expression too long");
        }
        CelCompilerBuilder b = CelCompilerFactory.standardCelCompilerBuilder()
                .setOptions(OPTIONS)
                .setStandardEnvironmentEnabled(false)
                .setStandardDeclarations(DECLS)
                .setStandardMacros(CelStandardMacro.ALL, CelStandardMacro.EXISTS,
                        CelStandardMacro.MAP, CelStandardMacro.FILTER)
                .setResultType(SimpleType.INT);
        variables.forEach(b::addVar);
        CelCompiler compiler = b.build();

        CelValidationResult parsed = compiler.parse(expr);
        if (parsed.hasError()) {
            throw new RuleException("COMPILE_ERROR", parsed.getErrorString());
        }
        CelAbstractSyntaxTree parsedAst;
        try {
            parsedAst = parsed.getAst();
        } catch (CelValidationException e) {
            throw new RuleException("COMPILE_ERROR", e.getMessage(), e);
        }
        List<String> forbidden = CelNavigableAst.fromAst(parsedAst).getRoot().allNodes()
                .map(n -> n.expr())
                .filter(e -> e.getKind() == CelExpr.ExprKind.Kind.CALL)
                .map(e -> e.call().function())
                .filter(fn -> !ALLOWED_FUNCTIONS.contains(fn))
                .distinct().sorted().collect(Collectors.toList());
        if (!forbidden.isEmpty()) {
            throw new RuleException("FORBIDDEN_FUNCTION", "functions not allowed: " + forbidden);
        }

        long maxNesting = CelNavigableAst.fromAst(parsedAst).getRoot().allNodes()
                .filter(n -> n.getKind() == CelExpr.ExprKind.Kind.COMPREHENSION)
                .mapToLong(n -> {
                    long depth = 1;
                    for (var p = n.parent(); p.isPresent(); p = p.get().parent()) {
                        if (p.get().getKind() == CelExpr.ExprKind.Kind.COMPREHENSION) {
                            depth++;
                        }
                    }
                    return depth;
                }).max().orElse(0);
        if (staticGuard && maxNesting > MAX_COMPREHENSION_NESTING) {
            throw new RuleException("TOO_COMPLEX", "comprehension nesting " + maxNesting);
        }

        CelValidationResult checked = compiler.check(parsedAst);
        if (checked.hasError()) {
            throw new RuleException("COMPILE_ERROR", checked.getErrorString());
        }
        try {
            return new Compiled(RUNTIME.createProgram(checked.getAst()));
        } catch (CelValidationException | CelEvaluationException e) {
            throw new RuleException("COMPILE_ERROR", e.getMessage(), e);
        }
    }

    private static RuleException mapEvalError(CelEvaluationException e) {
        CelErrorCode code = e.getErrorCode();
        if (code == CelErrorCode.NUMERIC_OVERFLOW) {
            return new RuleException("OVERFLOW", e.getMessage(), e);
        }
        if (code == CelErrorCode.ITERATION_BUDGET_EXCEEDED) {
            return new RuleException("COST_LIMIT", e.getMessage(), e);
        }
        return new RuleException("EVAL_ERROR", e.getMessage(), e);
    }
}
