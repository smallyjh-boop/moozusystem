# moozu 门店网关：纯 Go（SQLite 用 modernc.org/sqlite），CGO_ENABLED=0 直接交叉编译
VERSION ?= $(shell git describe --tags --always --dirty 2>/dev/null || echo dev)
LDFLAGS := -s -w -X main.version=$(VERSION)
# 本机 Go 低于 go.mod 要求时自动下载对应版本（安全补丁靠它保证）
export GOTOOLCHAIN ?= auto

.PHONY: all build test vet linux-amd64 linux-arm64 clean

all: vet test linux-amd64 linux-arm64

build:
	go build -o bin/moozu-gateway ./cmd/moozu-gateway

test:
	go test ./... -count=1

vet:
	go vet ./...

linux-amd64:
	CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -ldflags "$(LDFLAGS)" -o bin/moozu-gateway-linux-amd64 ./cmd/moozu-gateway

linux-arm64:
	CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags "$(LDFLAGS)" -o bin/moozu-gateway-linux-arm64 ./cmd/moozu-gateway

clean:
	rm -rf bin
