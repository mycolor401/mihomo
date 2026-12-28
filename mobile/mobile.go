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
	"time"

	"github.com/metacubex/mihomo/common/yaml"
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

// 健康检查统一走 HTTPS：明文 HTTP 会被机场劫持测速或不兼容重复 HEAD，
// 好节点被误判成 dead（内核日志 alive:false delay:65535），选择器原地不动。
const testURL = "https://www.gstatic.com/generate_204"

// DefaultController 是兜底监听地址。实际端口由 App 侧动态挑选，
// 因为 9090 是 Clash 系客户端的默认端口，同时开着别的客户端会绑不上。
const DefaultController = "127.0.0.1:19090"

var (
	mu      sync.Mutex
	started bool
	homeDir string

	// 装载代号：每次 Load 递增。用于识别「加载完成时已经被更新的加载取代」，
	// 避免旧的 shutdown（无 TUN 重载）把新连上的隧道配置覆盖掉。
	loadGen   uint64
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

// buildConfig 把 App 侧的原始配置与运行时参数合成最终配置。
//
// 纯函数，不碰文件系统、不启动任何东西 —— 单测直接打这里。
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
			"inet6-address": []string{"fdfe:dcba:9876::1/126"},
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
	sanitizeGroups(doc)

	// geo 数据统一走 metadb：App 侧 GeoDataManager 只下载 geoip.metadb +
	// GeoSite.dat，不下载 GeoIP.dat。订阅若带 geodata-mode: true，内核会去找
	// GeoIP.dat，stripGeoRules 也会按 GeoIP.dat 判断缺失 —— 文件永远不存在，
	// GEOIP 规则被永久剥离，国内流量全走 MATCH 进代理（银行/政务类直接没网）。
	// 强制关掉 geodata-mode，让判断与下载的文件对齐。
	if g, ok := doc["geodata-mode"].(bool); ok && g {
		log.Warnln("[APP] geodata-mode 强制改为 false（统一用 geoip.metadb，App 不下载 GeoIP.dat）")
	}
	doc["geodata-mode"] = false

	// 剥离依赖 geo 数据文件的规则，避免内核启动时同步下载阻塞。
	// 注意剥离只是本次装载的临时措施，不写回订阅原文；geo 数据下载完成后
	// App 侧会重载配置，规则自动恢复，不存在「永久剥离」。
	stripGeoRules(doc)
	injectRejectRules(doc)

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
func sanitizeDNS(existing any) map[string]any {
	base := map[string]any{
		"enable":        true,
		"ipv6":          false,
		"enhanced-mode": "fake-ip",
		"fake-ip-range": "198.18.0.1/16",
		// default-nameserver 必须是纯 IP：它是用来解析 DoH 服务器域名的引导 DNS，
		// 填域名会造成循环依赖，内核直接拒收。
		"default-nameserver": []string{"223.5.5.5", "119.29.29.29", "114.114.114.114"},
		"nameserver":         dnsNameserver(),
		"use-hosts":          true,
		"fake-ip-filter": []string{
			"*.lan", "*.local", "*.localdomain", "*.localhost",
			"localhost.ptlogin2.qq.com", "dns.msftncsi.com",
			"*.msftconnecttest.com", "time.*.com", "ntp.*.com",
		},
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

	// fallback / fallback-filter / respect-rules 一律丢弃：
	//   - fallback 的境外 DNS 直连超时
	//   - fallback-filter 依赖 GeoSite.dat
	//   - respect-rules 会让 DNS 自身也走规则，加剧失败
	for _, k := range []string{"fallback", "fallback-filter", "respect-rules", "proxy-server-nameserver"} {
		if _, exists := m[k]; exists {
			log.Infoln("[APP] 移除 DNS 配置项 %s（fake-ip 下不需要）", k)
		}
	}

	return base
}

func toStringList(v any) ([]string, bool) {
	arr, ok := v.([]any)
	if !ok {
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

// filterDomestic 只保留可直连的国内公共 DNS。
func filterDomestic(list []string) []string {
	domestic := map[string]bool{
		"223.5.5.5": true, "223.6.6.6": true,
		"119.29.29.29": true, "182.254.116.116": true,
		"114.114.114.114": true, "114.114.115.115": true,
		"180.76.76.76": true, "1.2.4.8": true, "210.2.4.8": true,
	}
	out := make([]string, 0, len(list))
	for _, s := range list {
		if domestic[s] {
			out = append(out, s)
		}
	}
	return out
}

func stripGeoRules(doc map[string]any) {
	rules, ok := doc["rules"].([]any)
	if !ok || len(rules) == 0 {
		return
	}

	// buildConfig 已强制 geodata-mode=false，这里只按 metadb 判断，
	// 与 GeoDataManager 下载的文件（geoip.metadb）保持一致。
	haveGeoIP := fileExists(C.Path.MMDB())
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
// 这里统一：lazy 关掉、interval 收到 120 秒内、timeout 收到 3 秒、
// url-test 补 tolerance，让选择器始终跟着节点真实质量走。
// 注意 url 不再擅自升 HTTPS —— 实测 gstatic 的 HTTPS 反而慢到 6 秒、
// 甚至 SSL_ERROR_SYSCALL，而 apple 的 HTTP 稳定 0.1 秒。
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
	// 只处理确实要探测的组，select 这类没有 url 的不动。
	typ, _ := m["type"].(string)
	lower := strings.ToLower(typ)
	probe := lower == "url-test" || lower == "fallback" || lower == "load-balance"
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
	if probe {
		m["lazy"] = false
	}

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

	// 测速超时显式收紧到 3 秒。内核默认 5000ms，死节点要 5 秒才判失败，
	// 期间连接一直挂着 —— 用户感知就是「一直连接中」。
	if probe {
		if tv, ok := asInt(m["timeout"]); !ok || tv <= 0 || tv > 3000 {
			m["timeout"] = 3000
		}
	}

	// 不再擅自把 http:// 测速地址升级成 https://。
	// 实测（本机经内核 mixed 端口，HEAD 各 3 次）：
	//     apple   HTTP  -> 200  0.10~0.12s   稳定最快
	//     gstatic HTTP  -> 204  0.23~1.03s
	//     gstatic HTTPS -> 204  6.06s / 一次 SSL_ERROR_SYSCALL
	// 盲目升 HTTPS 反而把能用的地址改慢甚至改坏，所以保留原样。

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
