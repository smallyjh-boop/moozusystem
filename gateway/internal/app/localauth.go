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
		if token != "" {
			got := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
			if subtle.ConstantTimeCompare([]byte(got), []byte(token)) != 1 {
				writeJSON(w, http.StatusUnauthorized, map[string]any{"code": 401, "msg": "本地接口口令不正确"})
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}
