// Package rules 是计价与提成规则引擎的 Go 实现（门店网关侧），
// 与 backend/moozu-framework-rules 的 Java 实现对同一份规则、同一输入必须给出完全相同的结果。
package rules

import "fmt"

// RuleError 是业务错误，Code 与 Java 的 RuleException.code 一一对应。
type RuleError struct {
	Code string
	Msg  string
}

func (e *RuleError) Error() string { return e.Code + ": " + e.Msg }

func fail(code, format string, args ...any) *RuleError {
	return &RuleError{Code: code, Msg: fmt.Sprintf(format, args...)}
}
