package io.github.offlineglass.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.isSystemInDarkTheme
import io.github.offlineglass.config.ColorMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.config.UiMode
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop

@Composable
fun ManagerRoot(settings: ManagerSettings, actions: UiActions) {
    val postureView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect { managerRefractionScale = settings.glass.refractionScale }
    androidx.compose.runtime.SideEffect {
        managerHighlightTransparency.floatValue = settings.glass.highlightTransparency
    }
    if (settings.liquidGlassEnabled && !settings.solidBarEnabled && !settings.glass.glassmioEnabled && settings.glass.postureEffectsEnabled) {
        androidx.compose.runtime.LaunchedEffect(settings.glass.liquidViscosity,
            settings.glass.flowHorizontalStrength, settings.glass.flowVerticalStrength) {
            io.github.offlineglass.rendering.LiquidMotion.configure(postureView,
                settings.glass.flowHorizontalStrength, settings.glass.flowVerticalStrength)
            io.github.offlineglass.rendering.PostureCompose.viscosity = settings.glass.liquidViscosity
            io.github.offlineglass.rendering.PostureCompose.update()
        }
        androidx.compose.runtime.DisposableEffect(postureView, settings.liquidGlassEnabled, settings.solidBarEnabled, settings.glass.postureEffectsEnabled) {
            io.github.offlineglass.rendering.PostureCompose.view = java.lang.ref.WeakReference(postureView)
            io.github.offlineglass.rendering.PostureGlass.track(postureView, settings.liquidGlassEnabled && !settings.solidBarEnabled && settings.glass.postureEffectsEnabled)
            onDispose { io.github.offlineglass.rendering.PostureGlass.track(postureView, false); io.github.offlineglass.rendering.PostureCompose.reset() }
        }
    }
    WarmAppIcons(settings.installedPackages)
    var selectedPageName by rememberSaveable { mutableStateOf(ManagerPage.HOME.name) }
    val selectedPage = ManagerPage.available.firstOrNull { it.name == selectedPageName } ?: ManagerPage.HOME
    val onSelected: (ManagerPage) -> Unit = { selectedPageName = it.name }

    val dark = when (settings.colorMode) {
        ColorMode.SYSTEM -> isSystemInDarkTheme()
        ColorMode.LIGHT -> false
        ColorMode.DARK -> true
    }
    val controlAccent = if (settings.dynamicColor && settings.liquidGlassEnabled && !settings.solidBarEnabled) {
        when (settings.uiMode) {
            UiMode.MATERIAL -> androidx.compose.material3.MaterialTheme.colorScheme.primary
            UiMode.MIUIX -> top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary
        }
    } else null
    val sliderGestures = androidx.compose.runtime.remember { ManagerSliderGesture() }
    CompositionLocalProvider(LocalManagerSliderGesture provides sliderGestures,
        LocalManagerControlPrimary provides (if (settings.uiMode == UiMode.MATERIAL) androidx.compose.material3.MaterialTheme.colorScheme.primary
            else top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary),
        LocalManagerLanguage provides settings.language,
        LocalIosStyle provides settings.iosStyle,
        LocalIosAccentColor provides controlAccent,
        LocalIosDark provides dark, LocalIosSmoothing provides settings.glass.cornerSmoothing) {
    var alertMounted by remember { mutableStateOf(false) }
    var popupMenu by androidx.compose.runtime.remember { mutableStateOf<ManagerPopupMenu?>(null) }
    var confirmation by remember { mutableStateOf<ManagerConfirmation?>(null) }
    var frostConfirmation by rememberSaveable { mutableStateOf(false) }
    val blurIsZero = settings.glass.blurRadius == 0f
    val settingsActions = remember(actions, blurIsZero) { actions.copy(setFrostedGlassEnabled = { enabled ->
        if (enabled && blurIsZero) frostConfirmation = true
        else actions.setFrostedGlassEnabled(enabled)
    }) }
    val notice = rememberRootPermissionNotice()
    val alert = confirmation?.let { request ->
        ManagerAlert(request.title, request.body,
            onDismiss = { if (confirmation === request) confirmation = null },
            onConfirm = {
                if (confirmation === request) {
                    confirmation = null
                    request.confirm()
                }
            })
    } ?: if (frostConfirmation) {
        ManagerAlert("开启磨砂玻璃", "当前模糊半径为 0。确认后将半径设为 4，并开启磨砂玻璃。",
            onDismiss = { frostConfirmation = false },
            onConfirm = {
                if (frostConfirmation) {
                    frostConfirmation = false
                    actions.setFrostedGlassEnabled(true)
                }
            })
    } else notice.takeIf { popupMenu == null }
    val rootBackdrop = if (popupMenu != null) rememberLayerBackdrop() else null
    val alertScene = if (alert != null || alertMounted) rememberManagerGlasmioScene(Color.Transparent) else null
    Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize()
        .then(if (alertScene != null) Modifier.managerGlasmioSource(alertScene) else Modifier)
        .then(if (rootBackdrop != null && !settings.solidBarEnabled) Modifier.layerBackdrop(rootBackdrop) else Modifier)) {
        CompositionLocalProvider(LocalOpenManagerPopupMenu provides { popupMenu = it }, LocalManagerConfirmation provides { confirmation = it }) {
            when (settings.uiMode) {
                UiMode.MATERIAL -> MaterialManager(settings, selectedPage, onSelected, settingsActions)
                UiMode.MIUIX -> MiuixManager(settings, selectedPage, onSelected, settingsActions)
            }
        }
    }
    if (rootBackdrop != null) popupMenu?.let { menu ->
        ManagerGlassPopupMenu(settings, rootBackdrop, menu, dark, onDismiss = { popupMenu = null })
    }
    if (alertScene != null) ManagerGlassDialog(alertScene, alert) { alertMounted = it }
    }
    }
}
