# build 失败 @ 2026-12-15T15:48:44Z

- commit: ee2a9386180773f76830fa8996162fae8f8461a8
- run: 49579059190
- go: go version go1.26.11 linux/amd64
- sdk: /usr/local/lib/android/sdk
- ndk: /usr/local/lib/android/sdk/ndk/27.3.13750724

## 步骤轨迹（最后一行 = 卡住的位置）
```
STEP sdk-env 15:41:33
STEP ndk 15:41:33
STEP gomobile-install 15:41:33
STEP go-get-tool 15:41:42
STEP bind 15:41:43
STEP unit-test 15:43:26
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
         > Could not get resource 'https://repo.maven.apache.org/maven2/org/apache/httpcomponents/httpcore/4.4.16/httpcore-4.4.16.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/apache/httpcomponents/httpcore/4.4.16/httpcore-4.4.16.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve org.apache.httpcomponents:httpcore:4.4.16.
         > Could not get resource 'https://plugins.gradle.org/m2/org/apache/httpcomponents/httpcore/4.4.16/httpcore-4.4.16.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/apache/httpcomponents/httpcore/4.4.16/httpcore-4.4.16.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve com.google.jimfs:jimfs:1.1.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools:repository:31.7.3
      > Could not resolve com.google.jimfs:jimfs:1.1.
         > Could not get resource 'https://repo.maven.apache.org/maven2/com/google/jimfs/jimfs/1.1/jimfs-1.1.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/jimfs/jimfs/1.1/jimfs-1.1.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve com.google.jimfs:jimfs:1.1.
         > Could not get resource 'https://plugins.gradle.org/m2/com/google/jimfs/jimfs/1.1/jimfs-1.1.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/jimfs/jimfs/1.1/jimfs-1.1.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve com.sun.activation:javax.activation:1.2.0.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools:repository:31.7.3
      > Could not resolve com.sun.activation:javax.activation:1.2.0.
         > Could not get resource 'https://repo.maven.apache.org/maven2/com/sun/activation/javax.activation/1.2.0/javax.activation-1.2.0.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/sun/activation/javax.activation/1.2.0/javax.activation-1.2.0.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve com.sun.activation:javax.activation:1.2.0.
         > Could not get resource 'https://plugins.gradle.org/m2/com/sun/activation/javax.activation/1.2.0/javax.activation-1.2.0.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/sun/activation/javax.activation/1.2.0/javax.activation-1.2.0.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve org.apache.httpcomponents:httpclient:4.5.14.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.analytics-library:crash:31.7.3
      > Could not resolve org.apache.httpcomponents:httpclient:4.5.14.
         > Could not get resource 'https://repo.maven.apache.org/maven2/org/apache/httpcomponents/httpclient/4.5.14/httpclient-4.5.14.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/apache/httpcomponents/httpclient/4.5.14/httpclient-4.5.14.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve org.apache.httpcomponents:httpclient:4.5.14.
         > Could not get resource 'https://plugins.gradle.org/m2/org/apache/httpcomponents/httpclient/4.5.14/httpclient-4.5.14.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/apache/httpcomponents/httpclient/4.5.14/httpclient-4.5.14.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve net.java.dev.jna:jna-platform:5.6.0.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.analytics-library:shared:31.7.3
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools:sdk-common:31.7.3 > com.android.tools:common:31.7.3
      > Could not resolve net.java.dev.jna:jna-platform:5.6.0.
         > Could not get resource 'https://repo.maven.apache.org/maven2/net/java/dev/jna/jna-platform/5.6.0/jna-platform-5.6.0.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/net/java/dev/jna/jna-platform/5.6.0/jna-platform-5.6.0.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve net.java.dev.jna:jna-platform:5.6.0.
         > Could not get resource 'https://plugins.gradle.org/m2/net/java/dev/jna/jna-platform/5.6.0/jna-platform-5.6.0.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/net/java/dev/jna/jna-platform/5.6.0/jna-platform-5.6.0.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve com.googlecode.juniversalchardet:juniversalchardet:1.0.3.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > androidx.databinding:databinding-compiler-common:8.7.3
      > Could not resolve com.googlecode.juniversalchardet:juniversalchardet:1.0.3.
         > Could not get resource 'https://repo.maven.apache.org/maven2/com/googlecode/juniversalchardet/juniversalchardet/1.0.3/juniversalchardet-1.0.3.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/googlecode/juniversalchardet/juniversalchardet/1.0.3/juniversalchardet-1.0.3.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve com.googlecode.juniversalchardet:juniversalchardet:1.0.3.
         > Could not get resource 'https://plugins.gradle.org/m2/com/googlecode/juniversalchardet/juniversalchardet/1.0.3/juniversalchardet-1.0.3.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/googlecode/juniversalchardet/juniversalchardet/1.0.3/juniversalchardet-1.0.3.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve javax.annotation:javax.annotation-api:1.3.2.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.utp:android-test-plugin-result-listener-gradle-proto:31.7.3
      > Could not resolve javax.annotation:javax.annotation-api:1.3.2.
         > Could not get resource 'https://repo.maven.apache.org/maven2/javax/annotation/javax.annotation-api/1.3.2/javax.annotation-api-1.3.2.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/javax/annotation/javax.annotation-api/1.3.2/javax.annotation-api-1.3.2.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve javax.annotation:javax.annotation-api:1.3.2.
         > Could not get resource 'https://plugins.gradle.org/m2/javax/annotation/javax.annotation-api/1.3.2/javax.annotation-api-1.3.2.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/javax/annotation/javax.annotation-api/1.3.2/javax.annotation-api-1.3.2.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve com.google.auto.value:auto-value-annotations:1.6.2.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build:bundletool:1.17.1
      > Could not resolve com.google.auto.value:auto-value-annotations:1.6.2.
         > Could not get resource 'https://repo.maven.apache.org/maven2/com/google/auto/value/auto-value-annotations/1.6.2/auto-value-annotations-1.6.2.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/auto/value/auto-value-annotations/1.6.2/auto-value-annotations-1.6.2.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve com.google.auto.value:auto-value-annotations:1.6.2.
         > Could not get resource 'https://plugins.gradle.org/m2/com/google/auto/value/auto-value-annotations/1.6.2/auto-value-annotations-1.6.2.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/auto/value/auto-value-annotations/1.6.2/auto-value-annotations-1.6.2.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve com.google.errorprone:error_prone_annotations:2.3.1.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build:bundletool:1.17.1
      > Could not resolve com.google.errorprone:error_prone_annotations:2.3.1.
         > Could not get resource 'https://repo.maven.apache.org/maven2/com/google/errorprone/error_prone_annotations/2.3.1/error_prone_annotations-2.3.1.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/errorprone/error_prone_annotations/2.3.1/error_prone_annotations-2.3.1.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve com.google.errorprone:error_prone_annotations:2.3.1.
         > Could not get resource 'https://plugins.gradle.org/m2/com/google/errorprone/error_prone_annotations/2.3.1/error_prone_annotations-2.3.1.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/errorprone/error_prone_annotations/2.3.1/error_prone_annotations-2.3.1.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve com.google.dagger:dagger:2.28.3.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build:bundletool:1.17.1
      > Could not resolve com.google.dagger:dagger:2.28.3.
         > Could not get resource 'https://repo.maven.apache.org/maven2/com/google/dagger/dagger/2.28.3/dagger-2.28.3.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/dagger/dagger/2.28.3/dagger-2.28.3.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve com.google.dagger:dagger:2.28.3.
         > Could not get resource 'https://plugins.gradle.org/m2/com/google/dagger/dagger/2.28.3/dagger-2.28.3.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/dagger/dagger/2.28.3/dagger-2.28.3.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve org.bitbucket.b_c:jose4j:0.9.5.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build:bundletool:1.17.1
      > Could not resolve org.bitbucket.b_c:jose4j:0.9.5.
         > Could not get resource 'https://repo.maven.apache.org/maven2/org/bitbucket/b_c/jose4j/0.9.5/jose4j-0.9.5.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/bitbucket/b_c/jose4j/0.9.5/jose4j-0.9.5.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve org.bitbucket.b_c:jose4j:0.9.5.
         > Could not get resource 'https://plugins.gradle.org/m2/org/bitbucket/b_c/jose4j/0.9.5/jose4j-0.9.5.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/bitbucket/b_c/jose4j/0.9.5/jose4j-0.9.5.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve org.slf4j:slf4j-api:1.7.30.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build:bundletool:1.17.1
      > Could not resolve org.slf4j:slf4j-api:1.7.30.
         > Could not get resource 'https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/1.7.30/slf4j-api-1.7.30.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/1.7.30/slf4j-api-1.7.30.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve org.slf4j:slf4j-api:1.7.30.
         > Could not get resource 'https://plugins.gradle.org/m2/org/slf4j/slf4j-api/1.7.30/slf4j-api-1.7.30.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/1.7.30/slf4j-api-1.7.30.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve org.jdom:jdom2:2.0.6.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build.jetifier:jetifier-processor:1.0.0-beta10
      > Could not resolve org.jdom:jdom2:2.0.6.
         > Could not get resource 'https://repo.maven.apache.org/maven2/org/jdom/jdom2/2.0.6/jdom2-2.0.6.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/jdom/jdom2/2.0.6/jdom2-2.0.6.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve org.jdom:jdom2:2.0.6.
         > Could not get resource 'https://plugins.gradle.org/m2/org/jdom/jdom2/2.0.6/jdom2-2.0.6.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/org/jdom/jdom2/2.0.6/jdom2-2.0.6.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve commons-codec:commons-codec:1.10.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build:builder:8.7.3
      > Could not resolve commons-codec:commons-codec:1.10.
         > Could not get resource 'https://repo.maven.apache.org/maven2/commons-codec/commons-codec/1.10/commons-codec-1.10.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/commons-codec/commons-codec/1.10/commons-codec-1.10.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve commons-codec:commons-codec:1.10.
         > Could not get resource 'https://plugins.gradle.org/m2/commons-codec/commons-codec/1.10/commons-codec-1.10.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/commons-codec/commons-codec/1.10/commons-codec-1.10.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve com.squareup:javawriter:2.5.0.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build:builder:8.7.3
      > Could not resolve com.squareup:javawriter:2.5.0.
         > Could not get resource 'https://repo.maven.apache.org/maven2/com/squareup/javawriter/2.5.0/javawriter-2.5.0.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/squareup/javawriter/2.5.0/javawriter-2.5.0.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve com.squareup:javawriter:2.5.0.
         > Could not get resource 'https://plugins.gradle.org/m2/com/squareup/javawriter/2.5.0/javawriter-2.5.0.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/squareup/javawriter/2.5.0/javawriter-2.5.0.pom'. Received status code 429 from server: Too Many Requests
   > Could not resolve com.google.code.findbugs:jsr305:3.0.2.
     Required by:
         root project : > com.android.application:com.android.application.gradle.plugin:8.7.3 > com.android.tools.build:gradle:8.7.3 > com.android.tools.build:builder:8.7.3 > com.android.tools.build:apkzlib:8.7.3
      > Could not resolve com.google.code.findbugs:jsr305:3.0.2.
         > Could not get resource 'https://repo.maven.apache.org/maven2/com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2.pom'. Received status code 429 from server: Too Many Requests
      > Could not resolve com.google.code.findbugs:jsr305:3.0.2.
         > Could not get resource 'https://plugins.gradle.org/m2/com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2.pom'.
            > Could not GET 'https://repo.maven.apache.org/maven2/com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2.pom'. Received status code 429 from server: Too Many Requests
> There are 18 more failures with identical causes.

* Try:
> Run with --stacktrace option to get the stack trace.
> Run with --info or --debug option to get more log output.
> Run with --scan to get full insights.
> Get more help at https://help.gradle.org.

BUILD FAILED in 5m 17s
```
