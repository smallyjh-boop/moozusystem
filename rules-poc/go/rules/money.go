package rules

import (
	"math"
	"math/big"
)

// 金额一律 int64（最小货币单位），禁止浮点。
// 乘除用大数中间值，避免 price*minutes、amount*bps 中间乘积溢出；结果超 int64 报 OVERFLOW，绝不回绕。

var bigMaxInt64 = big.NewInt(math.MaxInt64)

// mulDivHalfUp 返回 round_half_up(a*b/c)，要求 a,b >= 0, c > 0。
func mulDivHalfUp(a, b, c int64) (int64, error) {
	if a < 0 || b < 0 || c <= 0 {
		return 0, fail("INVALID_INPUT", "mulDivHalfUp requires a,b >= 0 and c > 0")
	}
	num := new(big.Int).Mul(big.NewInt(a), big.NewInt(b))
	bc := big.NewInt(c)
	num.Add(num, new(big.Int).Rsh(bc, 1))
	// 注意：Go 的 big.Int.Quo 向零截断、Div 是欧几里得除法；这里被除数非负，两者一致，用 Quo 与 Java BigInteger.divide 对齐。
	q := num.Quo(num, bc)
	if q.Cmp(bigMaxInt64) > 0 {
		return 0, fail("OVERFLOW", "amount exceeds int64")
	}
	return q.Int64(), nil
}

func addExact(a, b int64) (int64, error) {
	s := a + b
	if (a > 0 && b > 0 && s < 0) || (a < 0 && b < 0 && s >= 0) {
		return 0, fail("OVERFLOW", "amount exceeds int64")
	}
	return s, nil
}

func subExact(a, b int64) (int64, error) {
	d := a - b
	if (a >= 0 && b < 0 && d < 0) || (a < 0 && b > 0 && d >= 0) {
		return 0, fail("OVERFLOW", "amount exceeds int64")
	}
	return d, nil
}
