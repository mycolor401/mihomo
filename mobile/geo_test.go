package mihomo

import (
	"testing"

	"github.com/metacubex/mihomo/common/yaml"
)

func TestStripGeoRulesRemovesWhenMissing(t *testing.T) {
	doc := map[string]any{
		"rules": []any{
			"GEOIP,CN,直连",
			"DOMAIN-SUFFIX,google.com,节点选择",
			"MATCH,直连",
		},
		"proxy-groups": []any{
			map[string]any{"name": "节点选择", "type": "select"},
		},
	}

	stripGeoRules(doc)

	rules, _ := doc["rules"].([]any)
	if len(rules) != 2 {
		t.Fatalf("GEOIP 规则应被剥离，剩 2 条，实际 %d 条: %v", len(rules), rules)
	}
	for _, r := range rules {
		if s, _ := r.(string); s == "GEOIP,CN,直连" {
			t.Error("GEOIP 规则未被移除")
		}
	}
	// 非 geo 规则必须原样保留
	joined := ""
	for _, r := range rules {
		joined += r.(string) + ";"
	}
	if !contains(joined, "DOMAIN-SUFFIX,google.com,节点选择") {
		t.Errorf("普通规则被误删: %v", rules)
	}
	if !contains(joined, "MATCH,直连") {
		t.Errorf("MATCH 规则被误删: %v", rules)
	}
}

func TestStripGeoRulesRemovesGeoSite(t *testing.T) {
	doc := map[string]any{
		"rules": []any{
			"GEOSITE,google,节点选择",
			"GEOIP,CN,DIRECT",
			"MATCH,直连",
		},
		"proxy-groups": []any{
			map[string]any{"name": "节点选择", "type": "select"},
		},
	}

	stripGeoRules(doc)

	rules, _ := doc["rules"].([]any)
	if len(rules) != 1 {
		t.Fatalf("两条 geo 规则都应剥离，剩 1 条，实际 %d: %v", len(rules), rules)
	}
	if s, _ := rules[0].(string); s != "MATCH,直连" {
		t.Errorf("剩下的应该是 MATCH,直连，实际 %v", rules[0])
	}
}

// 全被剥光时必须补 MATCH，否则流量不会走代理。
func TestStripGeoRulesAddsMatchFallback(t *testing.T) {
	doc := map[string]any{
		"rules": []any{
			"GEOIP,CN,DIRECT",
		},
		"proxy-groups": []any{
			map[string]any{"name": "自动选择", "type": "url-test"},
			map[string]any{"name": "节点选择", "type": "select"},
		},
	}

	stripGeoRules(doc)

	rules, _ := doc["rules"].([]any)
	if len(rules) != 1 {
		t.Fatalf("应补一条兜底规则，实际 %v", rules)
	}
	// 优先指向「节点选择」
	if s, _ := rules[0].(string); s != "MATCH,节点选择" {
		t.Errorf("兜底规则应指向节点选择，实际 %v", rules[0])
	}
}

func TestStripGeoRulesNoopOnEmpty(t *testing.T) {
	// 没有 rules 字段不应 panic 或凭空造规则
	doc := map[string]any{}
	stripGeoRules(doc)
	if _, ok := doc["rules"]; ok {
		t.Error("空配置不应被塞入 rules")
	}
}

func TestStripGeoRulesKeepsNonString(t *testing.T) {
	// 规则列表里混入非字符串元素时不应崩
	doc := map[string]any{
		"rules": []any{
			map[string]any{"type": "MATCH"},
			"GEOIP,CN,DIRECT",
		},
		"proxy-groups": []any{
			map[string]any{"name": "节点选择", "type": "select"},
		},
	}

	stripGeoRules(doc)

	rules, _ := doc["rules"].([]any)
	if len(rules) != 1 {
		t.Fatalf("应只剩非字符串那条，实际 %v", rules)
	}
}

/* ---------- buildConfig 整体行为 ---------- */

func TestBuildConfigStripsGeoRules(t *testing.T) {
	raw := []byte("" +
		"proxies:\n" +
		"  - name: A\n    type: ss\n    server: 1.1.1.1\n    port: 443\n" +
		"    cipher: aes-128-gcm\n    password: p\n" +
		"rules:\n" +
		"  - GEOIP,CN,DIRECT\n" +
		"  - MATCH,A\n")

	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "127.0.0.1:19090", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}

	var doc map[string]any
	if err := yaml.Unmarshal(out, &doc); err != nil {
		t.Fatalf("输出不是合法 YAML: %v", err)
	}

	rules, _ := doc["rules"].([]any)
	for _, r := range rules {
		if s, _ := r.(string); s == "GEOIP,CN,DIRECT" {
			t.Error("buildConfig 后 GEOIP 规则仍存在，会导致内核启动卡住")
		}
	}
}

// 订阅带 geodata-mode: true 时必须被强制关掉：App 只下载 geoip.metadb，
// 不关的话内核找 GeoIP.dat、stripGeoRules 按 GeoIP.dat 判缺失，
// GEOIP 规则会被永久剥离，国内流量全走代理。
func TestBuildConfigForcesGeodataModeFalse(t *testing.T) {
	raw := []byte("" +
		"geodata-mode: true\n" +
		"proxies:\n" +
		"  - name: A\n    type: ss\n    server: 1.1.1.1\n    port: 443\n" +
		"    cipher: aes-128-gcm\n    password: p\n" +
		"rules:\n" +
		"  - GEOIP,CN,DIRECT\n" +
		"  - MATCH,A\n")

	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "127.0.0.1:19090", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	var doc map[string]any
	if err := yaml.Unmarshal(out, &doc); err != nil {
		t.Fatalf("输出不是合法 YAML: %v", err)
	}
	if doc["geodata-mode"] != false {
		t.Errorf("geodata-mode 应被强制为 false，实际 %v", doc["geodata-mode"])
	}
}

func contains(haystack, needle string) bool {
	return len(haystack) >= len(needle) && indexOf(haystack, needle) >= 0
}

func indexOf(s, sub string) int {
	for i := 0; i+len(sub) <= len(s); i++ {
		if s[i:i+len(sub)] == sub {
			return i
		}
	}
	return -1
}