// Package mihomo 是 mihomo 核心的 Android 绑定层（gomobile bind）。
//
// 架构约定：
//   - TUN 由 Android 侧的 VpnService 建立，App 把 ParcelFileDescriptor 的 fd 交给核心；
//   - 核心不申请网络、不改系统路由，只在给定的 fd 上收发流量（sing-tun 直接接管）；
//   - 所有业务数据走核心内置的 RESTful API，UI 通过回环地址访问。
package mihomo

import (
	"os"
	"sort"
	"strconv"
	"strings"
	"sync"

	"github.com/metacubex/mihomo/common/yaml"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/log"
)

// 分流的三种形态，与 App 侧选项一致。
const (
	SplitOff     = "off"
	SplitInclude = "include"
	SplitExclude = "exclude"
)

const testURL = "http://www.gstatic.com/generate_204"

// DefaultController 是兜底监听地址。实际端口由 App 侧动态挑选，
// 因为 9090 是 Clash 系客户端的默认端口，同时开着别的客户端会绑不上。
const DefaultController = "127.0.0.1:19090"

var (
	mu      sync.Mutex
	started bool
	homeDir string
)

// Init 初始化核心工作目录（缓存、geodata、providers 都落在这里）。
func Init(home string) error {
	mu.Lock()
	defer mu.Unlock()

	if err := os.MkdirAll(home, 0o700); err != nil {
		return err
	}
	homeDir = home
	C.SetHomeDir(home)
	log.Infoln("[APP] mihomo %s init, home=%s", C.Version, home)
	return nil
}

// Version 返回核心版本号，用于 UI 展示。
func Version() string {
	return "mihomo " + C.Version
}

// SetLogLevel 设置核心日志级别：0=silent 1=error 2=warning 3=info 4=debug 5=verbose。
func SetLogLevel(level int32) {
	log.SetLevel(log.LogLevel(level))
}

// TestConfig 只做配置解析校验，不启动任何监听。
func TestConfig(configPath string) error {
	raw, err := os.ReadFile(configPath)
	if err != nil {
		return err
	}
	_, err = executor.ParseWithBytes(raw)
	return err
}

// CountProxies 解析配置并返回节点/分组数量的 JSON，用于导入后的即时反馈。
// gomobile 只支持 (值, error) 形式的返回，所以这里用字符串承载两个数字。
func CountProxies(configPath string) string {
	p, g := 0, 0
	if raw, err := os.ReadFile(configPath); err == nil {
		var doc map[string]any
		if err := yaml.Unmarshal(raw, &doc); err == nil {
			if v, ok := doc["proxies"].([]any); ok {
				p = len(v)
			}
			if v, ok := doc["proxy-groups"].([]any); ok {
				g = len(v)
			}
		}
	}
	return `{"proxies":` + strconv.Itoa(p) + `,"groups":` + strconv.Itoa(g) + `}`
}

// Load 装载配置并启动核心。
//
// controller  RESTful API 监听地址，形如 "127.0.0.1:19090"。
//             端口由 App 侧动态挑选 —— 9090 是 Clash 系客户端的默认端口，
//             同时开着别的客户端时会绑不上，而 ApplyConfig 不会因此返回错误，
//             表现为「内核显示就绪但所有 API 都是空」。
func Load(configPath string, tunFd int32, stack string, mtu int32, secret string, splitMode string, packages string, controller string) error {
	mu.Lock()
	defer mu.Unlock()

	raw, err := os.ReadFile(configPath)
	if err != nil {
		return err
	}

	out, err := buildConfig(raw, tunFd, stack, mtu, secret, splitMode, packages, controller)
	if err != nil {
		return err
	}

	cfg, err := executor.ParseWithBytes(out)
	if err != nil {
		return err
	}

	// 必须用 hub.ApplyConfig，不能用 executor.ApplyConfig。
	//
	// hub.ApplyConfig 内部会先调 route.ReCreateServer 启动 External Controller，
	// 再调 executor.ApplyConfig 装载内核。直接用后者的话，mixed-port 等监听器会起来，
	// 但控制 API 永远不会监听 —— UI 用它判断内核是否就绪，于是必然超时。
	hub.ApplyConfig(cfg)
	started = true
	log.Infoln("[APP] mihomo loaded: tunFd=%d stack=%s mtu=%d split=%s(%d pkgs) controller=%s",
		tunFd, stack, mtu, splitMode, len(splitPackages(packages)), controller)
	return nil
}

// splitPackages 把逗号分隔的包名整理成去空、去重的切片。
func splitPackages(packages string) []string {
	out := make([]string, 0, 8)
	seen := make(map[string]struct{}, 8)
	for _, p := range strings.Split(packages, ",") {
		p = strings.TrimSpace(p)
		if p == "" {
			continue
		}
		if _, ok := seen[p]; ok {
			continue
		}
		seen[p] = struct{}{}
		out = append(out, p)
	}
	return out
}

// buildConfig 把 App 侧的原始配置与运行时参数合成最终配置。
//
// 纯函数，不碰文件系统、不启动任何东西 —— 单测直接打这里。
func buildConfig(raw []byte, tunFd int32, stack string, mtu int32, secret string, splitMode string, packages string, controller string) ([]byte, error) {
	var doc map[string]any
	if err := yaml.Unmarshal(raw, &doc); err != nil {
		return nil, err
	}
	if doc == nil {
		doc = map[string]any{}
	}

	if controller == "" {
		controller = DefaultController
	}
	doc["external-controller"] = controller
	if secret != "" {
		doc["secret"] = secret
	} else {
		delete(doc, "secret")
	}
	if _, ok := doc["mode"]; !ok {
		doc["mode"] = "rule"
	}
	if _, ok := doc["log-level"]; !ok {
		doc["log-level"] = "info"
	}
	if _, ok := doc["ipv6"]; !ok {
		doc["ipv6"] = false
	}

	if tunFd > 0 {
		stackName := stack
		if stackName == "" {
			stackName = "mixed"
		}
		tun := map[string]any{
			"enable":                   true,
			"stack":                    stackName,
			"file-descriptor":          int(tunFd),
			"mtu":                      int(mtu),
			"dns-hijack":               []string{"any:53"},
			"auto-route":               false,
			"auto-detect-interface":    false,
			"strict-route":             false,
			"endpoint-independent-nat": true,
		}

		pkgs := splitPackages(packages)
		if len(pkgs) > 0 {
			switch strings.ToLower(strings.TrimSpace(splitMode)) {
			case SplitInclude:
				tun["include-package"] = pkgs
			case SplitExclude:
				tun["exclude-package"] = pkgs
			}
		}
		doc["tun"] = tun

		doc["dns"] = sanitizeDNS(doc["dns"])
	} else {
		doc["tun"] = map[string]any{"enable": false}
	}

	// 关键：把「有节点但没分组」的配置补全，否则客户端看不到任何可选节点
	ensureGroups(doc)

	// 剥离依赖 geo 数据文件的规则，避免内核启动时同步下载阻塞
	stripGeoRules(doc)

	return yaml.Marshal(doc)
}

// stripGeoRules 移除依赖 geo 数据文件的规则。
//
// 为什么必须做：GEOIP / GEOSITE 规则需要 GeoIP.dat / GeoSite.dat / Country.mmdb。
// 这些文件首次运行时不存在，mihomo 会在 ApplyConfig 里**同步下载**（单次超时 90 秒），
// 网络不好就直接把内核启动卡死 —— 表现为界面一直「内核启动中」，最后超时报错。
//
// 我们的 APK 不打包这些数据（geoip 16MB + geosite 4MB + mmdb 8MB），
// 所以缺文件时就把这类规则跳过，保留其余规则不动；如果全被剥光了，
// 补一条 MATCH 指向默认分组，保证流量仍然能走代理。
// sanitizeDNS 保证 DNS 配置自包含。
//
// 机场订阅常用这种写法：
//
//	fallback: [1.1.1.1, 8.8.8.8]
//	fallback-filter: { geoip: true, geosite: [gfw] }
//
// 它依赖 Country.mmdb 与 GeoSite.dat。我们不带这些数据、也会剥掉 geo 规则，
// 于是 fallback-filter 判不了、fallback 里的境外 DNS 直连又被墙 —— 结果是
// 被代理应用的 DNS 全部超时，表现为「勾选的应用连不上，其他应用正常」。
//
// 缺 geo 数据时改用一套不依赖任何外部数据的配置：fake-ip + 国内公共 DNS。
func sanitizeDNS(existing any) map[string]any {
	base := map[string]any{
		"enable":        true,
		"ipv6":          false,
		"enhanced-mode": "fake-ip",
		"fake-ip-range": "198.18.0.1/16",
		"fake-ip-filter": []string{
			"*.lan", "*.local", "*.localdomain", "*.localhost",
			"localhost.ptlogin2.qq.com", "dns.msftncsi.com",
			"*.msftconnecttest.com", "time.*.com", "ntp.*.com",
		},
		"default-nameserver": []string{"223.5.5.5", "119.29.29.29"},
		"nameserver":         []string{"223.5.5.5", "119.29.29.29", "114.114.114.114"},
		// 订阅里的 fallback / fallback-filter 直接丢弃：没有 geo 数据它们只会导致解析失败
		"respect-rules": false,
		"use-hosts":     true,
	}

	haveGeo := fileExists(C.Path.MMDB()) || fileExists(C.Path.GeoIP())
	if haveGeo {
		// geo 数据在，就尊重用户配置
		if m, ok := existing.(map[string]any); ok && len(m) > 0 {
			if _, ok := m["enable"]; ok {
				return m
			}
		}
	}
	return base
}

func stripGeoRules(doc map[string]any) {
	rules, ok := doc["rules"].([]any)
	if !ok || len(rules) == 0 {
		return
	}

	// geodata-mode 为 true 用 GeoIP.dat，否则用 Country.mmdb
	geoMode := false
	if g, ok := doc["geodata-mode"].(bool); ok {
		geoMode = g
	}

	haveGeoIP := fileExists(C.Path.MMDB())
	if geoMode {
		haveGeoIP = fileExists(C.Path.GeoIP())
	}
	haveGeoSite := fileExists(C.Path.GeoSite())

	if haveGeoIP && haveGeoSite {
		return // 数据都在，不改动用户的规则
	}

	kept := make([]any, 0, len(rules))
	for _, r := range rules {
		s, ok := r.(string)
		if !ok {
			kept = append(kept, r)
			continue
		}
		upper := strings.ToUpper(strings.TrimSpace(s))
		if !haveGeoIP && strings.HasPrefix(upper, "GEOIP,") {
			log.Warnln("[APP] 跳过 GEOIP 规则（缺 geo 数据文件）: %s", s)
			continue
		}
		if !haveGeoSite && strings.HasPrefix(upper, "GEOSITE,") {
			log.Warnln("[APP] 跳过 GEOSITE 规则（缺 GeoSite.dat）: %s", s)
			continue
		}
		kept = append(kept, r)
	}

	// 全被剥光了就补 MATCH 兜底，否则流量不会走代理
	if len(kept) == 0 {
		if target := defaultGroupName(doc); target != "" {
			kept = append(kept, "MATCH,"+target)
		}
	}
	doc["rules"] = kept
}

// defaultGroupName 取一个可用的分组名：优先「节点选择」，否则第一个分组。
func defaultGroupName(doc map[string]any) string {
	groups, ok := doc["proxy-groups"].([]any)
	if !ok || len(groups) == 0 {
		return ""
	}
	for _, g := range groups {
		if m, ok := g.(map[string]any); ok {
			if n, _ := m["name"].(string); n == "节点选择" {
				return n
			}
		}
	}
	return firstGroupName(groups)
}

func fileExists(path string) bool {
	if path == "" {
		return false
	}
	st, err := os.Stat(path)
	return err == nil && !st.IsDir() && st.Size() > 0
}

// ensureGroups 在缺少 proxy-groups 时补一组默认分组。
func ensureGroups(doc map[string]any) {
	if groups, ok := doc["proxy-groups"].([]any); ok && len(groups) > 0 {
		ensureRules(doc, firstGroupName(groups))
		return
	}

	names := proxyNames(doc)
	providerNames := providerKeys(doc)

	if len(names) == 0 && len(providerNames) == 0 {
		return
	}

	if len(names) > 0 {
		refs := make([]any, 0, len(names))
		for _, n := range names {
			refs = append(refs, n)
		}
		selectRefs := make([]any, 0, len(names)+1)
		selectRefs = append(selectRefs, "自动选择")
		selectRefs = append(selectRefs, refs...)

		doc["proxy-groups"] = []any{
			map[string]any{
				"name":     "自动选择",
				"type":     "url-test",
				"url":      testURL,
				"interval": 300,
				"proxies":  refs,
			},
			map[string]any{
				"name":    "节点选择",
				"type":    "select",
				"proxies": selectRefs,
			},
		}
		ensureRules(doc, "节点选择")
		return
	}

	use := make([]any, 0, len(providerNames))
	for _, n := range providerNames {
		use = append(use, n)
	}
	doc["proxy-groups"] = []any{
		map[string]any{
			"name": "节点选择",
			"type": "select",
			"use":  use,
		},
	}
	ensureRules(doc, "节点选择")
}

// ensureRules 没有可用规则时补一条 MATCH，保证流量会走 target 分组。
func ensureRules(doc map[string]any, target string) {
	if target == "" {
		return
	}
	if rules, ok := doc["rules"].([]any); ok && len(rules) > 0 {
		return
	}
	doc["rules"] = []any{"GEOIP,CN,DIRECT", "MATCH," + target}
}

func firstGroupName(groups []any) string {
	for _, g := range groups {
		if m, ok := g.(map[string]any); ok {
			if n, ok := m["name"].(string); ok && n != "" {
				return n
			}
		}
	}
	return ""
}

func proxyNames(doc map[string]any) []string {
	list, ok := doc["proxies"].([]any)
	if !ok {
		return nil
	}
	names := make([]string, 0, len(list))
	for _, p := range list {
		m, ok := p.(map[string]any)
		if !ok {
			continue
		}
		if n, ok := m["name"].(string); ok && n != "" {
			names = append(names, n)
		}
	}
	return names
}

func providerKeys(doc map[string]any) []string {
	m, ok := doc["proxy-providers"].(map[string]any)
	if !ok || len(m) == 0 {
		return nil
	}
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys
}

// Stop 关闭所有监听与连接。
func Stop() {
	mu.Lock()
	defer mu.Unlock()

	if !started {
		return
	}
	executor.Shutdown()
	started = false
	log.Infoln("[APP] mihomo stopped")
}

// Home 返回当前工作目录。
func Home() string {
	return homeDir
}