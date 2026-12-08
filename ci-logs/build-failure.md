# build 失败 @ 2026-12-08T15:47:52Z

- commit: b599ffe4976a7857dcce1c4b1853a54ab56c985e
- run: 48097768491
- go: go version go1.26.11 linux/amd64
- sdk: /usr/local/lib/android/sdk
- ndk: /usr/local/lib/android/sdk/ndk/27.3.13750724

## 步骤轨迹（最后一行 = 卡住的位置）
```
STEP sdk-env 15:47:42
STEP ndk 15:47:42
STEP gomobile-install 15:47:42
STEP go-get-tool 15:47:50
STEP bind 15:47:51
```

## /tmp/sdk-probe.log
```
SDK=/usr/local/lib/android/sdk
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
go: downloading golang.org/x/mod v0.43.0
go: downloading golang.org/x/sync v0.25.0
go: downloading golang.org/x/tools v0.53.0
```

## /tmp/goget.log
```
go: downloading golang.org/x/crypto v0.59.0
go: downloading golang.org/x/net v0.63.0
go: downloading golang.org/x/sys v0.50.0
go: downloading golang.org/x/term v0.48.0
go: downloading golang.org/x/text v0.44.0
go: upgraded go 1.20 => 1.26.0
go: upgraded golang.org/x/crypto v0.33.0 => v0.59.0
go: added golang.org/x/mobile v0.0.0-20261202152028-1141fba19917
go: upgraded golang.org/x/mod v0.20.0 => v0.43.0
go: upgraded golang.org/x/net v0.35.0 => v0.63.0
go: upgraded golang.org/x/sync v0.11.0 => v0.25.0
go: upgraded golang.org/x/sys v0.30.0 => v0.50.0
go: upgraded golang.org/x/term v0.29.0 => v0.48.0
go: upgraded golang.org/x/text v0.22.0 => v0.44.0
go: upgraded golang.org/x/tools v0.24.0 => v0.53.0
```

## /tmp/bind.log
```
/home/runner/work/_temp/21c585be-0027-4186-8a86-fe858c6e61ee.sh: line 4: /bin/gomobile: No such file or directory
```
