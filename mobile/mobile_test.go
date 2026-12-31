package mihomo

import (
	"strings"
	"testing"

	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/constant"
)

func mustParse(t *testing.T, out []byte) map[string]any {
	t.Helper()
	var doc map[string]any
	if err := yaml.Unmarshal(out, &doc); err != nil {
		t.Fatalf("生成结果不是合法 YAML: %v", err)
	}
	return doc
}

func tunOf(t *testing.T, doc map[string]any) map[string]any {
	t.Helper()
	tun, ok := doc["tun"].(map[string]any)
	if !ok {
		t.Fatal("缺少 tun 段")
	}
	return tun
}

func TestBuildConfigInjectsTunDescriptor(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 42, "gvisor", 8500, "s3cr3t", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	tun := tunOf(t, mustParse(t, out))

	if tun["enable"] != true {
		t.Errorf("tun.enable 应为 true，实际 %v", tun["enable"])
	}
	if fd, ok := tun["file-descriptor"].(int); !ok || fd != 42 {
		t.Errorf("tun.file-descriptor 应为 42，实际 %v", tun["file-descriptor"])
	}
	if tun["stack"] != "gvisor" {
		t.Errorf("tun.stack 应为 gvisor，实际 %v", tun["stack"])
	}
	if tun["mtu"] != 8500 {
		t.Errorf("tun.mtu 应为 8500，实际 %v", tun["mtu"])
	}
	// 路由由 VpnService 层接管（Builder.addRoute），内核侧不能自己去改系统路由
	if tun["auto-route"] != false {
		t.Errorf("tun.auto-route 必须为 false，实际 %v", tun["auto-route"])
	}
	// 必须是 false：打开会创建 NetworkUpdateMonitor 去开 netlink socket，
	// 而 Android 非 root 应用被禁，内核直接报 Start TUN listening error 导致 TUN 起不来
	// （v2.0.21 踩过：连着但没网）。换网跟随由 Kotlin 侧的换网回调 + 重建隧道负责。
	if tun["auto-detect-interface"] != false {
		t.Errorf("tun.auto-detect-interface 必须为 false，实际 %v", tun["auto-detect-interface"])
	}
}

func TestBuildConfigForcesLoopbackController(t *testing.T) {
	raw := []byte("external-controller: 0.0.0.0:9090\nsecret: leaked\n")
	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)

	if doc["external-controller"] != DefaultController {
		t.Errorf("控制接口必须被强制为回环地址，实际 %v", doc["external-controller"])
	}
	if _, ok := doc["secret"]; ok {
		t.Error("secret 为空时不应保留配置里的 secret")
	}
}

func TestBuildConfigDefaults(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 0, "", 0, "abc", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)

	if doc["mode"] != "rule" {
		t.Errorf("mode 缺省应为 rule，实际 %v", doc["mode"])
	}
	if doc["log-level"] != "info" {
		t.Errorf("log-level 缺省应为 info，实际 %v", doc["log-level"])
	}
	if doc["secret"] != "abc" {
		t.Errorf("secret 应透传，实际 %v", doc["secret"])
	}
	tun := tunOf(t, doc)
	if tun["enable"] != false {
		t.Errorf("无 fd 时 tun.enable 必须为 false，实际 %v", tun["enable"])
	}
	if _, ok := doc["dns"]; ok {
		t.Error("未启用 TUN 时不应注入默认 dns")
	}
}

func TestBuildConfigInjectsDefaultDNS(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 7, "mixed", 9000, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	dns, ok := mustParse(t, out)["dns"].(map[string]any)
	if !ok {
		t.Fatal("TUN 模式必须注入默认 dns")
	}
	if dns["enable"] != true {
		t.Errorf("dns.enable 应为 true，实际 %v", dns["enable"])
	}
	if dns["enhanced-mode"] != "fake-ip" {
		t.Errorf("dns.enhanced-mode 应为 fake-ip，实际 %v", dns["enhanced-mode"])
	}
}

// sanitizeDNS 的现行策略：强制 fake-ip、境外 nameserver 直连必超时所以剔除，
// 但订阅自带 fake-ip-filter 合并保留、国内 proxy-server-nameserver 与
// 国内 nameserver-policy 保留，fallback 一律丢弃。
func TestBuildConfigSanitizesUserDNS(t *testing.T) {
	withGeoHome(t) // 缺 GeoSite.dat，geosite: 条目应被过滤
	raw := []byte("dns:\n" +
		"  enable: true\n" +
		"  enhanced-mode: redir-host\n" +
		"  nameserver: [1.1.1.1]\n" +
		"  fallback: [8.8.8.8]\n" +
		"  fake-ip-filter: ['custom.example.com', 'geosite:cn']\n" +
		"  proxy-server-nameserver: ['https://dns.alidns.com/dns-query', '8.8.8.8']\n" +
		"  nameserver-policy:\n" +
		"    '+.example.cn': ['tls://dot.pub']\n" +
		"    'geosite:cn': ['223.5.5.5']\n")
	out, err := buildConfig(raw, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	dns, _ := mustParse(t, out)["dns"].(map[string]any)
	if dns == nil || dns["enhanced-mode"] != "fake-ip" {
		t.Errorf("dns 应被强制为 fake-ip，实际 %v", dns)
	}
	if ns, _ := dns["nameserver"].([]any); len(ns) == 1 && ns[0] == "1.1.1.1" {
		t.Errorf("境外 nameserver 应被剔除，实际 %v", dns["nameserver"])
	}
	if _, exists := dns["fallback"]; exists {
		t.Errorf("fallback 应被丢弃，实际 %v", dns["fallback"])
	}
	filter := stringListOf(t, dns["fake-ip-filter"])
	if !containsStr(filter, "custom.example.com") {
		t.Errorf("订阅 fake-ip-filter 应合并保留，实际 %v", filter)
	}
	if containsStr(filter, "geosite:cn") {
		t.Errorf("缺 GeoSite.dat 时 geosite: 条目应过滤，实际 %v", filter)
	}
	if !containsStr(filter, "+.msftncsi.com") {
		t.Errorf("默认 fake-ip 豁免应保留，实际 %v", filter)
	}
	proxyNS := stringListOf(t, dns["proxy-server-nameserver"])
	if len(proxyNS) != 1 || proxyNS[0] != "https://dns.alidns.com/dns-query" {
		t.Errorf("proxy-server-nameserver 应只保留国内 DoH，实际 %v", proxyNS)
	}
	policy, _ := dns["nameserver-policy"].(map[string]any)
	if _, ok := policy["+.example.cn"]; !ok {
		t.Errorf("国内 nameserver-policy 应保留，实际 %v", policy)
	}
	if _, ok := policy["geosite:cn"]; ok {
		t.Errorf("缺 GeoSite.dat 时 geosite:cn policy 应过滤，实际 %v", policy)
	}
}

func TestBuildConfigRejectsBrokenYAML(t *testing.T) {
	if _, err := buildConfig([]byte("proxies: [:::\n"), 0, "", 0, "", SplitOff, "", "", ""); err == nil {
		t.Fatal("非法 YAML 应当报错")
	}
}

func TestBuildConfigStackFallback(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 3, "", 9000, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	if tunOf(t, mustParse(t, out))["stack"] != "mips" {
		t.Errorf("空 stack 应回退到 mips（CMFA 默认）")
	}
}

// TestBuildConfigTunStackAcceptedByKernel 把 buildConfig 生成的 YAML 按内核
// config.RawTun 的字段类型（constant.TUNStack）反序列化，确认：
//   - 四种合法栈名都能被内核枚举接受，不再只停留在字符串层面；
//   - 大小写/空白、空串与未知值会被归一化为默认 mips，而不是触发
//     TUNStack.UnmarshalText 返回 "invalid tun stack" 让整份配置装载失败。
func TestBuildConfigTunStackAcceptedByKernel(t *testing.T) {
	cases := []struct {
		in   string
		want constant.TUNStack
	}{
		{"mips", constant.TunMips},
		{"mixed", constant.TunMixed},
		{"gvisor", constant.TunGvisor},
		{"system", constant.TunSystem},
		{" MIPS ", constant.TunMips},
		{"bogus", constant.TunMips},
		{"", constant.TunMips},
	}
	for _, tc := range cases {
		out, err := buildConfig([]byte("proxies: []\n"), 42, tc.in, 9000, "", SplitOff, "", "", "")
		if err != nil {
			t.Fatalf("stack=%q buildConfig: %v", tc.in, err)
		}
		var parsed struct {
			Tun struct {
				Stack constant.TUNStack `yaml:"stack"`
			} `yaml:"tun"`
		}
		if err := yaml.Unmarshal(out, &parsed); err != nil {
			t.Fatalf("stack=%q 内核按 constant.TUNStack 解析失败: %v", tc.in, err)
		}
		if parsed.Tun.Stack != tc.want {
			t.Errorf("stack=%q 生效栈=%v(%d)，期望 %v(%d)", tc.in, parsed.Tun.Stack, int(parsed.Tun.Stack), tc.want, int(tc.want))
		}
	}
}

func TestBuildConfigDNSHijackAlwaysAny53(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 11, "mixed", 9000, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	hijack, ok := tunOf(t, mustParse(t, out))["dns-hijack"].([]any)
	if !ok || len(hijack) == 0 {
		t.Fatalf("dns-hijack 缺失")
	}
	if !strings.Contains(hijack[0].(string), "53") {
		t.Errorf("dns-hijack 必须指向 53 端口，实际 %v", hijack[0])
	}
}

/* ---------------- 按应用分流 ---------------- */

func TestBuildConfigIncludePackages(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 5, "mixed", 9000, "", SplitInclude,
		"com.tencent.mm, com.tencent.mobileqq", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	tun := tunOf(t, mustParse(t, out))

	inc, ok := tun["include-package"].([]any)
	if !ok {
		t.Fatalf("include-package 缺失: %v", tun)
	}
	if len(inc) != 2 || inc[0] != "com.tencent.mm" || inc[1] != "com.tencent.mobileqq" {
		t.Errorf("包名应去空格后原样注入，实际 %v", inc)
	}
	if _, exists := tun["exclude-package"]; exists {
		t.Error("include 模式不应同时出现 exclude-package")
	}
}

func TestBuildConfigExcludePackages(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 5, "mixed", 9000, "", SplitExclude, "com.android.vending", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	tun := tunOf(t, mustParse(t, out))
	exc, ok := tun["exclude-package"].([]any)
	if !ok || len(exc) != 1 || exc[0] != "com.android.vending" {
		t.Fatalf("exclude-package 注入错误: %v", tun["exclude-package"])
	}
}

func TestBuildConfigSplitOffIgnoresPackages(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 5, "mixed", 9000, "", SplitOff, "com.tencent.mm", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	tun := tunOf(t, mustParse(t, out))
	if _, ok := tun["include-package"]; ok {
		t.Error("off 模式不应注入 include-package")
	}
	if _, ok := tun["exclude-package"]; ok {
		t.Error("off 模式不应注入 exclude-package")
	}
}

// 配置文件里自带的分流名单必须被 UI 的选择覆盖，否则用户改了没效果。
func TestBuildConfigOverridesConfigPackages(t *testing.T) {
	raw := []byte("tun:\n  include-package: [old.pkg]\n  exclude-package: [old2.pkg]\n")
	out, err := buildConfig(raw, 5, "mixed", 9000, "", SplitExclude, "new.pkg", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	tun := tunOf(t, mustParse(t, out))
	if _, ok := tun["include-package"]; ok {
		t.Error("配置里的 include-package 应被清掉")
	}
	exc, _ := tun["exclude-package"].([]any)
	if len(exc) != 1 || exc[0] != "new.pkg" {
		t.Errorf("exclude-package 应为 UI 选择，实际 %v", tun["exclude-package"])
	}
}

func TestSplitPackages(t *testing.T) {
	cases := map[string]int{
		"":                  0,
		"  ":                0,
		"a":                 1,
		"a,b":               2,
		" a , b ,,":         2,
		"com.x,com.y,com.z": 3,
	}
	for in, want := range cases {
		if got := len(splitPackages(in)); got != want {
			t.Errorf("splitPackages(%q) = %d 项，期望 %d", in, got, want)
		}
	}
}

// 用户在界面上选的模式必须压过订阅自带的 mode。
//
// 曾经的 bug：订阅一律带 mode: rule，而 buildConfig 只在「配置里没有 mode」
// 时才写默认值，于是用户点「全局」永远不生效，重连后又被订阅带回 rule。
func TestBuildConfigModeOverridesSubscription(t *testing.T) {
	raw := []byte("mode: rule\nproxies: []\n")
	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "", "global")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)
	if doc["mode"] != "global" {
		t.Errorf("显式传入 mode 时应覆盖订阅里的 rule，实际 %v", doc["mode"])
	}
}

// 没传 mode 时保持订阅原值，不要擅自改写。
func TestBuildConfigKeepsSubscriptionModeWhenEmpty(t *testing.T) {
	raw := []byte("mode: direct\nproxies: []\n")
	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	if doc := mustParse(t, out); doc["mode"] != "direct" {
		t.Errorf("未指定 mode 时应保留订阅的 direct，实际 %v", doc["mode"])
	}
}

// 订阅没写 mode 时兜底 rule。
func TestBuildConfigDefaultsModeWhenAbsent(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	if doc := mustParse(t, out); doc["mode"] != "rule" {
		t.Errorf("缺省应为 rule，实际 %v", doc["mode"])
	}
}

// 没有装载 TUN 时 TunUp 必须为 false。
//
// Android 侧靠它判断「内核是否真的接管了隧道」：不能看 tun0 接口 ——
// VpnService.establish() 一返回系统就把 tun0 建好了，那时内核还没接管。
// 只看接口会把「内核没接管」误判成连接成功。
func TestTunUpFalseWithoutTun(t *testing.T) {
	if TunUp() {
		t.Error("没有装载 TUN 时 TunUp 应为 false")
	}
}

/* ---------------- DNS 合并/过滤、IPv6 开关、测速、内存 ---------------- */

func dnsOf(t *testing.T, doc map[string]any) map[string]any {
	t.Helper()
	dns, ok := doc["dns"].(map[string]any)
	if !ok {
		t.Fatal("缺少 dns 段")
	}
	return dns
}

func stringListOf(t *testing.T, v any) []string {
	t.Helper()
	list, ok := v.([]any)
	if !ok {
		t.Fatalf("期望字符串列表，实际 %T %v", v, v)
	}
	out := make([]string, 0, len(list))
	for _, e := range list {
		if s, ok := e.(string); ok {
			out = append(out, s)
		}
	}
	return out
}

func containsStr(list []string, want string) bool {
	for _, s := range list {
		if s == want {
			return true
		}
	}
	return false
}

func countStr(list []string, want string) int {
	n := 0
	for _, s := range list {
		if s == want {
			n++
		}
	}
	return n
}

// fake-ip-filter：订阅条目与默认豁免合并（去重），缺失的 geosite:/
// rule-set: 与非法域名条目过滤，已定义的 rule-set: 保留。
func TestBuildConfigFakeIPFilterMerge(t *testing.T) {
	withGeoHome(t) // 无 GeoSite.dat
	raw := []byte("" +
		"rule-providers:\n" +
		"  present:\n    type: http\n    behavior: domain\n    url: https://example.com/present.yaml\n" +
		"  ipcidr-set:\n    type: http\n    behavior: ipcidr\n    url: https://example.com/ip.yaml\n" +
		"dns:\n" +
		"  enable: true\n" +
		"  enhanced-mode: fake-ip\n" +
		"  nameserver: [223.5.5.5]\n" +
		"  fake-ip-filter:\n" +
		"    - '*.lan'\n" + // 与默认重复，应去重
		"    - 'custom.example.com'\n" +
		"    - '+.example.org'\n" +
		"    - 'geosite:cn'\n" + // 缺 GeoSite.dat，过滤
		"    - 'rule-set:present'\n" + // 已定义，保留
		"    - 'rule-set:missing'\n" + // 未定义，过滤
		"    - 'rule-set:present,missing'\n" + // 部分缺失，重写为 rule-set:present（与上条去重）
		"    - 'rule-set:ipcidr-set'\n" + // behavior=ipcidr，过滤
		"    - 'invalid..domain'\n" + // 非法域名，过滤
		"    - '+.bad..example.com'\n") // 剥前缀后仍非法，过滤
	out, err := buildConfig(raw, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	filter := stringListOf(t, dnsOf(t, mustParse(t, out))["fake-ip-filter"])

	for _, want := range []string{
		// 默认豁免扩充项
		"localhost", "+.msftncsi.com", "connectivitycheck.gstatic.com",
		"connectivitycheck.android.com", "connectivitycheck.platform.hicloud.com",
		"connect.rom.miui.com", "wifi.vivo.com.cn",
		"localhost.work.weixin.qq.com", "time.*.com", "ntp.*.com",
		"+.stun.*.*", "+.stun.*.*.*",
		// 订阅合并项
		"custom.example.com", "+.example.org", "rule-set:present",
	} {
		if !containsStr(filter, want) {
			t.Errorf("fake-ip-filter 应含 %q，实际 %v", want, filter)
		}
	}
	for _, banned := range []string{
		"geosite:cn", "rule-set:missing", "rule-set:ipcidr-set",
		"invalid..domain", "+.bad..example.com",
	} {
		if containsStr(filter, banned) {
			t.Errorf("fake-ip-filter 不应含 %q，实际 %v", banned, filter)
		}
	}
	if n := countStr(filter, "*.lan"); n != 1 {
		t.Errorf("*.lan 应去重只剩 1 条，实际 %d 条: %v", n, filter)
	}
	if n := countStr(filter, "rule-set:present"); n != 1 {
		t.Errorf("rule-set:present 应去重只剩 1 条，实际 %d 条: %v", n, filter)
	}
}

// fake-ip-filter-mode: rule 的订阅条目转成 blacklist 模式合并；
// whitelist 语义相反，整表不合并。
func TestBuildConfigFakeIPFilterModes(t *testing.T) {
	withGeoHome(t)
	raw := []byte("" +
		"dns:\n  enable: true\n  enhanced-mode: fake-ip\n  nameserver: [223.5.5.5]\n" +
		"  fake-ip-filter-mode: rule\n" +
		"  fake-ip-filter:\n" +
		"    - 'DOMAIN-SUFFIX,qq.com,real-ip'\n" +
		"    - 'DOMAIN,www.example.com,real-ip'\n" +
		"    - 'GEOSITE,cn,real-ip'\n" + // 缺 GeoSite.dat，过滤
		"    - 'DOMAIN-KEYWORD,example,real-ip'\n" + // 无法转模式，丢弃
		"    - 'DOMAIN-SUFFIX,jd.com,fake-ip'\n" + // fake-ip 动作，丢弃
		"    - 'MATCH,real-ip'\n") // 无法转模式，丢弃
	out, err := buildConfig(raw, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	dns := dnsOf(t, mustParse(t, out))
	if _, exists := dns["fake-ip-filter-mode"]; exists {
		t.Errorf("归一后不应保留 fake-ip-filter-mode，实际 %v", dns["fake-ip-filter-mode"])
	}
	filter := stringListOf(t, dns["fake-ip-filter"])
	for _, want := range []string{"+.qq.com", "www.example.com", "+.msftncsi.com"} {
		if !containsStr(filter, want) {
			t.Errorf("rule 模式合并后应含 %q，实际 %v", want, filter)
		}
	}
	for _, banned := range []string{"geosite:cn", "+.jd.com"} {
		if containsStr(filter, banned) {
			t.Errorf("rule 模式合并后不应含 %q，实际 %v", banned, filter)
		}
	}

	rawWhitelist := []byte("" +
		"dns:\n  enable: true\n  enhanced-mode: fake-ip\n  nameserver: [223.5.5.5]\n" +
		"  fake-ip-filter-mode: whitelist\n" +
		"  fake-ip-filter: ['only-this.example.com']\n")
	out, err = buildConfig(rawWhitelist, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	filter = stringListOf(t, dnsOf(t, mustParse(t, out))["fake-ip-filter"])
	if containsStr(filter, "only-this.example.com") {
		t.Errorf("whitelist 条目不应合并进 blacklist，实际 %v", filter)
	}
	if !containsStr(filter, "+.msftncsi.com") {
		t.Errorf("whitelist 时默认豁免仍应在，实际 %v", filter)
	}
}

// nameserver-policy：只保留国内 key + 国内/加密值的条目，
// 混合 key/值只保留合格部分，缺失 geosite:/rule-set: 过滤。
func TestBuildConfigNameserverPolicyFilter(t *testing.T) {
	withGeoHome(t) // 无 GeoSite.dat
	raw := []byte("" +
		"rule-providers:\n" +
		"  cn-set:\n    type: http\n    behavior: domain\n    url: https://example.com/cn.yaml\n" +
		"dns:\n" +
		"  enable: true\n" +
		"  enhanced-mode: fake-ip\n" +
		"  nameserver: [223.5.5.5]\n" +
		"  proxy-server-nameserver: [223.5.5.5]\n" +
		"  nameserver-policy:\n" +
		"    '+.example.cn': ['https://dns.alidns.com/dns-query', '8.8.8.8']\n" + // 值只留国内
		"    '+.example.com': ['223.5.5.5']\n" + // 非国内域名，丢弃
		"    'a.example.cn,google.com': 'tls://dot.pub'\n" + // 混合 key 只留 .cn，字符串值
		"    'geosite:cn': ['223.5.5.5']\n" + // 缺 GeoSite.dat，丢弃
		"    'geosite:geolocation-!cn': ['https://dns.google/dns-query']\n" + // 境外分类+境外值，丢弃
		"    'rule-set:cn-set': ['119.29.29.29']\n" + // 已定义，保留
		"    'rule-set:missing': ['223.5.5.5']\n" + // 未定义，丢弃
		"    '+.only-foreign.cn': ['1.1.1.1']\n") // 值无国内，丢弃
	out, err := buildConfig(raw, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	policy, _ := dnsOf(t, mustParse(t, out))["nameserver-policy"].(map[string]any)
	if policy == nil {
		t.Fatal("nameserver-policy 应保留合格条目")
	}
	if got := stringListOf(t, policy["+.example.cn"]); len(got) != 1 || got[0] != "https://dns.alidns.com/dns-query" {
		t.Errorf("+.example.cn 应只保留国内 DoH，实际 %v", got)
	}
	if got := stringListOf(t, policy["a.example.cn"]); len(got) != 1 || got[0] != "tls://dot.pub" {
		t.Errorf("混合 key 应重写为 a.example.cn 并保留字符串值，实际 %v（policy=%v）", got, policy)
	}
	if _, ok := policy["rule-set:cn-set"]; !ok {
		t.Errorf("已定义 rule-set policy 应保留，实际 %v", policy)
	}
	for _, banned := range []string{
		"+.example.com", "geosite:cn", "geosite:geolocation-!cn",
		"rule-set:missing", "+.only-foreign.cn",
	} {
		if _, ok := policy[banned]; ok {
			t.Errorf("nameserver-policy 不应含 %q，实际 %v", banned, policy)
		}
	}
	if len(policy) != 3 {
		t.Errorf("nameserver-policy 应剩 3 条，实际 %v", policy)
	}
}

// filterDomestic 识别国内 DoH/DoT 的各种写法（scheme/路径/端口/fragment），
// 境外一律剔除。
func TestFilterDomestic(t *testing.T) {
	keep := []string{
		"223.5.5.5", "223.6.6.6", "119.29.29.29", "114.114.114.114", "180.76.76.76",
		"223.5.5.5:53", "tls://223.5.5.5:853",
		"dns.alidns.com", "doh.pub", "dot.pub", "dns.pub",
		"https://dns.alidns.com/dns-query",
		"https://dns.alidns.com/dns-query#h3=true",
		"https://doh.pub/dns-query",
		"tls://dot.pub", "tls://dot.pub:853",
		"https://dns.pub/dns-query",
		"quic://dns.alidns.com:853",
		"HTTPS://DNS.ALIDNS.COM/dns-query",
	}
	drop := []string{
		"1.1.1.1", "8.8.8.8", "8.8.4.4", "9.9.9.9",
		"https://dns.google/dns-query", "tls://dns.google",
		"https://cloudflare-dns.com/dns-query",
		"dns.google", "system", "", "not a dns!!",
	}
	got := filterDomestic(append(append([]string{}, keep...), drop...))
	if len(got) != len(keep) {
		t.Fatalf("filterDomestic 应保留 %d 条，实际 %d 条: %v", len(keep), len(got), got)
	}
	for i, want := range keep {
		if got[i] != want {
			t.Errorf("filterDomestic[%d] 应为 %q，实际 %q", i, want, got[i])
		}
	}
}

// 订阅 nameserver 带国内 DoH 时保留（明文预设下不被默认覆盖）。
func TestBuildConfigKeepsDomesticDoHNameserver(t *testing.T) {
	withGeoHome(t)
	SetDnsPreset("system")
	raw := []byte("dns:\n  enable: true\n  enhanced-mode: fake-ip\n" +
		"  nameserver: ['https://dns.alidns.com/dns-query', 'tls://dot.pub', '8.8.8.8']\n")
	out, err := buildConfig(raw, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	ns := stringListOf(t, dnsOf(t, mustParse(t, out))["nameserver"])
	if len(ns) != 2 || ns[0] != "https://dns.alidns.com/dns-query" || ns[1] != "tls://dot.pub" {
		t.Errorf("国内 DoH/DoT nameserver 应保留、境外剔除，实际 %v", ns)
	}
}

// IPv6 开关两态：关 = doc/dns ipv6 false 且 TUN 无 inet6；
// 开 = 三处一起打开。dns-hijack 恒为 any:53。
func TestBuildConfigAllowIpv6(t *testing.T) {
	withGeoHome(t)
	t.Cleanup(func() { SetAllowIpv6(false) })
	raw := []byte("ipv6: true\nproxies: []\n")

	SetAllowIpv6(false)
	out, err := buildConfig(raw, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)
	if doc["ipv6"] != false {
		t.Errorf("IPv6 关时 doc ipv6 应为 false，实际 %v", doc["ipv6"])
	}
	if dnsOf(t, doc)["ipv6"] != false {
		t.Errorf("IPv6 关时 dns.ipv6 应为 false，实际 %v", dnsOf(t, doc)["ipv6"])
	}
	tun := tunOf(t, doc)
	if _, exists := tun["inet6-address"]; exists {
		t.Errorf("IPv6 关时 TUN 不应带 inet6-address，实际 %v", tun["inet6-address"])
	}
	if hijack := stringListOf(t, tun["dns-hijack"]); len(hijack) != 1 || hijack[0] != "any:53" {
		t.Errorf("dns-hijack 应为 [any:53]，实际 %v", hijack)
	}

	SetAllowIpv6(true)
	out, err = buildConfig(raw, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc = mustParse(t, out)
	if doc["ipv6"] != true {
		t.Errorf("IPv6 开时 doc ipv6 应为 true，实际 %v", doc["ipv6"])
	}
	if dnsOf(t, doc)["ipv6"] != true {
		t.Errorf("IPv6 开时 dns.ipv6 应为 true，实际 %v", dnsOf(t, doc)["ipv6"])
	}
	tun = tunOf(t, doc)
	if inet6 := stringListOf(t, tun["inet6-address"]); len(inet6) != 1 || inet6[0] != "fdfe:dcba:9876::1/126" {
		t.Errorf("IPv6 开时 TUN inet6-address 应为 fdfe:dcba:9876::1/126，实际 %v", inet6)
	}
}

// unified-delay 强制开；健康检查 url/timeout 统一覆盖，
// interval/tolerance 收敛保持原口径；provider health-check 同处理。
func TestBuildConfigUnifiedDelayAndHealthCheck(t *testing.T) {
	withGeoHome(t)
	t.Cleanup(func() { SetTestURL("") })
	SetTestURL("")
	raw := []byte("" +
		"unified-delay: false\n" +
		"proxies:\n  - name: A\n    type: ss\n    server: 1.1.1.1\n    port: 443\n    cipher: aes-128-gcm\n    password: p\n" +
		"proxy-groups:\n" +
		"  - name: 自动选择\n    type: url-test\n    url: https://example.com/old-204\n    interval: 86400\n    timeout: 3000\n    proxies: [A]\n" +
		"  - name: 节点选择\n    type: select\n    url: https://example.com/should-stay\n    proxies: [自动选择]\n" +
		"proxy-providers:\n" +
		"  sub:\n    type: http\n    url: https://example.com/sub.yaml\n" +
		"    health-check: {enable: true, url: https://example.com/old-204, interval: 86400, timeout: 9000}\n" +
		"rules: [MATCH,节点选择]\n")
	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)
	if doc["unified-delay"] != true {
		t.Errorf("unified-delay 应强制为 true，实际 %v", doc["unified-delay"])
	}
	groups, _ := doc["proxy-groups"].([]any)
	auto, _ := groups[0].(map[string]any)
	if auto["url"] != defaultTestURL {
		t.Errorf("url-test url 应覆盖为默认测速 URL %q，实际 %v", defaultTestURL, auto["url"])
	}
	if auto["timeout"] != 5000 {
		t.Errorf("url-test timeout 应统一 5000，实际 %v", auto["timeout"])
	}
	if auto["interval"] != 120 {
		t.Errorf("url-test interval 应收敛到 120，实际 %v", auto["interval"])
	}
	if auto["lazy"] != false {
		t.Errorf("url-test lazy 应关，实际 %v", auto["lazy"])
	}
	if auto["tolerance"] != 50 {
		t.Errorf("url-test tolerance 应补 50，实际 %v", auto["tolerance"])
	}
	sel, _ := groups[1].(map[string]any)
	if sel["url"] != "https://example.com/should-stay" {
		t.Errorf("select 组 url 不应被覆盖，实际 %v", sel["url"])
	}
	hc, _ := doc["proxy-providers"].(map[string]any)["sub"].(map[string]any)["health-check"].(map[string]any)
	if hc["url"] != defaultTestURL || hc["timeout"] != 5000 || hc["interval"] != 120 || hc["lazy"] != false {
		t.Errorf("provider health-check 应同口径收敛，实际 %v", hc)
	}
}

// SetTestURL 自定义覆盖 ensureGroups 生成的 url-test 与订阅分组；
// 空字符串恢复默认，非法 URL 忽略。
func TestSetTestURL(t *testing.T) {
	withGeoHome(t)
	t.Cleanup(func() { SetTestURL("") })
	raw := []byte("proxies:\n  - name: A\n    type: ss\n    server: 1.1.1.1\n    port: 443\n    cipher: aes-128-gcm\n    password: p\n")

	SetTestURL("http://connectivitycheck.gstatic.com/generate_204")
	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	groups, _ := mustParse(t, out)["proxy-groups"].([]any)
	auto, _ := groups[0].(map[string]any)
	if auto["url"] != "http://connectivitycheck.gstatic.com/generate_204" {
		t.Errorf("ensureGroups 应使用自定义测速 URL，实际 %v", auto["url"])
	}
	if auto["timeout"] != 5000 {
		t.Errorf("ensureGroups 生成组 timeout 应统一 5000，实际 %v", auto["timeout"])
	}

	SetTestURL("not-a-url")
	if effectiveTestURL() != "http://connectivitycheck.gstatic.com/generate_204" {
		t.Errorf("非法测速 URL 应忽略并保持原值，实际 %q", effectiveTestURL())
	}

	SetTestURL("")
	if effectiveTestURL() != defaultTestURL {
		t.Errorf("空测速 URL 应恢复默认 %q，实际 %q", defaultTestURL, effectiveTestURL())
	}
	if defaultTestURL != "http://www.gstatic.com/generate_204" {
		t.Errorf("默认测速 URL 应为 http://www.gstatic.com/generate_204，实际 %q", defaultTestURL)
	}
}

// Init 设置内存收敛且 TrimMemory 可安全调用（不 panic、不阻塞）。
func TestInitAndTrimMemory(t *testing.T) {
	dir := withGeoHome(t)
	if err := Init(dir); err != nil {
		t.Fatalf("Init: %v", err)
	}
	if Home() != dir {
		t.Errorf("Init 后 Home 应为 %q，实际 %q", dir, Home())
	}
	TrimMemory()
}

// 订阅关掉 profile.store-selected / store-fake-ip 也要强制打开：
// 前者保证重载/重启后仍用用户选的节点，后者保证旧 fake-ip 映射不被清空/顶掉。
func TestBuildConfigForcesProfilePersistence(t *testing.T) {
	withGeoHome(t)
	raw := []byte("profile:\n  store-selected: false\n  store-fake-ip: false\n")
	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	prof, ok := mustParse(t, out)["profile"].(map[string]any)
	if !ok {
		t.Fatal("输出缺少 profile 段")
	}
	if prof["store-selected"] != true {
		t.Errorf("store-selected 应被强制为 true，实际 %v", prof["store-selected"])
	}
	if prof["store-fake-ip"] != true {
		t.Errorf("store-fake-ip 应被强制为 true，实际 %v", prof["store-fake-ip"])
	}

	// 订阅完全没写 profile 时也要显式写出来
	out2, err := buildConfig([]byte("proxies: []\n"), 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	prof2, ok := mustParse(t, out2)["profile"].(map[string]any)
	if !ok {
		t.Fatal("缺省配置也应注入 profile 段")
	}
	if prof2["store-fake-ip"] != true || prof2["store-selected"] != true {
		t.Errorf("缺省应写入两个持久化开关，实际 %v", prof2)
	}
}

// 订阅未启用嗅探时补一套默认 HTTP/TLS/QUIC 嗅探；订阅自带了不覆盖。
func TestBuildConfigSnifferDefaults(t *testing.T) {
	withGeoHome(t)
	out, err := buildConfig([]byte("proxies: []\n"), 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	sn, ok := mustParse(t, out)["sniffer"].(map[string]any)
	if !ok {
		t.Fatal("缺省应注入 sniffer 段")
	}
	if sn["enable"] != true {
		t.Errorf("sniffer.enable 应为 true，实际 %v", sn["enable"])
	}
	if sn["parse-pure-ip"] != true {
		t.Errorf("sniffer.parse-pure-ip 应为 true，实际 %v", sn["parse-pure-ip"])
	}
	if sn["force-dns-mapping"] != true {
		t.Errorf("sniffer.force-dns-mapping 应为 true，实际 %v", sn["force-dns-mapping"])
	}
	sniff, ok := sn["sniff"].(map[string]any)
	if !ok {
		t.Fatal("缺省 sniffer 应带 sniff 协议表")
	}
	for _, proto := range []string{"HTTP", "TLS", "QUIC"} {
		if _, exists := sniff[proto]; !exists {
			t.Errorf("缺省 sniff 缺少协议 %s", proto)
		}
	}

	custom := []byte("sniffer:\n  enable: true\n  sniff:\n    TLS:\n      ports: [\"443\"]\n")
	out2, err := buildConfig(custom, 0, "", 0, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	sn2, ok := mustParse(t, out2)["sniffer"].(map[string]any)
	if !ok {
		t.Fatal("输出缺少 sniffer 段")
	}
	if sn2["enable"] != true {
		t.Errorf("订阅已启用的 sniffer 应保留 enable=true，实际 %v", sn2["enable"])
	}
	sniff2, _ := sn2["sniff"].(map[string]any)
	if _, hasHTTP := sniff2["HTTP"]; hasHTTP {
		t.Error("不应覆盖订阅自带的 sniffer.sniff")
	}
	if _, hasTLS := sniff2["TLS"]; !hasTLS {
		t.Error("订阅自带的 TLS 嗅探配置不应丢失")
	}
}
