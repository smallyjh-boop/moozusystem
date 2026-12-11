package app

import (
	"net"
	"net/url"
	"strconv"
	"strings"
)

// 网关店内访问地址（G2）：顾客手机连店内 Wi-Fi 时访问网关点单页 / 点单接口的基址，随设备通道轮询上报云端，
// 顾客扫包房码时云端随断网点单凭证一起下发（只下发私网地址）。

// IsPrivateIPv4 10/8、172.16/12、192.168/16（不含回环、链路本地、公网）
func IsPrivateIPv4(ip net.IP) bool {
	v4 := ip.To4()
	if v4 == nil {
		return false
	}
	return v4[0] == 10 || (v4[0] == 172 && v4[1]&0xf0 == 16) || (v4[0] == 192 && v4[1] == 168)
}

// GuestBaseURL 店内访问地址：配置了 ops.guestBaseUrl 用配置（去掉末尾 /）；否则按监听地址探测：
//   - 监听具体的私网 IPv4：用它
//   - 监听全部地址（":8090"、"0.0.0.0:8090"）：取第一个已启用、非回环网卡上的私网 IPv4
//   - 监听回环 / 公网 / IPv6：返回空（顾客手机访问不到，不上报）
//
// addrs 为网卡地址来源（测试注入；nil 用 net.InterfaceAddrs）
func GuestBaseURL(configured, listen string, addrs func() ([]net.Addr, error)) string {
	if c := strings.TrimRight(strings.TrimSpace(configured), "/"); c != "" {
		if u, err := url.Parse(c); err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" {
			return c
		}
		return ""
	}
	host, portStr, err := net.SplitHostPort(listen)
	if err != nil {
		return ""
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port <= 0 || port > 65535 {
		return ""
	}
	build := func(ip net.IP) string { return "http://" + net.JoinHostPort(ip.To4().String(), portStr) }
	if host != "" && host != "0.0.0.0" && host != "::" {
		if ip := net.ParseIP(host); ip != nil && IsPrivateIPv4(ip) {
			return build(ip)
		}
		return ""
	}
	if addrs == nil {
		addrs = upInterfaceAddrs
	}
	list, err := addrs()
	if err != nil {
		return ""
	}
	for _, a := range list {
		var ip net.IP
		switch v := a.(type) {
		case *net.IPNet:
			ip = v.IP
		case *net.IPAddr:
			ip = v.IP
		}
		if ip != nil && !ip.IsLoopback() && IsPrivateIPv4(ip) {
			return build(ip)
		}
	}
	return ""
}

// upInterfaceAddrs 已启用、非回环网卡的地址
func upInterfaceAddrs() ([]net.Addr, error) {
	ifs, err := net.Interfaces()
	if err != nil {
		return nil, err
	}
	var out []net.Addr
	for _, i := range ifs {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 {
			continue
		}
		if as, err := i.Addrs(); err == nil {
			out = append(out, as...)
		}
	}
	return out, nil
}
