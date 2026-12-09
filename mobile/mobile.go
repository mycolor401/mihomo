// Package mihomo 是 mihomo 核心的 Android 绑定层（gomobile bind）。
//
// 架构约定：
//   - TUN 由 Android 侧的 VpnService 建立，App 把 ParcelFileDescriptor 的 fd 交给核心；
//   - 核心不申请网络、不改系统路由，只在给定的 fd 上收发流量（sing-tun 直接接管）；
//   - 所有业务数据走核心内置的 RESTful API，UI 通过 127.0.0.1:9090 访问。
package mihomo

import (
	"os"
	"sort"
	"strconv"
	"strings"
	"sync"

	"github.com/metacubex/mihomo/common/yaml"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/log"
)

// DefaultController 是内嵌 RESTful API 的监听地址，固定回环，安全由 secret 保证。
const DefaultController = "127.0.0.1:9090"

// 分流的三种形态，与 App 侧选项一致。
const (
	SplitOff     = "off"
	SplitInclude = "include"
	SplitExclude = "exclude"
)

const testURL = "http://www.gstatic.com/generate_204"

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
func Load(configPath string, tunFd int32, stack string, mtu int32, secret string, splitMode string, packages string) error {
	mu.Lock()
	defer mu.Unlock()

	raw, err := os.ReadFile(configPath)
	if err != nil {
		return err
	}

	out, err := buildConfig(raw, tunFd, stack, mtu, secret, splitMode, packages)
	if err != nil {
		return err
	}

	cfg, err := executor.ParseWithBytes(out)
	if err != nil {
		return err
	}

	executor.ApplyConfig(cfg, true)
	started = true
	log.Infoln("[APP] mihomo loaded: tunFd=%d stack=%s mtu=%d split=%s(%d pkgs)",
		tunFd, stack, mtu, splitMode, len(splitPackages(packages)))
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
// 约束：
//  1. external-controller 必须是回环地址；
//  2. TUN 接管的是 App 给的 fd，auto-route / auto-detect-interface 必须关；
//  3. TUN 模式下必须有 DNS，否则 53 被 hijack 后无解析器；
//  4. 分流名单只能来自 App 的 UI；
//  5. 有节点但没分组时必须补默认分组，否则客户端按分组渲染会看到空列表。
func buildConfig(raw []byte, tunFd int32, stack string, mtu int32, secret string, splitMode string, packages string) ([]byte, error) {
	var doc map[string]any
	if err := yaml.Unmarshal(raw, &doc); err != nil {
		return nil, err
	}
	if doc == nil {
		doc = map[string]any{}
	}

	doc["external-controller"] = DefaultController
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

		if _, ok := doc["dns"]; !ok {
			doc["dns"] = map[string]any{
				"enable":        true,
				"ipv6":          false,
				"enhanced-mode": "fake-ip",
				"fake-ip-range": "198.18.0.1/16",
				"fake-ip-filter": []string{
					"*.lan", "*.local", "*.localdomain", "*.localhost",
					"localhost.ptlogin2.qq.com", "dns.msftncsi.com",
				},
				"nameserver": []string{"223.5.5.5", "119.29.29.29", "8.8.8.8"},
			}
		}
	} else {
		doc["tun"] = map[string]any{"enable": false}
	}

	// 关键：把「有节点但没分组」的配置补全，否则客户端看不到任何可选节点
	ensureGroups(doc)

	return yaml.Marshal(doc)
}

// ensureGroups 在缺少 proxy-groups 时补一组默认分组。
//
// 很多订阅只给 proxies 不给 proxy-groups（或改用 proxy-providers），
// 客户端按分组渲染就会显示为空。这里按节点列表补两个组：
//   - 自动选择（url-test）：自动挑最快节点
//   - 节点选择（select）：手动挑
// 并确保至少有一条 MATCH 规则指向它，否则流量不会走代理。
func ensureGroups(doc map[string]any) {
	if groups, ok := doc["proxy-groups"].([]any); ok && len(groups) > 0 {
		ensureRules(doc, firstGroupName(groups))
		return
	}

	names := proxyNames(doc)
	providerNames := providerKeys(doc)

	if len(names) == 0 && len(providerNames) == 0 {
		return // 真的是空配置，不伪造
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
		return // 已有规则就尊重用户的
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
