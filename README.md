# LiquidTab

LiquidTab 是适用于 LSPosed 的 Android 液态底栏模块。项目包含模块管理界面、统一玻璃渲染核心和按应用目录组织的适配代码。应用 ID 保持为 `io.github.offlineglass`，用于兼容既有安装和本地设置。

## 特别致谢：kyant0 / AndroidLiquidGlass

特别感谢 [kyant0 的 AndroidLiquidGlass（Backdrop）](https://github.com/Kyant0/AndroidLiquidGlass)。LiquidTab 的液态玻璃折射方案参考、借鉴并改编了该项目的开源实现；这些上游贡献不应被视为 LiquidTab 独创。该项目采用 Apache License 2.0。

LiquidTab 同时使用 Miuix、AndroidX 和 Android 原生渲染能力，并包含自身的原生 View 桥接、动态高光、生命周期管理和应用适配代码。具体许可见 [NOTICE.md](NOTICE.md)。

## 运行条件

- Android 15（API 35）或更高版本
- 已安装并启用 LSPosed；将 LiquidTab 的作用域限制在需要适配的应用
- 建议每次设置应用适配后重启目标应用进程

模块离线运行，不需要账号、网络授权或在线更新。底栏设置通过本地配置接口传递给目标进程。

## 适配范围和版本

测试版与正式版共用一套适配代码。可在[适配版本表](docs/APP_VERSIONS.md)核对记录的应用版本。版本提示仅供参考，实际功能按应用能力启用。

小米相册已纳入两个渠道，位于 HyperOS 分组。系统适配按设备环境启用，非澎湃设备不会收到这些系统包的默认作用域推荐。智能助理（负一屏）继续保留。超级小爱已暂停适配，移动交大已移除。

## 项目结构

- `app/src/main/java/io/github/offlineglass/hook/adapters/<应用键>/`：应用专属配置、适配器、Hook 信号与该应用的工作说明。
- `app/src/main/java/io/github/offlineglass/targets/`：按稳定顺序汇总应用配置，并管理正式列表和查找。
- `app/src/main/java/io/github/offlineglass/hook/`：模块入口、适配调度、通用导航发现和共享宿主/绘制生命周期。
- `app/src/main/java/io/github/offlineglass/rendering/`：跨应用共享的液态玻璃、模糊和材质绘制实现。
- `app/src/main/java/io/github/offlineglass/config/`：模块及目标应用共用的配置协议、默认值和本地存储。
- `app/src/main/java/io/github/offlineglass/ui/`：模块主页、应用列表、设置页和说明二级页面。
- `xposed-stubs/`：仅供编译使用的 Xposed API 最小接口声明；不会打包进 APK。
- `design/`、`docs/`：设计规范和开发文档。

## 构建与检查

使用 JDK 21、Android SDK 37.1、Build Tools 37.0.0、NDK r30、Python 3、PowerShell 7 和 Flutter 着色器工具。在已备好 Gradle 依赖的 Windows 环境下，执行以下命令进行本地检查和未签名构建。

```powershell
py -3 -B tools/release.py check
.\gradlew.bat :app:assembleRelease --offline --max-workers=1
py -3 -B tools/release.py check --unsigned --apk app/build/outputs/apk/release/app-release-unsigned.apk
```

渠道、版本同步、签名及验收流程见[发版说明](RELEASE.md)。私钥和设备数据不随源码分发。

## 开源与第三方材料

LiquidTab 源码按 GNU GPL v3 发布，完整文本见 `LICENSE`。直接依赖及授权说明见 `NOTICE.md`。随 APK 使用的若干应用导航图标属于第三方应用素材，详见 `THIRD_PARTY_ASSETS.md`；本项目许可证不授予这些素材的额外权利。请在公开分发前确认相关素材的授权范围。

本工程不包含第三方应用 APK、反编译输出、用户数据、签名密钥或设备调试记录。赞赏码由项目作者提供，仅用于模块说明页。


