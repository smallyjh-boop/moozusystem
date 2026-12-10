package rules

import (
	"errors"
	"fmt"
	"sort"
	"strings"
	"unicode/utf16"

	"github.com/google/cel-go/cel"
	celast "github.com/google/cel-go/common/ast"
	"github.com/google/cel-go/common/env"
	"github.com/google/cel-go/common/types"
)

// CEL 沙箱（cel-go）。安全措施与 Java 版 CelSandbox 逐条对应：
//  1. 表达式长度上限 MaxExprLength，否则 TOO_COMPLEX；
//  2. 解析后遍历 AST，函数名必须在 allowedFunctions 白名单，否则 FORBIDDEN_FUNCTION；
//  3. 标准库只启用白名单函数和 all/exists/map/filter 宏（StdLibSubset，纵深防御）；
//  4. 推导式嵌套深度 <= MaxComprehensionNesting，否则 TOO_COMPLEX（两边相同的静态规则；
//     第 5 条运行期上限两边语义不同，只作兜底，见 README）；结果类型必须是 int；
//  5. 运行期 CostLimit（cel-go 的执行成本上限），超出映射为 COST_LIMIT；
//  6. int64 溢出报错，映射为 OVERFLOW。
const (
	MaxExprLength = 1000
	// MaxCost 是兜底：静态规则下迭代总数 <= 500，正常不可能触达（见 compileExprOpts 注释）
	MaxCost = 100000

	MaxComprehensionNesting = 1
)

var allowedFunctions = map[string]bool{
	"_+_": true, "_-_": true, "_*_": true, "_/_": true, "_%_": true, "-_": true,
	"_==_": true, "_!=_": true, "_<_": true, "_<=_": true, "_>_": true, "_>=_": true,
	"!_": true, "_&&_": true, "_||_": true, "_?_:_": true, "@in": true, "_[_]": true,
	"size": true, "@not_strictly_false": true,
}

type varDecl struct {
	name string
	typ  *cel.Type
}

var roomVars = []varDecl{
	{"totalMinutes", cel.IntType}, {"isMember", cel.BoolType}, {"memberLevel", cel.StringType},
	{"goodsAmount", cel.IntType}, {"roomFee", cel.IntType},
}

var commissionVars = []varDecl{
	{"itemPrice", cel.IntType}, {"coefficientBps", cel.IntType}, {"requested", cel.BoolType},
	{"technicianLevel", cel.StringType}, {"itemCode", cel.StringType},
}

func newEnv(vars []varDecl) (*cel.Env, error) {
	subset := env.NewLibrarySubset().AddIncludedMacros("all", "exists", "map", "filter")
	names := make([]string, 0, len(allowedFunctions))
	for fn := range allowedFunctions {
		names = append(names, fn)
	}
	sort.Strings(names)
	for _, fn := range names {
		subset.AddIncludedFunctions(env.NewFunction(fn))
	}
	opts := []cel.EnvOption{cel.StdLib(cel.StdLibSubset(subset))}
	for _, v := range vars {
		opts = append(opts, cel.Variable(v.name, v.typ))
	}
	return cel.NewCustomEnv(opts...)
}

type compiled struct {
	prg cel.Program
}

func compileExpr(src string, vars []varDecl) (*compiled, error) {
	return compileExprOpts(src, vars, true)
}

// compileExprOpts 的 staticGuard=false 仅供单元测试验证运行期兜底（CostLimit）是否生效。
// 静态规则（长度 <= 1000 字节、推导式不嵌套、变量全是标量）保证迭代总数 <= 列表字面量元素数 <= 500，
// 通过静态规则的表达式触达不了 Go CostLimit / Java 迭代预算，两边结果一致。
// 坑：Java 用 String.length()（UTF-16 码元），Go 用 len()（UTF-8 字节），含中文字符串字面量时长度不同；
// 这里 Go 用 utf16 码元数与 Java 对齐。
func compileExprOpts(src string, vars []varDecl, staticGuard bool) (*compiled, error) {
	if staticGuard && len(utf16.Encode([]rune(src))) > MaxExprLength {
		return nil, fail("TOO_COMPLEX", "expression too long")
	}
	e, err := newEnv(vars)
	if err != nil {
		return nil, fail("COMPILE_ERROR", "env: %v", err)
	}
	parsed, iss := e.Parse(src)
	if iss.Err() != nil {
		return nil, fail("COMPILE_ERROR", "%v", iss.Err())
	}
	forbidden := map[string]bool{}
	celast.PreOrderVisit(parsed.NativeRep().Expr(), celast.NewExprVisitor(func(x celast.Expr) {
		if x.Kind() == celast.CallKind {
			if fn := x.AsCall().FunctionName(); !allowedFunctions[fn] {
				forbidden[fn] = true
			}
		}
	}))
	if len(forbidden) > 0 {
		list := make([]string, 0, len(forbidden))
		for fn := range forbidden {
			list = append(list, fn)
		}
		sort.Strings(list)
		return nil, fail("FORBIDDEN_FUNCTION", "functions not allowed: %v", list)
	}
	maxNesting := 0
	for _, n := range celast.MatchDescendants(celast.NavigateAST(parsed.NativeRep()), celast.KindMatcher(celast.ComprehensionKind)) {
		depth := 1
		for p, ok := n.Parent(); ok; p, ok = p.Parent() {
			if p.Kind() == celast.ComprehensionKind {
				depth++
			}
		}
		maxNesting = max(maxNesting, depth)
	}
	if staticGuard && maxNesting > MaxComprehensionNesting {
		return nil, fail("TOO_COMPLEX", "comprehension nesting %d", maxNesting)
	}
	checked, iss := e.Check(parsed)
	if iss.Err() != nil {
		return nil, fail("COMPILE_ERROR", "%v", iss.Err())
	}
	if !checked.OutputType().IsExactType(cel.IntType) {
		return nil, fail("COMPILE_ERROR", "result type must be int, got %v", checked.OutputType())
	}
	prg, err := e.Program(checked, cel.CostLimit(MaxCost), cel.InterruptCheckFrequency(100))
	if err != nil {
		return nil, fail("COMPILE_ERROR", "%v", err)
	}
	return &compiled{prg: prg}, nil
}

func (c *compiled) evalInt(activation map[string]any) (int64, error) {
	out, _, err := c.prg.Eval(activation)
	if err != nil {
		return 0, mapEvalError(err)
	}
	if types.IsError(out) {
		return 0, mapEvalError(fmt.Errorf("%v", out))
	}
	v, ok := out.Value().(int64)
	if !ok {
		return 0, fail("INVALID_RESULT", "expression did not return int: %v", out)
	}
	return v, nil
}

func mapEvalError(err error) error {
	var re *RuleError
	if errors.As(err, &re) {
		return re
	}
	msg := err.Error()
	switch {
	// cel-go 只给出错误文本，没有 Java 那样的 CelErrorCode，只能按文本分类（坑：升级 cel-go 需回归）。
	case strings.Contains(msg, "cost limit exceeded"):
		return fail("COST_LIMIT", "%s", msg)
	case strings.Contains(msg, "integer overflow"):
		return fail("OVERFLOW", "%s", msg)
	default:
		return fail("EVAL_ERROR", "%s", msg)
	}
}
