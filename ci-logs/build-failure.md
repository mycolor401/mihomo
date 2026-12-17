# build 失败 @ 2026-12-17T16:00:35Z

- commit: 124f54006578440d30095a99cf43277c06e2f153
- run: 50093574828
- go: go version go1.26.12 linux/amd64
- sdk: /usr/local/lib/android/sdk
- ndk: /usr/local/lib/android/sdk/ndk/27.3.13750724

## 步骤轨迹（最后一行 = 卡住的位置）
```
STEP sdk-env 15:52:52
STEP ndk 15:52:52
STEP gomobile-install 15:52:52
STEP go-get-tool 15:53:01
STEP bind 15:53:03
STEP unit-test 15:55:43
STEP keystore 15:57:53
STEP assemble 15:57:54
STEP verify-apk 16:00:24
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
android-37.2-ext25
android-38.0-beta1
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
go: downloading golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca
go: downloading golang.org/x/mod v0.44.0
go: downloading golang.org/x/sync v0.25.0
go: downloading golang.org/x/tools v0.54.0
```

## /tmp/goget.log
```
go: downloading golang.org/x/crypto v0.61.0
go: downloading golang.org/x/net v0.65.0
go: downloading golang.org/x/sys v0.51.0
go: downloading golang.org/x/term v0.49.0
go: downloading golang.org/x/text v0.45.0
go: upgraded go 1.20 => 1.26.0
go: upgraded golang.org/x/crypto v0.33.0 => v0.61.0
go: added golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca
go: upgraded golang.org/x/mod v0.20.0 => v0.44.0
go: upgraded golang.org/x/net v0.35.0 => v0.65.0
go: upgraded golang.org/x/sync v0.11.0 => v0.25.0
go: upgraded golang.org/x/sys v0.30.0 => v0.51.0
go: upgraded golang.org/x/term v0.29.0 => v0.49.0
go: upgraded golang.org/x/text v0.22.0 => v0.45.0
go: upgraded golang.org/x/tools v0.24.0 => v0.54.0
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
> Task :app:processDebugMainManifest
> Task :app:processDebugManifest
> Task :app:preDebugUnitTestBuild UP-TO-DATE
> Task :app:javaPreCompileDebug
> Task :app:javaPreCompileDebugUnitTest
> Task :app:processDebugManifestForPackage
> Task :app:processDebugResources

> Task :app:compileDebugKotlin
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/AppsScreen.kt:106:35 'val Icons.Filled.ArrowBack: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Filled.ArrowBack.
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/HomeScreen.kt:87:40 'val Icons.Filled.List: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Filled.List.
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/MihomoApp.kt:66:29 'val Icons.Filled.List: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Filled.List.
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/RulesScreen.kt:86:35 'val Icons.Filled.ArrowBack: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Filled.ArrowBack.
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/vpn/MihomoVpnService.kt:394:26 'val allNetworks: (Array<Network!>..Array<out Network!>)' is deprecated. Deprecated in Java.

> Task :app:compileDebugJavaWithJavac NO-SOURCE
> Task :app:bundleDebugClassesToRuntimeJar
> Task :app:bundleDebugClassesToCompileJar
> Task :app:processDebugJavaRes
> Task :app:compileDebugUnitTestKotlin
> Task :app:compileDebugUnitTestJavaWithJavac NO-SOURCE
> Task :app:processDebugUnitTestJavaRes
> Task :app:testDebugUnitTest
gradle/actions: Writing build results to /home/runner/work/_temp/.gradle-actions/build-results/__run_6-1797522951325.json

BUILD SUCCESSFUL in 2m 8s
22 actionable tasks: 22 executed
```

## /tmp/gradle.log
```
To honour the JVM settings for this build a single-use Daemon process will be forked. For more on this, please refer to https://docs.gradle.org/8.11.1/userguide/gradle_daemon.html#sec:disabling_the_daemon in the Gradle documentation.
Daemon will be stopped at the end of the build 
> Task :app:buildKotlinToolingMetadata
> Task :app:checkKotlinGradlePluginConfigurationErrors SKIPPED
> Task :app:preBuild UP-TO-DATE
> Task :app:preReleaseBuild UP-TO-DATE
> Task :app:checkReleaseAarMetadata
> Task :app:generateReleaseResValues FROM-CACHE
> Task :app:mapReleaseSourceSetPaths
> Task :app:generateReleaseResources
> Task :app:packageReleaseResources
> Task :app:parseReleaseLocalResources FROM-CACHE
> Task :app:createReleaseCompatibleScreenManifests
> Task :app:extractDeepLinksRelease FROM-CACHE
> Task :app:processReleaseMainManifest
> Task :app:processReleaseManifest
> Task :app:javaPreCompileRelease FROM-CACHE
> Task :app:extractProguardFiles
> Task :app:mergeReleaseJniLibFolders
> Task :app:processReleaseManifestForPackage
> Task :app:mergeReleaseResources
> Task :app:mergeReleaseNativeLibs
> Task :app:checkReleaseDuplicateClasses
> Task :app:processReleaseResources
> Task :app:mergeReleaseArtProfile

> Task :app:stripReleaseDebugSymbols
Unable to strip the following libraries, packaging them as they are: libandroidx.graphics.path.so, libgojni.so.

> Task :app:mergeReleaseStartupProfile
> Task :app:mergeReleaseShaders
> Task :app:extractReleaseNativeSymbolTables
> Task :app:mergeReleaseNativeDebugMetadata NO-SOURCE
> Task :app:compileReleaseShaders NO-SOURCE
> Task :app:generateReleaseAssets UP-TO-DATE
> Task :app:mergeReleaseAssets
> Task :app:compressReleaseAssets
> Task :app:extractReleaseVersionControlInfo
> Task :app:collectReleaseDependencies
> Task :app:convertLinkedResourcesToProtoRelease
> Task :app:sdkReleaseDependencyData
> Task :app:validateSigningRelease
> Task :app:writeReleaseAppMetadata
> Task :app:writeReleaseSigningConfigVersions

> Task :app:compileReleaseKotlin
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/AppsScreen.kt:106:35 'val Icons.Filled.ArrowBack: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Filled.ArrowBack.
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/HomeScreen.kt:87:40 'val Icons.Filled.List: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Filled.List.
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/MihomoApp.kt:66:29 'val Icons.Filled.List: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Filled.List.
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/ui/RulesScreen.kt:86:35 'val Icons.Filled.ArrowBack: ImageVector' is deprecated. Use the AutoMirrored version at Icons.AutoMirrored.Filled.ArrowBack.
w: file:///home/runner/work/mihomo/mihomo/android/app/src/main/java/dev/jishu/mihomo/vpn/MihomoVpnService.kt:394:26 'val allNetworks: (Array<Network!>..Array<out Network!>)' is deprecated. Deprecated in Java.

> Task :app:compileReleaseJavaWithJavac NO-SOURCE
> Task :app:generateReleaseLintVitalReportModel
> Task :app:mergeReleaseGeneratedProguardFiles
> Task :app:processReleaseJavaRes
> Task :app:expandReleaseArtProfileWildcards
> Task :app:mergeReleaseJavaResource
> Task :app:lintVitalAnalyzeRelease
> Task :app:minifyReleaseWithR8
> Task :app:lintVitalReportRelease
> Task :app:lintVitalRelease
> Task :app:compileReleaseArtProfile
> Task :app:shrinkReleaseRes
> Task :app:convertShrunkResourcesToBinaryRelease
> Task :app:optimizeReleaseResources
> Task :app:packageRelease
> Task :app:createReleaseApkListingFileRedirect
> Task :app:assembleRelease
gradle/actions: Writing build results to /home/runner/work/_temp/.gradle-actions/build-results/__run_7-1797523077959.json

BUILD SUCCESSFUL in 2m 29s
49 actionable tasks: 45 executed, 4 from cache
```
