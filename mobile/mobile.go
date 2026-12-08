// Package mihomo 是 mihomo 核心的 Android 绑定层（gomobile bind）。
//
// 架构约定：
//   - TUN 由 Android 侧的 VpnService 建立，App 把 ParcelFileDescriptor 的 fd 交给核心；
//   - 核心不申请网络、不改系统路由，只在给定的 fd 上收发流量（sing-tun 直接接管）；
//   - 所有业务数据（节点 / 延迟 / 流量 / 日志 / 模式）走核心内置的 RESTful API，
//     UI 通过 127.0.0.1:9090 访问，不做 JNI 级数据交互。
//
// 因此这里只暴露生命周期与配置装载，保持绑定面极小，升级核心时几乎不需要改动。
package mihomo

import (
	"os"
	"sync"

	"github.com/metacubex/mihomo/common/yaml"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/log"
)

// DefaultController 是内嵌 RESTful API 的监听地址，固定回环，安全由 secret 保证。
const DefaultController = "127.0.0.1:9090"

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
// configPath  App 侧准备好的 base 配置（订阅内容即可，无需自己写 tun 段）
// tunFd       VpnService 建立 TUN 后拿到的 fd；<=0 表示不启用 TUN（纯本机代理）
// stack       TUN 栈：gvisor / system / mixed
// mtu         TUN 的 MTU
// secret      RESTful API 的访问密钥，由 App 生成
func Load(configPath string, tunFd int32, stack string, mtu int32, secret string) error {
	mu.Lock()
	defer mu.Unlock()

	raw, err := os.ReadFile(configPath)
	if err != nil {
		return err
	}

	out, err := buildConfig(raw, tunFd, stack, mtu, secret)
	if err != nil {
		return err
	}

	cfg, err := executor.ParseWithBytes(out)
	if err != nil {
		return err
	}

	executor.ApplyConfig(cfg, true)
	started = true
	log.Infoln("[APP] mihomo loaded: tunFd=%d stack=%s mtu=%d", tunFd, stack, mtu)
	return nil
}

// buildConfig 把 App 侧的原始配置与运行时参数合成最终配置。
//
// 纯函数，不碰文件系统、不启动任何东西 —— 单测直接打这里（见 mobile_test.go）。
// 三条不可被用户配置覆盖的约束：
//  1. external-controller 必须是回环地址，否则内嵌 API 会暴露到局域网；
//  2. TUN 接管的是 App 给的 fd，auto-route / auto-detect-interface 必须关；
//  3. TUN 模式下必须有 DNS 配置，否则 53 端口被 hijack 后无解析器可用。
func buildConfig(raw []byte, tunFd int32, stack string, mtu int32, secret string) ([]byte, error) {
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
		doc["tun"] = map[string]any{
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
