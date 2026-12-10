// Package metrics: 延迟直方图（保存样本后排序取分位）与 /proc 进程资源采样。
package metrics

import (
	"fmt"
	"os"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

type Hist struct {
	mu      sync.Mutex
	samples []int64 // 微秒
}

func (h *Hist) Add(d time.Duration) {
	h.mu.Lock()
	h.samples = append(h.samples, d.Microseconds())
	h.mu.Unlock()
}

func (h *Hist) AddSinceNS(ts int64) {
	if ts > 0 {
		h.Add(time.Duration(time.Now().UnixNano() - ts))
	}
}

func (h *Hist) Count() int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return len(h.samples)
}

func (h *Hist) Reset() {
	h.mu.Lock()
	h.samples = h.samples[:0]
	h.mu.Unlock()
}

type Summary struct {
	N                        int
	P50, P90, P99, P999, Max time.Duration
}

func (h *Hist) Summary() Summary {
	h.mu.Lock()
	s := append([]int64(nil), h.samples...)
	h.mu.Unlock()
	if len(s) == 0 {
		return Summary{}
	}
	sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
	q := func(p float64) time.Duration {
		i := int(p * float64(len(s)-1))
		return time.Duration(s[i]) * time.Microsecond
	}
	return Summary{N: len(s), P50: q(0.50), P90: q(0.90), P99: q(0.99), P999: q(0.999), Max: time.Duration(s[len(s)-1]) * time.Microsecond}
}

func (s Summary) String() string {
	if s.N == 0 {
		return "n=0"
	}
	r := func(d time.Duration) string { return fmt.Sprintf("%.2fms", float64(d.Microseconds())/1000) }
	return fmt.Sprintf("n=%d p50=%s p90=%s p99=%s p99.9=%s max=%s", s.N, r(s.P50), r(s.P90), r(s.P99), r(s.P999), r(s.Max))
}

// ---------- /proc 采样 ----------

type ProcSample struct {
	RSSKB   int64
	CPUTick int64 // utime+stime，单位 clock tick（通常 100Hz）
	Threads int
	FDs     int
	At      time.Time
}

func ReadProc(pid int) (ProcSample, error) {
	ps := ProcSample{At: time.Now()}
	b, err := os.ReadFile(fmt.Sprintf("/proc/%d/status", pid))
	if err != nil {
		return ps, err
	}
	for _, line := range strings.Split(string(b), "\n") {
		if strings.HasPrefix(line, "VmRSS:") {
			f := strings.Fields(line)
			ps.RSSKB, _ = strconv.ParseInt(f[1], 10, 64)
		}
		if strings.HasPrefix(line, "Threads:") {
			f := strings.Fields(line)
			ps.Threads, _ = strconv.Atoi(f[1])
		}
	}
	b, err = os.ReadFile(fmt.Sprintf("/proc/%d/stat", pid))
	if err != nil {
		return ps, err
	}
	s := string(b)
	s = s[strings.LastIndexByte(s, ')')+2:]
	f := strings.Fields(s)
	ut, _ := strconv.ParseInt(f[11], 10, 64)
	st, _ := strconv.ParseInt(f[12], 10, 64)
	ps.CPUTick = ut + st
	if ents, err := os.ReadDir(fmt.Sprintf("/proc/%d/fd", pid)); err == nil {
		ps.FDs = len(ents)
	}
	return ps, nil
}

// CPUPercent 返回两次采样间的 CPU 占用（100% = 1 核）。
func CPUPercent(a, b ProcSample) float64 {
	dt := b.At.Sub(a.At).Seconds()
	if dt <= 0 {
		return 0
	}
	return float64(b.CPUTick-a.CPUTick) / 100.0 / dt * 100
}

// Watch 周期采样多个进程，返回停止函数，停止时返回各 pid 的峰值 RSS 与平均 CPU。
type WatchResult struct {
	PID       int
	PeakRSSMB float64
	LastRSSMB float64
	AvgCPU    float64
	PeakCPU   float64
	LastFDs   int
}

func Watch(pids []int, every time.Duration) func() []WatchResult {
	stop := make(chan struct{})
	done := make(chan []WatchResult)
	go func() {
		first := map[int]ProcSample{}
		prev := map[int]ProcSample{}
		res := map[int]*WatchResult{}
		for _, p := range pids {
			s, _ := ReadProc(p)
			first[p], prev[p] = s, s
			res[p] = &WatchResult{PID: p}
		}
		t := time.NewTicker(every)
		defer t.Stop()
		sample := func() {
			for _, p := range pids {
				s, err := ReadProc(p)
				if err != nil {
					continue
				}
				r := res[p]
				mb := float64(s.RSSKB) / 1024
				if mb > r.PeakRSSMB {
					r.PeakRSSMB = mb
				}
				r.LastRSSMB = mb
				r.LastFDs = s.FDs
				if c := CPUPercent(prev[p], s); c > r.PeakCPU {
					r.PeakCPU = c
				}
				r.AvgCPU = CPUPercent(first[p], s)
				prev[p] = s
			}
		}
		for {
			select {
			case <-t.C:
				sample()
			case <-stop:
				sample()
				out := []WatchResult{}
				for _, p := range pids {
					out = append(out, *res[p])
				}
				done <- out
				return
			}
		}
	}()
	return func() []WatchResult { close(stop); return <-done }
}

func (h *Hist) AddMicros(v int64) {
	h.mu.Lock()
	h.samples = append(h.samples, v)
	h.mu.Unlock()
}

func (h *Hist) Raw() []int64 {
	h.mu.Lock()
	defer h.mu.Unlock()
	return append([]int64(nil), h.samples...)
}
