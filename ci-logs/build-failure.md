# build 失败 @ 2026-12-08T14:31:52Z

- commit: f52f1028d27d7c98232d07be3189c868057d6c0a
- run: 48082255629
- go: go version go1.24.13 linux/amd64
- sdk: /usr/local/lib/android/sdk
- ndk: /usr/local/lib/android/sdk/ndk/30.0.16248370

## 步骤轨迹（最后一行 = 卡住的位置）
```
STEP sdk-env 14:31:27
STEP ndk 14:31:28
STEP gomobile-install 14:31:28
STEP bind 14:31:52
```

## /tmp/sdk-probe.log
```
SDK=/usr/local/lib/android/sdk
--- 顶层 ---
build-tools
cmake
cmdline-tools
extras
licenses
ndk
packages-list.txt
platform-tools
platforms
--- platforms ---
android-34
android-34-ext10
android-34-ext11
android-34-ext12
android-34-ext8
android-35
android-35-ext14
android-35-ext15
android-36
android-36-ext18
android-36-ext19
android-36.1
android-37.0
android-37.1
android-37.2
android-37.2-beta1
android-37.2-beta2
android-37.2-beta3
--- build-tools ---
34.0.0
35.0.0
35.0.1
36.0.0
36.1.0
37.0.0
--- ndk ---
27.3.13750724
29.0.14206865
30.0.16248370
```

## /tmp/gomobile-install.log
```
go: downloading golang.org/x/mobile v0.0.0-20261202152028-1141fba19917
go: golang.org/x/mobile@v0.0.0-20261202152028-1141fba19917 requires go >= 1.26.0; switching to go1.26.11
go: downloading go1.26.11 (linux/amd64)
go: downloading golang.org/x/mod v0.43.0
go: downloading golang.org/x/sync v0.25.0
go: downloading golang.org/x/tools v0.53.0
go: golang.org/x/mobile@v0.0.0-20261202152028-1141fba19917 requires go >= 1.26.0; switching to go1.26.11
```

## /tmp/bind.log
```
gomobile bind requires golang.org/x/mobile in the current module, but it is not in the module dependency graph.

Add it with:

	go get -tool golang.org/x/mobile/cmd/gobind

This records a tool directive in go.mod so subsequent go mod tidy runs keep
the dependency. See https://go.dev/doc/modules/managing-dependencies#tools
for details and https://go.dev/issue/77183 for background.
/home/runner/go/bin/gomobile: missing golang.org/x/mobile dependency
```
