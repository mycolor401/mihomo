# build 失败 @ 2026-12-08T14:38:46Z

- commit: 91e5efd0bd4cdaa4910006d04eab20659b802d69
- run: 48083015003
- go: go version go1.26.11 linux/amd64
- sdk: /usr/local/lib/android/sdk
- ndk: /usr/local/lib/android/sdk/ndk/27.3.13750724

## 步骤轨迹（最后一行 = 卡住的位置）
```
STEP sdk-env 14:36:06
STEP ndk 14:36:06
STEP gomobile-install 14:36:06
STEP go-get-tool 14:36:11
STEP bind 14:36:12
STEP unit-test 14:37:28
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
```

## /tmp/test.log
```

Welcome to Gradle 8.11.1!

Here are the highlights of this release:
 - Parallel load and store for Configuration Cache
 - Java compilation errors at the end of the build output
 - Consolidated report for warnings and deprecations

For more details see https://docs.gradle.org/8.11.1/release-notes.html

To honour the JVM settings for this build a single-use Daemon process will be forked. For more on this, please refer to https://docs.gradle.org/8.11.1/userguide/gradle_daemon.html#sec:disabling_the_daemon in the Gradle documentation.
Daemon will be stopped at the end of the build 
> Task :app:checkKotlinGradlePluginConfigurationErrors SKIPPED
> Task :app:preBuild UP-TO-DATE
> Task :app:preDebugBuild UP-TO-DATE
> Task :app:generateDebugResValues
> Task :app:checkDebugAarMetadata
> Task :app:mapDebugSourceSetPaths
> Task :app:generateDebugResources
> Task :app:packageDebugResources
> Task :app:createDebugCompatibleScreenManifests
> Task :app:extractDeepLinksDebug
> Task :app:parseDebugLocalResources
> Task :app:mergeDebugResources
> Task :app:processDebugMainManifest
> Task :app:processDebugManifest
> Task :app:preDebugUnitTestBuild UP-TO-DATE
> Task :app:processDebugManifestForPackage
> Task :app:javaPreCompileDebug
> Task :app:javaPreCompileDebugUnitTest
> Task :app:processDebugResources

> Task :app:compileDebugKotlin FAILED
e: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/data/AppViewModel.kt:81:59 No value passed for parameter 'key'.
e: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/data/AppViewModel.kt:82:54 No value passed for parameter 'key'.
e: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/data/AppViewModel.kt:83:64 No value passed for parameter 'key'.
e: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/HomeScreen.kt:193:79 No parameter with name 'alpha' found.
e: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/vpn/MihomoVpnService.kt:159:46 Unresolved reference 'stat_sys_vpn_ic'.
e: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/vpn/MihomoVpnService.kt:160:14 Unresolved reference 'setContentTitle'.
gradle/actions: Writing build results to /home/runner/work/_temp/.gradle-actions/build-results/__run_6-1796740653899.json

FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:compileDebugKotlin'.
> A failure occurred while executing org.jetbrains.kotlin.compilerRunner.GradleCompilerRunnerWithWorkers$GradleKotlinCompilerWorkAction
   > Compilation error. See log for more details

* Try:
> Run with --stacktrace option to get the stack trace.
> Run with --info or --debug option to get more log output.
> Run with --scan to get full insights.
> Get more help at https://help.gradle.org.

BUILD FAILED in 1m 17s
16 actionable tasks: 16 executed
```
