# Mihomo for Android

mihomo（原 Clash.Meta）内核的 Android 图形前端。核心一行不改，直接以 Go 模块形式复用本仓库代码，
通过 `gomobile bind` 打成 AAR 塞进 APK；界面是 Kotlin + Jetpack Compose。

- 内核：本仓库的 `Meta` 分支（Go）
- 界面：Kotlin 2.0 + Jetpack Compose（Material 3）
- 最低系统：Android 8.0（API 26），**不需要 root**，走系统 `VpnService`
- ABI：`arm64-v8a` + `armeabi-v7a`

## 功能

| 页面 | 能力 |
|---|---|
| 概览 | 电源环开关、上下行/连接数、规则·全局·直连切换、当前节点、错误提示 |
| 代理 | 策略组列表（支持嵌套组）、并发测速、节点切换、延迟分级配色 |
| 连接 | 活动连接明细（host / 规则 / 链路 / 流量），单条或全部断开 |
| 配置 | 订阅导入、手动刷新、自动更新（6 小时）、TUN 栈 / MTU / 日志级别 |
| 按应用分流 | 只代理或排除指定应用（从配置页进入） |
| 快捷设置磁贴 | 下拉通知栏一键开关（首次需在 App 内授权 VPN） |
| 日志面板 | 核心 `/logs` SSE 流，按级别着色，最多 500 条 |

## 它是怎么跑起来的

```
┌───────────────────────────────────────────────┐
│ Kotlin 进程                                   │
│                                               │
│  Compose UI ──HTTP──► 127.0.0.1:9090 (核心API)│
│      │                                        │
│  MihomoVpnService                             │
│      ├─ VpnService.Builder → TUN (fd)         │
│      └─ Core.load(path, fd, stack, mtu) ──┐   │
│                                           │   │
│  ┌────────────────────────────────────────┴─┐ │
│  │ libmihomo.aar（gomobile 生成）            │ │
│  │   mihomo.Init / Load / Stop              │ │
│  │   ↓ 解析 YAML → executor.ApplyConfig     │ │
│  │   ↓ sing-tun 接管 fd（file-descriptor）  │ │
│  │   tunnel + dns + rules + outbound        │ │
│  └──────────────────────────────────────────┘ │
└───────────────────────────────────────────────┘
```

三条关键约定：

1. **TUN 只由 App 建**：`VpnService.Builder` 负责地址、路由、DNS，核心只在拿到的 fd 上收发。
   核心里的 `auto-route` / `auto-detect-interface` 强制关闭 —— 普通应用没有改系统路由的权限。
2. **控制面走 RESTful API**：节点、延迟、流量、日志、模式全部从 `127.0.0.1:9090` 拿，
   Kotlin 与 Go 之间不传业务结构体，内核升级时前端零改动。
3. **自身流量不进 TUN**：`addDisallowedApplication(自身包名)`，核心的出站 socket 和 UI 的本地请求
   天然绕过自己的隧道，不需要逐 socket `protect()`，也就没有环路。

## 目录

```
mobile/mobile.go                 gomobile 绑定层（Init / Load / Stop / Version）
mobile/mobile_test.go            绑定层单测（配置注入、分流、默认值）
android/                         Android 工程（独立 Gradle 根）
  app/src/main/java/dev/jishu/mihomo/
    core/Core.kt                 绑定层封装
    vpn/MihomoVpnService.kt      TUN 建立、前台服务、生命周期
    tile/MihomoTileService.kt    快捷设置磁贴
    data/                        Prefs / ConfigStore / ClashApi / AppViewModel / 解析
    ui/                          Compose 界面（概览/代理/连接/配置/应用分流/日志）
  app/src/test/                  JVM 单测（JSON 解析、请求体转义、流量格式化）
  local-repo/                    本地 maven 仓库，放 gomobile 产物（不入库）
.github/workflows/android.yml    CI：verify → bind → test → assembleRelease → 校验
.github/workflows/release.yml    tag 触发：复用 android.yml 并发 Release
.github/ci-release.jks.b64       固定签名 keystore（CI 无 Secret 时使用）
```

## 构建与发版

**发版**：打一个 `v*` 的 tag 即可，`release.yml` 会调用 `android.yml` 完整构建，
校验 APK 通过后自动创建 Release 并把 APK 挂上去。

```bash
git tag v1.0.0 && git push origin v1.0.0
```

也可以手动触发 `Actions → Build Android APK → Run workflow`（只出 artifact，不发 Release）。

**签名**：优先级 `secrets.ANDROID_KEYSTORE_BASE64` → `.github/ci-release.jks.b64` → 临时生成。
固定签名是覆盖升级的前提。仓库内那份是公开的，自用没问题；要分发请换成自己的 keystore 塞进 Secret。

**本地构建**需要 Go 1.26 + NDK r27 + JDK 17：

```bash
go install golang.org/x/mobile/cmd/gomobile@latest
go install golang.org/x/mobile/cmd/gobind@latest
go get -tool golang.org/x/mobile/cmd/gobind@latest   # 新版 gomobile 必需
mkdir -p android/local-repo/dev/jishu/mihomocore/1.0.0
gomobile bind -target=android/arm64,android/arm -androidapi 21 \
  -o android/local-repo/dev/jishu/mihomocore/1.0.0/mihomocore-1.0.0.aar ./mobile

gradle -p android assembleRelease \
  -PkeystorePath=/abs/path/your.jks -PkeystorePassword=*** \
  -PkeyAlias=*** -PkeyPassword=***
```

## 已知限制

- 订阅下载走 App 自己的网络栈（不经隧道），机场有 IP 白名单时需要注意。
- `system` 栈在部分厂商内核上可能不稳，可切 `gvisor`。
- 磁贴首次点击只能把用户带回 App 授权，之后才能一键开关。

## 许可证

内核部分沿用 mihomo 的 GPL-3.0；Android 前端同许可。
