# 补丁清单

当前基线：上游 `v3.0.3`（`9b26f478dd8ce153c14693f49f704c3825d2ec2b`，见 [`upstream-base`](upstream-base)）。
当前补丁级：`patch=59`。2027-01-02 已将上游 `v3.0.3` 合并进 `custom`；本页下面的提交清单是历史补丁栈记录，后续同步以 `v3.0.3..custom` 为实际增量。同步脚本后续仍跳过 merge 提交，只重放非 merge 的补丁提交。

## 2027-01-02 同步上游 v3.0.3

- 上游 `v3.0.3` 压缩了历史，直接按 Git merge 会把 `v2.1.0` 当成旧基线并产生数百个假冲突；本次改用 `v3.0.2` 源码树作语义基线、忽略行尾空白三方合并，再把真实 `v3.0.3` 标签作为 merge 第二父。
- 保留 fork 的免唤醒配置读取、QQ 音乐/微博/小米桌面/微信自定义；微信“独立快捷键”接入上游新增的 `WeChatShortcut`（无/折叠/搜索/更多），保留“返回顶部”为第五项，旧的独立折叠开关迁移到“返回顶部”。二级界面开关继续默认关闭。
- 同步后修复 CI：`Read version` 从 `app/distribution.properties` 读取 `version`、`versionCode` 与 `channel`，因为上游 v3.0.3 改为 Gradle provider 后旧正则从 `build.gradle.kts` 抓不到值。

代码补丁栈相对基线有 **55 个代码提交**（另有 2 个文档提交；合计 57 个提交、78 个变更文件）。下面按主题列出全部提交；每个提交就是一个补丁，下次上游同步按提交顺序 cherry-pick。

## 构建与上游同步（5）

- `cfee3ab` `merge: rebase the fork onto upstream v3.0.1` — 把补丁栈搬到 3.0.1，保留上游历史。
- `077b52c` `build(ci): provide impellerc for the 3.0.1 shader step` — Linux runner 缺少 Flutter shader 工具的修复。
- `ee21c94` `build(ci): precache the engine so impellerc exists` — CI 先缓存引擎，保证 impellerc 可执行文件存在。
- `42b9dbf` `build: pick the Python launcher by OS in the assistant verifier` — 智能助理验证脚本按系统选择 `python`/`python3`。
- `2707b79` `build: ship the symbol assets the upstream release ships` — 产物补齐上游 release 使用的符号资源。

## v3.0.2 之后的增量

- `52a6a43d` `build(ci): fix Linux build for upstream 3.0.2` — upstream 3.0.2 在 Linux CI 的构建修复。
- `bb1e8f84` `fix(sync): skip merge commits when replaying patches` — 下次同步重放补丁时跳过 `95eb832b` 这种上游同步 merge。
- `27860358` `fix(wechat): hide native tab before its first draw` — 微信启动在 `LauncherUIBottomTabView.onLayout` 结束后、首帧绘制前就把原生底栏设为透明；安装成功后仍由玻璃宿主接管，安装失败时还原原始 alpha。
- `5adda170` `fix(wechat): decide chat gesture edge on the first pre-draw` — 对话页在输入玻璃首次上报前，直接按当前窗口 inset 判断手势导航，首帧不再套用白底和额外底部内边距。
- `17ac722c` `fix(wechat): stabilize gesture-edge decision during chat insets` — 首次按 inset 得到的手势导航判定会缓存，避免自己设置导航栏沉浸后重置 inset 造成整窗上下抖动。
- `3643076c` `fix(wechat): stop the fold button leaking taps to navigation` — 底部独立折叠箭头与导航宿主重叠；异步状态未就绪时改为吞掉点击，并在 native action 存在时即可绑定，避免误触进入“我”。
- `7f75a18b` `fix(wechat): use system navigation mode for early chat immersion` — 用 `SystemNavigationMode` 判定手势导航，在独立 ChattingUI 视图 attach 时先设置导航栏沉浸，避免首帧 pre-draw 才 requestApplyInsets 导致整窗顶部/底部重排闪烁。
- `e764f79a` `feat(wechat): make the detached button return to top` — 底部独立绿箭头仅在会话列表可上滑时出现，点击平滑回到顶部；退出 ChattingUI 时不在仍可见的关闭窗口上恢复导航条，避免返回首页时底栏下沉。
- `b75c5139` `fix(wechat): hide back-to-top at the top of the feed` — 微信列表在首行仍位于顶部时也可能报告 canScrollVertically；结合首个子节点相对列表顶部 padding 的位置判断真正滚动，顶部不再显示箭头。
- `e9d76416` `feat(wechat): add default-off secondary UI switch` — 新增“二级界面修改”开关；默认关闭时只安装首页/主壳的微信钩子，聊天、朋友圈、资料页、设置页等二级页面及其专用钩子全部跳过，修改后重开微信生效。

## 共享层：几何、主题、唤醒（13）

- `1e15b77` `fix(window): resize the glass bottom bar with the window` — 窗口尺寸变化时同步重置底栏尺寸。
- `7693091` `tweak(bar): one shared slot pitch for every injected bottom bar` — 所有自绘底栏共用一个槽位间距。
- `b0a3355` `tweak(topbar): share the Xiaohongshu top-bar geometry across apps` — 顶栏槽位几何抽到共享层。
- `b86d0a0` `fix(topbar): use HongguoTopBar's density field` — 红果顶栏改用自身的 density。
- `2405b1c` `fix(geometry): share one top/bottom bar geometry across secondary pages and remaining top bars` — 二级页和剩余顶栏统一几何。
- `4016a45` `fix: compile errors from geometry pass` — 几何改动的编译修复。
- `c688b03` `fix(geometry): scale the whole bottom bar proportionally in narrower windows` — 窄窗口时整体等比缩放底栏。
- `ee01dff` `fix: log ints without roundToInt` — 修复日志类型。
- `14d4d82` `fix(wake): stop waking the module process from hooked apps` — 停止被 hook 应用唤醒模块进程。
- `4cfe7c5` `fix(theme): let opted-in apps' bars follow their own content, not the system night flag` — 可选应用跟随自身内容明暗。
- `ffc8b2c` `fix(theme): auto bars follow a window that declares a light surface` — AUTO 栏跟随声明了浅色表面的窗口。
- `65ac818` `diag(bar): log host and slot geometry per app` — 几何诊断日志（可删）。
- `4c0ffd2` `diag(bar): log the installed host size too` — 已安装宿主尺寸诊断日志（可删）。

## 微博（20）

自绘底栏、二级页底栏、点赞触摸派发和变体适配。详细结构和实测见 [`apps/weibo.md`](apps/weibo.md)。

- `7d9005c` `fix(weibo): force detail footer controls into the shared bar geometry`
- `dc1a8a2` `fix(weibo): keep all three detail actions inside the shared-pitch pill`
- `616c6ac` `fix: import roundToInt for detail slot layout`
- `6012f00` `fix(weibo): align detail footer with the home bar position and centre the assistant glyph`
- `4f1c964` `fix(weibo): anchor detail footer to home-bar top; reapply on pre-draw`
- `6b89a09` `fix(weibo): give the detail capsule 8dp side padding`
- `a61680e` `fix(weibo): divide the detail capsule width between its action cells`
- `716463f` `fix(weibo): scale detail actions to the capsule so content never outgrows the glass`
- `97e065c` `fix(weibo): anchor detail capsule to the visible action cells`
- `5fbac77` `fix(weibo): use screen coordinates for detail footer bounds`
- `743764b` `fix(weibo): place detail hosts in layer coordinates`
- `3a0906f` `fix(weibo): move capsule and actions as one scaled group`
- `ff7e438` `feat(weibo): draw detail footer in module with 3-slot capsule and round assistant`
- `e685f21` `fix(weibo): resolve late-bound detail action icons`
- `a720527` `fix(weibo): keep detail overlay above native footer for touch`
- `e8d5b92` `fix(weibo): deliver touch to detail like control` — 原生点赞只挂 `OnTouchListener`，`performClick()` 失败后补发 DOWN/UP。
- `c950aaf` `fix(weibo): support detail posts without the AI search button` — `DetailAiSearchView` 改为可选。
- `72ec2f7` `fix(weibo): find detail actions outside the base footer` — 从整页查找真实动作行，兼容二楼/全屏展示。
- `d10c4ec` `fix(weibo): cast the derived detail footer to ViewGroup`
- `4d93b6e` `fix(weibo): bind the second-floor InteractOperationBtnView footer` — 二楼底栏的 `InteractOperationBtnView` 适配。

## 微信（9）

顶栏动作胶囊、未读徽标和 8.0.81 跨 ClassLoader 适配。详细结构和实测见 [`apps/wechat.md`](apps/wechat.md)。

- `e5ace57` `fix(wechat): resolve pager page through the runtime pager class` — 按运行时 pager 类型缓存 `getCurrentItem`。
- `8238190` `fix(wechat): match AppCompat views across duplicate class loaders` — 按类名及父类链匹配顶栏类型。
- `73ffbee` `fix(wechat): collect unread badges from per-slot native navigation draw` — 从逐槽位原生导航绘制收集未读徽标。
- `6fcf293` `fix(wechat): discover 8.0.81 top action views structurally` — 结构扫描搜索/添加动作根。
- `1891b5f` `chore(wechat): diagnose top action container and badge overlay` — 诊断日志（可删）。
- `125a61a` `fix(wechat): avoid View.setEnabled clash in badge overlay`
- `bd1f24f` `fix(wechat): lift unread badges above the host and diagnose top actions` — 徽标改父容器覆盖层；含诊断日志（可删）。
- `35fd642` `fix(wechat): rebind top actions when the header geometry changes` — 平行窗口比例/尺寸变化后重新查找动作。
- `dda5702` `fix(wechat): hide stale parallel-pane headers behind an opaque rest header` — 静止时绘制实体顶栏底色；待真实平行窗口复测。

## 小米市场（5）

- `298cd88` `fix(market): start search the way the app's own FAB does`
- `3d98350` `fix(market): open search through the intent the app still exposes`
- `c0833ae` `fix(market): bind the header by position and hide it only after binding`
- `f98db5b` `diag(market): log which binding step bails` — 诊断日志（可删）。
- `4b754fd` `diag(market): log chrome binding and search dispatch` — 诊断日志（可删）。

## 小红书（2）

- `a1c0aa9` `fix(xhs): re-check the caption text before hiding it`
- `2d64bf88` `fix(xhs): hide 9.59 hot-word search capsule` — 9.59 把胶囊移到页内浮层、旧图标层会折叠成 0×0、文案改为热词；层隐藏后不再提前返回，图标无尺寸时仍扫描胶囊，并识别顶栏带内、标签右侧的 clickable `TextTokenCustomView`。

## 米家（1）

- `140b7a7` `fix(mihome): restore the light-glass icon tint constant`

## 下次同步注意

- `fork/upstream-base` 必须是 git 可解析的标签名：当前为 `v3.0.1`。上游标签带 `v` 前缀，同步脚本中请传同样的 `v…` 名。
- 先 `git fetch upstream --tags`，确认本地有 `v3.0.1`；脚本随后从 `v3.0.1..custom` 重放这 55 个代码提交。
- 最容易冲突的区域：`GlassHostLayout.kt`、`GlassInstaller.kt`、`TargetAdapter.kt`、`FeedNavigationCollapse.kt`、`hook/topbar/` 及顶栏几何相关的多个适配器；微博 `WeiboDetailGlass.kt` 和微信顶栏四个文件次之。
- 诊断提交（`4b754fd`、`f98db5b`、`65ac818`、`4c0ffd2`、`1891b5f` 以及 `bd1f24f` 里的诊断段落）只写日志；同步冲突时可直接丢弃/合并，不影响功能。
- `bd1f24f`、`dda5702` 的微信平行窗口修复已在 custom.45 安装，但真实平行窗口未完成复测；验证前先关闭并重开微信进程。

## 旧基线（2.2.0）历史补丁

见仓库历史与 [`README.md`](README.md) 的“合并记录”章节。下面保留原清单，便于回查 2.2.0 时期的取舍。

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
