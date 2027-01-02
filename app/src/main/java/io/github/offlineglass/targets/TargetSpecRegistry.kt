package io.github.offlineglass.targets

import io.github.offlineglass.BuildConfig
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.WallpaperSwitches

/** Do not initialize unrelated adapters or their resource hints in an injected process. */
internal object TargetSpecRegistry {
    // Only the manager needs the complete display order.
    val all: List<TargetSpec> by lazy {
        listOf(
            "systemui", "bilibili", "bilibili_in", "meituan", "meituan_main", "mihome",
            "mi_home", "mi_settings", "mi_wallpaper", "mi_aod", "personalassistant", "mi_securitycenter",
            "mi_securitycore", "permission_dialog",
            "mi_health", "mi_market", "mi_community", "netease", "qqmusic",
            "qishui", "spotify", "apple_music", "apple_classical", "xhs", "pdd",
            "taobao", "amap", "douyin", "hongguo", "tiktok", "cainiao",
            "xianyu", "hellobike", "jd", "tieba", "youtube", "weibo",
            "mi_file_manager", "mi_clock", "mi_phone", "mi_messages", "mi_calendar", "mi_gallery", "mi_theme",
            "mi_personalization", "mi_notes", "wechat", "weread", "fanqie", "system_picker",
            "zhihu", "chatgpt", "doubao", "huawei_health", "x",
            "instagram", "facebook", "reddit", "quora", "telegram",
        ).mapNotNull(::forKey)
    }

    fun forKey(key: String): TargetSpec? = lookup(key)?.takeIf { it.key == key }
    fun forPackage(name: String): TargetSpec? = lookup(name)?.takeIf { it.covers(name) }

    // The actual spec verifies every match. A direct target takes precedence
    // over the archived Theme Store alias for com.android.thememanager.
    private fun lookup(id: String): TargetSpec? = when (id) {
        "systemui", "com.android.systemui" -> if (BuildConfig.INCLUDE_SYSTEM_UI) io.github.offlineglass.hook.adapters.systemui.targetSpec else null
        "bilibili", "tv.danmaku.bili" -> io.github.offlineglass.hook.adapters.bilibili.targetSpec
        "bilibili_in", "com.bilibili.app.in" -> io.github.offlineglass.hook.adapters.bilibili_in.targetSpec
        "meituan", "com.sankuai.meituan.takeoutnew" -> io.github.offlineglass.hook.adapters.meituan.targetSpec
        "meituan_main", "com.sankuai.meituan" -> io.github.offlineglass.hook.adapters.meituan_main.targetSpec
        "mihome", "com.xiaomi.smarthome" -> io.github.offlineglass.hook.adapters.mihome.targetSpec
        "mi_home", "com.miui.home" -> io.github.offlineglass.hook.adapters.mi_home.targetSpec
        "mi_settings", ConfigContract.MI_SETTINGS_PACKAGE -> io.github.offlineglass.hook.adapters.mi_settings.targetSpec
        "mi_wallpaper", WallpaperSwitches.SERVICE -> io.github.offlineglass.hook.adapters.mi_wallpaper.wallpaperTarget
        "mi_aod", WallpaperSwitches.AOD -> io.github.offlineglass.hook.adapters.mi_wallpaper.editorTarget
        "personalassistant", "com.miui.personalassistant" -> io.github.offlineglass.hook.adapters.personalassistant.targetSpec
        "mi_securitycenter", "com.miui.securitycenter" -> io.github.offlineglass.hook.adapters.securitycenter.targetSpec
        "mi_securitycore", ConfigContract.SECURITY_CORE_PACKAGE -> io.github.offlineglass.hook.adapters.securitycore.targetSpec
        "permission_dialog", ConfigContract.PERMISSION_CONTROLLER_PACKAGE -> io.github.offlineglass.hook.adapters.permissiondialog.targetSpec
        "mi_health", "com.mi.health" -> io.github.offlineglass.hook.adapters.mi_health.targetSpec
        "mi_market", "com.xiaomi.market" -> io.github.offlineglass.hook.adapters.mi_market.targetSpec
        "mi_community", "com.xiaomi.vipaccount" -> io.github.offlineglass.hook.adapters.mi_community.targetSpec
        "netease", "com.netease.cloudmusic" -> io.github.offlineglass.hook.adapters.netease.targetSpec
        "qqmusic", "com.tencent.qqmusic" -> io.github.offlineglass.hook.adapters.qqmusic.targetSpec
        "qishui", "com.luna.music" -> io.github.offlineglass.hook.adapters.qishui.targetSpec
        "spotify", "com.spotify.music" -> io.github.offlineglass.hook.adapters.spotify.targetSpec
        "apple_music", "com.apple.android.music" -> io.github.offlineglass.hook.adapters.apple_music.targetSpec
        "apple_classical", "com.apple.android.music.classical" -> io.github.offlineglass.hook.adapters.apple_classical.targetSpec
        "xhs", "com.xingin.xhs" -> io.github.offlineglass.hook.adapters.xhs.targetSpec
        "pdd", "com.xunmeng.pinduoduo" -> io.github.offlineglass.hook.adapters.pdd.targetSpec
        "taobao", "com.taobao.taobao" -> io.github.offlineglass.hook.adapters.taobao.targetSpec
        "amap", "com.autonavi.minimap" -> io.github.offlineglass.hook.adapters.amap.targetSpec
        "douyin", "com.ss.android.ugc.aweme" -> io.github.offlineglass.hook.adapters.douyin.targetSpec
        "hongguo", "com.phoenix.read" -> io.github.offlineglass.hook.adapters.hongguo.targetSpec
        "tiktok", "com.zhiliaoapp.musically" -> io.github.offlineglass.hook.adapters.tiktok.targetSpec
        "cainiao", "com.cainiao.wireless" -> io.github.offlineglass.hook.adapters.cainiao.targetSpec
        "xianyu", "com.taobao.idlefish" -> io.github.offlineglass.hook.adapters.xianyu.targetSpec
        "hellobike", "com.jingyao.easybike" -> io.github.offlineglass.hook.adapters.hellobike.targetSpec
        "jd", "com.jingdong.app.mall" -> io.github.offlineglass.hook.adapters.jd.targetSpec
        "tieba", "com.baidu.tieba" -> io.github.offlineglass.hook.adapters.tieba.targetSpec
        "youtube", "com.google.android.youtube" -> io.github.offlineglass.hook.adapters.youtube.targetSpec
        "weibo", "com.sina.weibo" -> io.github.offlineglass.hook.adapters.weibo.targetSpec
        "mi_file_manager", "com.android.fileexplorer" -> io.github.offlineglass.hook.adapters.mi_file_manager.targetSpec
        "mi_clock", "com.android.deskclock" -> io.github.offlineglass.hook.adapters.mi_clock.targetSpec
        "mi_phone", "com.android.contacts" -> io.github.offlineglass.hook.adapters.mi_phone.targetSpec
        "mi_messages", "com.android.mms" -> io.github.offlineglass.hook.adapters.mi_messages.targetSpec
        "mi_calendar", "com.android.calendar" -> io.github.offlineglass.hook.adapters.mi_calendar.targetSpec
        "mi_gallery", "com.miui.gallery" -> io.github.offlineglass.hook.adapters.mi_gallery.targetSpec
        "mi_theme", "com.miui.themestore" -> io.github.offlineglass.hook.adapters.mi_theme.targetSpec
        "mi_personalization", WallpaperSwitches.THEME -> io.github.offlineglass.hook.adapters.mi_wallpaper.personalizationTarget
        "mi_notes", "com.miui.notes" -> io.github.offlineglass.hook.adapters.mi_notes.targetSpec
        "wechat", "com.tencent.mm" -> io.github.offlineglass.hook.adapters.wechat.targetSpec
        "weread", "com.tencent.weread" -> io.github.offlineglass.hook.adapters.weread.targetSpec
        "fanqie", "com.dragon.read" -> io.github.offlineglass.hook.adapters.fanqie.targetSpec
        "system_picker", "com.android.intentresolver", "com.google.android.permissioncontroller" -> io.github.offlineglass.hook.adapters.system_picker.targetSpec
        "zhihu", "com.zhihu.android" -> io.github.offlineglass.hook.adapters.zhihu.targetSpec
        "chatgpt", "com.openai.chatgpt" -> io.github.offlineglass.hook.adapters.chatgpt.targetSpec
        "doubao", "com.larus.nova" -> io.github.offlineglass.hook.adapters.doubao.targetSpec
        "huawei_health", "com.huawei.health" -> io.github.offlineglass.hook.adapters.huawei_health.targetSpec
        "x", "com.twitter.android" -> io.github.offlineglass.hook.adapters.x.targetSpec
        "instagram", "com.instagram.android" -> io.github.offlineglass.hook.adapters.instagram.targetSpec
        "facebook", "com.facebook.katana" -> io.github.offlineglass.hook.adapters.facebook.targetSpec
        "reddit", "com.reddit.frontpage" -> io.github.offlineglass.hook.adapters.reddit.targetSpec
        "quora", "com.quora.android" -> io.github.offlineglass.hook.adapters.quora.targetSpec
        "telegram", "org.telegram.messenger" -> io.github.offlineglass.hook.adapters.telegram.targetSpec
        else -> null
    }
}
