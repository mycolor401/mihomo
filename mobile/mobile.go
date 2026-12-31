// Package mihomo 是 mihomo 核心的 Android 绑定层（gomobile bind）。
//
// 架构约定：
//   - TUN 由 Android 侧的 VpnService 建立，App 把 ParcelFileDescriptor 的 fd 交给核心；
//   - 核心不申请网络、不改系统路由，只在给定的 fd 上收发流量（sing-tun 直接接管）；
//   - 所有业务数据走核心内置的 RESTful API，UI 通过回环地址访问。
package mihomo

import (
	"net/url"
	"os"
	"runtime"
	"runtime/debug"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/component/trie"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	"github.com/metacubex/mihomo/log"
)

// 分流的三种形态，与 App 侧选项一致。
const (
	SplitOff     = "off"
	SplitInclude = "include"
	SplitExclude = "exclude"
)

// 健康检查默认测速地址。generate_204 明文 HTTP 响应最小、建连最快，
// 且 unified-delay 下测的是完整 HTTP 往返，延迟口径统一；
// App 可经 SetTestURL 覆盖（例如换成 apple 的 generate_204 镜像）。
const defaultTestURL = "http://www.gstatic.com/generate_204"

// DefaultController 是兜底监听地址。实际端口由 App 侧动态挑选，
// 因为 9090 是 Clash 系客户端的默认端口，同时开着别的客户端会绑不上。
const DefaultController = "127.0.0.1:19090"

var (
	mu      sync.Mutex
	started bool
	homeDir string

	// 装载代号：每次 Load 递增。用于识别「加载完成时已经被更新的加载取代」，
	// 避免旧的 shutdown（无 TUN 重载）把新连上的隧道配置覆盖掉。
	loadGen    uint64
	appliedGen uint64
	logStarted bool

	// DNS 预设：由 App 侧在 Load 之前设进来。
	// 空值 / "system" = 国内公共 DNS 明文；"doh" = 国内 DoH 加密。
	// 用包级变量而不是给 Load 加参数：gomobile 绑定签名一改，
	// Kotlin 侧每个调用点都得跟着动，而这是个纯本地偏好。
	dnsPreset string

	// mixed-port：内核 HTTP/SOCKS 混合代理端口。
	// 0 = 不覆盖（沿用配置里的值）；>0 = buildConfig 强制写入。
	// 同 dnsPreset 用包级变量，避免改 gomobile 绑定签名。
	mixedPort int32

	// allowIpv6：是否让内核接管 IPv6。默认关，对齐 CMFA/FlClash 的
	// allowIpv6=false（Android 侧不加 v6 地址/路由/DNS，v6 走系统默认网络）。
	// 开时 buildConfig 同步打开 doc ipv6、dns.ipv6 与 TUN inet6-address，
	// Android 侧必须同时加 v6 地址/路由，两边不一致正是国内 App
	// v6 直连挂死堆积的来源。同 dnsPreset 用包级变量，避免改 Load 签名。
	allowIpv6 bool

	// testURLCustom：App 配置的测速 URL，空 = defaultTestURL。
	// 同样是纯本地偏好，用包级变量在 Load 之前设进来。
	testURLCustom string
)

// 日志文件上限：超过就截断，避免跨重启无限累积（历史踩过 16MB 的坑）。
const maxLogBytes = 8 << 20 // 8MB

// SetDnsPreset 选择 DNS 预设："system"（默认，明文）或 "doh"（DoH 加密）。
//
// DoH 的意义是防 DNS 污染与中间人：明文 UDP 53 在公共网络上可以被篡改，
// 而 HTTPS 里的 DNS 查询不能。代价是首包解析多一个 TLS 建连，略慢。
func SetDnsPreset(preset string) {
	mu.Lock()
	defer mu.Unlock()
	switch strings.ToLower(strings.TrimSpace(preset)) {
	case "doh":
		dnsPreset = "doh"
	default:
		dnsPreset = "system"
	}
}

// SetMixedPort 设置内核 HTTP/SOCKS 混合代理端口。
// 0 = 不覆盖，沿用配置里的 mixed-port；>0 = buildConfig 强制写入该值。
// 在 Load 之前调用（与 SetDnsPreset 一样，只在配置装配阶段读一次）。
func SetMixedPort(port int32) {
	mu.Lock()
	defer mu.Unlock()
	if port >= 1024 && port <= 65535 {
		mixedPort = port
	} else {
		mixedPort = 0
	}
}

// SetAllowIpv6 设置是否让内核接管 IPv6，在 Load 之前调用。
// 关（默认）= 强制 ipv6:false、dns.ipv6 false、TUN 不带 inet6-address；
// 开 = 三处一起打开，Android 侧须同步给 VpnService 加 v6 地址/路由/DNS。
func SetAllowIpv6(allow bool) {
	mu.Lock()
	defer mu.Unlock()
	allowIpv6 = allow
}

// SetTestURL 设置健康检查测速 URL，在 Load 之前调用；空字符串恢复默认。
// 只接受 http:// / https:// 开头的地址，其余忽略并保持原值——
// 测速 URL 写错会让所有节点被判 dead，比不生效更糟。
func SetTestURL(url string) {
	mu.Lock()
	defer mu.Unlock()
	url = strings.TrimSpace(url)
	if url == "" {
		testURLCustom = ""
		return
	}
	lower := strings.ToLower(url)
	if !strings.HasPrefix(lower, "http://") && !strings.HasPrefix(lower, "https://") {
		log.Warnln("[APP] 忽略非法测速 URL（须 http/https 开头）: %s", url)
		return
	}
	testURLCustom = url
}

// effectiveTestURL 返回当前生效的测速 URL。
func effectiveTestURL() string {
	if testURLCustom != "" {
		return testURLCustom
	}
	return defaultTestURL
}

// dnsNameserver 按当前预设返回 nameserver 列表。
//
// 注意 DoH 的 URL 是给内核直接用的，不需要 App 侧解析域名 ——
// default-nameserver 里配了纯 IP 的国内 DNS 作为引导，内核会自己解。
func dnsNameserver() []string {
	if dnsPreset == "doh" {
		return []string{
			"https://dns.alidns.com/dns-query",
			"https://doh.pub/dns-query",
		}
	}
	return []string{"223.5.5.5", "119.29.29.29", "114.114.114.114"}
}

// StartLog 把内核日志写到文件，供 App 侧读取。
//
// 为什么需要它：mihomo 的 log 包默认写 os.Stdout，在 gomobile 绑定下 stdout
// 是黑洞，logcat 里一条都看不到 —— 出问题时完全没有观测手段。
//
// 三处关键修正（否则日志会失控）：
//  1. 只启动一次。StartLog 每次建隧道都会被调用，不加守卫会每次重连都新开一个
//     goroutine + 文件句柄，连得多了句柄和内存一直涨。
//  2. 按当前级别过滤。log.Subscribe() 订阅的是**原始事件流**，绕过了 log.print
//     里的 level 判断，配置写 info 也会把 debug 全写进文件（实测 89% 是 debug）。
//  3. 超过上限就截断。原来是 O_APPEND 只加不减，跨重启一路累积，
//     跑一晚上能到 16MB+，既占空间又拖慢读取。
func StartLog(path string) error {
	mu.Lock()
	defer mu.Unlock()

	if logStarted {
		return nil // 已有写手，重复调用直接返回，避免句柄/goroutine 泄漏
	}

	// 上次运行残留的日志超过上限就先清空，避免跨重启无限累积。
	if fi, err := os.Stat(path); err == nil && fi.Size() > maxLogBytes {
		_ = os.Truncate(path, 0)
	}

	f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		return err
	}
	logStarted = true

	var written int64
	if fi, err := f.Stat(); err == nil {
		written = fi.Size()
	}

	go func() {
		sub := log.Subscribe()
		defer log.UnSubscribe(sub)
		for msg := range sub {
			// 订阅到的是过滤前的原始事件，必须在这里按当前级别再挡一次。
			// 枚举序：DEBUG=0 < INFO=1 < WARNING=2 < ERROR=3 < SILENT=4，
			// 数值小于当前 level 的属于「更啰嗦」，直接丢弃。
			if msg.LogLevel < log.Level() {
				continue
			}
			line := time.Now().Format("15:04:05.000") + " " +
				msg.LogLevel.String() + " " + msg.Payload + "\n"
			n, _ := f.WriteString(line)
			// 单次运行内也设上限，长连接跑几天也不会撑爆存储。
			written += int64(n)
			if written > maxLogBytes {
				_ = f.Truncate(0)
				written = 0
			}
		}
	}()
	return nil
}

// Init 初始化核心工作目录（缓存、geodata、providers 都落在这里）。
func Init(home string) error {
	mu.Lock()
	defer mu.Unlock()

	// 内存收敛：Android 上 Go 运行时默认 GCPercent=100、内存上限无穷，
	// 长时间跑 fake-ip 池/连接表/geo 匹配器，堆只涨不缩，容易被系统
	// 按高内存进程杀掉。GCPercent 收到 50 让回收更勤，软上限 128MB
	// 逼运行时在逼近时主动 GC/归还，而不是等 LMK 来杀。
	// SetMemoryLimit 是软限制：真需要时仍可超，不会直接 OOM 崩。
	debug.SetGCPercent(50)
	debug.SetMemoryLimit(128 << 20)

	if err := os.MkdirAll(home, 0o700); err != nil {
		return err
	}
	homeDir = home
	C.SetHomeDir(home)
	log.Infoln("[APP] mihomo %s init, home=%s", C.Version, home)
	return nil
}

// TrimMemory 主动回收并把空闲堆归还操作系统。
// 供 App 在切后台/onTrimMemory 时调用：Go 堆的空闲页默认不立刻还给
// 系统，进程 RSS 看着一直高，后台更容易被杀。不持 mu：GC 本身线程安全，
// 且不应阻塞正在进行的 Load。
func TrimMemory() {
	runtime.GC()
	debug.FreeOSMemory()
}

// Version 返回核心版本号，用于 UI 展示。
func Version() string {
	return "mihomo " + C.Version
}

// SetLogLevel 设置核心日志级别。
//
// 入参是 UI 序号：0=silent 1=error 2=warning 3=info 4=debug 5=verbose，
// 但内核枚举是 0=DEBUG 1=INFO 2=WARNING 3=ERROR 4=SILENT —— 两套编号不一致。
// 以前直接把 UI 序号当内核值用，导致选「info」在核心里变成 ERROR、
// 选「debug」变成 SILENT、选「silent」变成 DEBUG，日志级别整个错位。
// 这里显式映射，别再让序号和枚举混用。
func SetLogLevel(level int32) {
	var lv log.LogLevel
	switch level {
	case 0:
		lv = log.SILENT
	case 1:
		lv = log.ERROR
	case 2:
		lv = log.WARNING
	case 3:
		lv = log.INFO
	case 4:
		lv = log.DEBUG
	case 5:
		lv = log.DEBUG // 内核没有 verbose，钳到 debug
	default:
		lv = log.INFO
	}
	log.SetLevel(lv)
}

// TestConfig 只做配置解析校验，不启动任何监听。
//
// 校验前必须先做与 Load 相同的 geo 降级：直接 ParseWithBytes 原始
// 订阅的话，GEOIP/GEOSITE/IP-ASN 规则构造时会同步下载 geo 数据
// （90 秒超时），导入校验反而把界面卡死；而且 Load 时这些规则本来
// 就会被剥掉，校验口径不一致还会把能用的配置判成坏的。
func TestConfig(configPath string) error {
	raw, err := os.ReadFile(configPath)
	if err != nil {
		return err
	}
	degraded, err := degradeGeoConfig(raw)
	if err != nil {
		return err
	}
	_, err = executor.ParseWithBytes(degraded)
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
//
//	端口由 App 侧动态挑选 —— 9090 是 Clash 系客户端的默认端口，
//	同时开着别的客户端时会绑不上，而 ApplyConfig 不会因此返回错误，
//	表现为「内核显示就绪但所有 API 都是空」。
func Load(configPath string, tunFd int32, stack string, mtu int32, secret string, splitMode string, packages string, controller string, mode string) error {
	mu.Lock()
	defer mu.Unlock()

	// 本次装载的代号
	loadGen++
	gen := loadGen

	raw, err := os.ReadFile(configPath)
	if err != nil {
		return err
	}

	out, err := buildConfig(raw, tunFd, stack, mtu, secret, splitMode, packages, controller, mode)
	if err != nil {
		return err
	}

	cfg, err := executor.ParseWithBytes(out)
	if err != nil {
		return err
	}

	// 竞态保护：解析期间如果又发起了一次 Load（例如「先 stop 再 start」的
	// 重启流程），本次装载已经过时，直接放弃。
	//
	// 之前没有这个检查，导致 shutdown 里的「无 TUN 重载」可能晚于新连接的
	// 「带 TUN 装载」执行，把内核配置覆盖成 enable:false —— TUN 接口还在，
	// 但内核不读 fd，tun0 收发计数恒为 0，所有应用都上不了网。
	if gen != loadGen {
		log.Warnln("[APP] 放弃过期的装载 #%d（已有更新的 #%d）", gen, loadGen)
		return nil
	}

	// 必须用 hub.ApplyConfig，不能用 executor.ApplyConfig。
	//
	// hub.ApplyConfig 内部会先调 route.ReCreateServer 启动 External Controller，
	// 再调 executor.ApplyConfig 装载内核。直接用后者的话，mixed-port 等监听器会起来，
	// 但控制 API 永远不会监听 —— UI 用它判断内核是否就绪，于是必然超时。
	hub.ApplyConfig(cfg)
	appliedGen = gen
	started = true
	log.Infoln("[APP] mihomo loaded #%d: tunFd=%d stack=%s mtu=%d split=%s(%d pkgs) controller=%s",
		gen, tunFd, stack, mtu, splitMode, len(splitPackages(packages)), controller)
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

// normalizeStack 把 App 侧传来的 TUN 栈名归一化为内核 constant.TUNStack
// 认识的四种之一（mips / mixed / gvisor / system）。
//
// 内核 config.RawTun.Stack 的类型是 constant.TUNStack，YAML 解析走
// TUNStack.UnmarshalText：只要值不在 constant.StackTypeMapping 里（空串、
// 拼错、带空格或大写），就会返回 "invalid tun stack"，整份配置装载失败。
// 之前只兜了空串，其他非法值原样写进配置；这里统一回落默认 mips
// （内核 TUN 默认栈，也是设置里的推荐项）。
func normalizeStack(stack string) string {
	switch strings.ToLower(strings.TrimSpace(stack)) {
	case "mips":
		return "mips"
	case "mixed":
		return "mixed"
	case "gvisor":
		return "gvisor"
	case "system":
		return "system"
	default:
		return "mips"
	}
}

// buildConfig 把 App 侧的原始配置与运行时参数合成最终配置。
//
// 除 geo 数据可用性检查（读 home 下的数据文件，见 geo.go）外不碰
// 文件系统、不启动任何东西 —— 单测直接打这里，geo 相关用例需先
// SetHomeDir 到临时目录保证 hermetic。
func buildConfig(raw []byte, tunFd int32, stack string, mtu int32, secret string, splitMode string, packages string, controller string, mode string) ([]byte, error) {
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
	// mixed-port 由用户在设置里指定时强制覆盖（避免和 FlClash 等抢 7890）。
	// 0 = 沿用订阅/默认配置里的值。
	if mixedPort > 0 {
		doc["mixed-port"] = int(mixedPort)
	}
	if secret != "" {
		doc["secret"] = secret
	} else {
		delete(doc, "secret")
	}
	// mode 必须由 App 侧显式传入并强制覆盖。
	//
	// 之前只写 `if _, ok := doc["mode"]; !ok` —— 订阅一般自带 mode: rule，
	// 于是这个条件永远为假，用户在界面上选的「全局」永远不会被写进配置。
	// 点全局 → PATCH /configs 生效 → 一旦重连或刷新订阅重新 Load，
	// 内核又读回 rule，而 prefs 里还留着 global，两边从此各说各话。
	// 这是本地偏好，不该由订阅决定。
	if mode != "" {
		doc["mode"] = mode
	} else if _, ok := doc["mode"]; !ok {
		doc["mode"] = "rule"
	}
	if _, ok := doc["log-level"]; !ok {
		doc["log-level"] = "info"
	}
	// IPv6 由 App 开关决定（SetAllowIpv6），不由订阅决定。
	// 关（默认）对齐 ClashMetaForAndroid/FlClash 的 allowIpv6=false：
	// Android 侧 buildTun 不加 v6 地址/路由/DNS，v6 流量走系统默认网络；
	// 订阅自带 ipv6: true 时若保留，内核 parseIPV6 会保留 TUN inet6
	// 地址、DNS 也解析 AAAA，两边不一致正是国内 App v6 直连挂死堆积的来源。
	// 开时 doc/dns/TUN 三处一起开（dns 见 sanitizeDNS，TUN 见下）。
	if v, ok := doc["ipv6"].(bool); ok && v && !allowIpv6 {
		log.Warnln("[APP] ipv6 强制改为 false（对齐 CMFA allowIpv6=false，Android 侧不接管 v6）")
	}
	doc["ipv6"] = allowIpv6

	// unified-delay：测速延迟统一为完整 HTTP 往返（含建连/握手），
	// 否则不同协议节点口径不一（有的只测 TCP 建连），url-test 选出的
	// 「最快」未必是真最快。订阅关掉也强制打开，这是本地偏好。
	doc["unified-delay"] = true

	// 节点选中记录与 fake-ip 映射必须持久化（见 ensureProfile）。
	ensureProfile(doc)

	if tunFd > 0 {
		// 默认 mips：内核 TUN 的默认栈，也是设置里的推荐项。mixed 是
		// system+gVisor 混合，兼容问题更多，留作设置里手动切。
		stackName := normalizeStack(stack)
		if raw := strings.ToLower(strings.TrimSpace(stack)); raw != "" && raw != stackName {
			log.Warnln("[APP] TUN stack %q 无法识别，回落为 %q", stack, stackName)
		}
		log.Infoln("[APP] TUN stack requested=%q effective=%q", stack, stackName)
		tun := map[string]any{
			"enable":          true,
			"stack":           stackName,
			"file-descriptor": int(tunFd),
			"mtu":             int(mtu),
			"dns-hijack":      []string{"any:53"},
			"auto-route":      false,
			// 必须是 false：打开会创建 NetworkUpdateMonitor，内部要开 netlink socket，
			// 而 Android 非 root 应用被 SELinux 禁止，内核直接报
			//   Start TUN listening error: create NetworkUpdateMonitor: netlink socket in Android is banned
			// 结果 TUN 根本起不来 —— v2.0.21 踩过这个坑（连着但没网）。
			// 换网跟随改在 Kotlin 侧做：setUnderlyingNetworks + 换网回调重建隧道。
			"auto-detect-interface":    false,
			"strict-route":             false,
			"endpoint-independent-nat": true,
			// 注意：inet4-address 在这里其实**不生效** —— 本 fork 的 RawTun 把该字段
			// 注释掉了（config/config.go），内核 parseTun 一律用 dns.fake-ip-range 的
			// 首地址派生 TUN 地址 = PrefixFrom(addr, 30)。真正必须对齐的是
			// sanitizeDNS 写死的 fake-ip-range 与 Kotlin 侧 VpnService.Builder.addAddress。
			// 两者曾写成 172.19.0.1 vs 198.18.0.1，导致内核
			// bind "cannot assign requested address"，TUN 静默失败。
			"inet4-address": []string{"198.18.0.1/30"},
		}
		// inet6-address 只在 IPv6 开关打开时带：关时带了它，内核
		// parseIPV6 虽会剥，但配置口径与 Android 侧不一致徒增误判；
		// 开时与 CMFA 的 fdfe:dcba:9876::1/126 对齐，Android 侧
		// VpnService 须同步 addAddress 同一地址。
		if allowIpv6 {
			tun["inet6-address"] = []string{"fdfe:dcba:9876::1/126"}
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

		doc["dns"] = sanitizeDNS(doc["dns"], ruleProviderBehaviors(doc))
	} else {
		doc["tun"] = map[string]any{"enable": false}
	}

	// 关键：把「有节点但没分组」的配置补全，否则客户端看不到任何可选节点
	ensureGroups(doc)
	sanitizeGroups(doc)

	// 默认打开域名嗅探：HTTPDNS / 直连 IP 的 App 也能按域名规则分流。
	ensureSniffer(doc)

	// geo 数据统一走 metadb：App 侧 GeoDataManager 只下载 geoip.metadb +
	// GeoSite.dat，不下载 GeoIP.dat。订阅若带 geodata-mode: true，内核会去找
	// GeoIP.dat，stripGeoRules 也会按 GeoIP.dat 判断缺失 —— 文件永远不存在，
	// GEOIP 规则被永久剥离，国内流量全走 MATCH 进代理（银行/政务类直接没网）。
	// 强制关掉 geodata-mode，让判断与下载的文件对齐。
	if g, ok := doc["geodata-mode"].(bool); ok && g {
		log.Warnln("[APP] geodata-mode 强制改为 false（统一用 geoip.metadb，App 不下载 GeoIP.dat）")
	}
	doc["geodata-mode"] = false

	// geox-url 删除、geo-auto-update 强制关：geo 数据由 App 侧
	// GeoDataManager 统一下载更新，内核不该自己下。订阅自带的
	// geox-url 可能指向慢/不可信的镜像，geo-auto-update 打开后内核
	// 会按它定时同步下载（还可能在启动路径上阻塞）。删掉 geox-url
	// 即回退内核默认地址（万一真触发下载也不用订阅的镜像）。
	if _, exists := doc["geox-url"]; exists {
		log.Warnln("[APP] 移除订阅的 geox-url（geo 数据由 App 统一下载，内核用默认地址）")
		delete(doc, "geox-url")
	}
	doc["geo-auto-update"] = false

	// 剥离依赖 geo 数据文件的规则，避免内核启动时同步下载阻塞。
	// 注意剥离只是本次装载的临时措施，不写回订阅原文；geo 数据下载完成后
	// App 侧会重载配置，规则自动恢复，不存在「永久剥离」。
	stripGeoRules(doc)
	injectRejectRules(doc)

	return yaml.Marshal(doc)
}

// sanitizeDNS 保证 DNS 配置可用，避免被污染或解析失败。
//
// 机场订阅常见写法：
//
//	fallback: [1.1.1.1, 8.8.8.8]
//	fallback-filter: { geoip: true, geosite: [gfw] }
//	respect-rules: true
//
// 问题在于 fallback 里的境外 DNS 是「直连」出去的（日志可见
// mihomo --> 1.1.1.1:53 using DIRECT），在受限网络里直接超时；
// 同时 fallback-filter 依赖 GeoSite.dat，缺数据时判不了。
// 结果是 google 这类域名解析失败或被污染，污染 IP 又命中
// GEOIP,CN,DIRECT 被踢去直连，于是「看着连上了但打不开网页」。
//
// 正确处理：用 fake-ip + 纯国内公共 DNS。fake-ip 会立刻返回 198.18.x.x，
// 真实解析推迟到连接时做，此时按域名规则分流即可，不会被 DNS 污染影响。
// defaultFakeIPFilter 默认不走 fake-ip 的域名（blacklist 语义：命中即真实解析）。
//
// 命中这些域名的共同点：拿 fake-ip 必然坏事——
//   - 局域网/localhost：真实地址就是本机/内网，fake-ip 指向虚空；
//   - NTP：校时要真实解析，且常被用来判网络通断；
//   - 连通性检测（Windows NCSI、Android/国产 ROM）：系统靠它判「有没有网」，
//     fake-ip 会让系统误判无网/受限，Wi-Fi 图标打叉、移动数据乱切；
//   - STUN：WebRTC 打洞要真实地址，fake-ip 直接打不通；
//   - 企业微信 localhost.*：本地服务探测，必须解析到 127.0.0.1。
//
// 通配语法与内核 trie 一致：*. 只匹配一层，+. 匹配自身及所有子域，
// 中间层 * 匹配一层（如 time.*.com、+.stun.*.*）。
var defaultFakeIPFilter = []string{
	"*.lan", "*.local", "*.localdomain", "*.localhost", "localhost",
	"localhost.ptlogin2.qq.com", "localhost.sec.qq.com", "localhost.work.weixin.qq.com",
	"dns.msftncsi.com", "+.msftncsi.com", "*.msftconnecttest.com",
	"connectivitycheck.gstatic.com", "connectivitycheck.android.com",
	"connectivitycheck.platform.hicloud.com", "connect.rom.miui.com",
	"wifi.vivo.com.cn", "+.market.xiaomi.com",
	"time.*.com", "ntp.*.com",
	"+.stun.*.*", "+.stun.*.*.*", "+.stun.*.*.*.*",
}

// ruleProviderBehaviors 取 doc 里 rule-providers 的 name -> behavior（小写）。
// fake-ip-filter / nameserver-policy 的 rule-set: 条目引用未定义的
// provider 时内核整份配置加载失败，合并/保留前必须先查这张表；
// behavior 为 ipcidr 的 provider 也不能用作域名匹配（parseDomainRuleSet 拒收）。
func ruleProviderBehaviors(doc map[string]any) map[string]string {
	provs, ok := doc["rule-providers"].(map[string]any)
	if !ok || len(provs) == 0 {
		return nil
	}
	out := make(map[string]string, len(provs))
	for name, v := range provs {
		behavior := ""
		if pm, ok := v.(map[string]any); ok {
			behavior, _ = pm["behavior"].(string)
		}
		out[name] = strings.ToLower(strings.TrimSpace(behavior))
	}
	return out
}

// sanitizeDNS 保证 DNS 配置可用，避免被污染或解析失败。
//
// 机场订阅常见写法：
//
//	fallback: [1.1.1.1, 8.8.8.8]
//	fallback-filter: { geoip: true, geosite: [gfw] }
//	respect-rules: true
//
// 问题在于 fallback 里的境外 DNS 是「直连」出去的（日志可见
// mihomo --> 1.1.1.1:53 using DIRECT），在受限网络里直接超时；
// 同时 fallback-filter 依赖 GeoSite.dat，缺数据时判不了。
// 结果是 google 这类域名解析失败或被污染，污染 IP 又命中
// GEOIP,CN,DIRECT 被踢去直连，于是「看着连上了但打不开网页」。
//
// 正确处理：用 fake-ip + 纯国内公共 DNS。fake-ip 会立刻返回 198.18.x.x，
// 真实解析推迟到连接时做，此时按域名规则分流即可，不会被 DNS 污染影响。
//
// 但订阅里有用的部分要保留合并，不能整段覆盖：
//   - fake-ip-filter 与默认豁免合并（订阅常带自家业务域名豁免）；
//   - proxy-server-nameserver 的国内条目保留（解析节点域名用）；
//   - nameserver-policy 中「国内域名/geosite:cn 类 key + 国内/加密 DNS 值」保留。
//
// 合并/保留前一律过滤：缺 GeoSite.dat 的 geosite: 条目、引用未定义
// rule-provider 的 rule-set: 条目、非法域名条目——任一漏过都会让
// 内核同步下载 geo 数据卡死或整份配置加载失败。
func sanitizeDNS(existing any, ruleProviders map[string]string) map[string]any {
	base := map[string]any{
		"enable":        true,
		"ipv6":          allowIpv6,
		"enhanced-mode": "fake-ip",
		"fake-ip-range": "198.18.0.1/16",
		// default-nameserver 必须是纯 IP：它是用来解析 DoH 服务器域名的引导 DNS，
		// 填域名会造成循环依赖，内核直接拒收。
		"default-nameserver": []string{"223.5.5.5", "119.29.29.29", "114.114.114.114"},
		"nameserver":         dnsNameserver(),
		"use-hosts":          true,
		"fake-ip-filter":     append([]string(nil), defaultFakeIPFilter...),
	}

	m, ok := existing.(map[string]any)
	if !ok || len(m) == 0 {
		return base
	}

	// fake-ip-range 一律固定 198.18.0.1/16，不保留机场自定义值：
	// 内核（mihomo parseTun）用 dns.fake-ip-range 派生 TUN 的 IPv4 地址
	// = PrefixFrom(addr, 30)，而 App 侧 VpnService.Builder 的 addAddress 写死
	// 198.18.0.1/30 —— 机场一旦自定义 fake-ip-range，两边就对不上，
	// 内核报 bind: cannot assign requested address，TUN 静默失败但 UI 显示已连接。
	// （上游 RawTun 的 inet4-address 字段被注释掉了，没法从配置指定 TUN 地址。）

	// 强制用 fake-ip：直连解析会被污染，这是「连上但不通」的根源
	if mode, ok := m["enhanced-mode"].(string); !ok || mode != "fake-ip" {
		log.Warnln("[APP] DNS 强制改为 fake-ip（原配置: %v），避免解析被污染", m["enhanced-mode"])
	}

	avail := refreshGeoAvailability()

	// 合并订阅自带 fake-ip-filter（不覆盖默认豁免）。
	if list, ok := toStringList(m["fake-ip-filter"]); ok && len(list) > 0 {
		base["fake-ip-filter"] = mergeFakeIPFilter(list, m["fake-ip-filter-mode"], avail, ruleProviders)
	}

	// 保留用户自定义的国内 nameserver（如果显式配了）
	//
	// 但 DoH 预设优先：用户显式选了「加密 DNS」时，不能被订阅自带的
	// 明文 53 覆盖回去 —— 否则这个选项目录页上看着生效、实际没生效。
	if dnsPreset != "doh" {
		if list, ok := toStringList(m["nameserver"]); ok && len(list) > 0 {
			// 但剔除纯境外 DNS，它们直连必然超时
			if domestic := filterDomestic(list); len(domestic) > 0 {
				base["nameserver"] = domestic
			}
		}
	}

	// proxy-server-nameserver 保留国内条目：它负责解析节点服务器域名，
	// 订阅配国内 DNS 是对的（节点域名多在国内解析才准）；境外条目直连
	// 超时剔除，过滤后为空就不写该项（内核回退用 nameserver）。
	if list, ok := toStringList(m["proxy-server-nameserver"]); ok && len(list) > 0 {
		if domestic := filterDomestic(list); len(domestic) > 0 {
			base["proxy-server-nameserver"] = domestic
		} else {
			log.Infoln("[APP] proxy-server-nameserver 无国内条目，移除（回退 nameserver）")
		}
	}

	// nameserver-policy 保留「国内 key + 国内/加密值」的条目，
	// 其余（境外域名走国内 DNS 会被污染、国内域名走境外 DNS 直连超时）丢弃。
	if policy := sanitizeNameserverPolicy(m["nameserver-policy"], avail, ruleProviders); len(policy) > 0 {
		base["nameserver-policy"] = policy
	}
	// proxy-server-nameserver-policy 同口径保留，但内核要求它存在时
	// proxy-server-nameserver 必须非空，否则整份配置加载失败。
	if _, hasProxyNS := base["proxy-server-nameserver"]; hasProxyNS {
		if policy := sanitizeNameserverPolicy(m["proxy-server-nameserver-policy"], avail, ruleProviders); len(policy) > 0 {
			base["proxy-server-nameserver-policy"] = policy
		}
	} else if _, exists := m["proxy-server-nameserver-policy"]; exists {
		log.Infoln("[APP] 移除 proxy-server-nameserver-policy（无国内 proxy-server-nameserver 支撑）")
	}

	// fallback / fallback-filter / respect-rules 一律丢弃：
	//   - fallback 的境外 DNS 直连超时
	//   - fallback-filter 依赖 GeoSite.dat
	//   - respect-rules 会让 DNS 自身也走规则，加剧失败
	for _, k := range []string{"fallback", "fallback-filter", "respect-rules"} {
		if _, exists := m[k]; exists {
			log.Infoln("[APP] 移除 DNS 配置项 %s（fake-ip 下不需要）", k)
		}
	}

	return base
}

// mergeFakeIPFilter 把订阅 fake-ip-filter 合并进默认豁免表（去重、保序：
// 默认在前，订阅新增在后）。
//
// 订阅的 fake-ip-filter-mode 决定条目语义，必须先归一到 blacklist：
//   - blacklist（默认）：条目即豁免域名模式，原样合并；
//   - rule：条目是 "DOMAIN-SUFFIX,qq.com,real-ip" 形式的规则，
//     把 real-ip 的域名类规则转成等价的 blacklist 模式再合并；
//     fake-ip 动作与 DOMAIN-KEYWORD/REGEX/MATCH 无法用 blacklist 表达，
//     丢弃并 log（默认本就走 fake-ip，丢 fake-ip 规则影响最小）；
//   - whitelist：条目是「只有这些才走 fake-ip」，与 blacklist 语义相反，
//     合并进来会把本该 fake 的域名豁免掉，整表丢弃并 log。
func mergeFakeIPFilter(list []string, modeRaw any, avail geoAvailability, ruleProviders map[string]string) []string {
	mode, _ := modeRaw.(string)
	mode = strings.ToLower(strings.TrimSpace(mode))

	out := append([]string(nil), defaultFakeIPFilter...)
	seen := make(map[string]struct{}, len(out)+len(list))
	for _, e := range out {
		seen[strings.ToLower(e)] = struct{}{}
	}
	add := func(entry string) {
		key := strings.ToLower(entry)
		if _, dup := seen[key]; dup {
			return
		}
		seen[key] = struct{}{}
		out = append(out, entry)
	}

	switch mode {
	case "", "blacklist":
		for _, e := range list {
			// 没写 mode 却贴了规则形式条目：按规则语义转换再合并。
			if isFakeIPRuleForm(e) {
				if pattern, ok := fakeIPRuleToPattern(e); ok {
					if kept, ok := filterDomainPatternEntry(pattern, avail, ruleProviders); ok {
						add(kept)
					}
				}
				continue
			}
			if kept, ok := filterDomainPatternEntry(e, avail, ruleProviders); ok {
				add(kept)
			}
		}
	case "rule":
		for _, e := range list {
			if pattern, ok := fakeIPRuleToPattern(e); ok {
				if kept, ok := filterDomainPatternEntry(pattern, avail, ruleProviders); ok {
					add(kept)
				}
			}
		}
	case "whitelist":
		log.Warnln("[APP] 订阅 fake-ip-filter 为 whitelist 模式，与默认 blacklist 豁免语义相反，不合并其 %d 条条目", len(list))
	default:
		log.Warnln("[APP] 订阅 fake-ip-filter-mode=%q 不认识，不合并其条目", mode)
	}
	return out
}

// isFakeIPRuleForm 判断条目是否为 rule 模式写法
// （"DOMAIN-SUFFIX,example.com,real-ip"）：订阅常忘了写
// fake-ip-filter-mode: rule 就直接贴规则形式条目，blacklist 下
// 内核会把它当域名模式（永不命中），合并时应按规则语义转换。
func isFakeIPRuleForm(entry string) bool {
	parts := strings.Split(strings.TrimSpace(entry), ",")
	if len(parts) < 3 {
		return false
	}
	action := strings.ToLower(strings.TrimSpace(parts[len(parts)-1]))
	if action != "real-ip" && action != "fake-ip" {
		return false
	}
	switch strings.ToUpper(strings.TrimSpace(parts[0])) {
	case "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-REGEX",
		"DOMAIN-WILDCARD", "GEOSITE", "RULE-SET", "MATCH":
		return true
	}
	return false
}

// fakeIPRuleToPattern 把 rule 模式的 fake-ip-filter 条目转成 blacklist
// 域名模式。只转 real-ip 动作的域名类规则，其余丢弃并 log。
func fakeIPRuleToPattern(entry string) (string, bool) {
	parts := strings.Split(strings.TrimSpace(entry), ",")
	if len(parts) < 3 {
		log.Warnln("[APP] 跳过 fake-ip-filter 条目（rule 模式格式非法）: %s", entry)
		return "", false
	}
	action := strings.ToLower(strings.TrimSpace(parts[len(parts)-1]))
	// 参数尾巴（如 no-resolve）不该出现在这里；动作取最后一段，
	// 若最后一段不是 fake-ip/real-ip，说明格式不对，内核也会拒收。
	if action != "real-ip" && action != "fake-ip" {
		log.Warnln("[APP] 跳过 fake-ip-filter 条目（动作不是 fake-ip/real-ip）: %s", entry)
		return "", false
	}
	if action == "fake-ip" {
		log.Warnln("[APP] 跳过 fake-ip-filter 条目（fake-ip 动作无法用 blacklist 表达，默认即 fake-ip）: %s", entry)
		return "", false
	}
	typ := strings.ToUpper(strings.TrimSpace(parts[0]))
	payload := strings.TrimSpace(parts[1])
	switch typ {
	case "DOMAIN":
		return payload, true
	case "DOMAIN-SUFFIX":
		return "+." + payload, true
	case "DOMAIN-WILDCARD":
		return payload, true
	case "GEOSITE":
		return "geosite:" + payload, true
	case "RULE-SET":
		return "rule-set:" + payload, true
	default:
		log.Warnln("[APP] 跳过 fake-ip-filter 条目（%s 无法转成域名模式）: %s", typ, entry)
		return "", false
	}
}

// keptRuleSetNames 过滤 rule-set: 后面的 provider 名列表：
// 只保留已定义且 behavior 非 ipcidr 的（ipcidr 不能作域名匹配，
// 内核 parseDomainRuleSet 拒收；未定义的引用会让整份配置加载失败）。
func keptRuleSetNames(part string, ruleProviders map[string]string, where string) []string {
	var kept []string
	for _, name := range strings.Split(part, ",") {
		name = strings.TrimSpace(name)
		behavior, defined := ruleProviders[name]
		if !defined {
			log.Warnln("[APP] 跳过 %s 中的 rule-set（未定义 rule-provider）: %s", where, name)
			continue
		}
		if behavior == "ipcidr" {
			log.Warnln("[APP] 跳过 %s 中的 rule-set（behavior=ipcidr 不能作域名匹配）: %s", where, name)
			continue
		}
		kept = append(kept, name)
	}
	return kept
}

// filterDomainPatternEntry 校验一条 blacklist 域名模式条目
// （fake-ip-filter / sniffer force-domain 同形）：
//   - geosite:<分类>[,<分类>...]：缺 GeoSite.dat 时整条丢弃；
//   - rule-set:<名>[,<名>...]：只保留已定义且 behavior 非 ipcidr 的
//     provider，全部缺失时整条丢弃，部分缺失时重写为保留部分；
//   - 普通域名模式：剥 +. / *. 前缀后用 trie.ValidAndSplitDomain 校验，
//     非法丢弃——留着内核 parseDomain 会整份配置加载失败。
//
// 返回（保留的条目文本, 是否保留）。丢弃一律 log。
func filterDomainPatternEntry(entry string, avail geoAvailability, ruleProviders map[string]string) (string, bool) {
	trimmed := strings.TrimSpace(entry)
	lower := strings.ToLower(trimmed)
	switch {
	case strings.HasPrefix(lower, "geosite:"):
		if !avail.geoSite {
			log.Warnln("[APP] 跳过 fake-ip-filter 条目（缺 GeoSite.dat）: %s", entry)
			return "", false
		}
		return trimmed, true
	case strings.HasPrefix(lower, "rule-set:"):
		kept := keptRuleSetNames(trimmed[len("rule-set:"):], ruleProviders, "fake-ip-filter 条目")
		if len(kept) == 0 {
			return "", false
		}
		return "rule-set:" + strings.Join(kept, ","), true
	default:
		// +.example.com / *.example.com 剥前缀再校验本体；
		// 中间层通配（time.*.com、stun.*.*）由 ValidAndSplitDomain 自行判定。
		body := trimmed
		body = strings.TrimPrefix(body, "+.")
		body = strings.TrimPrefix(body, "*.")
		if _, err := trie.ValidAndSplitDomain(body); err != nil {
			log.Warnln("[APP] 跳过 fake-ip-filter 条目（域名模式非法）: %s", entry)
			return "", false
		}
		return trimmed, true
	}
}

// sanitizeNameserverPolicy 过滤 nameserver-policy（及
// proxy-server-nameserver-policy）：只保留 key 为国内域名 /
// geosite:cn 类 / 已定义 rule-set，且值含国内/加密 DNS 的条目。
//
// 内核结构（parseNameServerPolicy）：map key -> string 或 []string；
// key 可为 "geosite:cn,private"、"rule-set:a,b"、"+.example.cn"
// 或逗号分隔的多个域名。混合 key 只保留合格子项并重写，
// 值只保留国内条目（filterDomestic），过滤后为空的条目整条丢弃。
func sanitizeNameserverPolicy(raw any, avail geoAvailability, ruleProviders map[string]string) map[string]any {
	m, ok := raw.(map[string]any)
	if !ok || len(m) == 0 {
		return nil
	}
	out := make(map[string]any, len(m))
	// 排序保证输出确定性（map 迭代序随机，日志/测试都不好对）。
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		keptKey, ok := filterPolicyKey(k, avail, ruleProviders)
		if !ok {
			continue
		}
		values, ok := toStringList(m[k])
		if !ok {
			// 内核允许值是单个字符串，toStringList 只认列表，这里补上。
			if s, isStr := m[k].(string); isStr && strings.TrimSpace(s) != "" {
				values, ok = []string{s}, true
			}
		}
		if !ok {
			log.Warnln("[APP] 跳过 nameserver-policy 条目（值不是字符串/列表）: %s", k)
			continue
		}
		domestic := filterDomestic(values)
		if len(domestic) == 0 {
			log.Infoln("[APP] 跳过 nameserver-policy 条目（无国内/加密 DNS）: %s -> %v", k, values)
			continue
		}
		out[keptKey] = domestic
	}
	return out
}

// filterPolicyKey 判定 nameserver-policy 的 key 是否保留，
// 返回重写后的 key（混合 key 只留合格子项）。
func filterPolicyKey(key string, avail geoAvailability, ruleProviders map[string]string) (string, bool) {
	trimmed := strings.TrimSpace(key)
	lower := strings.ToLower(trimmed)
	switch {
	case strings.HasPrefix(lower, "geosite:"):
		if !avail.geoSite {
			log.Warnln("[APP] 跳过 nameserver-policy 条目（缺 GeoSite.dat）: %s", key)
			return "", false
		}
		// 只保留国内分类：cn / private / geolocation-cn。
		// geosite:geolocation-!cn 之类指向境外，配国内 DNS 会被污染。
		var kept []string
		for _, sub := range strings.Split(trimmed[len("geosite:"):], ",") {
			sub = strings.TrimSpace(sub)
			switch strings.ToLower(sub) {
			case "cn", "private", "geolocation-cn":
				kept = append(kept, sub)
			default:
				log.Infoln("[APP] 跳过 nameserver-policy 的 geosite 子项（非国内分类）: %s", sub)
			}
		}
		if len(kept) == 0 {
			return "", false
		}
		return "geosite:" + strings.Join(kept, ","), true
	case strings.HasPrefix(lower, "rule-set:"):
		kept := keptRuleSetNames(trimmed[len("rule-set:"):], ruleProviders, "nameserver-policy 条目")
		if len(kept) == 0 {
			return "", false
		}
		return "rule-set:" + strings.Join(kept, ","), true
	default:
		// 普通域名 key（可逗号分隔多个）：只保留国内域名，
		// 且域名模式必须合法（非法 key 内核 parseNameServerPolicy 拒收）。
		var kept []string
		for _, sub := range strings.Split(trimmed, ",") {
			sub = strings.TrimSpace(sub)
			body := strings.TrimPrefix(sub, "+.")
			body = strings.TrimPrefix(body, "*.")
			if _, err := trie.ValidAndSplitDomain(body); err != nil {
				log.Warnln("[APP] 跳过 nameserver-policy 子项（域名模式非法）: %s", sub)
				continue
			}
			if !isDomesticDomain(body) {
				log.Infoln("[APP] 跳过 nameserver-policy 子项（非国内域名）: %s", sub)
				continue
			}
			kept = append(kept, sub)
		}
		if len(kept) == 0 {
			return "", false
		}
		return strings.Join(kept, ","), true
	}
}

// isDomesticDomain 判断普通域名是否国内：.cn 后缀（含 com.cn 等）
// 与局域网/localhost。境外域名配国内 DNS 解析会被污染，不保留其 policy；
// 国内大站的 .com 域名 policy 丢了也无妨——基础 nameserver 本就是国内 DNS。
func isDomesticDomain(domain string) bool {
	lower := strings.ToLower(strings.TrimSpace(domain))
	if lower == "localhost" || strings.HasSuffix(lower, ".localhost") ||
		strings.HasSuffix(lower, ".lan") || strings.HasSuffix(lower, ".local") {
		return true
	}
	return lower == "cn" || strings.HasSuffix(lower, ".cn")
}

func toStringList(v any) ([]string, bool) {
	arr, ok := v.([]any)
	if !ok {
		// sanitizeDNS 内部合并时列表可能是 []string（如已处理过的配置），一并认。
		if strs, ok := v.([]string); ok {
			return strs, len(strs) > 0
		}
		return nil, false
	}
	out := make([]string, 0, len(arr))
	for _, e := range arr {
		if s, ok := e.(string); ok {
			out = append(out, s)
		}
	}
	return out, len(out) > 0
}

// domesticDNSHosts 可直连的国内公共 DNS 主机（IP 与 DoH/DoT 域名）。
var domesticDNSHosts = map[string]bool{
	// 明文 IP
	"223.5.5.5": true, "223.6.6.6": true, // 阿里
	"119.29.29.29": true, "182.254.116.116": true, // 腾讯 DNSPod
	"114.114.114.114": true, "114.114.115.115": true, // 114
	"180.76.76.76": true,                    // 百度
	"1.2.4.8":      true, "210.2.4.8": true, // CNNIC
	// 加密 DNS 域名（DoH/DoT/DoQ 的 host）
	"dns.alidns.com": true, // 阿里 DoH/DoT
	"doh.pub":        true, // 腾讯 DoH
	"dot.pub":        true, // 腾讯 DoT
	"dns.pub":        true, // 腾讯
}

// filterDomestic 只保留可直连的国内公共 DNS（含国内 DoH/DoT）。
// 条目可带 scheme/路径/端口/fragment，如
// https://dns.alidns.com/dns-query、tls://dot.pub:853、223.5.5.5:53，
// 按 host 判定，保留原文。
func filterDomestic(list []string) []string {
	out := make([]string, 0, len(list))
	for _, s := range list {
		if domesticDNSHosts[dnsEntryHost(s)] {
			out = append(out, s)
		}
	}
	return out
}

// dnsEntryHost 提取 nameserver 条目的 host（小写、去尾点）。
// 形如 [scheme://]host[:port][/path][#参数]；解析不出返回空串（判为非国内）。
func dnsEntryHost(entry string) string {
	s := strings.TrimSpace(entry)
	if s == "" {
		return ""
	}
	if strings.Contains(s, "://") {
		u, err := url.Parse(s)
		if err != nil || u.Host == "" {
			return ""
		}
		return strings.TrimSuffix(strings.ToLower(u.Hostname()), ".")
	}
	// 无 scheme：先砍路径与 fragment，再砍端口。
	if i := strings.IndexAny(s, "/#?"); i >= 0 {
		s = s[:i]
	}
	if i := strings.LastIndex(s, ":"); i >= 0 {
		// 单个冒号才当端口分隔；多个冒号是裸 IPv6，原样返回（不在国内表里）。
		if strings.Count(s, ":") == 1 {
			s = s[:i]
		}
	}
	return strings.TrimSuffix(strings.ToLower(s), ".")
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
				"url":      effectiveTestURL(),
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

// TunUp 内核当前是否真的接管着一个 TUN。
//
// 为什么不能靠「看得到 tun0 判断」：VpnService.establish() 一返回 tun0 就出现了，
// 那时内核还没接管（甚至可能根本不接管）。必须问内核自己 ——
// 否则会出现界面显示「已接管流量」、实际没有内核读 TUN 的假连接，
// 表现是能连上但所有域名都解析不了（DNS 投进 198.18.0.2 没人应答）。
func TunUp() bool {
	return listener.TunListening()
}

// Home 返回当前工作目录。
func Home() string {
	return homeDir
}

// sanitizeGroups 收敛 proxy-groups / proxy-providers 的健康检查参数。
//
// 机场订阅常把 url-test 的 interval 写成 86400（整整 24 小时才测一次），
// fallback 写成 7200 —— 节点死了也永远不重测。更要命的是内核 groupOption
// 默认 Lazy: true：最近没流量时健康检查整段跳过，空闲回来后节点状态全是旧的，
// url-test 抱着死节点不放，首包必然 i/o timeout（用户表现：连着的，
// 过一会儿打开外网 App 显示「连接中」，几秒后才刷出来）。
//
// 这里统一：lazy 关掉、interval 收到 120 秒内、timeout 统一 5000ms、
// url 统一为 effectiveTestURL()（App 可配，默认 gstatic generate_204）、
// url-test 补 tolerance，让选择器始终跟着节点真实质量走，
// 且各组延迟口径一致（配合 unified-delay）。
func sanitizeGroups(doc map[string]any) {
	if groups, ok := doc["proxy-groups"].([]any); ok {
		for _, g := range groups {
			if gm, ok := g.(map[string]any); ok {
				sanitizeHealthCheck(gm)
			}
		}
	}
	if provs, ok := doc["proxy-providers"].(map[string]any); ok {
		for _, p := range provs {
			if pm, ok := p.(map[string]any); ok {
				if hc, ok := pm["health-check"].(map[string]any); ok {
					sanitizeHealthCheck(hc)
				}
			}
		}
	}
}

// sanitizeHealthCheck 收敛单个健康检查块：
// 分组把 url/interval 平铺在组对象上，provider 嵌在 health-check 下，两者结构同形。
func sanitizeHealthCheck(m map[string]any) {
	// 只处理确实要探测的块：url-test/fallback/load-balance 分组，
	// 以及无 type 的 provider health-check 块。select/relay 等
	// 不探测的组即使带了 url 也不动。
	typ, _ := m["type"].(string)
	lower := strings.ToLower(strings.TrimSpace(typ))
	probe := lower == "url-test" || lower == "fallback" || lower == "load-balance"
	if lower != "" && !probe {
		return
	}
	if _, hasURL := m["url"]; !hasURL && !probe {
		return
	}

	// 关闭 lazy —— 这是「空闲后首包卡几秒」的根因。
	//
	// 内核 parser.go 里 groupOption 默认 Lazy: true，healthcheck.go 的判定是：
	//     if !hc.lazy || since(lastTouch) < hc.interval { hc.check() }
	// 也就是「最近没有流量就整段跳过健康检查」（日志：Skip once health check ...）。
	// 空闲一段时间后，节点存活状态全部过期，url-test 仍抱着早就死了的节点；
	// 用户回来时首包发往死节点 → dial tcp ...: i/o timeout → 几秒后才切走。
	// 关掉 lazy 让健康检查照常跑，节点状态始终是新的。
	// provider health-check 同样默认 lazy，一并关。
	m["lazy"] = false

	// interval 收敛到 [60, 120] 秒。86400 那种一天一次等于永不重测；
	// 原来放到 300 秒，切网络后死节点要挂 5 分钟才被踢掉，太久。
	if iv, ok := asInt(m["interval"]); ok {
		if iv > 120 {
			m["interval"] = 120
		} else if iv < 60 {
			m["interval"] = 60
		}
	} else if probe {
		m["interval"] = 120
	}

	// 测速超时统一 5000ms：太短会把慢但能用的节点误判 dead
	// （unified-delay 测完整 HTTP 往返，跨境首包本就可能超 3 秒），
	// 太长则死节点迟迟不被踢。分组与 provider health-check 同口径。
	m["timeout"] = 5000

	// 测速 URL 统一覆盖为 App 配置值（空 = 默认 gstatic generate_204）：
	// 订阅自带 URL 五花八门（有的已被劫持/下线），各组口径不一时
	// 延迟数字不可比，url-test 选出的「最快」没有意义。
	m["url"] = effectiveTestURL()

	// url-test 补 tolerance，延迟小幅抖动时不至于频繁切换节点。
	if lower == "url-test" {
		if _, ok := m["tolerance"]; !ok {
			m["tolerance"] = 50
		}
	}
}

// asInt 兼容 YAML 反序列化出的多种整数类型。
func asInt(v any) (int, bool) {
	switch n := v.(type) {
	case int:
		return n, true
	case int32:
		return int(n), true
	case int64:
		return int(n), true
	case uint32:
		return int(n), true
	case uint64:
		return int(n), true
	case float64:
		return int(n), true
	}
	return 0, false
}

// 已知会解析到 0.0.0.1（死地址）却被客户端反复重试的心跳/埋点域名。
// 直连必然 i/o timeout，客户端却不停重连 —— 实测一秒内几次，跑几小时
// 上万条 dial 失败，白建无效连接还猛刷日志（zplan.gtimg.cn 单域名就 2000+ 条 warning）。
// 直接 REJECT，让失败变成瞬时返回，不再堆积 socket 和日志。
var deadDomains = []string{
	"zplan.gtimg.cn",
	"logsdata.cxkfwn.com",
}

// injectRejectRules 把死域名的 REJECT 规则插到规则表最前面。
// 必须前置：否则会被 DOMAIN-SUFFIX,cn → DIRECT 之类的规则先命中走直连。
func injectRejectRules(doc map[string]any) {
	rules, _ := doc["rules"].([]any)
	head := make([]any, 0, len(deadDomains)+len(rules))
	for _, d := range deadDomains {
		head = append(head, "DOMAIN,"+d+",REJECT")
	}
	head = append(head, rules...)
	doc["rules"] = head
}

// ensureProfile 强制开启「记住选中节点」与「fake-ip 映射持久化」。
//
// 这两项是 App 在 Android 上稳定运行的前提，不能让订阅里的 profile 段关掉：
//
//   - store-selected：记住每个策略组手动选的节点。关闭后内核每次重载/重启
//     都回落到组里第一个节点 —— 那个节点常常是机场列表里最上面、未必能通的
//     节点。规则模式下 MATCH 指向的组恰好选中它时，只有被直连规则覆盖的
//     App 还能上网，其余全部超时。
//   - store-fake-ip：把 fake-ip 映射落盘（cache.db），同时取消内存池 1000 条
//     上限。默认 false 时有两个坑：① 进程启动后用满 1000 个域名就开始顶掉
//     旧映射；② 内核每次重启（切模式 / 改设置 / 换订阅 / 换网重建 / 进程重建）
//     整个 pool 清零。App 侧缓存了旧假 IP 的连接（后台常驻、推送通道、长连接
//     重连）再来时内核只认得出 198.18 段却查不到对应域名，直接报
//     「fake DNS record missing」—— 表现就是某些 App 莫名没网，直到它自己
//     重新走一遍 DNS 才恢复。
func ensureProfile(doc map[string]any) {
	raw, ok := doc["profile"].(map[string]any)
	if !ok || raw == nil {
		raw = map[string]any{}
	}
	if v, ok := raw["store-selected"].(bool); ok && !v {
		log.Warnln("[APP] profile.store-selected 被订阅关闭，强制改为 true")
	}
	if v, ok := raw["store-fake-ip"].(bool); ok && !v {
		log.Warnln("[APP] profile.store-fake-ip 被订阅关闭，强制改为 true")
	}
	raw["store-selected"] = true
	raw["store-fake-ip"] = true
	doc["profile"] = raw
}

// hasSnifferConfig 判断订阅是否已经给了可用的嗅探协议配置。
func hasSnifferConfig(raw map[string]any) bool {
	if sniff, ok := raw["sniff"].(map[string]any); ok && len(sniff) > 0 {
		return true
	}
	if list, ok := raw["sniffing"].([]any); ok && len(list) > 0 {
		return true
	}
	return false
}

// ensureSniffer 在订阅没有启用嗅探时补一套默认配置（HTTP / TLS / QUIC）。
//
// 为什么：很多国内 App 走 HTTPDNS 或自研解析，解析完直接拿 IP 连接，TUN 里
// 看不到域名，规则引擎只能拿 IP 去匹配。订阅若以域名规则（GEOSITE / DOMAIN /
// RULE-SET）为主，这些连接就会掉到 MATCH 被送进代理；目标站点按境外 IP 拒绝
// 或风控时，表现就是「规则模式某些 App 没网」。嗅探出 TLS SNI / HTTP Host 后
// 先按域名规则分流，该直连的直连、该代理的代理。
//
// 订阅已自带并启用（enable: true 且给了 sniff/sniffing）时原样保留，不覆盖。
func ensureSniffer(doc map[string]any) {
	raw, ok := doc["sniffer"].(map[string]any)
	if !ok || raw == nil {
		raw = map[string]any{}
	}
	if en, _ := raw["enable"].(bool); en && hasSnifferConfig(raw) {
		return
	}
	raw["enable"] = true
	for k, v := range map[string]any{
		"force-dns-mapping":     true,
		"parse-pure-ip":         true,
		"override-destination":  true,
	} {
		if _, exists := raw[k]; !exists {
			raw[k] = v
		}
	}
	if !hasSnifferConfig(raw) {
		raw["sniff"] = map[string]any{
			"HTTP": map[string]any{"ports": []string{"80", "8080-8880"}},
			"TLS":  map[string]any{"ports": []string{"443", "8443"}},
			"QUIC": map[string]any{"ports": []string{"443", "8443"}},
		}
	}
	doc["sniffer"] = raw
}
