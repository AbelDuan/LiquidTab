# 补丁清单

基线：见 [`upstream-base`](upstream-base)。

## 小红书

| 提交 | 说明 |
| --- | --- |
| `0db21fa` `fix(xhs): hide native search hint layer` | 只隐藏搜索图标时，9.50/9.55 顶栏会剩一个带背景的搜索胶囊（提示文案或热词）。新增 `XhsSearchChrome`，按结构隐藏整层/胶囊。 |
| `5b76f2e` `fix(xhs): discover native search capsule in tab band` | 9.55 的放大镜是 `TextView` 的 compound drawable，不是独立图标；改为扫描顶栏带内、标签右侧、带背景的文字胶囊。 |
| `f8be902` `feat(xhs): support PadHomeTabLayout` | 内屏走 `PadHomeTabLayout`，与 `HomeTabLayout` 是兄弟类；补 hook，否则内屏完全退回原生头部。 |

## 共享判定：底栏深浅

| 提交 | 说明 |
| --- | --- |
| `fix(theme): take the bar tone from the page, not the night switch` | AUTO 分支最后一格改为 `pagePaintedDark() ?: detectedContentDark ?: systemNightMode()`；新增不看主题属性的页面底色采样，拼多多这类没有深色模式的应用不再被画成黑栏。 |
| `fix(theme): let the window's own pixels decide the bar tone` | AUTO 收敛成一条链：应用判定 → 窗口像素 → 页面底色 → 主题底色 → 文字明暗 → 系统开关。新增 `barPixelDark()`（PixelCopy 读底栏上方 16dp），修掉小红书/B 站（采样没被走到）和高德（地图页面没有可读背景）在系统深色下的黑栏。 |

| `fix(theme): keep one bar tone and follow the app's own mode` | AUTO 收敛为 `resolveAutoDarkMode ?: appThemeNight()`：只看本进程 uiMode，删掉 custom.10/11 的页面采样与 PixelCopy 探针；文字明暗扫描只对声明 `usesContentDarkMode` 的应用运行；米家去掉 `themeFollowsSystem`。修掉滚动时底栏反复变色。 |

| `fix(theme): settle on the page surface with uiMode as fallback` | 定案：`resolveAutoDarkMode ?: pagePaintedDark() ?: appThemeNight()`。页面底色只读不透明背景、滚动不变；uiMode 只作兜底（Android 会把夜间配置下发给所有进程，包括不实现深色的应用）。像素探针与文字明暗退出裁决。 |

| `fix(theme): decide the tone from the window background` | 定案：`resolveAutoDarkMode ?: themePageDark() ?: appThemeNight()`，`themePageDark()` 解析 `windowBackground`（其次 `colorBackground`）并缓存 300ms。实机日志证明 windowBackground 与页面一致（拼多多白、微信深、高德浅、米家浅），而 colorBackground/uiMode 在深色系统下一律判深。祖先背景扫描等采样全部退出裁决。 |

| `fix(theme): one rule - the app's own mode` | 最终定案：`resolveAutoDarkMode ?: appThemeNight()`。拼多多当时本就是深色模式（顶栏/状态栏黑，只是商品图白），页面底色不能代表应用状态；所有页面/窗口/像素推断退出裁决，底栏随应用模式稳定不变。 |

| `revert(meituan): keep the app's own bar on the embedded 外卖 page` | 撤回对内嵌外卖页的适配：四种方案均不达标（绑定失败 / 空栏 / 图标偏小 / 内容重复），适配器与共享层回到 custom.16 状态。美团主页仍是悬浮栏，「外卖」页用应用自己的底栏。 |

| `perf(config): drop the provider's duplicate cold-start work` | `SettingsProvider.onCreate` 重复执行 `LiquidTabApplication.onCreate` 已做过的初始化（Application 必先于 provider 创建），删除；后台进程本身是 provider 按需拉起的空缓存进程（PSS 21MB、CPU 0），拆分进程未采用（跨进程 prefs 缓存会读到旧配置）。 |

| `chore(config): drop the provider-call diagnostic` | 定位「后台唤醒偏高」用的临时 caller 日志（`LiquidTabCfgCall`）已移除。根因：桌面 `com.miui.home` 反复 acquire `home_native_endpoint`，模块进程每次都被 HyperOS `umms_selfcheck` 回收后重启；已用 Doze 白名单 + 后台运行权限解决。 |

| `build: match upstream version identifiers` | `applicationId`/`namespace`/`versionCode`/`versionName` 与上游 `v2.2.0` 完全一致（226 / 2.2.0）；本 fork 的补丁级移入 `fork/patch.properties`，只用于产物命名与 `BuildConfig.FORK_PATCH`，并新增 `tools/check-upstream.py` 自动比对漂移。 |

## CI / 仓库

| 提交 | 说明 |
| --- | --- |
| `1d8900d` | custom 分支、构建与同步脚本、README |
| `390abc5` | 上游 release 监视 workflow |
| `a8f150a` / `39fe371` / `b19f6e6` | Linux runner：SDK 37.0 安装、CRLF `gradlew`、跳过 `lintVitalRelease` |

补丁原则：

- 只动应用目录，共享层改动要单独说明；
- 按结构绑定，不按版本号；
- 失败保留原生 UI，不吞异常。
