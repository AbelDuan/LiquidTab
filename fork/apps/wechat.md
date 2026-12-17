# 微信适配记录

包名：`com.tencent.mm`；本机验证版本：8.0.81（折叠屏，HyperOS 4 / Android 17）。

## 主界面顶栏动作胶囊

- 微信 8.0.81 的 `androidx.appcompat.widget.ActionBarContainer` / `Toolbar` 由另一套 `PathClassLoader` 加载，
  同名类的 `Class` 对象不同，`isInstance` 全部失败。`WeChatChatToolbarGradient` 改用 `isType(view, 类名)`
  沿父类链匹配；第一次找到真实容器后才安装 `onLayout` / `setPrimaryBackground` 钩子。
- 搜索和加号是 `MenuItem` 的 `actionView`，不一定在自定义标题行里。`WeChatTopActions.findActions`
  在 toolbar 子树做结构扫描：可见、可点击、含一个直属 `WeImageView`、其余直属子节点均为 `ImageView` 的
  `ViewGroup`，取靠右的两项。没有写死版本号或容器类。
- 页面选择 `WeChatLauncherPages.selectedPage()` 按**当前运行时 pager 类型**缓存 `getCurrentItem` 方法，
  不再使用跨 ClassLoader 的旧 Method；`setScrollState` 钩子按需安装。
- 标题显示/隐藏由 `WeChatLauncherTitleVisibility` 根据页面与 `scrolled` 状态处理。
- `custom.40` 起：`toolbar` 或 `ActionBarContainer` 宽高变化（平行窗口比例调整、折叠/展开、窗口缩放）时，
  `WeChatTopActions` 清空缓存并在下一帧重新查找搜索/添加动作，避免胶囊绑在旧的一组 actionView 上。
  同一次扫描若发现多于两个候选，会把候选数和位置写入 `LiquidTabWeChatTop` 日志。
- `custom.45` 起：`ActionLayer` 增加一层顶栏实体底。静止时用模块跟踪的 `baseColor` 不透明铺满顶栏，
  用于遮住并行窗口/系统快照里遗留的旧标题和旧按钮；滚动后随 `backgroundOpacity` 淡出，恢复透明顶栏。
  **这一条针对平行窗口，真实设备上的平行窗口复测尚未完成。**

## 底栏未读徽标

- 微信的底栏走 `drawNativeNavigation(..., forOptics=false)` 的逐槽位绘制，不走常规 `draw` 路径。
  `WeChatNavigationState` 在这里收集徽标，用当前 Canvas 的 matrix 换算到宿主本地坐标，并按 clip
  判断属于哪个 tab，结果放入 `nativeBadges[4]`。
- `WeChatBadgeOverlay` 是独立的父容器覆盖层，不再经过宿主选中前景的 `clipOutPath`，因此红底白字
  未读数不会被裁掉。custom.37/38 实测徽标“23”完整显示在底栏胶囊上方。
- 徽标原型的文本、半径、字号跟着当前 Canvas 的缩放一起变换。

## 实测记录与状态

- 8.0.81，custom.38，外屏 1168×1712：顶栏状态和动作胶囊成功绑定；下滑后胶囊出现在右上；底栏徽标 23 可见。
- 8.0.81，custom.39，外屏 1168×1712：会话列表完成一次上下滑动往返，标题与搜索/加号没有重复。
- 平行窗口场景（内屏横屏、平行窗口比例调整）：几何重绑和实体顶栏底色修复已进 custom.45；
  尚未在真实平行窗口里复测。复测前先彻底关闭并重新打开微信进程，让模块加载新代码。
- 日志 tag：`LiquidTabWeChatTop`。常用定位点：`state container=…`、`box page=… background=…`、
  `rebind header=… toolbar=…`、`candidates=…`、`nativeBadge tab=…`。

## 待继续观察

- 如果平行窗口里仍出现两组标题/按钮，先取一组复现时的 `LiquidTabWeChatTop` 日志（特别是 `candidates=`
  和 `rebind`），并确认空白时的顶栏背景是否被实体底色盖住；再决定隐藏重复原生 view 还是调整底色时机。
