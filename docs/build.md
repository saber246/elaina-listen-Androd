# 构建与安装

在 Android Studio 中打开仓库根目录，选择 Studio Embedded JDK 作为 Gradle JDK，然后同步项目。工程需要 Android SDK Platform 37.0 和 Build-Tools 36.0.0。

在 Windows PowerShell 中也可以直接构建。下方使用标准安装路径，实际路径以本机为准。

```powershell
$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

首次运行会下载 Gradle 发行包和依赖。Wrapper 使用固定发行版本并校验 SHA-256。项目使用 Android Gradle Plugin 9.3.1、Gradle 9.5.0、Kotlin 与 Compose Compiler 2.4.21、Compose BOM 2026.09.00、Activity Compose 1.13.0 和 Navigation Compose 2.9.7。Java 和 Kotlin 的字节码目标为 17。

## 语音资源

构建会下载并校验锁定的 Sherpa-ONNX 1.12.21 AAR。APK 不包含 Matcha 模型资源。安装应用后，在「声音选择」下载语音包。语音包通过大小和 SHA-256 校验后保存在应用私有目录，安装后可离线使用。

默认构建 `arm64-v8a` 手机 APK。在 x86_64 模拟器上运行时，将 `'-PelainaAbi=x86_64'` 加到 Gradle 命令。

Azure 晓晓与云希继续使用应用内的资源区域和密钥。上游 Matcha 模型卡注明训练数据限非商业使用。[Matcha 模型卡](https://huggingface.co/csukuangfj/matcha-icefall-zh-baker) · [Sherpa-ONNX 1.12.21](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.12.21)

## 验证

P4 至 P6 增加 Jsoup 1.24.1、NIO core library desugaring 2.1.5，以及 AndroidX Media3 ExoPlayer 1.11.1。P8 使用 Media3 Session 1.11.1，P9 使用 Room 2.8.5 与 KSP 2.3.12。[Room 发布说明](https://developer.android.com/jetpack/androidx/releases/room) · [KSP 2.3.12](https://github.com/google/ksp/releases/tag/2.3.12)

版本依据见 [AGP 9.3 版本说明](https://developer.android.com/build/releases/agp-9-3-0-release-notes)、[Kotlin Gradle 兼容性表](https://kotlinlang.org/docs/gradle-configure-project.html)和 [Compose 编译器配置](https://developer.android.com/develop/ui/compose/setup-compose-dependencies-and-compiler)。

启动 Android Studio 的模拟器后，可安装并运行界面测试。测试依赖包括 Compose UI Test（由 BOM 管理）、AndroidX Test Runner 1.7.0 和 Espresso 3.7.0。

```powershell
.\gradlew.bat :app:installDebug :app:connectedDebugAndroidTest
```

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

## Windows 一键安装到手机

### 仅构建 ARM64 Debug APK

进入桌面安装器实际使用的原始 `elaina listen` 项目目录，确认当前源码包含本次改动，在 PowerShell 中执行：

```powershell
.\gradlew.bat :app:assembleDebug '-PelainaAbi=arm64-v8a'
```

输出为 `app/build/outputs/apk/debug/app-debug.apk`。此命令不安装到手机。交付时记录提交号、APK 路径、版本与真机验证状态。

### USB 覆盖安装（另行执行）

连接一台 ARM64 手机，解锁并允许 USB 调试。使用桌面的 `install-debug-to-phone.cmd`：它先找脚本所在目录的 `gradlew.bat`，找不到再查找旁边的 `elaina listen` 目录。脚本从选定源码重新构建并核对调试包，再用 ADB 覆盖安装，不会导入任意现成 APK。终端显示 `Success` 后，可核对手机上的版本号。同签名调试版可保留数据升级；签名不一致时不要卸载旧版来规避。

自动化任务不得把 USB 安装当成普通构建的一部分；仅在本次获得安装授权后运行脚本。

## Release APK

Release 使用 R8 混淆与资源压缩，并保留 Sherpa-ONNX 通过 JNI 查找的类。若要生成签名包，在用户目录下的 `.elaina-listen/release-signing.properties` 配置 `storeFile`、`storePassword`、`keyAlias` 和 `keyPassword`。`storeFile` 可以是相对配置文件目录的 PKCS12 路径。其他位置通过环境变量 `ELAINA_RELEASE_SIGNING_FILE` 指定。签名私钥和密码保存在本地。

```powershell
.\gradlew.bat :app:assembleRelease
& "$env:ANDROID_HOME\build-tools\36.0.0\apksigner.bat" verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
```

签名 APK 位于 `app/build/outputs/apk/release/app-release.apk`。未配置签名时生成 `app-release-unsigned.apk`。旧调试 APK 使用调试证书，仍装有旧调试版且需要保留数据的设备可以用新调试包覆盖升级。正式证书用于后续 release 覆盖更新。[Android 应用签名说明](https://developer.android.com/studio/publish/app-signing)
