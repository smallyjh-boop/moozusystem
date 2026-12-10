// moozu-gateway 门店网关：租约与离线收银、设备通道（代管继电器 / 打印机）、本地 SQLite、命令日志哈希链。
//
//	moozu-gateway -config /etc/moozu-gateway/gateway.json
package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"os"
	"os/signal"
	"syscall"

	"moozu/gateway/internal/app"
	"moozu/gateway/internal/config"
)

var version = "dev" // 构建时 -ldflags "-X main.version=..."

func main() {
	cfgPath := flag.String("config", "/etc/moozu-gateway/gateway.json", "配置文件")
	showVersion := flag.Bool("version", false, "打印版本")
	flag.Parse()
	if *showVersion {
		fmt.Println(version)
		return
	}
	cfg, err := config.Load(*cfgPath)
	if err != nil {
		log.Fatalf("配置错误：%v", err)
	}
	a, err := app.New(cfg)
	if err != nil {
		log.Fatalf("启动失败：%v", err)
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if err := a.Run(ctx); err != nil {
		log.Fatalf("运行失败：%v", err)
	}
}
