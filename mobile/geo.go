package mihomo

import (
	"os"
	"strings"
	"sync"

	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/component/geodata"
	"github.com/metacubex/mihomo/component/mmdb"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

// geo 数据可用性与规则降级。
//
// 为什么必须做：GEOIP / GEOSITE / IP-ASN 等规则在构造时（NewGEOIP /
// NewGEOSITE / NewIPASN）会调 geodata.InitGeoIP / InitGeoSite / InitASN，
// 文件缺失或损坏时内核会在配置解析里**同步下载**（单次超时 90 秒），
// 网络不好就把启动卡死；下载再失败则整份配置加载失败。更糟的是
// mmdb.IPInstance / ASNInstance 打开失败直接 log.Fatalln 进程退出。
//
// 我们的 APK 不打包这些数据，geoip.metadb + GeoSite.dat 由 App 侧
// GeoDataManager 下载（ASN.mmdb 根本不下载）。所以装载前先判定每个
// 数据文件「存在且可解析」，不可用的就把依赖它的规则/配置项剥掉降级，
// 其余原样保留；数据下载完成后 App 侧重载配置，规则自动恢复。
// 剥离只是本次装载的临时措施，不写回订阅原文。

// geoAvailability 三类 geo 数据当前是否可用（存在且可解析）。
type geoAvailability struct {
	geoIP   bool // geoip.metadb（geodata-mode 已强制 false，不看 GeoIP.dat）
	geoSite bool // GeoSite.dat
	asn     bool // ASN.mmdb，App 不下载，通常恒为 false
}

// geoFileStamp 文件指纹：路径 + 大小 + 修改时间。
// 路径也要算进去：Country.mmdb 换成 geoip.metadb 时大小/mtime 可能撞上，
// 但内核实际打开的是另一个文件，必须当作变化处理。
type geoFileStamp struct {
	path        string
	size        int64
	modUnixNano int64
	exists      bool
}

func stampOf(path string) geoFileStamp {
	if path == "" {
		return geoFileStamp{}
	}
	st, err := os.Stat(path)
	if err != nil || st.IsDir() {
		return geoFileStamp{path: path}
	}
	return geoFileStamp{
		path:        path,
		size:        st.Size(),
		modUnixNano: st.ModTime().UnixNano(),
		exists:      true,
	}
}

type geoVerifyEntry struct {
	stamp geoFileStamp
	ok    bool
}

var (
	// geoMu 串行化「检测变化 → 清缓存 → 校验 → 更新指纹」整段，
	// 避免两次 Load 交错时拿旧指纹判新文件。Load 本身有 mu 串行，
	// 这里再加一层是防 TestConfig 等路径将来也调到。
	geoMu       sync.Mutex
	geoVerify   = map[string]geoVerifyEntry{}
	geoLastSeen = map[string]geoFileStamp{}
)

// cachedVerify 按指纹缓存校验结果：文件没变就不重复解析。
// GeoSite 校验要实际解一遍 CN 列表、mmdb 校验要 mmap 打开，
// 每次 Load（切节点/刷新订阅都会触发）全量重做纯属浪费。
// 调用方须持有 geoMu。
func cachedVerify(stamp geoFileStamp, verify func() bool) bool {
	if !stamp.exists || stamp.size == 0 {
		return false
	}
	if e, ok := geoVerify[stamp.path]; ok && e.stamp == stamp {
		return e.ok
	}
	ok := verify()
	geoVerify[stamp.path] = geoVerifyEntry{stamp: stamp, ok: ok}
	return ok
}

// refreshGeoAvailability 检测 geo 文件变化、失效内核缓存，并返回可用性。
//
// 缓存失效为什么放在这里、且必须在 ParseWithBytes 之前：
//   - GeoSite 匹配器走 singleflight 且 StoreResult，文件更新后不清缓存，
//     新规则拿到的还是旧数据的匹配器；更隐蔽的是 geodata.Verify 本身
//     也走这条缓存——不清就校验，损坏的新文件会被旧的成功结果判成可用。
//   - mmdb 的 IPInstance/ASNInstance 是 sync.Once 单例，文件换了不清
//     Once 就永远读旧 mmap。ReloadIP/ReloadASN 只是重置 Once，
//     下次用时重新打开文件；但若新文件缺失/损坏就重置，下一次
//     IPInstance 会 log.Fatalln 退出进程，所以只在新文件校验通过时重置。
//     旧 reader 的 mmap 不主动关：流量匹配可能正在并发用它，关掉有
//     崩溃风险；代价是每次 geo 更新漏一个 mmap，更新频率极低，可接受。
func refreshGeoAvailability() geoAvailability {
	geoMu.Lock()
	defer geoMu.Unlock()

	// Path.MMDB()/GeoSite()/ASN() 会扫描 home 目录并顺带把
	// C.GeoipName/GeositeName/ASNName 同步成实际文件名（大小写变体），
	// geodata.Verify 按 GeositeName 分发，调用前必须先走这一步。
	mmdbStamp := stampOf(C.Path.MMDB())
	siteStamp := stampOf(C.Path.GeoSite())
	asnStamp := stampOf(C.Path.ASN())

	changed := map[string]bool{}
	for name, stamp := range map[string]geoFileStamp{
		"mmdb": mmdbStamp, "geosite": siteStamp, "asn": asnStamp,
	} {
		if geoLastSeen[name] != stamp {
			changed[name] = true
		}
	}
	if len(changed) > 0 {
		// 先清缓存再校验，顺序不能反（见上）。
		// ClearGeoIPCache 虽然 geodata-mode=false 时用不上，
		// 但清掉无害，防将来模式变化时残留旧匹配器。
		geodata.ClearGeoSiteCache()
		geodata.ClearGeoIPCache()
	}

	avail := geoAvailability{
		geoIP: cachedVerify(mmdbStamp, func() bool {
			return mmdb.Verify(mmdbStamp.path)
		}),
		geoSite: cachedVerify(siteStamp, func() bool {
			// Verify 实际加载 CN 列表验证可解析；文件完好但没有 CN
			// 也判不可用——与内核 InitGeoSite 的判定一致。
			return geodata.Verify(C.GeositeName) == nil
		}),
		asn: cachedVerify(asnStamp, func() bool {
			return mmdb.Verify(asnStamp.path)
		}),
	}

	if changed["mmdb"] && avail.geoIP {
		mmdb.ReloadIP()
	}
	if changed["asn"] && avail.asn {
		mmdb.ReloadASN()
	}

	geoLastSeen["mmdb"] = mmdbStamp
	geoLastSeen["geosite"] = siteStamp
	geoLastSeen["asn"] = asnStamp

	if len(changed) > 0 {
		log.Infoln("[APP] geo 数据状态: geoip=%v geosite=%v asn=%v", avail.geoIP, avail.geoSite, avail.asn)
	}
	return avail
}

// stripGeoRules 剥离依赖不可用 geo 数据的规则与配置项。
//
// 入口不止顶层 rules：SRC-GEOIP、IP-ASN/SRC-IP-ASN、逻辑规则
// AND/OR/NOT 内嵌、SUB-RULE 条件与 sub-rules 列表、inline classical
// rule-provider 的 payload、sniffer 的 force/skip-domain（geosite:）与
// skip-src/dst-address（geoip:）、dns 的 fallback-filter /
// nameserver-policy / fake-ip-filter（tunFd=0 时 dns 不会被
// sanitizeDNS 整体替换，这些项会原样进内核）——它们最终都汇到
// NewGEOIP/NewGEOSITE/NewIPASN，漏任何一个都会同步下载或整载失败。
func stripGeoRules(doc map[string]any) {
	avail := refreshGeoAvailability()
	// 注意不能因 geo 数据齐全就整段跳过：dns/sniffer 里引用未定义
	// rule-provider 的 rule-set: 条目与 geo 数据无关，漏过同样整载失败，
	// stripSnifferGeo/stripDNSGeo 内部按可用性自行决定剥不剥 geo 项。
	ruleProviders := ruleProviderBehaviors(doc)

	if rules, ok := doc["rules"].([]any); ok && len(rules) > 0 {
		kept := filterGeoRuleList(rules, avail, "rules")
		// 全被剥光了就补 MATCH 兜底，否则流量不会走代理
		if len(kept) == 0 {
			if target := defaultGroupName(doc); target != "" {
				kept = append(kept, "MATCH,"+target)
			}
		}
		doc["rules"] = kept
	}

	if subs, ok := doc["sub-rules"].(map[string]any); ok {
		for name, v := range subs {
			if list, ok := v.([]any); ok {
				// 剥空了也保留 key（空列表）：删掉 key 会让引用它的
				// SUB-RULE 规则报 sub-rule not found，整份配置加载失败；
				// 空列表内核可解析、永不命中，是安全的降级。
				subs[name] = filterGeoRuleList(list, avail, "sub-rules["+name+"]")
			}
		}
	}

	stripInlineClassicalProviders(doc, avail)
	stripSnifferGeo(doc, avail, ruleProviders)
	stripDNSGeo(doc, avail, ruleProviders)
}

// filterGeoRuleList 过滤规则列表，非字符串元素原样保留（不该由我们判死刑，
// 交给内核解析报错）。
func filterGeoRuleList(list []any, avail geoAvailability, where string) []any {
	kept := make([]any, 0, len(list))
	for _, r := range list {
		s, ok := r.(string)
		if ok && ruleNeedsUnavailableGeo(s, avail) {
			log.Warnln("[APP] 跳过 %s 规则（缺 geo 数据文件）: %s", where, s)
			continue
		}
		kept = append(kept, r)
	}
	return kept
}

// stripInlineClassicalProviders 剥 inline classical rule-provider payload
// 里的 geo 规则。http/file 型 provider 的内容不在配置里、装载前看不到，
// 无法在此处理（见报告残留项）；inline 的就在手边，顺手剥掉。
func stripInlineClassicalProviders(doc map[string]any, avail geoAvailability) {
	provs, ok := doc["rule-providers"].(map[string]any)
	if !ok {
		return
	}
	for name, v := range provs {
		pm, ok := v.(map[string]any)
		if !ok {
			continue
		}
		typ, _ := pm["type"].(string)
		behavior, _ := pm["behavior"].(string)
		if !strings.EqualFold(typ, "inline") || !strings.EqualFold(behavior, "classical") {
			continue
		}
		if list, ok := pm["payload"].([]any); ok {
			pm["payload"] = filterGeoRuleList(list, avail, "rule-providers["+name+"].payload")
		}
	}
}

// stripSnifferGeo 剥 sniffer 里 geosite:/geoip: 形式的条目。
// parseSniffer 不看 enable 与否都会解析 force/skip-domain 与
// skip-src/dst-address，禁用状态下也不能留。
func stripSnifferGeo(doc map[string]any, avail geoAvailability, ruleProviders map[string]string) {
	sniffer, ok := doc["sniffer"].(map[string]any)
	if !ok {
		return
	}
	for _, key := range []string{"force-domain", "skip-domain"} {
		if list, ok := sniffer[key].([]any); ok {
			sniffer[key] = filterGeoDomainList(list, avail, ruleProviders, "sniffer."+key)
		}
	}
	for _, key := range []string{"skip-src-address", "skip-dst-address"} {
		if list, ok := sniffer[key].([]any); ok {
			sniffer[key] = filterGeoIPList(list, avail, "sniffer."+key)
		}
	}
}

// stripDNSGeo 剥 dns 里依赖 geo 数据的项。
// tunFd>0 时 dns 已被 sanitizeDNS 整体替换成无 geo 的版本，这里是 no-op；
// tunFd=0（无 TUN 重载/仅 mixed 端口）时订阅的 dns 原样进内核，必须剥。
func stripDNSGeo(doc map[string]any, avail geoAvailability, ruleProviders map[string]string) {
	dns, ok := doc["dns"].(map[string]any)
	if !ok {
		return
	}

	if ff, ok := dns["fallback-filter"].(map[string]any); ok {
		if !avail.geoIP {
			if on, _ := ff["geoip"].(bool); on {
				// geoip-code 缺省时内核默认 CN；写 lan 时 NewGEOIP 特判
				// 不需要数据文件，可以保留。
				code, _ := ff["geoip-code"].(string)
				if !strings.EqualFold(strings.TrimSpace(code), "lan") {
					ff["geoip"] = false
					log.Warnln("[APP] 关闭 dns.fallback-filter.geoip（缺 geoip 数据文件）")
				}
			}
		}
		if !avail.geoSite {
			if _, exists := ff["geosite"]; exists {
				delete(ff, "geosite")
				log.Warnln("[APP] 移除 dns.fallback-filter.geosite（缺 GeoSite.dat）")
			}
		}
	}

	// nameserver-policy 的 key 形如 "geosite:cn" 或 "geosite:cn,google"，
	// 整条 key 都依赖 GeoSite.dat，缺失时整条删；"rule-set:a,b" 引用
	// 未定义/ipcidr provider 时只保留合格子项，全部不合格整条删。
	for _, key := range []string{"nameserver-policy", "proxy-server-nameserver-policy"} {
		policy, ok := dns[key].(map[string]any)
		if !ok {
			continue
		}
		for k := range policy {
			trimmed := strings.TrimSpace(k)
			lower := strings.ToLower(trimmed)
			switch {
			case strings.HasPrefix(lower, "geosite:") && !avail.geoSite:
				delete(policy, k)
				log.Warnln("[APP] 移除 dns.%s 条目（缺 GeoSite.dat）: %s", key, k)
			case strings.HasPrefix(lower, "rule-set:"):
				kept := keptRuleSetNames(trimmed[len("rule-set:"):], ruleProviders, "dns."+key+" 条目")
				if len(kept) == 0 {
					delete(policy, k)
				} else if rewritten := "rule-set:" + strings.Join(kept, ","); rewritten != k {
					policy[rewritten] = policy[k]
					delete(policy, k)
				}
			}
		}
	}

	if list, ok := dns["fake-ip-filter"].([]any); ok {
		// rule 模式条目是规则形式，只查 geo/rule-set 引用；
		// blacklist/whitelist 是域名模式，非法域名条目一并剥
		// （留着内核 parseDomain 整份配置加载失败）。
		mode, _ := dns["fake-ip-filter-mode"].(string)
		ruleMode := strings.EqualFold(strings.TrimSpace(mode), "rule")
		kept := make([]any, 0, len(list))
		for _, e := range list {
			s, ok := e.(string)
			if !ok {
				kept = append(kept, e)
				continue
			}
			trimmed := strings.TrimSpace(s)
			lower := strings.ToLower(trimmed)
			switch {
			case strings.HasPrefix(lower, "geosite:"):
				if !avail.geoSite {
					log.Warnln("[APP] 跳过 dns.fake-ip-filter 条目（缺 GeoSite.dat）: %s", s)
					continue
				}
				kept = append(kept, e)
			case strings.HasPrefix(lower, "rule-set:"):
				names := keptRuleSetNames(trimmed[len("rule-set:"):], ruleProviders, "dns.fake-ip-filter 条目")
				if len(names) == 0 {
					continue
				}
				kept = append(kept, "rule-set:"+strings.Join(names, ","))
			case ruleMode:
				// 规则模式两种 geo 写法都要认："GEOSITE,cn,real-ip"
				// 与 "RULE-SET,名,real-ip"（后者引用未定义 provider 整载失败）。
				if ruleNeedsUnavailableGeo(s, avail) {
					log.Warnln("[APP] 跳过 dns.fake-ip-filter 条目（缺 geo 数据文件）: %s", s)
					continue
				}
				if typ, payload, _ := strings.Cut(trimmed, ","); strings.EqualFold(strings.TrimSpace(typ), "RULE-SET") {
					name, _, _ := strings.Cut(payload, ",")
					if len(keptRuleSetNames(strings.TrimSpace(name), ruleProviders, "dns.fake-ip-filter 条目")) == 0 {
						continue
					}
				}
				kept = append(kept, e)
			default:
				// 没写 mode 却贴了规则形式条目（"GEOSITE,cn,real-ip"）：
				// 仍按规则查 geo/rule-set 引用，其余原样保留不转换
				// （whitelist 语义下转换会反转含义）。
				if isFakeIPRuleForm(s) {
					if ruleNeedsUnavailableGeo(s, avail) {
						log.Warnln("[APP] 跳过 dns.fake-ip-filter 条目（缺 geo 数据文件）: %s", s)
						continue
					}
					if typ, payload, _ := strings.Cut(trimmed, ","); strings.EqualFold(strings.TrimSpace(typ), "RULE-SET") {
						name, _, _ := strings.Cut(payload, ",")
						if len(keptRuleSetNames(strings.TrimSpace(name), ruleProviders, "dns.fake-ip-filter 条目")) == 0 {
							continue
						}
					}
					kept = append(kept, e)
					continue
				}
				if keptEntry, ok := filterDomainPatternEntry(s, avail, ruleProviders); ok {
					kept = append(kept, keptEntry)
				}
			}
		}
		dns["fake-ip-filter"] = kept
	}
}

// filterGeoDomainList 过滤 parseDomain 形式的列表（geosite:/rule-set: 条目）。
// 普通条目原样保留不做域名校验：sniffer skip-domain 里有 "Mijia Cloud"
// 这类带空格的合法条目，校验会误剥。
func filterGeoDomainList(list []any, avail geoAvailability, ruleProviders map[string]string, where string) []any {
	kept := make([]any, 0, len(list))
	for _, e := range list {
		s, ok := e.(string)
		if !ok {
			kept = append(kept, e)
			continue
		}
		trimmed := strings.TrimSpace(s)
		lower := strings.ToLower(trimmed)
		switch {
		case strings.HasPrefix(lower, "geosite:") && !avail.geoSite:
			log.Warnln("[APP] 跳过 %s 条目（缺 GeoSite.dat）: %s", where, s)
		case strings.HasPrefix(lower, "rule-set:"):
			names := keptRuleSetNames(trimmed[len("rule-set:"):], ruleProviders, where+" 条目")
			if len(names) > 0 {
				kept = append(kept, "rule-set:"+strings.Join(names, ","))
			}
		default:
			kept = append(kept, e)
		}
	}
	return kept
}

// filterGeoIPList 过滤 parseIPCIDR 形式的列表（geoip: 条目）。
// "geoip:lan,cn" 这种混合写法只去掉需要数据的部分、保留 lan，
// 不整条误删。
func filterGeoIPList(list []any, avail geoAvailability, where string) []any {
	kept := make([]any, 0, len(list))
	for _, e := range list {
		s, ok := e.(string)
		if !ok || avail.geoIP {
			kept = append(kept, e)
			continue
		}
		trimmed := strings.TrimSpace(s)
		if !strings.HasPrefix(strings.ToLower(trimmed), "geoip:") {
			kept = append(kept, e)
			continue
		}
		var lan []string
		for _, sub := range strings.Split(trimmed[len("geoip:"):], ",") {
			if strings.EqualFold(strings.TrimSpace(sub), "lan") {
				lan = append(lan, "lan")
			}
		}
		if len(lan) == 0 {
			log.Warnln("[APP] 跳过 %s 条目（缺 geoip 数据文件）: %s", where, s)
			continue
		}
		kept = append(kept, "geoip:"+strings.Join(lan, ","))
	}
	return kept
}

// ruleNeedsUnavailableGeo 判断一条规则是否依赖当前不可用的 geo 数据。
// 按规则类型解析，不做子串匹配——DOMAIN-REGEX 的 payload 里出现
// "GEOIP," 字样不该被误剥。
func ruleNeedsUnavailableGeo(rule string, avail geoAvailability) bool {
	return fragmentNeedsUnavailableGeo(strings.TrimSpace(rule), avail, 0)
}

// fragmentNeedsUnavailableGeo 处理规则片段：顶层规则、逻辑规则内嵌的
// "(GEOIP,CN)"、以及 "((GEOIP,CN),(DOMAIN,x))" 这种括号组列表。
func fragmentNeedsUnavailableGeo(s string, avail geoAvailability, depth int) bool {
	if s == "" || depth > 16 {
		return false
	}
	if strings.HasPrefix(s, "(") {
		groups, ok := topLevelGroups(s)
		if !ok {
			// 括号不配平：内核解析必然整载失败。含 geo 规则字样时
			// 直接剥掉降级，比让整份配置陪葬好。
			return malformedNeedsUnavailableGeo(s, avail)
		}
		for _, g := range groups {
			if fragmentNeedsUnavailableGeo(strings.TrimSpace(g), avail, depth+1) {
				return true
			}
		}
		return false
	}

	tp, rest, _ := strings.Cut(s, ",")
	switch strings.ToUpper(strings.TrimSpace(tp)) {
	case "GEOIP", "SRC-GEOIP":
		payload, _, _ := strings.Cut(rest, ",")
		// GEOIP,LAN / SRC-GEOIP,LAN 内核特判（isLan 纯地址判断），
		// NewGEOIP 对 lan 直接返回、不碰数据文件，误剥会让局域网
		// 直连规则消失。payload 大小写不敏感（内核 ToLower 后比对）。
		if strings.EqualFold(strings.TrimSpace(payload), "lan") {
			return false
		}
		return !avail.geoIP
	case "GEOSITE":
		return !avail.geoSite
	case "IP-ASN", "SRC-IP-ASN":
		// ASN.mmdb App 不下载，缺失时只能剥；将来若下载了，
		// avail.asn 变 true 后自动恢复。
		return !avail.asn
	case "AND", "OR", "NOT", "SUB-RULE":
		// rest 形如 "((GEOIP,CN),(DOMAIN,x)),目标" 或 "(GEOIP,CN),子规则名"，
		// 只看括号组部分，尾巴上的目标不参与判断。
		return fragmentNeedsUnavailableGeo(strings.TrimSpace(rest), avail, depth+1)
	}
	return false
}

// topLevelGroups 提取字符串里顶层括号组的内容（不含括号本身）。
// 与内核 logic.format 一样朴素数括号：逻辑规则里 DOMAIN-REGEX 的
// payload 带括号本来就会让内核误解析，这里保持同一语义。
// 括号不配平时 ok=false。
func topLevelGroups(s string) (groups []string, ok bool) {
	depth := 0
	start := -1
	for i := 0; i < len(s); i++ {
		switch s[i] {
		case '(':
			if depth == 0 {
				start = i
			}
			depth++
		case ')':
			depth--
			if depth < 0 {
				return nil, false
			}
			if depth == 0 && start >= 0 {
				groups = append(groups, s[start+1:i])
				start = -1
			}
		}
	}
	if depth != 0 {
		return nil, false
	}
	return groups, true
}

// malformedNeedsUnavailableGeo 括号不配平时的保守判断：
// 出现不可用 geo 类型的内嵌字样就剥。
func malformedNeedsUnavailableGeo(s string, avail geoAvailability) bool {
	upper := strings.ToUpper(s)
	if !avail.geoIP && (strings.Contains(upper, "(GEOIP,") || strings.Contains(upper, "(SRC-GEOIP,")) {
		return true
	}
	if !avail.geoSite && strings.Contains(upper, "(GEOSITE,") {
		return true
	}
	if !avail.asn && (strings.Contains(upper, "(IP-ASN,") || strings.Contains(upper, "(SRC-IP-ASN,")) {
		return true
	}
	return false
}

// degradeGeoConfig 对原始配置做 geo 相关降级后重新序列化，
// 供 TestConfig 在解析校验前使用（Load 路径在 buildConfig 里做同样的事）。
func degradeGeoConfig(raw []byte) ([]byte, error) {
	var doc map[string]any
	if err := yaml.Unmarshal(raw, &doc); err != nil {
		return nil, err
	}
	if doc == nil {
		return raw, nil
	}
	doc["geodata-mode"] = false
	delete(doc, "geox-url")
	doc["geo-auto-update"] = false
	stripGeoRules(doc)
	return yaml.Marshal(doc)
}
