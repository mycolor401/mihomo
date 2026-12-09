# 穿云 · Android

mihomo（Clash.Meta）内核的 Android 客户端。内核取自本仓库 `Meta` 分支原样编译，
通过 `gomobile bind` 打成 AAR 塞进 APK；界面是 Kotlin + Jetpack Compose。

- 内核：本仓库 `Meta` 分支（Go），一行不用改
- 界面：Kotlin 2.0 + Compose Material 3
- 系统：Android 8.0+（API 26），**不需要 root**
- ABI：`arm64-v8a` / `armeabi-v7a`（分开打包，单包约 31 MB）

## 能干什么

| 页面 | 能力 |
|---|---|
| 概览 | 电源球开关（未连接空心圆 / 连接中旋转弧 / 已连接呼吸波纹）、上下行与连接数、规则·全局·直连 |
| 代理 | 策略组列表、**全部测速**、组内测速、单节点点延迟测速 |
| 连接 | 活动连接明细，可单条或全部断开 |
| 配置 | 订阅导入与刷新、自动更新（6 小时）、TUN 栈 / MTU / 日志级别、按应用分流 |
| 快捷磁贴 | 通知栏一键开关 |

### 订阅兼容性

不再只认 Clash 配置，导入时按这个顺序尝试：

1. **Clash YAML** —— 原样使用（含 `proxies:` / `proxy-groups:` / `proxy-providers:` / `mixed-port:`）
2. **base64 订阅** —— 解码后解析分享链接
3. **纯文本分享链接** —— `ss://` `vmess://` `trojan://` `vless://` `hysteria2://`

2、3 会被自动转成 Clash 配置（生成「自动选择」url-test 组 +「节点选择」select 组 + 基础分流规则），
转换入口在 `data/SubscriptionConverter.kt`，有对应的 JVM 单测。

## 三个设计要点

1. **TUN 只由 App 建**：`VpnService.Builder` 负责地址、路由、DNS，核心只在拿到的 fd 上收发；
   核心侧的 `auto-route` / `auto-detect-interface` 强制关闭（普通应用没有改系统路由的权限）。
2. **内核常驻**：App 一启动就以无 TUN 模式装载配置，**没连 VPN 也能看节点、测速**；
   点连接再用真实 fd 重载成 TUN，断开时降级回无 TUN 而不是关内核。
3. **控制面走 RESTful API**：节点、延迟、流量、连接、日志全部从 `127.0.0.1:9090` 拿，
   Kotlin 与 Go 之间不传业务结构体，内核升级前端零改动。

## 目录

```
mobile/mobile.go                 gomobile 绑定层（Init / Load / Stop / Version）
mobile/mobile_test.go            绑定层单测（config 注入、分流、默认值）
android/app/src/main/java/dev/jishu/mihomo/
  core/Core.kt                   绑定层封装（含 loaded 状态）
  vpn/MihomoVpnService.kt        TUN 建立、前台服务、断开降级
  tile/MihomoTileService.kt      快捷设置磁贴
  data/                          Prefs / ConfigStore / ClashApi / AppViewModel
  data/SubscriptionConverter.kt  任意订阅 → Clash 配置
  ui/                            概览 / 代理 / 连接 / 配置 / 应用分流 / 日志
android/app/src/test/            JVM 单测（JSON 解析、订阅转换、转义、格式化）
.github/workflows/android.yml    CI：verify → bind → test → assembleRelease → 校验
.github/ci-release.jks.b64       固定签名 keystore
```

## 构建与发版

发版：打 `v*` tag，CI 会完整构建、校验并把两个 ABI 的 APK 挂到 Release。

```bash
git tag v1.3.0-android && git push origin v1.3.0-android
```

tag 后缀 `-android` 别省，否则会和上游 mihomo 的 `v1.x` tag 撞。

本地构建需要 Go 1.26 + NDK r27 + JDK 17：

```bash
go install golang.org/x/mobile/cmd/gomobile@latest
go install golang.org/x/mobile/cmd/gobind@latest
go get -tool golang.org/x/mobile/cmd/gobind@latest   # 新版 gomobile 必需
mkdir -p android/local-repo/dev/jishu/mihomocore/1.0.0
gomobile bind -target=android/arm64,android/arm -androidapi 21 \
  -o android/local-repo/dev/jishu/mihomocore/1.0.0/mihomocore-1.0.0.aar ./mobile
gradle -p android assembleRelease -PkeystorePath=...
```

## 已知限制

- 订阅下载走 App 自己的网络栈（不经隧道），机场有 IP 白名单时要注意。
- `system` TUN 栈在部分厂商内核上可能不稳，可在配置页切 `gvisor`。
- 磁贴首次点击只能把用户带回 App 授权，之后才能一键开关。
- 同时只能运行一个 VPN：如果开着 Clash Meta 等其它 VPN，本应用建立 TUN 会失败并提示先关掉。

## 更新日志

| 版本 | 内容 |
|---|---|
| v1.3.0 | 改名「穿云」、云层光柱图标、电源球自绘动画、订阅兼容任意格式、全部测速、VPN 冲突提示 |
| v1.2.0 | 内核常驻（无 TUN 也能看节点）、应用分流页、快捷磁贴、订阅自动更新 |
| v1.1.0 | 跟随系统深浅色 + Material You、按 ABI 拆包降体积、列表性能优化 |
| v1.0.0 | 首个版本：TUN 直通内核、RESTful 控制面、三页 UI |

## 许可证

内核沿用 mihomo 的 GPL-3.0；Android 前端同许可。
