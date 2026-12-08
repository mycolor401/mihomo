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

func TestBuildConfigInjectsTunDescriptor(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 42, "gvisor", 8500, "s3cr3t")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)

	tun, ok := doc["tun"].(map[string]any)
	if !ok {
		t.Fatal("缺少 tun 段")
	}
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
	// 无 root 环境下改系统路由会失败，这两项必须是 false
	if tun["auto-route"] != false {
		t.Errorf("tun.auto-route 必须为 false，实际 %v", tun["auto-route"])
	}
	if tun["auto-detect-interface"] != false {
		t.Errorf("tun.auto-detect-interface 必须为 false，实际 %v", tun["auto-detect-interface"])
	}
}

func TestBuildConfigForcesLoopbackController(t *testing.T) {
	raw := []byte("external-controller: 0.0.0.0:9090\nsecret: leaked\n")
	out, err := buildConfig(raw, 0, "", 0, "")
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
	out, err := buildConfig([]byte("proxies: []\n"), 0, "", 0, "abc")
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
	tun, _ := doc["tun"].(map[string]any)
	if tun == nil || tun["enable"] != false {
		t.Errorf("无 fd 时 tun.enable 必须为 false，实际 %v", doc["tun"])
	}
	if _, ok := doc["dns"]; ok {
		t.Error("未启用 TUN 时不应注入默认 dns")
	}
}

func TestBuildConfigInjectsDefaultDNS(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 7, "mixed", 9000, "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)

	dns, ok := doc["dns"].(map[string]any)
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

func TestBuildConfigKeepsUserDNS(t *testing.T) {
	raw := []byte("dns:\n  enable: true\n  enhanced-mode: redir-host\n  nameserver: [1.1.1.1]\n")
	out, err := buildConfig(raw, 9, "system", 1500, "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)

	dns, _ := doc["dns"].(map[string]any)
	if dns == nil || dns["enhanced-mode"] != "redir-host" {
		t.Errorf("用户自定义 dns 不应被覆盖，实际 %v", doc["dns"])
	}
}

func TestBuildConfigRejectsBrokenYAML(t *testing.T) {
	_, err := buildConfig([]byte("proxies: [:::\n"), 0, "", 0, "")
	if err == nil {
		t.Fatal("非法 YAML 应当报错")
	}
}

func TestBuildConfigStackFallback(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 3, "", 9000, "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)
	tun, _ := doc["tun"].(map[string]any)
	if tun["stack"] != "mixed" {
		t.Errorf("空 stack 应回退到 mixed，实际 %v", tun["stack"])
	}
}

func TestBuildConfigDNSHijackAlwaysAny53(t *testing.T) {
	out, err := buildConfig([]byte("proxies: []\n"), 11, "mixed", 9000, "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	doc := mustParse(t, out)
	tun, _ := doc["tun"].(map[string]any)

	hijack, ok := tun["dns-hijack"].([]any)
	if !ok || len(hijack) == 0 {
		t.Fatalf("dns-hijack 缺失: %v", tun["dns-hijack"])
	}
	if !strings.Contains(hijack[0].(string), "53") {
		t.Errorf("dns-hijack 必须指向 53 端口，实际 %v", hijack[0])
	}
}
