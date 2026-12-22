package app

import (
	"crypto/subtle"
	"net/http"
	"strings"

	"moozu/gateway/internal/config"
)

// guardLocalAPI 本地接口鉴权（安全审查 E2）：
//   - 配置了 localApiToken：所有接口都要 Authorization: Bearer <口令>（常量时间比较）
//   - 没配口令：只允许监听本机地址（config.Validate 已拒绝非本机地址无口令的配置）
//   - 演练接口 /debug/*：监听本机地址或显式 debugApi=true 才开放，否则 404
//   - 员工接口 /admin-api/*：见 staffPath；staffOK 判断是不是云端认可的员工令牌
func guardLocalAPI(cfg *config.Config, staffOK func(token string) bool, next http.Handler) http.Handler {
	token := strings.TrimSpace(cfg.LocalAPIToken)
	debugAllowed := cfg.DebugAPI || config.ListenIsLoopback(cfg.Listen)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/debug/") && !debugAllowed {
			http.NotFound(w, r)
			return
		}
		if token != "" && !selfAuthenticatedPath(r.URL.Path) {
			got := bearerOf(r)
			isLocal := subtle.ConstantTimeCompare([]byte(got), []byte(token)) == 1
			switch {
			case !strings.HasPrefix(r.URL.Path, "/admin-api/"):
				if !isLocal {
					writeJSON(w, http.StatusUnauthorized, map[string]any{"code": 401, "msg": "本地接口口令不正确"})
					return
				}
			case isLocal:
				// 收银台持本地口令：以网关身份转发（口令不能发给云端）
				r = r.Clone(r.Context())
				r.Header.Del("Authorization")
			case got == "", !strings.HasPrefix(r.URL.Path, "/admin-api/clock/tech/") && !staffOK(got):
				// 必须拦在这里：下游对空令牌会改用网关配置的店长令牌转发
				writeJSON(w, http.StatusUnauthorized, map[string]any{"code": 401, "msg": "请先登录员工账号"})
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}

// selfAuthenticatedPath 顾客接口自带凭证，不要求本地口令或员工登录。
// 员工接口 /admin-api/* 不在此列：必须带本地口令或云端认可的员工令牌；技师端 /admin-api/clock/tech/* 必须带令牌，
// 在线由云端校验，断网只认网关见过的技师令牌、只能报自己的钟（pos.techOf）
//
//   - /local/clock/confirm：加钟确认页，凭一次性确认码（只存摘要）
//
//   - /local/guest/order、/local/guest/call（G3）：断网时顾客连店内 Wi-Fi 点单 / 呼叫，凭断网点单凭证（X-Guest-Pass，云端用本网关设备密钥签发，只能给自己包房的当前会话点单）
//
//   - /local/guest/menu、/local/guest/orders（G2）：店内点单页读菜单 / 本房已点，凭同一凭证
//
//   - /local/guest/pass（G2）：包房桌贴码换店内码凭证，凭桌贴码里的包房密钥（设备密钥派生），只在断网、本房在消费时签发
//
//   - /guest/（G2）：店内点单页（只读静态页，不含数据）
//
//   - /staff/、/local/staff/*（H2）：员工断网页（静态）与接口，凭员工断网凭证 + 本人 key 的请求签名，按权限逐个校验（staff.go）；
//     逐条登记，不按前缀放行
//
// /local/guest/stickers（桌贴码清单，含各包房密钥）不在此列，需要本地口令
func selfAuthenticatedPath(path string) bool {
	switch path {
	case "/local/clock/confirm", "/admin-api/clock/customer/extension/confirm", "/local/guest/order", "/local/guest/call", "/local/guest/menu", "/local/guest/orders", "/local/guest/pass",
		"/guest", "/guest/":
		return true
	}
	return staffPublicPath(path)
}
