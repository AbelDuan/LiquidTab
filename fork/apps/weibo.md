
## 上滑收起底栏（custom.2 of 2.2.0）

v2.2.0 的「信息流上滑收起底栏」由 `config/FeedScrollCollapseTargets.kt` 控制，名单里只有
bilibili、bilibili_in、tieba、zhihu、youtube、spotify —— 微博不在其中，所以别人都收、微博不收。
不是本地修复被改坏。

`FeedNavigationCollapse` 本身是通用的（监听宿主 rootView 的滚动 + 惯性），只需把 `weibo`
加进名单：上滑到底栏收起，下滑或点按收起的底栏可展开。实测内屏微博首页上滑一次即收起。
