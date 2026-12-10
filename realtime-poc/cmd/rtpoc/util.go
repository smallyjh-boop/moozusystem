package main

import (
	"bufio"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"realtime-poc/internal/metrics"
)

func listenAndServe(srv *http.Server) error {
	ln, err := net.Listen("tcp", srv.Addr)
	if err != nil {
		return err
	}
	return srv.Serve(ln)
}

// ---------- 子进程 ----------

type child struct {
	name string
	cmd  *exec.Cmd
	log  string
}

func spawn(outDir, name string, args ...string) *child {
	self, _ := os.Executable()
	lf := filepath.Join(outDir, name+".log")
	f, err := os.Create(lf)
	if err != nil {
		log.Fatal(err)
	}
	c := exec.Command(self, args...)
	c.Stdout, c.Stderr = f, f
	c.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
	if err := c.Start(); err != nil {
		log.Fatal(err)
	}
	log.Printf("spawn %s pid=%d: rtpoc %s", name, c.Process.Pid, strings.Join(args, " "))
	return &child{name: name, cmd: c, log: lf}
}

func (c *child) pid() int { return c.cmd.Process.Pid }

func (c *child) stop(timeout time.Duration) {
	c.cmd.Process.Signal(syscall.SIGTERM)
	done := make(chan struct{})
	go func() { c.cmd.Wait(); close(done) }()
	select {
	case <-done:
	case <-time.After(timeout):
		c.cmd.Process.Kill()
		<-done
	}
}

func waitTCP(addr string, d time.Duration) {
	dl := time.Now().Add(d)
	for time.Now().Before(dl) {
		if c, err := net.Dial("tcp", addr); err == nil {
			c.Close()
			return
		}
		time.Sleep(100 * time.Millisecond)
	}
	log.Fatalf("timeout waiting %s", addr)
}

func getJSON(url string, v any) error {
	r, err := http.Get(url)
	if err != nil {
		return err
	}
	defer r.Body.Close()
	return json.NewDecoder(r.Body).Decode(v)
}

// ---------- 延迟样本文件（子进程写、父进程合并） ----------

func writeSamples(path string, h *metrics.Hist) {
	f, err := os.Create(path)
	if err != nil {
		log.Print(err)
		return
	}
	defer f.Close()
	w := bufio.NewWriter(f)
	defer w.Flush()
	for _, v := range h.Raw() {
		binary.Write(w, binary.LittleEndian, v)
	}
}

func readSamples(path string, h *metrics.Hist) {
	f, err := os.Open(path)
	if err != nil {
		return
	}
	defer f.Close()
	r := bufio.NewReader(f)
	var v int64
	for {
		if err := binary.Read(r, binary.LittleEndian, &v); err != nil {
			if err != io.EOF {
				log.Print(err)
			}
			return
		}
		h.AddMicros(v)
	}
}

func writeJSON(path string, v any) {
	b, _ := json.MarshalIndent(v, "", "  ")
	os.WriteFile(path, b, 0o644)
}

func ms(d time.Duration) string { return fmt.Sprintf("%.2f", float64(d.Microseconds())/1000) }

type latRow struct {
	N                                  int
	P50ms, P90ms, P99ms, P999ms, MaxMs string
}

func row(s metrics.Summary) latRow {
	return latRow{s.N, ms(s.P50), ms(s.P90), ms(s.P99), ms(s.P999), ms(s.Max)}
}

func procRows(ws []metrics.WatchResult, names map[int]string) []map[string]any {
	var out []map[string]any
	for _, w := range ws {
		out = append(out, map[string]any{"proc": names[w.PID], "pid": w.PID, "peak_rss_mb": int(w.PeakRSSMB), "last_rss_mb": int(w.LastRSSMB),
			"avg_cpu_pct": int(w.AvgCPU), "peak_cpu_pct": int(w.PeakCPU), "fds": w.LastFDs})
	}
	return out
}

func printProcs(ws []metrics.WatchResult, names map[int]string) {
	for _, w := range ws {
		log.Printf("  %-12s pid=%-7d peakRSS=%6.0fMB lastRSS=%6.0fMB avgCPU=%5.0f%% peakCPU=%5.0f%% fds=%d",
			names[w.PID], w.PID, w.PeakRSSMB, w.LastRSSMB, w.AvgCPU, w.PeakCPU, w.LastFDs)
	}
}
