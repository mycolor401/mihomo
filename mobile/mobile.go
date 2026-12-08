// Package mihomo 是 mihomo 核心的 Android 绑定层（gomobile bind）。
//
// 架构约定：
//   - TUN 由 Android 侧的 VpnService 建立，App 把 ParcelFileDescriptor 的 fd 交给核心；
//   - 核心不申请网络、不改系统路由，只在给定的 fd 上收发流量（sing-tun 直接接管）；
//   - 所有业务数据（节点 / 延迟 / 流量 / 日志 / 模式）走核心内置的 RESTful API，
//     UI 通过 127.0.0.1:9090 访问，不做 JNI 级数据交互。
package mihomo

import (
	"os"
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
	SplitOff     = "off"     // 全量代理，不看包名
	SplitInclude = "include" // 只代理选中的应用
	SplitExclude = "exclude" // 排除选中的应用，其余走代理
)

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

// Load 装载配置并启动核心。
//
// configPath  App 侧准备好的 base 配置
// tunFd       VpnService 建立 TUN 后拿到的 fd；<=0 表示不启用 TUN
// stack       TUN 栈：gvisor / system / mixed
// mtu         TUN 的 MTU
// secret      RESTful API 访问密钥
// splitMode   off / include / exclude
// packages    参与分流的包名，逗号分隔（gomobile 不支持 slice 参数）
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
// 四条不可被用户配置覆盖的约束：
//  1. external-controller 必须是回环地址；
//  2. TUN 接管的是 App 给的 fd，auto-route / auto-detect-interface 必须关；
//  3. TUN 模式下必须有 DNS，否则 53 被 hijack 后无解析器；
//  4. 分流名单只能来自 App 的 UI，配置里的同名项一律覆盖。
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

		// 按应用分流：两条通道互斥，名单来自 UI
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

	return yaml.Marshal(doc)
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
