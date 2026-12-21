# Android Studio 工作流指南

`Android/` 是标准的 Gradle Kotlin DSL 多模块工程（AGP `8.7.3`、Gradle `8.11.1`、Kotlin `2.1.0`、JDK `17`），可直接在 Android Studio 中打开、同步、运行与调试，同时与工作区的 `ws gate` 和 CI 流程保持兼容。

## 1. macOS 首次环境准备

在普通终端中运行一键脚本（安装 Android Studio、Temurin JDK 17、SDK 36 / 26、Build-Tools 36.0.0、Platform-Tools、Emulator 及 API 36 系统镜像，并生成 gitignored 的 `local.properties`）：

```sh
bash Android/scripts/setup-android-studio.sh
```

可选参数：
- `--skip-emulator`：跳过模拟器与系统镜像下载（仅接真机调试时使用）
- `--with-ndk`：额外安装 NDK r28c（仅在需要修改 `localagent/src/main/cpp/` 时需要）

## 2. 在 Android Studio 中打开工程

1. 直接打开 **`DSH-Mizar/Android`** 目录（不要打开工作区根目录）：
   ```sh
   open -a "Android Studio" Android
   ```
2. 检查 **Settings → Build, Execution, Deployment → Build Tools → Gradle**：
   - **Gradle JDK**：选择 **JDK 17**（项目锁定 `jvmToolchain(17)`，AGP 8.7 不接受更高版本 JDK）。
   - **Gradle user home**（推荐）：设为 `<workspace>/Android/.gradle-home`，即可与 `ws gate` / `scripts/release.sh` 共享依赖缓存，避免重复下载。

## 3. 内置共享运行配置（`.run/`）

仓库已在 `Android/.run/` 下提供开箱即用的运行配置（Android Studio 打开即自动识别，不提交 `.idea/`）：

- **`app`**（Android Studio 首次 Sync 自动生成）：编译并安装调试到真机 / AVD
- **`MizarKit JVM Tests`**：秒级运行 `:mizarkit:test`
- **`App Unit Tests`**：运行 `:app:testDebugUnitTest`
- **`Android API 26 Check`**：运行 `:mizarkit-android-api:androidApiCheck`，确保纯 JVM 协议层没有误用 Android API 26 以上的方法
- **`Full Local Gate`**：与 CI `verify` 对齐的一键全量检查（`androidApiCheck` + 单元测试 + `assembleDebug` + `lintDebug`）
- **`Sync LocalAgent Kernel`**：从 `../iOS/LocalKernel/kernel/dist/mizar-kernel.js` 同步并校验 `localagent` 内核产物

## 4. `:mizarkit-android-api` 与 IDE Sync 说明

`:mizarkit-android-api` 为了用 API 26 的 `android.jar` 校验协议层，刻意与 `:mizarkit` 共享 `mizarkit/src/main/kotlin` 源码目录。

- 在 `settings.gradle.kts` 中，Android Studio Gradle Sync（`idea.sync.active=true`）默认跳过该模块，避免触发 IntelliJ 的重复源码根（Duplicate content roots）警告与索引干扰。
- 命令行 `./gradlew :mizarkit-android-api:androidApiCheck`、CI 及工具栏中的 **`Android API 26 Check`** 运行配置都会正常包含并执行该模块。
- 如需在 IDE Sync 中强制挂载，可传 `-PincludeAndroidApiCheck=true`。

## 5. 可选配置与日常边界

- **Firebase 推送（可选）**：无 `app/google-services.json` 时照常编译运行，仅关闭推送；放入该文件后 Sync 即可启用 FCM（已 gitignore）。
- **Debug / Release 覆盖安装**：若真机已装正式签名包，可在 `Android/keystore.properties` 配置签名（gitignored），`app/build.gradle.kts` 会让 `debug` 与 `release` 共用签名以保留配对数据；否则需先卸载再装 Debug 包。
- **视觉快照测试**：普通单测与 UI 测试可在 Android Studio 直接点运行；涉及抓取快照 diff 证据的仪器测试请继续使用 `bash scripts/run-android-emulator-instrumentation.sh`（Gradle 内置 `connectedDebugAndroidTest` 会在结束后卸载 App，清掉快照产物）。
- **原生 QuickJS-NG 重编**：日常编译直接使用 `localagent/src/main/jniLibs/` 中的预编译 16 KB 对齐 `.so`，无需 NDK；仅改动 `localagent/src/main/cpp/**` 后运行 `bash localagent/scripts/build-quickjs.sh`。
- **发版与工作区门禁**：签发发布包继续走 `scripts/release.sh`，提交前门禁继续走 `node tools/workspace/ws.mjs gate --repo android --full`。
