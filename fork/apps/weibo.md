
## 上滑收起底栏（custom.2 of 2.2.0）

v2.2.0 的「信息流上滑收起底栏」由 `config/FeedScrollCollapseTargets.kt` 控制，名单里只有
bilibili、bilibili_in、tieba、zhihu、youtube、spotify —— 微博不在其中，所以别人都收、微博不收。
不是本地修复被改坏。

`FeedNavigationCollapse` 本身是通用的（监听宿主 rootView 的滚动 + 惯性），只需把 `weibo`
加进名单：上滑到底栏收起，下滑或点按收起的底栏可展开。实测内屏微博首页上滑一次即收起。

### 收起后的样子（custom.3）

只把 `weibo` 加进名单后，上滑能收，但收起的是「五颗图标挤进一个小圆」——因为微博的底栏是
`WeiboNavigationState.draw` 自绘，它把 `enabledIndices` 里每个槽位都画了一遍，坐标仍按展开宽度算。

上游对这种自绘底栏已经给了统一入口：`AdapterNavigationFrame.beginFeedArtwork` /
`drawFeedArtwork` → `EdgeNavigationCollapse.beginArtwork`，它会

- 把**选中**槽位移到收起圆的中心并缩放（`selectedCenter` + `artworkScale`）；
- 其余槽位的 alpha 按 `1 - 2*progress` 淡出，进度到 1 时直接返回 -1 跳过绘制；
- 标签用 `labelFraction` 收缩。

微博的画法改成在这层里画（`canvas.restoreToCount(saved)` 收尾），标签也按 `labelFraction` 决定
是否绘制。实测收起后只剩选中那一个圆形按钮，与 bilibili 等一致。

## 二级页详情底栏（3.0.1 时期）

`DetailPageActivity` 的原生底栏不再直接显示，改由模块在页面根层挂一个 `Layer`，隐藏原动作行并绘制自绘胶囊。
模块只从原生 `ImageView` 的 drawable 取 glyph，所以选中态和点赞动画仍由微博自己驱动。

### 绑定结构

- 在 `rootLayout` 整页里找可见的三种动作控件，而不是只认 `footerLayout`：
  - 普通详情：三个 `DetailBottomComponentView`，同一父行。
  - 二楼/全屏详情：三个 `InteractOperationBtnView`，按钮内部是 `LinearLayout(lyButton)` →
    `ImageView(ivButton)` + `TextView(tvButton)`，因此图标查找必须看后代，不能只看直属子节点。
- `DetailAiSearchView` 改为**可选**：
  - 存在时，展示“AI 圆形按钮 + 三项动作胶囊”；
  - 不存在时，只展示居中的三项动作胶囊。`custom.41` 先放宽了 AI 必选，`custom.44` 又补上二楼按钮类。
- 动作行从其父级向上找到直属 `page` 的容器作为 footer，兼容 `footerLayout` 被清空或被二楼另一个
  页面子容器替换的情况。
- 几何使用共享 `TopBarGeometry`/底栏 pitch，宿主放在 `Layer` 中；位置按屏幕坐标换算，避免平行窗口或
  嵌套页面里 `getLocationInWindow` 不一致。`Layer` 后加到页面上方，保留原生点击目标的触摸分发。

### 点赞点击路径

- 普通详情的 `DetailBottomComponentView` 根 View 只有 `OnTouchListener`（`DetailLikeState`），没有
  `OnClickListener`，所以 `action.performClick()` 返回 false。
  `custom.39` 起在 `performClick()` 失败后向仍挂载的原生控件派发一对 `ACTION_DOWN`/`ACTION_UP`
  （间隔 40ms，坐标取控件中心）。实机日志 ` tap action=2 click=false touch=true`，说明原生
  `DetailLikeState` 已接收事件。
- 二楼 `InteractOperationBtnView` 本身可点击，`performClick()` 返回 true；实机日志
  `tap action=2 click=true`，点赞图标由线框变为橙色。
- 模块只画三个图标，不画原生按钮文字/点赞数；要和原生数值文案对齐时需要另做。

### 实测

- 2026-12-17，微博 16.12.2，custom.39，AI 详情页：点赞动作的 `performClick()` 失败，补发触摸返回
  `touch=true`。
- 2026-12-17，微博 16.12.2，custom.44，外屏 1168×1712，无 AI 的二楼详情“吴磊LEO / Burberry”：
  `selfDrawn bar=506x105 round=105 left=331 mainTop=1563`，三项悬浮胶囊出现；
  点赞 `tap action=2 click=true`，心形图标变为橙色。
- `custom.43` 起 `missing` 诊断会在找不到动作时打印页面子节点和可见控件，帮助确认是否是新底栏类。
