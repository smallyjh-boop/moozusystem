package app

// 钟房 / 包房服务的店内接口：路径与云端相同（/admin-api/...，返回芋道 CommonResult {code, data, msg}），
// 技师端 / 手表 / 收银台在门店里把接口基址指向网关即可：在线时网关用调用方自己的登录令牌转发云端（带网关签名与租约令牌），
// 断网时在白名单内本地处理、恢复后重放。只是云端接口的最小子集，见 README「钟房与点单离线」。

import (
	"encoding/json"
	"errors"
	"html"
	"net/http"
	"strconv"
	"strings"

	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/pos"
)

// GuestPassHeader 断网点单凭证请求头（顾客在线扫包房码时云端返回的 offlinePass）
const GuestPassHeader = "X-Guest-Pass"

func bearerOf(r *http.Request) string {
	return strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
}

func writeResult(w http.ResponseWriter, data any, err error) {
	if err != nil {
		var pe *pos.Error
		var ce *cloud.Error
		switch {
		case errors.As(err, &pe):
			writeJSON(w, 200, map[string]any{"code": pe.Code, "msg": pe.Msg})
		case errors.As(err, &ce):
			writeJSON(w, 200, map[string]any{"code": ce.Code, "msg": ce.Msg})
		default:
			writeJSON(w, 200, map[string]any{"code": 500, "msg": err.Error()})
		}
		return
	}
	writeJSON(w, 200, map[string]any{"code": 0, "data": data, "msg": ""})
}

// withCORS 技师端 / 手表页面（H5）跨源访问网关
func withCORS(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Headers", "Authorization, Content-Type, tenant-id, store-id, room-token, X-Guest-Pass")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		h.ServeHTTP(w, r)
	})
}

func (a *App) registerOps(mux *http.ServeMux) {
	post := func(path string, fn func(r *http.Request) (any, error)) {
		mux.HandleFunc("POST "+path, func(w http.ResponseWriter, r *http.Request) {
			data, err := fn(r)
			writeResult(w, data, err)
		})
	}
	get := func(path string, fn func(r *http.Request) (any, error)) {
		mux.HandleFunc("GET "+path, func(w http.ResponseWriter, r *http.Request) {
			data, err := fn(r)
			writeResult(w, data, err)
		})
	}
	decode := func(r *http.Request, v any) error {
		if err := json.NewDecoder(http.MaxBytesReader(nil, r.Body, 1<<20)).Decode(v); err != nil {
			return &pos.Error{Code: 400, Msg: "请求格式不正确：" + err.Error()}
		}
		return nil
	}
	p := a.pos

	// ---------- 钟房（员工） ----------
	post("/admin-api/clock/order/dispatch", func(r *http.Request) (any, error) {
		var req pos.DispatchReq
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.ClockDispatch(bearerOf(r), req)
	})
	post("/admin-api/clock/order/start", func(r *http.Request) (any, error) {
		return p.ClockStart(bearerOf(r), r.URL.Query().Get("orderId"), false)
	})
	post("/admin-api/clock/order/finish", func(r *http.Request) (any, error) {
		return p.ClockFinish(bearerOf(r), r.URL.Query().Get("orderId"), false)
	})
	post("/admin-api/clock/extension/request", func(r *http.Request) (any, error) {
		var req pos.ExtensionReq
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.ClockExtend(bearerOf(r), req, false)
	})
	post("/admin-api/clock/rotation/work-status", func(r *http.Request) (any, error) {
		var req struct {
			TechnicianID cloud.FlexInt `json:"technicianId"`
			WorkStatus   string        `json:"workStatus"`
		}
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.ClockWork(bearerOf(r), int64(req.TechnicianID), req.WorkStatus, false)
	})
	get("/admin-api/clock/board", func(r *http.Request) (any, error) {
		return p.ProxyGet(bearerOf(r), "/clock/board", func() any { return p.Board() })
	})
	get("/admin-api/clock/item/list", func(r *http.Request) (any, error) {
		return p.ProxyGet(bearerOf(r), "/clock/item/list", func() any { return p.CatalogCached("clock.items") })
	})
	get("/admin-api/clock/technician/list", func(r *http.Request) (any, error) {
		return p.ProxyGet(bearerOf(r), "/clock/technician/list", func() any { return p.CatalogCached("clock.technicians") })
	})

	// ---------- 钟房（技师端 / 手表） ----------
	get("/admin-api/clock/tech/my", func(r *http.Request) (any, error) { return p.MyStatus(bearerOf(r)) })
	post("/admin-api/clock/tech/work-status", func(r *http.Request) (any, error) {
		var req struct {
			WorkStatus string `json:"workStatus"`
		}
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.ClockWork(bearerOf(r), 0, req.WorkStatus, true)
	})
	post("/admin-api/clock/tech/report-start", func(r *http.Request) (any, error) {
		return p.ClockStart(bearerOf(r), r.URL.Query().Get("orderId"), true)
	})
	post("/admin-api/clock/tech/report-finish", func(r *http.Request) (any, error) {
		return p.ClockFinish(bearerOf(r), r.URL.Query().Get("orderId"), true)
	})
	post("/admin-api/clock/tech/request-extension", func(r *http.Request) (any, error) {
		var req pos.ExtensionReq
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.ClockExtend(bearerOf(r), req, true)
	})

	// ---------- 顾客确认加钟（店内 Wi-Fi） ----------
	post("/admin-api/clock/customer/extension/confirm", func(r *http.Request) (any, error) {
		var req struct {
			Token string `json:"token"`
		}
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.ClockConfirm(strings.TrimSpace(req.Token))
	})
	mux.HandleFunc("GET /local/clock/confirm", func(w http.ResponseWriter, r *http.Request) {
		token := html.EscapeString(r.URL.Query().Get("token"))
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>确认加钟</title><body style="font:18px sans-serif;padding:24px">
<h3>确认加钟 / Confirm extension</h3><p>确认后按加钟计费；不确认不计费。</p>
<button id="b" style="font-size:20px;padding:12px 32px">确认 Confirm</button><p id="r"></p>
<script>document.getElementById('b').onclick=function(){fetch('/admin-api/clock/customer/extension/confirm',{method:'POST',
headers:{'Content-Type':'application/json'},body:JSON.stringify({token:'` + token + `'})}).then(function(x){return x.json()})
.then(function(j){document.getElementById('r').textContent=j.code===0?'已确认 Confirmed':('失败 Failed：'+j.msg)})}</script>`))
	})

	// ---------- 包房服务 ----------
	get("/admin-api/service/store-menu", func(r *http.Request) (any, error) {
		return p.ProxyGet(bearerOf(r), "/service/store-menu", func() any { return p.MenuCached() })
	})
	post("/admin-api/service/order/place", func(r *http.Request) (any, error) {
		var req pos.PlaceReq
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.SvcPlace(bearerOf(r), req)
	})
	post("/admin-api/service/call/create", func(r *http.Request) (any, error) {
		var req pos.CallReq
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.SvcCallCreate(bearerOf(r), req)
	})
	post("/admin-api/service/call/done", func(r *http.Request) (any, error) {
		return p.SvcCallDone(bearerOf(r), r.URL.Query().Get("id"))
	})
	// 店内扫码点单（断网时，顾客手机连店内 Wi-Fi）：凭断网点单凭证（请求头 X-Guest-Pass）按凭证里的包房定位当前会话
	post("/local/guest/order", func(r *http.Request) (any, error) {
		var req pos.PlaceReq
		if err := decode(r, &req); err != nil {
			return nil, err
		}
		return p.GuestPlace(r.Header.Get(GuestPassHeader), req)
	})
	// 运维：本地钟单 / 点单（演练、排障）
	get("/local/clock/orders", func(r *http.Request) (any, error) { return p.LocalOrders(), nil })
	get("/local/ops/sync", func(r *http.Request) (any, error) {
		p.RefreshFromCloud()
		return map[string]any{"refreshed": true, "at": strconv.FormatInt(a.clock.NowMs(), 10)}, nil
	})
}
