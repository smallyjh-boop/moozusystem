// Package auth 模拟会话令牌：role|store|room|exp|hmac。
// 正式实现应由账号服务签发短期 JWT/PASETO，这里只验证"顾客令牌只能订阅自己包房"的授权逻辑。
package auth

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"
)

const (
	RoleStaff    = "staff"
	RoleCustomer = "cust"
)

type Claims struct {
	Role  string
	Store string
	Room  string // 顾客必填；员工为空表示全店
	Exp   int64
}

var secret = []byte("poc-secret-change-me")

func SetSecret(s string) { secret = []byte(s) }

func sign(payload string) string {
	m := hmac.New(sha256.New, secret)
	m.Write([]byte(payload))
	return hex.EncodeToString(m.Sum(nil))[:32]
}

func Issue(role, store, room string, ttl time.Duration) string {
	p := fmt.Sprintf("%s|%s|%s|%d", role, store, room, time.Now().Add(ttl).Unix())
	return p + "|" + sign(p)
}

func Verify(tok string) (*Claims, error) {
	i := strings.LastIndexByte(tok, '|')
	if i < 0 {
		return nil, errors.New("bad token")
	}
	p, sig := tok[:i], tok[i+1:]
	if !hmac.Equal([]byte(sign(p)), []byte(sig)) {
		return nil, errors.New("bad signature")
	}
	f := strings.Split(p, "|")
	if len(f) != 4 {
		return nil, errors.New("bad token fields")
	}
	exp, err := strconv.ParseInt(f[3], 10, 64)
	if err != nil {
		return nil, err
	}
	if time.Now().Unix() > exp {
		return nil, errors.New("token expired")
	}
	c := &Claims{Role: f[0], Store: f[1], Room: f[2], Exp: exp}
	if c.Role != RoleStaff && c.Role != RoleCustomer {
		return nil, errors.New("bad role")
	}
	if c.Role == RoleCustomer && c.Room == "" {
		return nil, errors.New("customer token without room")
	}
	return c, nil
}
