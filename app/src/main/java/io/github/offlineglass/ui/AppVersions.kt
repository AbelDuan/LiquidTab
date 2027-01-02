package io.github.offlineglass.ui

import io.github.offlineglass.config.ManagerSettings

// Informational only. Synced by tools/sync-target-versions.py.
private val supportedVersions = mapOf(
    "com.tencent.weread" to "10.3.1",
    "com.dragon.read" to "7.5.1.32",
    "com.autonavi.minimap" to "17.06.0.2020", // 高德地图
    "tv.danmaku.bili" to "9.26.0", // 哔哩哔哩
    "com.android.systemui" to "17.03.260226.r", // 系统界面
    "com.miui.home" to "RELEASE-8.01.03.1675-261221-12281611-R", // 小米桌面
    "com.miui.personalassistant" to "25.41.91.00-11202016", // 智能助理
    "com.miui.securitycenter" to "13.8.6-261127.0.1", // 手机管家
    "com.miui.securitycore" to "4.4.6.1-4-261130", // 系统功能组件
    "com.bilibili.app.in" to "6.12.0", // 哔哩哔哩国际版
    "com.sankuai.meituan.takeoutnew" to "8.89.1", // 美团外卖
    "com.sankuai.meituan" to "13.1.202", // 美团
    "com.xiaomi.smarthome" to "11.11.501", // 米家
    "com.xiaomi.vipaccount" to "6.8.5", // 小米社区
    "com.mi.health" to "3.63.0", // 小米运动健康
    "com.xiaomi.market" to "4.133.10", // 小米应用商店
    "com.miui.gallery" to "5.4.3.14-1211-cn", // 小米相册
    "com.netease.cloudmusic" to "9.6.50", // 网易云音乐
    "com.tencent.qqmusic" to "21.0.7.8", // QQ 音乐
    "com.spotify.music" to "9.2.10.3040", // Spotify
    "com.apple.android.music" to "7.1.0", // Apple Music
    "com.apple.android.music.classical" to "4.1", // Apple Music Classical
    "com.xingin.xhs" to "9.61.1", // 小红书
    "com.xunmeng.pinduoduo" to "8.38.0", // 拼多多
    "com.taobao.taobao" to "10.70.30", // 淘宝
    "com.ss.android.ugc.aweme" to "41.7.0", // 抖音
    "com.phoenix.read" to "7.5.2.32", // 红果短剧
    "com.zhiliaoapp.musically" to "48.3.3", // TikTok
    "com.cainiao.wireless" to "8.11.1225", // 菜鸟
    "com.taobao.idlefish" to "7.29.80", // 闲鱼
    "com.jingdong.app.mall" to "16.3.0", // 京东
    "com.baidu.tieba" to "23.1.1.0", // 百度贴吧
    "com.google.android.youtube" to "21.51.370", // YouTube
    "com.sina.weibo" to "16.12.4", // 微博
    "com.tencent.mm" to "8.0.81", // 微信
    "com.zhihu.android" to "11.21.0", // 知乎
    "com.openai.chatgpt" to "1.2026.349", // ChatGPT
    "com.larus.nova" to "16.4.0", // 豆包
    "com.huawei.health" to "17.0.11.310", // 华为运动健康
    "com.twitter.android" to "12.54.4-prod.01", // X
    "com.instagram.android" to "460.0.0.45.74", // Instagram
    "com.facebook.katana" to "591.1.0.61.56", // Facebook
    "com.reddit.frontpage" to "2026.50.0", // Reddit
    "com.quora.android" to "3.3.0", // Quora
    "org.telegram.messenger" to "13.5.0", // Telegram
    "com.android.settings" to "17",
    "com.miui.miwallpaper" to "7.2.3-ALPHA-11201538",
    "com.miui.aod" to "DEV-2461.1.0.1-11041541",
    "com.android.permissioncontroller" to "33 system image",
    "com.android.fileexplorer" to "9.3.1.0",
    "com.android.deskclock" to "18.33.0",
    "com.android.calendar" to "18.0.2.6",
    "com.android.thememanager" to "11.6.7.1",
)

private val hyperOsVersions = listOf("4.0.6", "4.0.8")
private val hyperOsBuild = Regex("""^OS([0-9]+\.[0-9]+\.[0-9]+)(?:\.|$)""")
private val hyperOsVersion by lazy {
    hyperOsBuild.find(android.os.Build.VERSION.INCREMENTAL)?.groupValues?.get(1)
}

internal fun ManagerSettings.displayVersion(pkg: String): String? =
    if (pkg == HyperOsApps.route) hyperOsVersion else installedVersions[pkg]

internal fun ManagerSettings.mismatchedVersion(pkg: String): String? {
    val actual = displayVersion(pkg) ?: return null
    if (pkg == HyperOsApps.route) return if (actual in hyperOsVersions) null else hyperOsVersions.joinToString(" / ")
    return supportedVersions[pkg]?.takeIf { it != actual }
}

internal val VersionRed = androidx.compose.ui.graphics.Color(0xFFFF453A)
