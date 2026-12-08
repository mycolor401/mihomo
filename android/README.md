# Mihomo for Android

mihomo（原 Clash.Meta）内核的 Android 图形前端。核心一行不改，直接以 Go 模块形式复用本仓库代码，
通过 `gomobile bind` 打成 AAR 塞进 APK；界面是 Kotlin + Jetpack Compose。

- 内核：本仓库的 `Meta` 分支（Go）
- 界面：Kotlin 2.0 + Jetpack Compose（Material 3）
- 最低系统：Android 8.0（API 26），**仅 arm64-v8a**
- 权限：**不需要 root**，走系统 `VpnService`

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

三个关键约定：

1. **TUN 只由 App 建**：`VpnService.Builder` 负责地址、路由、DNS，核心只在拿到的 fd 上收发。
   核心里的 `auto-route` / `auto-detect-interface` 强制关闭 —— 普通应用没有改系统路由的权限。
2. **控制面走 RESTful API**：节点、延迟、流量、日志、模式全部从 `127.0.0.1:9090` 拿，
   Kotlin 与 Go 之间不传业务结构体，内核升级时前端零改动。
3. **自身流量不进 TUN**：`addDisallowedApplication(自身包名)`，核心的出站 socket 和 UI 的本地请求
   天然绕过自己的隧道，不需要逐 socket `protect()`，也就没有环路。

## 目录

```
mobile/mobile.go                 gomobile 绑定层（Init / Load / Stop / Version）
android/                         Android 工程（独立 Gradle 根）
  app/src/main/java/dev/jishu/mihomo/
    core/Core.kt                 绑定层封装
    vpn/MihomoVpnService.kt      TUN 建立、前台服务、生命周期
    data/                        Prefs / ConfigStore / ClashApi / AppViewModel
    ui/                          Compose 界面（概览 / 代理 / 配置 / 日志）
  local-repo/                    本地 maven 仓库，放 gomobile 产物（不入库）
.github/workflows/android.yml    CI：gomobile bind + gradle assembleRelease
```

## 本地/CI 构建

CI（推荐）：push 到 `Meta` 分支的 `android/**` 或 `mobile/**`，或手动触发
`Actions → Build Android APK → Run workflow`，产物在该次运行的 Artifacts 里。

手动构建需要：

```bash
# 1. 核心 AAR
go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init
mkdir -p android/local-repo/dev/jishu/mihomocore/1.0.0
gomobile bind -target=android/arm64 -androidapi 21 \
  -o android/local-repo/dev/jishu/mihomocore/1.0.0/mihomocore-1.0.0.aar ./mobile

# 2. APK
gradle -p android assembleRelease \
  -PkeystorePath=/abs/path/your.jks -PkeystorePassword=*** \
  -PkeyAlias=*** -PkeyPassword=***
```

未提供 `keystorePath` 时 release 为未签名产物（可 `assembleDebug` 直接装）。

## 已知限制

- 只编 arm64-v8a（省一半构建时间，覆盖现有设备足够）。
- TUN 转发依赖内核 `sing-tun`，`system` 栈在部分厂商内核上可能需要切 `gvisor`。
- 不支持「只代理部分应用」的图形选择（`include-package` 得自己在配置里写，核心支持）。
- 订阅下载走 App 自己的网络栈（不经隧道），机场有 IP 白名单时需要注意。

## 许可证

内核部分沿用 mihomo 的 GPL-3.0；Android 前端同许可。
