# LiquidTab 自定义维护仓库

上游：<https://github.com/big-dictator/LiquidTab>（GPL-3.0）
本仓库：<https://github.com/AbelDuan/LiquidTab>

这个 fork 只做三件事：

1. 保留上游全部历史与 tag，随时能看清上游改了什么。
2. `custom` 分支放我们自己的补丁（默认分支），每个补丁一个独立提交，便于回滚。
3. GitHub Actions 自动出未签名/已签名 APK，原仓库没适配的新版应用，我们自己改完就能装。

## 分支约定

| 分支/标签 | 用途 |
| --- | --- |
| `main` | 上游原样镜像，只用于 `git fetch upstream` 和对照，不直接构建 |
| `custom` | 生产分支：`v3.0.1` + 我们的补丁，默认分支，CI 从这里出包 |
| `custom-v*` | 我们自己的发布标签，推送后自动创建 GitHub Release |
| `v*`（上游标签） | 上游每个版本的源码快照，`fork/upstream-base` 记录当前补丁基于哪个标签 |

`fork/upstream-base` 是当前补丁栈的基线。同步上游时脚本会读它，并把补丁逐个 cherry-pick 到新 tag 上。

> 当前（2026-12-17）：`custom` = 上游 `v3.0.1` + 代码补丁栈（`patch=45`，代码补丁头 `dda5702e`）。
> 完整提交清单、77 个变更文件和下次同步的冲突提示见 [`PATCHES.md`](PATCHES.md)；后续文档提交也在 `custom` 上。

## 快速同步上游

上游发新版本（比如 `v3.0.2`）后：

```bash
git remote add upstream https://github.com/big-dictator/LiquidTab.git  # 只需一次
git fetch upstream --tags
tools/sync-upstream.sh v3.0.2
git push origin custom --follow-tags
```

脚本会：

1. 从 `v3.0.2` 建 `sync/v3.0.2` 分支；
2. 把 `v3.0.1..custom` 的补丁逐个 cherry-pick 过去；
3. 更新 `fork/upstream-base`；
4. 把 `custom` 重置到同步结果（只在成功后执行）。

有冲突时脚本会停下，保留 `sync/v3.0.2` 现场。按提示解决后 `git cherry-pick --continue`，再手工把 `custom` 指过去。**不要**用 GitHub 网页的 “Sync fork” 覆盖 `custom`。

补丁导出/重放：

```bash
tools/export-patches.sh        # 导出到 patches/
```

## 出包

首次在新环境启用：

1. 在仓库 Settings → Secrets and variables → Actions 配置 `KEYSTORE_B64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`；
2. 在 Actions 里启用 workflow（fork 默认是关的）；
3. 推送 `custom` 或手动运行 `build-apk`。

推送到 `custom` 或手动 `workflow_dispatch` 即构建：

- 有 `KEYSTORE_B64` 等 secrets：直接产出已签名 APK + SHA256；
- 没有 secrets：产出 `-unsigned.apk`，下载后本地用 `apksigner` 签。

发布标签：

```bash
git tag custom-v2.1.2.1
git push origin custom-v2.1.2.1
```

CI 会创建 Release 并附 APK。

## 安装

本机（HyperOS / KernelSU）允许跨签名覆盖安装，可直接盖官方包并保留数据；其他设备若签名不同，需要先卸载官方版（会丢模块设置）。

## 补丁清单

见 [`PATCHES.md`](PATCHES.md)。每个补丁都应满足：

- 只动某个应用目录，或只动该应用会用到的共享点；
- 不按版本号 gate 行为，用结构/语义绑定；
- 失败时保留原生界面并打日志，不白屏、不吞异常。

## 新应用版本适配

上游没跟上某个应用改版时，看 [`ADAPTING.md`](ADAPTING.md)。

## 合并记录：v2.1.2 → v2.2.0（2026-11-29）

上游 v2.2.0（`dded476`）是一次大改：新增 hongguo、apple_classical、mi_home 原生载荷适配器，
重写 `GlassHostLayout`、`GlassConfig`、`LocalSettings`、`TargetAdapter`、`GlassInstaller`。
补丁栈按 `tools/sync-upstream.sh v2.2.0` 的方法搬过来，结果分三类：

**自动应用**：xhs 搜索胶囊（`XhsSearchChrome` + `PadHomeTabLayout`）、CI 相关补丁、全部文档。
`XhsTopBar.kt` 有一处冲突，因为 v2.2.0 改成无 id 的 `headerAction(nativeTabs, true)`；
按新签名保留我们的 `searchChrome` 创建与 `suppress` 调用。

**上游已自带，删除我方补丁**：
- `isDarkGlass()` 的 AUTO 分支在 v2.2.0 里已经先问 `appNavigationState?.resolveAutoDarkMode`
  （我们 custom.14 的同一条判断），不再重复；
- `updateAdapterSlotCount` 与 `MeituanMainTabContract.SLOT_COUNT` 上游已有，美团槽位不再单独改。

**在新基底上重做**：
- `XhsNavigationState.resolveAutoDarkMode` → `XhsTopTheme.dark`（底栏与顶栏同一皮肤来源）；
- `isDarkGlass`：`disablePlatformForceDark` 的 App（微博）按**页面实际底色**判定，不看系统夜间开关；
  新增 `pageSurfaceDark()`（页面级容器 ≥80%宽×30%高 → 窗口背景 → 主题背景 → 父容器链）；
- `HookConfigReader`：配置请求只答内存快照，删掉 ordered broadcast 与 SettingsProvider 探测，
  宿主 attach 时的多余 `ACTION_CONFIG_REQUEST` 广播一并删除。

**上游自身的 CI 缺陷（fork 修）**：
- `app/build.gradle.kts` 用 Windows 启动器 `py` 跑 native 脚本 → Linux runner 上直接失败；
- `mi_home/native/inprocess/build.py` 硬编码 `D:/CodexAndroidBuild/...windows-x86_64/bin/*.cmd`
  → 改为读 `ANDROID_NDK_HOME`/`ANDROID_NDK_ROOT`/`ANDROID_SDK_ROOT/ndk/*`，按宿主加 `.cmd` 后缀。

装机验证（versionCode 226 / 2.2.0）：小红书深色顶栏底栏都深、微博浅色两栏都浅、
模块进程被拉起 0 次。

## 与上游 v2.2.0 的差异核对（2026-11-30）

用户报 QQ 音乐底栏异常、怀疑没有完全同步。核对结果：

**真被回退的两处（已修）**：早期“整文件重写”的补丁把两个 mi_home 原生文件带回了 v2.1.2 ——
`payload/arm64_direct_branch.h` 整个丢失、`payload/material_roles_v59.cpp` 丢掉了
`write_role_relay` 的转移范围检查。两者已按上游 v2.2.0 原文恢复，`-w` 差异表里只剩我们自己的改动。

**QQ 音乐是上游 v2.2.0 的回归，不是本地改坏**：用纯上游 v2.2.0 构建（仅加 CI 必需的 python3/NDK 修复）
装机复现，底栏同样没有图标、顶部搜索栏同样与状态栏重叠。v2.2.0 重写了
`QqMusicAdapter` / `QqMusicBinding` / `QqMusicContentInsets` / `QqMusicNavigationState`
并新增 `QqMusicBackdropSources`。

处理：适配器、绑定、内容边距、导航状态回退到 v2.1.2（本机最后验证可用的实现），
共享框架缺的方法走默认实现。回退后又定位到一个真正的原因：

- `QqMusicNavigationState.draw()` 走的是适配器自己的前景绘制路径
  （`drawForeground` → `draw`），而 **`prepare()` 只在共享渲染器那条路里被调用**；
- 于是 `holders` 永远是空的：`cells=5`、`enabled=[0..4]`、`slotWidth=162.7`，但一个图标都不画；
- 修法是把填充抽成 `ensureArtwork(source)`，`prepare()` 与 `draw()` 都调用它；
- 另外单个 cell 的 `extractArtwork` 抛异常不再中断整栏（原来会让五格全空）。

装机验证：底栏五个图标（首页/视频/刷歌/星光/我）与标签都回来了，顶部搜索栏回到状态栏下方不再重叠。

**微信**：`adapters/wechat/` 在 v2.2.0 里有 3 个文件更新（`WeChatChatToolbarGradient`、
`WeChatFoldTouchProxy`、`WeChatStatusGradientSurface`），本地就是这三个文件的 v2.2.0 版本，
我们一行没碰；真机实测深色模式下顶栏、底栏都正常。

### QQ 音乐补齐（custom.5 of 2.2.0）

回退之后还剩两个问题，都在真机日志里定死了：

1. **选中格没有图标**：`drawForeground` 先 `clipOutPath(selectionPath)` 再画整栏，
   选中格正好落在被裁掉的区域里 —— 画了又被擦掉。这条底栏没有额外的选中层要保护，
   去掉裁剪后五格齐全。
2. **不上滑收起**：`qqmusic` 不在 `FeedScrollCollapseTargets`，且绘制没用共享的收起入口。
   加进名单并在 `draw()` 里套 `frame.beginFeedArtwork`（选中项进圆心、其余按进度淡出）。
   横屏不收起是共享规则（`orientation != LANDSCAPE`），竖屏上滑即收起成一个圆。

排查时用到的探针（已移除）：`[QqMusic] artwork cells=… icons=…`、
`[QqMusic] icon slot=… img=WxHa… pair=…` —— 正是后者打出
`slot=0 sel=true img=66x66a255 pair=66x66/66x66 draw=true`，说明数据没问题，
才把方向转到「画了但被裁掉」。

### 横屏也要能收起（custom.7 of 2.2.0）

共享规则原本在横屏跳过收起（`orientation != LANDSCAPE`），折叠屏内屏横放时底栏就永远不收 ——
用户正是这么用的，所以看到“最新版没有上滑收缩”。

- `TargetAdapter.feedCollapseAllowsLandscape`（默认 false）作为适配器级开关；
- `GlassHostLayout` 的进度与 `canCollapseFeedNavigation`、`FeedNavigationCollapse.hasGestureWindow`
  三处都改走这个开关；
- `QqMusicAdapter` 打开它（音乐类 App 基本横着用）。

实测：竖屏上滑收成一个圆；横屏（2364×1672）上滑同样收成左下角一个圆。

### 米家（custom.8 of 2.2.0）

用户报三件事：编辑按钮被底栏盖住、底栏颜色不跟系统、上滑不收。按最后的要求只做前两件：

- **颜色跟系统**：新增 `TargetAdapter.themeFollowsSystem`（默认 false），`isDarkGlass()` 的 AUTO
  分支最前面判断它，为真就直接用 `systemNightMode()`。米家打开它 —— 原来走
  `usesContentDarkMode` → `detectedContentDark`，是从卡片内容取色，所以深浅会跟着页面里
  某块图走而不是系统开关。
- **编辑按钮**：`MiHomeNativeLayout` 的底部预留原来只给「我的」和「产品」页，首页不在其中，
  列表末尾的编辑按钮就停在浮动玻璃下面。首页加入 `scrollSafetyPage`。
- **上滑收起**：做过又撤了（用户明确不要这个 App 的收起），`mihome` 不在
  `FeedScrollCollapseTargets`，绘制也不用 `beginFeedArtwork`。

#### 浅色玻璃上的图标（custom.9 of 2.2.0）

米家底栏的图标不是矢量，是把原生 `mImageView` / `mAnimView` 直接投影上来的。米家深色皮肤用的
是一套浅色图标，所以系统切到浅色、模块画浅色玻璃时，图标也是浅色 → 看不见。

处理：`frame.darkGlass == false` 时给投影的 `ImageView` 临时 `setColorFilter(0xFF8A8A8A, SRC_IN)`
（跟原生浅色栏用的灰一致），画完恢复原 filter。深色玻璃不染色，保持原生观感。

### 底栏深浅按页面自己的颜色（custom.10 of 2.2.0）

用户报：拼多多这种本身不兼容夜间模式的应用，系统开着深色时底栏被画成黑色，压在白页面上很突兀。
要求是「应用在浅色状态就浅色，在深色状态就深色」——也就是看页面自己画的颜色，不看系统开关。

`isDarkGlass()` 的 AUTO 分支最后一格（没有任何主题声明、也没有 `resolveAutoDarkMode` 的应用）
原来直接 `systemNightMode()`。现在改成：

```
pagePaintedDark() ?: detectedContentDark ?: systemNightMode()
```

- `pagePaintedDark()` 复用微博那套页面底色采样，但**不看主题属性**：主题说的是应用
  「声明」什么，不是它「画」什么（DayNight 主题却不重绘的应用会是白页面；平台强制深色是在
  绘制时反色，属性也仍是浅的）。它只认页面真正填满的不透明背景：页面级祖先（≥80% 宽、≥30% 高）
  → window 装饰层 → 由底栏往上 6 层的背景。取不到就返回 null，交回原来的判定。
- 采样结果为 null 时再看 `detectedContentDark`（从文字明暗反推），最后才是系统开关 —— 
  取不到任何页面证据的应用，行为和以前完全一样。
- 需要「只跟系统开关」的应用仍可用 `TargetAdapter.themeFollowsSystem`（米家）覆盖。

改的是一个共享判定格，标志位、`usesContentDarkMode`、`disablePlatformForceDark` 三条既有分支没动。

### 底栏深浅改由「页面自己画的像素」裁决（custom.11 of 2.2.0）

实测（custom.10 装在机器上，系统深色，逐个应用截图）发现光靠页面背景色还不够：

| 应用 | 系统深色时的页面 | custom.10 的底栏 | 问题 |
| --- | --- | --- | --- |
| 拼多多 | 白 | 浅 ✓ | 已修 |
| 小红书 | 白 | **深 ✗** | 走 `usesContentDarkMode` 分支，采样压根没跑，`detectedContentDark` 为空就退回系统开关 |
| B 站（搜索页） | 白 | **深 ✗** | 同上 |
| 高德 | 浅色地图 | **深 ✗** | 它没有可读的页面背景（地图是 SurfaceView），采样返回 null 后退回系统开关 |

结论：`systemNightMode()` 这一格不能留在默认链里，只要它还能被走到，就一定会出现「应用浅色、底栏深色」。
改成按「离应用自己有多近」排序的单一链：

```
应用自己的判定(resolveAutoDarkMode/forceDarkMode/forceLightMode/themeFollowsSystem)
  → 窗口像素（新增）→ 页面底色 → 主题底色 → 文字明暗 → 系统开关（最后的兜底）
```

新增 `barPixelDark()`：用 `PixelCopy.request(window, rect, bitmap, …)` 每 500ms 读一次**底栏正上方**
那条 16dp 高的窗口像素，算平均亮度定深浅。为什么在底栏上方而不是底栏本身：
自己画的玻璃就在窗口里，直接读会把输出喂回输入；上方那条是页面，正是玻璃要折射的内容。
为什么用像素而不是主题/背景色：平台强制深色是在绘制时反色的，`colorBackground` 仍是浅的；
地图、视频这类 GL/Surface 页面的背景色更是什么都不说明，而像素永远是画出来的样子。

读失败（窗口不可见、受保护内容）就保持上一次结果并继续往下走，不吞异常、也不当成功。

### 底栏基调改成「应用当前模式」，不再逐帧采样（custom.12 of 2.2.0）

用户实测反馈：拼多多开着自动深色时，上下滑动底栏会不断变色。根因是 custom.11 让**像素/内容**
参与裁决——滚动时采样区域的内容变了，判定就跟着来回翻。这不是需求。

需求是**稳定**：应用现在是深色模式，底栏就深色；应用是浅色模式，底栏就浅色。

改成单一来源 `appThemeNight()`：

```kotlin
else -> if (targetAdapter?.themeFollowsSystem == true) systemNightMode()
    else appNavigationState?.resolveAutoDarkMode(this) ?: appThemeNight()
```

- 取值是**本进程的 `resources.configuration.uiMode`**：这就是应用此刻真正应用的主题
  （系统切换会改它，应用自己的深色开关也会改它），且只在模式变化时变一次 → 不随滚动变色。
- 刻意**不看** `Resources.getSystem()`、`UiModeManager`、`Settings.Global dark_mode`：那三个说的是
  「设备想怎样」，不是「这个应用画成什么样」。拼多多不跟系统走，进程是 DAY，之前却被这三个判成深色。
- 随之删掉 custom.10/11 加的页面底色采样与 `PixelCopy` 探针（含 `pageSurfaceDark`、`pagePaintedDark`、
  `barPixelDark`、`noteBarPixel` 与相关常量），它们是这次变色的来源。`detectedContentDark`
  的文字扫描只留给适配器自己声明 `usesContentDarkMode` 的应用（小米健康），其余应用不再每 500ms 走一遍。
- 米家去掉 `themeFollowsSystem`：它自己的模式（含系统切换带来的变化）已经是准的，不需要再旁路。

### 定案：页面底色裁决、uiMode 兜底、其余采样全删（custom.13 of 2.2.0）

custom.12 只看 `uiMode` 走过了头：Android 会把夜间配置**下发给所有进程**，包括不实现深色的应用。
拼多多进程里 `uiMode` 就是 NIGHT，于是底栏又变黑了（横屏实机复现）。

这次的规则，按「稳定」和「贴近应用实际画的东西」两条一起定：

```kotlin
else -> if (targetAdapter?.themeFollowsSystem == true) systemNightMode()
    else appNavigationState?.resolveAutoDarkMode(this)
        ?: pagePaintedDark()      // 页面真正填满的那块不透明底色，300ms 缓存
        ?: appThemeNight()        // 取不到才看进程 uiMode
```

- `pagePaintedDark()` 走的是视图祖先的不透明背景色，**滚动不会改变它**（滚动改的是内容，
  不是页面容器），所以底色稳定；拼多多的白页面因此稳定地给浅色底栏。
- 它只看页面容器/装饰层的**背景色**，不看**主题属性**、不看文字明暗、不读像素。
  主题属性和 uiMode 一样是「声明」，文字明暗与像素读数是**逐帧内容**——后两者正是
  custom.11 让底栏随滚动变色的原因，现已全部删除（`barPixelDark`、`PixelCopy` 请求、
  `detectedContentDark` 参与裁决）。
- 文字明暗扫描只保留给声明 `usesContentDarkMode` 的适配器（小米健康）。
- 米家继续不用 `themeFollowsSystem`：它的页面底色就是它自己的主题。

### 定案二：窗口背景（windowBackground）裁决（custom.15 of 2.2.0）

custom.13 的页面祖先底色在本机实测**又错了一次**：拼多多横屏时，页面容器背景是深的，
而它真正画出来的商品页是白的 —— 祖先背景同样不是「应用画了什么」。

在 232 上把三件事同时打日志，同一台机器（系统深色）实测：

| 应用 | 页面实际 | windowBackground | colorBackground | 进程 uiMode |
| --- | --- | --- | --- | --- |
| 拼多多 | 白 | **浅 ✓** | 浅 | 深 |
| 微信 | 深 | **深 ✓** | 深 | 深 |
| 高德 | 浅色地图 | **浅 ✓** | 深 | 深 |
| 米家 | 浅（系统深色时它没转深） | **浅 ✓** | 深 | 深 |
| B 站 | — | 未解析 | 深 | 深 |

结论：`windowBackground` 才是应用**自己往窗口里填的那块面**，随应用真实主题走；
`colorBackground` 跟着 DayNight 主题声明走（拼多多/高德/米家在深色系统下都被判深）；
进程 uiMode 一律是深（Android 会把夜间配置下发给所有进程）。

最终链：

```kotlin
resolveAutoDarkMode(app) ?: themePageDark() ?: appThemeNight()
```

`themePageDark()` = `windowBackground` → `colorBackground`（解析不到时）→ 300ms 缓存。
这是**资源解析**，不是逐帧采样：滚动不改变它，所以基调稳定；应用换主题才会变一次。
祖先背景扫描、文字明暗、像素探针全部退出裁决。

### 定案（最终）：只看应用当前模式（custom.16 of 2.2.0）

用户澄清了关键事实：拼多多当时**就是深色模式** —— 顶部、状态栏都是黑的，界面本身是深的，
只是商品图/商品背景是白的，所以画面看起来白。也就是说「页面底色」根本不是应用状态，
拿它裁决必然出错（custom.10/13 两次都是这么错的）。

最终规则就一句：**应用现在是什么模式，底栏就是什么模式**。

```kotlin
resolveAutoDarkMode(app) ?: appThemeNight()
```

`appThemeNight()` 读本进程 `resources.configuration.uiMode`：它随应用真正应用的主题走
（系统切换、应用自己的深色开关都会改它），只在模式变化时变一次，滚动不变 → 稳定。
不读页面底色、不读文字明暗、不读像素、不读 `colorBackground`/`windowBackground`。

这也解释了此前几次「修好又坏」：它们都在试图推断「应用画成什么样」，而正确答案是
「应用处于哪个模式」。窗口背景/页面容器/像素在读图页面（拼多多商品流、高德地图）上必然失真。

### 撤回：美团内嵌「外卖」页不做了（custom.28 of 2.2.0）

用户要求：搞不定就别搞，恢复美团默认。

试过四种做法，都不达标，已全部撤回（适配器目录与共享层回到 custom.16 的状态）：

| 做法 | 结果 |
| --- | --- |
| 隐掉原生行、交给现成的外卖结构绑定 | 绑不上：这一页没有 `tab_title` / `ll_normal` / `navigation_bar_margin_layout_container` |
| 拍快照投影进玻璃 | 栏是空的（这一页没有投影所需的绑定） |
| 保留原生行 + 只藏栏底色 | 单条玻璃了，但图标比独立 App 小一号；图标是自绘容器，`sourceIconScale` 无效 |
| 再手工放大原生图标 | 两套渲染叠在一起，内容重复 |

结论：这一页是同一套外卖代码的紧凑变体，和独立 App 的结构不一致；要一致就得给外卖绑定加一条只对
`com.sankuai.meituan` 生效的宽松解析路径，改的是外卖适配器的核心绑定，收益不抵风险。

现在：美团主页仍是悬浮栏（原适配器），点进「外卖」用应用自己的底栏。

### 后台进程：为什么在、要不要优化（custom.29 of 2.2.0）

用户注意到「模块会在后台」，实机查到的结论：

| 项 | 值 |
| --- | --- |
| 进程状态 | `curProcState=19`（CACHED_EMPTY）、`empty=true`、无 Service |
| Alarm / Job | 0 个 / 无自有作业 |
| 今日激活 | 46 次，时间点与「安装模块」「打开已适配应用」一一对应 |
| 内存 | PSS **21MB**、CPU 时间 0（RSS 154MB 主要是 APK 映射等共享页） |

拉起它的是 ContentProvider：`config.SettingsProvider`（目标 App 跨进程读自己的底栏配置）、
`libxposed.service.XposedProvider`（LSPosed 入口）、`androidx.startup.InitializationProvider`。
这是设计所需的通道 —— 目标 App 与模块是两个 UID，只能通过 provider 交换配置。

试过的「拆到 `:config` 独立进程」没有采用：跨进程的 `SharedPreferences` 缓存会让目标 App 读到
改设置前的旧值，要一并处理 DE 迁移与 `ModernSettingsBridge` 镜像，换来的只是 10MB 左右内存。

本版只做了一处确定安全的优化：`SettingsProvider.onCreate` 里原本又跑了一次
`applyFormalDefaultsOnce` 与 `HomeRootController.ensureStarted`，而 `LiquidTabApplication.onCreate`
在同一进程里更早就跑过（Application 一定先于 provider 创建），属于每次冷启动都重复的活，已删除。

### 后台唤醒的真实来源（custom.34 of 2.2.0）

「墓碑统计」里 LiquidTab 后台唤醒偏高，实测链条：

| 观察 | 值 |
| --- | --- |
| `am_proc_start` 原因 | `content provider, {io.github.offlineglass/.config.SettingsProvider}` |
| `am_kill` 原因 | `umms_selfcheck`（HyperOS 内存自检），进程存活仅 700~900ms |
| 调用方（临时加了 caller 日志） | `com.miui.home`（桌面），method=`home_native_endpoint` |
| 起步频率 | 75 秒内 `startSeq` 832→848，约 13 次/分钟 |

即：桌面通过 provider 取一次模块的 Binder 端点（`HomeNativeSettings.acquire`）→ 模块进程被拉起 →
进程里没有 Service/Activity，AMS 视为 empty → HyperOS 在端点返回后立刻回收 → 桌面的 Binder 死亡 →
再次 acquire → 循环。

**处置**：把模块加入 Doze 白名单并放开后台运行
（`dumpsys deviceidle whitelist +io.github.offlineglass`、`appops set … RUN_IN_BACKGROUND/RUN_ANY_IN_BACKGROUND allow`）。
实测白名单后 2 分钟 PID 不变、`startSeq` 停在 933、无新的 `umms_selfcheck` 记录。

结构上更彻底的做法是把端点改成真正的 bound Service（进程有绑定客户端就不会被判 empty），
但那要同时改模块侧与桌面侧的取端点方式，风险落在桌面这一层，暂不采用。

### 版本标识与上游对齐（custom.35）

目的：上游发新版时，靠版本号就能一眼看出要不要合入，不必先翻代码。

| 字段 | 值 | 说明 |
| --- | --- | --- |
| `applicationId` / `namespace` | `io.github.offlineglass` | 与上游完全相同 |
| `versionCode` | `226` | = 上游 `v2.2.0` 的值 |
| `versionName` | `2.2.0` | = 上游 `v2.2.0` 的值 |
| 本 fork 补丁级 | `fork/patch.properties` 的 `patch=N` | **只**用于产物命名与 `BuildConfig.FORK_PATCH`，不参与包名/版本号 |

因此：
- 每次构建的 APK 都是 `LiquidTab-2.2.0-226-custom.<N>.apk`，装到设备上 `versionCode` 恒为 226；
- 判断设备上装的是哪一版看日志 `LiquidTabStartup: READY … base=2.2.0 vc=226 fork=<N>`；
- 上游一升级（比如 `2.3.0` → `versionCode 3xx`），`python3 tools/check-upstream.py` 会直接报出差异字段。

检查命令：

```bash
python3 tools/check-upstream.py            # 版本标识是否漂移
python3 tools/check-upstream.py --verbose  # 附带上游最近提交
```

合入流程：`git fetch upstream --tags` → 把 `versionCode/versionName` 改成新 tag 的值、`patch` 归零或继续累计 →
按 `fork/PATCHES.md` 逐条重放补丁 → 构建验证。
