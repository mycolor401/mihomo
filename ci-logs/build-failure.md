# build 失败 @ 2026-12-09T06:08:36Z

- commit: 67187589e962f42e51baa2d4b4d8f188bb482821
- run: 48240233220
- go: go version go1.26.11 linux/amd64
- sdk: /usr/local/lib/android/sdk
- ndk: /usr/local/lib/android/sdk/ndk/27.3.13750724

## 步骤轨迹（最后一行 = 卡住的位置）
```
STEP sdk-env 06:05:20
STEP ndk 06:05:20
STEP gomobile-install 06:05:20
STEP go-get-tool 06:05:25
STEP bind 06:05:26
STEP unit-test 06:07:23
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
> Task :app:mergeDebugResources
> Task :app:createDebugCompatibleScreenManifests
> Task :app:extractDeepLinksDebug
> Task :app:parseDebugLocalResources

> Task :app:processDebugMainManifest FAILED
/home/runner/work/mihomo/mihomo/android/app/src/main/AndroidManifest.xml:44:13-53 Error:
	Attribute activity#com.journeyapps.barcodescanner.CaptureActivity@theme value=(@style/Theme.Mihomo.Scan) from AndroidManifest.xml:44:13-53
	is also present at [com.journeyapps:zxing-android-embedded:4.3.0] AndroidManifest.xml:52:13-54 value=(@style/zxing_CaptureTheme).
	Suggestion: add 'tools:replace="android:theme"' to <activity> element at AndroidManifest.xml:41:9-45:49 to override.

See https://developer.android.com/r/studio-ui/build/manifest-merger for more information about the manifest merger.

gradle/actions: Writing build results to /home/runner/work/_temp/.gradle-actions/build-results/__run_6-1796796448561.json

FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:processDebugMainManifest'.
> Manifest merger failed : Attribute activity#com.journeyapps.barcodescanner.CaptureActivity@theme value=(@style/Theme.Mihomo.Scan) from AndroidManifest.xml:44:13-53
  	is also present at [com.journeyapps:zxing-android-embedded:4.3.0] AndroidManifest.xml:52:13-54 value=(@style/zxing_CaptureTheme).
  	Suggestion: add 'tools:replace="android:theme"' to <activity> element at AndroidManifest.xml:41:9-45:49 to override.

* Try:
> Run with --stacktrace option to get the stack trace.
> Run with --info or --debug option to get more log output.
> Run with --scan to get full insights.
> Get more help at https://help.gradle.org.

BUILD FAILED in 1m 12s
10 actionable tasks: 10 executed
```
