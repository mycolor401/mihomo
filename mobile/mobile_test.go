package mihomo

import (
	"strings"
	"testing"

	"github.com/metacubex/mihomo/common/yaml"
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

// sanitizeDNS 的现行策略：强制 fake-ip、境外 nameserver 直连必超时所以剔除。
// 旧测试断言「用户 dns 原样保留」与该策略脱节，按现行行为改断言。
func TestBuildConfigSanitizesUserDNS(t *testing.T) {
	raw := []byte("dns:\n  enable: true\n  enhanced-mode: redir-host\n  nameserver: [1.1.1.1]\n")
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
		"":                      0,
		"  ":                    0,
		"a":                     1,
		"a,b":                   2,
		" a , b ,,":             2,
		"com.x,com.y,com.z":     3,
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
