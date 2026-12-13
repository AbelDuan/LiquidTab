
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
