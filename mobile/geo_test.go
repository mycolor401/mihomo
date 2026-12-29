package mihomo

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/component/geodata/router"
	C "github.com/metacubex/mihomo/constant"

	"google.golang.org/protobuf/proto"
)

// withGeoHome 把内核 home 切到临时目录并在用例后恢复。
//
// 必须 hermetic：stripGeoRules 按 home 下 geo 文件是否存在/可解析决定
// 剥不剥，开发机 ~/.config/mihomo 里恰好有 geoip.metadb 时，
// 「缺失应剥离」的用例会假失败；反之 CI 上没有又测不到「存在应保留」。
// geo 的指纹/校验缓存也一并清掉，避免跨用例串扰。
func withGeoHome(t *testing.T) string {
	t.Helper()
	dir := t.TempDir()
	prev := C.Path.HomeDir()
	C.SetHomeDir(dir)
	resetGeoCaches()
	t.Cleanup(func() {
		C.SetHomeDir(prev)
		resetGeoCaches()
	})
	return dir
}

func resetGeoCaches() {
	geoMu.Lock()
	defer geoMu.Unlock()
	geoVerify = map[string]geoVerifyEntry{}
	geoLastSeen = map[string]geoFileStamp{}
}

// writeValidGeoSite 写一份可解析的 GeoSite.dat（含 CN 列表，
// geodata.Verify 就是靠加载 CN 判定文件是否完好）。
func writeValidGeoSite(t *testing.T, dir string) {
	t.Helper()
	data, err := proto.Marshal(&router.GeoSiteList{
		Entry: []*router.GeoSite{
			{
				CountryCode: "CN",
				Domain: []*router.Domain{
					{Type: router.Domain_Domain, Value: "example.cn"},
				},
			},
		},
	})
	if err != nil {
		t.Fatalf("构造 GeoSite.dat 夹具: %v", err)
	}
	writeGeoFile(t, filepath.Join(dir, "GeoSite.dat"), data)
}

// minimalMMDB 拼一份 mmdb.Verify（maxminddb.Open）能打开的最小文件：
// 1 个节点的搜索树 + 16 字节分隔 + metadata。只验证「可解析」判定，
// 不做真实 IP 查询，所以树内容无所谓。
func minimalMMDB() []byte {
	var b []byte
	b = append(b, 0, 0, 1, 0, 0, 1)         // 1 节点 × 24bit 双记录，值=node_count 表示无数据
	b = append(b, make([]byte, 16)...)      // data section 分隔
	b = append(b, 0xab, 0xcd, 0xef)         // metadata marker
	b = append(b, []byte("MaxMind.com")...) //
	b = append(b, 0xe8)                     // map，8 个字段
	putStr := func(s string) {              // utf8_string: type=2
		b = append(b, byte(2<<5|len(s)))
		b = append(b, s...)
	}
	putUint := func(typ byte, v byte) { // uint16 type=5 / uint32 type=6，1 字节
		b = append(b, typ<<5|1, v)
	}
	putStr("binary_format_major_version")
	putUint(5, 2)
	putStr("binary_format_minor_version")
	putUint(5, 0)
	putStr("build_epoch")
	putUint(6, 0)
	putStr("database_type")
	putStr("Meta-geoip0")
	putStr("description")
	b = append(b, 0xe1) // map，1 个字段
	putStr("en")
	putStr("test")
	putStr("ip_version")
	putUint(5, 6)
	putStr("node_count")
	putUint(6, 1)
	putStr("record_size")
	putUint(5, 24)
	return b
}

func writeGeoFile(t *testing.T, path string, data []byte) {
	t.Helper()
	if err := os.WriteFile(path, data, 0o644); err != nil {
		t.Fatalf("写 geo 夹具 %s: %v", path, err)
	}
}

// bumpMtime 把文件 mtime 往后拨，确保指纹变化不被文件系统时间粒度吞掉。
func bumpMtime(t *testing.T, path string, d time.Duration) {
	t.Helper()
	st, err := os.Stat(path)
	if err != nil {
		t.Fatalf("stat %s: %v", path, err)
	}
	mt := st.ModTime().Add(d)
	if err := os.Chtimes(path, mt, mt); err != nil {
		t.Fatalf("chtimes %s: %v", path, err)
	}
}

func rulesOf(t *testing.T, doc map[string]any) []string {
	t.Helper()
	list, _ := doc["rules"].([]any)
	out := make([]string, 0, len(list))
	for _, r := range list {
		if s, ok := r.(string); ok {
			out = append(out, s)
		}
	}
	return out
}

func hasRule(rules []string, want string) bool {
	for _, r := range rules {
		if r == want {
			return true
		}
	}
	return false
}

func TestStripGeoRulesRemovesWhenMissing(t *testing.T) {
	withGeoHome(t)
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

	rules := rulesOf(t, doc)
	if len(rules) != 2 {
		t.Fatalf("GEOIP 规则应被剥离，剩 2 条，实际 %d 条: %v", len(rules), rules)
	}
	if hasRule(rules, "GEOIP,CN,直连") {
		t.Error("GEOIP 规则未被移除")
	}
	if !hasRule(rules, "DOMAIN-SUFFIX,google.com,节点选择") {
		t.Errorf("普通规则被误删: %v", rules)
	}
	if !hasRule(rules, "MATCH,直连") {
		t.Errorf("MATCH 规则被误删: %v", rules)
	}
}

func TestStripGeoRulesRemovesGeoSite(t *testing.T) {
	withGeoHome(t)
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

	rules := rulesOf(t, doc)
	if len(rules) != 1 || rules[0] != "MATCH,直连" {
		t.Fatalf("两条 geo 规则都应剥离，只剩 MATCH,直连，实际 %v", rules)
	}
}

// SRC-GEOIP / IP-ASN / SRC-IP-ASN 与 GEOIP 一样会触发同步下载
// （ASN.mmdb App 根本不下载），缺失时必须一并剥。
func TestStripGeoRulesRemovesSrcAndASN(t *testing.T) {
	withGeoHome(t)
	doc := map[string]any{
		"rules": []any{
			"SRC-GEOIP,CN,DIRECT",
			"IP-ASN,4134,DIRECT",
			"SRC-IP-ASN,4134,DIRECT",
			"IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
			"MATCH,节点选择",
		},
		"proxy-groups": []any{map[string]any{"name": "节点选择", "type": "select"}},
	}
	stripGeoRules(doc)
	rules := rulesOf(t, doc)
	if len(rules) != 2 {
		t.Fatalf("SRC-GEOIP/IP-ASN/SRC-IP-ASN 应剥离，剩 2 条，实际 %v", rules)
	}
	if !hasRule(rules, "IP-CIDR,192.168.0.0/16,DIRECT,no-resolve") {
		t.Errorf("IP-CIDR 被误删: %v", rules)
	}
}

// GEOIP,LAN 内核特判不需要数据文件，大小写不敏感，缺失时也不能剥。
func TestStripGeoRulesKeepsLAN(t *testing.T) {
	withGeoHome(t)
	doc := map[string]any{
		"rules": []any{
			"GEOIP,LAN,DIRECT",
			"SRC-GEOIP,lan,DIRECT",
			"GeoIP,LaN,DIRECT",
			"GEOIP,CN,DIRECT",
			"MATCH,节点选择",
		},
		"proxy-groups": []any{map[string]any{"name": "节点选择", "type": "select"}},
	}
	stripGeoRules(doc)
	rules := rulesOf(t, doc)
	for _, want := range []string{"GEOIP,LAN,DIRECT", "SRC-GEOIP,lan,DIRECT", "GeoIP,LaN,DIRECT", "MATCH,节点选择"} {
		if !hasRule(rules, want) {
			t.Errorf("LAN 豁免规则 %q 被误剥，实际 %v", want, rules)
		}
	}
	if hasRule(rules, "GEOIP,CN,DIRECT") {
		t.Errorf("GEOIP,CN 应被剥离，实际 %v", rules)
	}
}

// 逻辑规则内嵌 geo、SUB-RULE 条件、sub-rules 列表内部都要递归剥；
// DOMAIN-REGEX payload 里出现 GEOIP 字样不算依赖，不能误剥。
func TestStripGeoRulesLogicAndSubRules(t *testing.T) {
	withGeoHome(t)
	doc := map[string]any{
		"rules": []any{
			"AND,((GEOIP,CN),(DOMAIN-SUFFIX,example.com)),DIRECT",
			"OR,((DOMAIN-SUFFIX,a.com),(GEOSITE,google)),节点选择",
			"NOT,((SRC-GEOIP,CN)),节点选择",
			"AND,((DOMAIN-SUFFIX,a.com),(NETWORK,UDP)),DIRECT",
			"DOMAIN-REGEX,^GEOIP,CN\\.example\\.com$,DIRECT",
			"SUB-RULE,(GEOIP,CN),子规则",
			"SUB-RULE,(DOMAIN-SUFFIX,a.com),子规则",
			"MATCH,节点选择",
		},
		"sub-rules": map[string]any{
			"子规则": []any{
				"GEOSITE,cn,DIRECT",
				"AND,((IP-ASN,4134),(DOMAIN-SUFFIX,b.com)),DIRECT",
				"DOMAIN-SUFFIX,c.com,DIRECT",
			},
			"全geo": []any{"GEOIP,CN,DIRECT"},
		},
		"proxy-groups": []any{map[string]any{"name": "节点选择", "type": "select"}},
	}
	stripGeoRules(doc)

	rules := rulesOf(t, doc)
	for _, want := range []string{
		"AND,((DOMAIN-SUFFIX,a.com),(NETWORK,UDP)),DIRECT",
		"DOMAIN-REGEX,^GEOIP,CN\\.example\\.com$,DIRECT",
		"SUB-RULE,(DOMAIN-SUFFIX,a.com),子规则",
		"MATCH,节点选择",
	} {
		if !hasRule(rules, want) {
			t.Errorf("规则 %q 被误剥，实际 %v", want, rules)
		}
	}
	if len(rules) != 4 {
		t.Errorf("含 geo 的逻辑/SUB-RULE 规则应剥离，剩 4 条，实际 %v", rules)
	}

	subs := doc["sub-rules"].(map[string]any)
	sub, _ := subs["子规则"].([]any)
	if len(sub) != 1 || sub[0] != "DOMAIN-SUFFIX,c.com,DIRECT" {
		t.Errorf("sub-rules 内部 geo 规则应剥离，实际 %v", sub)
	}
	// 剥空也要保留 key，否则引用它的 SUB-RULE 会让整份配置加载失败
	empty, ok := subs["全geo"].([]any)
	if !ok || len(empty) != 0 {
		t.Errorf("剥空的 sub-rules 应保留空列表，实际 %v", subs["全geo"])
	}
}

// sniffer force/skip-domain 的 geosite:、skip-src/dst 的 geoip:
// （geoip:lan,cn 混合写法保留 lan 部分）。
func TestStripGeoRulesSniffer(t *testing.T) {
	withGeoHome(t)
	doc := map[string]any{
		"rules": []any{"MATCH,DIRECT"},
		"sniffer": map[string]any{
			"enable":           true,
			"force-domain":     []any{"geosite:google", "+.example.com"},
			"skip-domain":      []any{"GeoSite:cn", "Mijia Cloud"},
			"skip-src-address": []any{"geoip:cn", "192.168.0.0/16"},
			"skip-dst-address": []any{"geoip:lan,cn"},
		},
	}
	stripGeoRules(doc)
	sniffer := doc["sniffer"].(map[string]any)
	if got := sniffer["force-domain"].([]any); len(got) != 1 || got[0] != "+.example.com" {
		t.Errorf("force-domain geosite 条目应剥离，实际 %v", got)
	}
	if got := sniffer["skip-domain"].([]any); len(got) != 1 || got[0] != "Mijia Cloud" {
		t.Errorf("skip-domain geosite 条目应剥离，实际 %v", got)
	}
	if got := sniffer["skip-src-address"].([]any); len(got) != 1 || got[0] != "192.168.0.0/16" {
		t.Errorf("skip-src-address geoip 条目应剥离，实际 %v", got)
	}
	if got := sniffer["skip-dst-address"].([]any); len(got) != 1 || got[0] != "geoip:lan" {
		t.Errorf("geoip:lan,cn 应只保留 lan，实际 %v", got)
	}
}

// tunFd=0 时 dns 不被 sanitizeDNS 替换：fallback-filter /
// nameserver-policy / fake-ip-filter 的 geo 项必须降级。
func TestStripGeoRulesDNS(t *testing.T) {
	withGeoHome(t)
	doc := map[string]any{
		"rules": []any{"MATCH,DIRECT"},
		"dns": map[string]any{
			"enable":   true,
			"fallback": []any{"1.1.1.1"},
			"fallback-filter": map[string]any{
				"geoip":      true,
				"geoip-code": "CN",
				"geosite":    []any{"gfw"},
				"ipcidr":     []any{"240.0.0.0/4"},
			},
			"nameserver-policy": map[string]any{
				"geosite:cn,google": []any{"223.5.5.5"},
				"+.example.com":     []any{"223.5.5.5"},
			},
			"proxy-server-nameserver-policy": map[string]any{
				"GeoSite:cn": []any{"223.5.5.5"},
			},
			"fake-ip-filter": []any{
				"geosite:cn",
				"GEOSITE,google,real-ip",
				"*.lan",
				"DOMAIN-SUFFIX,example.com,real-ip",
			},
		},
	}
	stripGeoRules(doc)
	dns := doc["dns"].(map[string]any)
	ff := dns["fallback-filter"].(map[string]any)
	if ff["geoip"] != false {
		t.Errorf("fallback-filter.geoip 应关闭，实际 %v", ff)
	}
	if _, exists := ff["geosite"]; exists {
		t.Errorf("fallback-filter.geosite 应移除，实际 %v", ff)
	}
	if _, exists := ff["ipcidr"]; !exists {
		t.Errorf("fallback-filter.ipcidr 不依赖 geo，不应动，实际 %v", ff)
	}
	policy := dns["nameserver-policy"].(map[string]any)
	if len(policy) != 1 {
		t.Errorf("nameserver-policy geosite key 应移除，实际 %v", policy)
	}
	if _, ok := policy["+.example.com"]; !ok {
		t.Errorf("nameserver-policy 普通 key 被误删，实际 %v", policy)
	}
	if got := dns["proxy-server-nameserver-policy"].(map[string]any); len(got) != 0 {
		t.Errorf("proxy-server-nameserver-policy geosite key 应移除，实际 %v", got)
	}
	filter := dns["fake-ip-filter"].([]any)
	if len(filter) != 2 {
		t.Errorf("fake-ip-filter geo 条目应剥离，剩 2 条，实际 %v", filter)
	}
}

// fallback-filter.geoip-code=lan 时不需要数据文件，保留。
func TestStripGeoRulesDNSFallbackLAN(t *testing.T) {
	withGeoHome(t)
	doc := map[string]any{
		"rules": []any{"MATCH,DIRECT"},
		"dns": map[string]any{
			"fallback-filter": map[string]any{"geoip": true, "geoip-code": "LAN"},
		},
	}
	stripGeoRules(doc)
	ff := doc["dns"].(map[string]any)["fallback-filter"].(map[string]any)
	if ff["geoip"] != true {
		t.Errorf("geoip-code=lan 应保留，实际 %v", ff)
	}
}

// inline classical rule-provider payload 里的 geo 规则一并剥。
func TestStripGeoRulesInlineProvider(t *testing.T) {
	withGeoHome(t)
	doc := map[string]any{
		"rules": []any{"RULE-SET,内联,DIRECT", "MATCH,DIRECT"},
		"rule-providers": map[string]any{
			"内联": map[string]any{
				"type": "inline", "behavior": "classical",
				"payload": []any{"GEOIP,CN", "DOMAIN-SUFFIX,example.com"},
			},
			"远程": map[string]any{
				"type": "http", "behavior": "classical",
				"url": "https://example.com/rules.yaml",
			},
		},
	}
	stripGeoRules(doc)
	payload := doc["rule-providers"].(map[string]any)["内联"].(map[string]any)["payload"].([]any)
	if len(payload) != 1 || payload[0] != "DOMAIN-SUFFIX,example.com" {
		t.Errorf("inline classical payload 的 GEOIP 应剥离，实际 %v", payload)
	}
}

// 文件存在且可解析时保留规则；ASN 缺失时只剥 IP-ASN 类。
func TestStripGeoRulesKeepsWhenPresent(t *testing.T) {
	dir := withGeoHome(t)
	writeGeoFile(t, filepath.Join(dir, "geoip.metadb"), minimalMMDB())
	writeValidGeoSite(t, dir)

	doc := map[string]any{
		"rules": []any{
			"GEOIP,CN,DIRECT",
			"SRC-GEOIP,CN,DIRECT",
			"GEOSITE,cn,DIRECT",
			"IP-ASN,4134,DIRECT",
			"MATCH,DIRECT",
		},
	}
	stripGeoRules(doc)
	rules := rulesOf(t, doc)
	if len(rules) != 4 {
		t.Fatalf("geoip/geosite 可用时只应剥 IP-ASN，实际 %v", rules)
	}
	if hasRule(rules, "IP-ASN,4134,DIRECT") {
		t.Errorf("ASN.mmdb 缺失时 IP-ASN 应剥离，实际 %v", rules)
	}

	// ASN 也补齐后什么都不剥
	writeGeoFile(t, filepath.Join(dir, "ASN.mmdb"), minimalMMDB())
	doc2 := map[string]any{"rules": []any{"IP-ASN,4134,DIRECT", "MATCH,DIRECT"}}
	stripGeoRules(doc2)
	if rules := rulesOf(t, doc2); len(rules) != 2 {
		t.Errorf("ASN 可用时 IP-ASN 应保留，实际 %v", rules)
	}
}

// 文件存在但损坏（size>0）同样判不可用：旧实现只查 size>0，
// 损坏文件会让内核同步下载/整载失败，mmdb 甚至 Fatalln 退出。
func TestStripGeoRulesCorruptFiles(t *testing.T) {
	dir := withGeoHome(t)
	writeGeoFile(t, filepath.Join(dir, "geoip.metadb"), []byte("not a mmdb at all, just garbage bytes"))
	writeGeoFile(t, filepath.Join(dir, "GeoSite.dat"), []byte{0xff, 0xfe, 0xfd, 0x00, 0x01, 0x02})
	writeGeoFile(t, filepath.Join(dir, "ASN.mmdb"), []byte("garbage"))

	doc := map[string]any{
		"rules": []any{
			"GEOIP,CN,DIRECT",
			"GEOSITE,cn,DIRECT",
			"IP-ASN,4134,DIRECT",
			"GEOIP,LAN,DIRECT",
			"MATCH,DIRECT",
		},
	}
	stripGeoRules(doc)
	rules := rulesOf(t, doc)
	if len(rules) != 2 || !hasRule(rules, "GEOIP,LAN,DIRECT") {
		t.Errorf("损坏文件应判不可用并剥离（LAN 除外），实际 %v", rules)
	}
}

// geo 文件更新后缓存必须失效：完好→损坏应重新判不可用
// （不清 singleflight 缓存的话 geodata.Verify 会拿旧结果判可用），
// 损坏→完好应恢复保留。
func TestStripGeoRulesFileUpdateInvalidatesCache(t *testing.T) {
	dir := withGeoHome(t)
	sitePath := filepath.Join(dir, "GeoSite.dat")
	mmdbPath := filepath.Join(dir, "geoip.metadb")
	writeValidGeoSite(t, dir)
	writeGeoFile(t, mmdbPath, minimalMMDB())

	mkDoc := func() map[string]any {
		return map[string]any{"rules": []any{"GEOIP,CN,DIRECT", "GEOSITE,cn,DIRECT", "MATCH,DIRECT"}}
	}
	if rules := rulesOf(t, func() map[string]any { d := mkDoc(); stripGeoRules(d); return d }()); len(rules) != 3 {
		t.Fatalf("文件完好时不应剥离，实际 %v", rules)
	}

	// 换成损坏文件（大小与 mtime 都变）
	writeGeoFile(t, sitePath, []byte{0xff, 0xfe, 0xfd, 0x00})
	writeGeoFile(t, mmdbPath, []byte("corrupted after update"))
	bumpMtime(t, sitePath, 2*time.Second)
	bumpMtime(t, mmdbPath, 2*time.Second)
	d := mkDoc()
	stripGeoRules(d)
	if rules := rulesOf(t, d); len(rules) != 1 {
		t.Errorf("文件更新为损坏后应剥离，实际 %v", rules)
	}

	// 再换回完好文件
	writeValidGeoSite(t, dir)
	writeGeoFile(t, mmdbPath, minimalMMDB())
	bumpMtime(t, sitePath, 4*time.Second)
	bumpMtime(t, mmdbPath, 4*time.Second)
	d = mkDoc()
	stripGeoRules(d)
	if rules := rulesOf(t, d); len(rules) != 3 {
		t.Errorf("文件恢复完好后应保留规则，实际 %v", rules)
	}
}

// 全被剥光时必须补 MATCH，否则流量不会走代理。
func TestStripGeoRulesAddsMatchFallback(t *testing.T) {
	withGeoHome(t)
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

	rules := rulesOf(t, doc)
	if len(rules) != 1 || rules[0] != "MATCH,节点选择" {
		t.Fatalf("应补 MATCH,节点选择 兜底，实际 %v", rules)
	}
}

func TestStripGeoRulesNoopOnEmpty(t *testing.T) {
	withGeoHome(t)
	// 没有 rules 字段不应 panic 或凭空造规则
	doc := map[string]any{}
	stripGeoRules(doc)
	if _, ok := doc["rules"]; ok {
		t.Error("空配置不应被塞入 rules")
	}
}

func TestStripGeoRulesKeepsNonString(t *testing.T) {
	withGeoHome(t)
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
	withGeoHome(t)
	raw := []byte("" +
		"proxies:\n" +
		"  - name: A\n    type: ss\n    server: 1.1.1.1\n    port: 443\n" +
		"    cipher: aes-128-gcm\n    password: p\n" +
		"rules:\n" +
		"  - GEOIP,CN,DIRECT\n" +
		"  - SRC-GEOIP,CN,DIRECT\n" +
		"  - IP-ASN,4134,DIRECT\n" +
		"  - GEOIP,LAN,DIRECT\n" +
		"  - MATCH,A\n")

	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "127.0.0.1:19090", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}

	var doc map[string]any
	if err := yaml.Unmarshal(out, &doc); err != nil {
		t.Fatalf("输出不是合法 YAML: %v", err)
	}

	rules := rulesOf(t, doc)
	for _, stripped := range []string{"GEOIP,CN,DIRECT", "SRC-GEOIP,CN,DIRECT", "IP-ASN,4134,DIRECT"} {
		if hasRule(rules, stripped) {
			t.Errorf("buildConfig 后 %s 仍存在，会导致内核启动卡住", stripped)
		}
	}
	if !hasRule(rules, "GEOIP,LAN,DIRECT") {
		t.Errorf("GEOIP,LAN 不需要数据文件，不应被剥，实际 %v", rules)
	}
}

// tunFd=0 时订阅 dns 原样保留，但其中 geo 项必须降级；
// 同时 geox-url 删除、geo-auto-update 强制 false。
func TestBuildConfigNoTunDNSGeoAndGeoX(t *testing.T) {
	withGeoHome(t)
	raw := []byte("" +
		"geo-auto-update: true\n" +
		"geox-url:\n  mmdb: https://example.com/evil.metadb\n  geosite: https://example.com/evil.dat\n" +
		"proxies:\n" +
		"  - name: A\n    type: ss\n    server: 1.1.1.1\n    port: 443\n" +
		"    cipher: aes-128-gcm\n    password: p\n" +
		"dns:\n" +
		"  enable: true\n" +
		"  nameserver: [223.5.5.5]\n" +
		"  fallback: [1.1.1.1]\n" +
		"  fallback-filter: {geoip: true, geoip-code: CN, geosite: [gfw]}\n" +
		"  nameserver-policy:\n    geosite:cn: [223.5.5.5]\n    '+.example.com': [223.5.5.5]\n" +
		"  fake-ip-filter: ['geosite:cn', '*.lan']\n" +
		"sniffer:\n  enable: true\n  force-domain: ['geosite:google', '+.example.com']\n" +
		"rules:\n  - MATCH,A\n")

	out, err := buildConfig(raw, 0, "", 0, "", SplitOff, "", "127.0.0.1:19090", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	var doc map[string]any
	if err := yaml.Unmarshal(out, &doc); err != nil {
		t.Fatalf("输出不是合法 YAML: %v", err)
	}
	if _, exists := doc["geox-url"]; exists {
		t.Errorf("geox-url 应被删除（回退内核默认），实际 %v", doc["geox-url"])
	}
	if doc["geo-auto-update"] != false {
		t.Errorf("geo-auto-update 应强制 false，实际 %v", doc["geo-auto-update"])
	}
	dns := doc["dns"].(map[string]any)
	ff := dns["fallback-filter"].(map[string]any)
	if ff["geoip"] != false {
		t.Errorf("fallback-filter.geoip 应关闭，实际 %v", ff)
	}
	if _, exists := ff["geosite"]; exists {
		t.Errorf("fallback-filter.geosite 应移除，实际 %v", ff)
	}
	policy := dns["nameserver-policy"].(map[string]any)
	if len(policy) != 1 {
		t.Errorf("nameserver-policy geosite key 应移除，实际 %v", policy)
	}
	if filter := dns["fake-ip-filter"].([]any); len(filter) != 1 || filter[0] != "*.lan" {
		t.Errorf("fake-ip-filter geosite 条目应剥离，实际 %v", filter)
	}
	force := doc["sniffer"].(map[string]any)["force-domain"].([]any)
	if len(force) != 1 || force[0] != "+.example.com" {
		t.Errorf("sniffer force-domain geosite 条目应剥离，实际 %v", force)
	}
	if strings.Contains(string(out), "evil") {
		t.Error("输出不应残留订阅的 geox-url 地址")
	}
}

// 订阅带 geodata-mode: true 时必须被强制关掉：App 只下载 geoip.metadb，
// 不关的话内核找 GeoIP.dat，stripGeoRules 按 GeoIP.dat 判缺失，
// GEOIP 规则会被永久剥离，国内流量全走代理。
func TestBuildConfigForcesGeodataModeFalse(t *testing.T) {
	withGeoHome(t)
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

// TestConfig 校验时同样不能触发 geo 同步下载：缺数据时降级后应能通过。
func TestTestConfigDegradesGeo(t *testing.T) {
	dir := withGeoHome(t)
	raw := "" +
		"proxies:\n" +
		"  - name: A\n    type: ss\n    server: 1.1.1.1\n    port: 443\n" +
		"    cipher: aes-128-gcm\n    password: p\n" +
		"dns:\n  enable: true\n  fallback: [1.1.1.1]\n" +
		"  fallback-filter: {geoip: true, geosite: [gfw]}\n" +
		"  nameserver-policy:\n    geosite:cn: [223.5.5.5]\n" +
		"sniffer:\n  enable: true\n  force-domain: ['geosite:google']\n" +
		"rules:\n  - GEOIP,CN,DIRECT\n  - GEOSITE,google,A\n  - IP-ASN,4134,DIRECT\n  - MATCH,A\n"
	path := filepath.Join(dir, "config.yaml")
	writeGeoFile(t, path, []byte(raw))
	if err := TestConfig(path); err != nil {
		t.Errorf("缺 geo 数据时 TestConfig 应降级通过，实际 %v", err)
	}
}

/* ---------- fake-ip-filter / nameserver-policy 的 geo 可用性 ---------- */

// GeoSite.dat 存在且可解析时，sanitizeDNS 合并的 geosite: fake-ip
// 条目与 geosite:cn nameserver-policy 应保留（混合分类只留国内部分）；
// 缺失时过滤的用例见 mobile_test.go 的 TestBuildConfigFakeIPFilterMerge。
func TestBuildConfigFakeIPAndPolicyKeepGeoSiteWhenPresent(t *testing.T) {
	dir := withGeoHome(t)
	writeValidGeoSite(t, dir)
	raw := []byte("" +
		"dns:\n" +
		"  enable: true\n  enhanced-mode: fake-ip\n  nameserver: [223.5.5.5]\n" +
		"  fake-ip-filter: ['geosite:cn', 'custom.example.com']\n" +
		"  nameserver-policy:\n" +
		"    'geosite:cn,private,google': ['223.5.5.5']\n" +
		"    'geosite:google': ['223.5.5.5']\n")
	out, err := buildConfig(raw, 9, "system", 1500, "", SplitOff, "", "", "")
	if err != nil {
		t.Fatalf("buildConfig: %v", err)
	}
	var doc map[string]any
	if err := yaml.Unmarshal(out, &doc); err != nil {
		t.Fatalf("输出不是合法 YAML: %v", err)
	}
	dns := doc["dns"].(map[string]any)
	filter := stringListOf(t, dns["fake-ip-filter"])
	if !containsStr(filter, "geosite:cn") || !containsStr(filter, "custom.example.com") {
		t.Errorf("GeoSite 可用时 geosite: 条目应保留，实际 %v", filter)
	}
	policy, _ := dns["nameserver-policy"].(map[string]any)
	if _, ok := policy["geosite:cn,private"]; !ok {
		t.Errorf("geosite:cn,private,google 应重写保留国内分类，实际 %v", policy)
	}
	if _, ok := policy["geosite:google"]; ok {
		t.Errorf("geosite:google policy 非国内分类应丢弃，实际 %v", policy)
	}
}

// tunFd=0 时 dns 不被 sanitizeDNS 替换：fake-ip-filter /
// nameserver-policy / sniffer 中引用未定义 rule-provider 的
// rule-set: 条目必须过滤（与 geo 数据是否齐全无关），非法域名
// fake-ip 条目一并剥，rule 模式的 RULE-SET 引用同样查。
func TestStripGeoRulesRuleSetMissing(t *testing.T) {
	withGeoHome(t)
	doc := map[string]any{
		"rules": []any{"MATCH,DIRECT"},
		"rule-providers": map[string]any{
			"present": map[string]any{"type": "http", "behavior": "domain"},
		},
		"sniffer": map[string]any{
			"force-domain": []any{"rule-set:present", "rule-set:missing", "+.example.com"},
		},
		"dns": map[string]any{
			"enable": true,
			"nameserver-policy": map[string]any{
				"rule-set:present,missing": []any{"223.5.5.5"},
				"rule-set:missing":         []any{"223.5.5.5"},
				"+.example.cn":             []any{"223.5.5.5"},
			},
			"fake-ip-filter": []any{
				"rule-set:missing",
				"rule-set:present",
				"invalid..domain",
				"*.lan",
			},
		},
	}
	stripGeoRules(doc)

	force := doc["sniffer"].(map[string]any)["force-domain"].([]any)
	if len(force) != 2 || force[0] != "rule-set:present" || force[1] != "+.example.com" {
		t.Errorf("sniffer force-domain 未定义 rule-set 应剥离，实际 %v", force)
	}
	dns := doc["dns"].(map[string]any)
	policy := dns["nameserver-policy"].(map[string]any)
	if _, ok := policy["rule-set:present"]; !ok {
		t.Errorf("nameserver-policy 混合 rule-set 应重写保留已定义部分，实际 %v", policy)
	}
	if _, ok := policy["rule-set:missing"]; ok {
		t.Errorf("nameserver-policy 未定义 rule-set 应移除，实际 %v", policy)
	}
	if _, ok := policy["+.example.cn"]; !ok {
		t.Errorf("nameserver-policy 普通 key 被误删，实际 %v", policy)
	}
	filter := dns["fake-ip-filter"].([]any)
	if len(filter) != 2 || filter[0] != "rule-set:present" || filter[1] != "*.lan" {
		t.Errorf("fake-ip-filter 未定义 rule-set/非法域名应剥离，实际 %v", filter)
	}

	// rule 模式：RULE-SET 引用未定义 provider 同样剥，GEOSITE 缺数据剥。
	doc2 := map[string]any{
		"rules": []any{"MATCH,DIRECT"},
		"dns": map[string]any{
			"fake-ip-filter-mode": "rule",
			"fake-ip-filter": []any{
				"RULE-SET,missing,real-ip",
				"GEOSITE,cn,real-ip",
				"DOMAIN-SUFFIX,example.com,real-ip",
			},
		},
	}
	stripGeoRules(doc2)
	filter2 := doc2["dns"].(map[string]any)["fake-ip-filter"].([]any)
	if len(filter2) != 1 || filter2[0] != "DOMAIN-SUFFIX,example.com,real-ip" {
		t.Errorf("rule 模式 fake-ip-filter 应只剩普通规则，实际 %v", filter2)
	}
}
