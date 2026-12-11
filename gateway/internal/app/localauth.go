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
func guardLocalAPI(cfg *config.Config, next http.Handler) http.Handler {
	token := strings.TrimSpace(cfg.LocalAPIToken)
	debugAllowed := cfg.DebugAPI || config.ListenIsLoopback(cfg.Listen)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/debug/") && !debugAllowed {
			http.NotFound(w, r)
			return
		}
		if token != "" && !selfAuthenticatedPath(r.URL.Path) {
			got := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
			if subtle.ConstantTimeCompare([]byte(got), []byte(token)) != 1 {
				writeJSON(w, http.StatusUnauthorized, map[string]any{"code": 401, "msg": "本地接口口令不正确"})
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}

// selfAuthenticatedPath 店内技师 / 顾客接口自带身份，不要求本地接口口令（技师 / 顾客手机拿不到口令）：
//   - /admin-api/*：带调用方自己的云端登录令牌；在线转发云端校验，断网只认网关见过的令牌摘要（见 README「钟房与点单离线」）
//   - /local/clock/confirm：加钟确认页，凭一次性确认码（只存摘要）
//   - /local/guest/order、/local/guest/call（G3）：断网时顾客连店内 Wi-Fi 点单 / 呼叫，凭断网点单凭证（X-Guest-Pass，云端用本网关设备密钥签发，只能给自己包房的当前会话点单）
//   - /local/guest/menu、/local/guest/orders（G2）：店内点单页读菜单 / 本房已点，凭同一凭证
//   - /local/guest/pass（G2）：包房桌贴码换店内码凭证，凭桌贴码里的包房密钥（设备密钥派生），只在断网、本房在消费时签发
//   - /guest/（G2）：店内点单页（只读静态页，不含数据）
//
// /local/guest/stickers（桌贴码清单，含各包房密钥）不在此列，需要本地口令
func selfAuthenticatedPath(path string) bool {
	switch path {
	case "/local/clock/confirm", "/local/guest/order", "/local/guest/call", "/local/guest/menu", "/local/guest/orders", "/local/guest/pass",
		"/guest", "/guest/":
		return true
	}
	return strings.HasPrefix(path, "/admin-api/")
}
