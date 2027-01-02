package io.github.offlineglass.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.*
import io.github.offlineglass.hook.adapters.systemui.SystemUiEditSession
import io.github.offlineglass.hook.adapters.systemui.LocalSystemUiEditorConfig
import io.github.offlineglass.hook.adapters.systemui.systemUiEditorSurface
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/** Only the board is embedded. The plugin retains its edit header, Done,
 * original QS catalogue, scroll physics and window. No Activity or dialog. */
@Composable
internal fun NativeControlEditor(session: SystemUiEditSession) {
    val settings = remember(session, session.config.rendersShadeGlass) {
        ManagerSettings(UiMode.MIUIX, ColorMode.DARK, dynamicColor = false, liquidGlassEnabled = session.config.rendersShadeGlass,
            bottomGradientBlurEnabled = false, solidBarEnabled = false, outlineEnabled = true,
            glass = session.config, appEnabled = emptyMap(), installedPackages = emptySet(),
            appConfigs = emptyMap(), appOverrides = emptySet(), miMarketTabEnabled = emptyMap(),
            lastActivePackage = null, lastActiveTime = 0L)
    }
    val theme = remember { ThemeController(ColorSchemeMode.Dark, isDark = true) }
    var pending by remember { mutableStateOf<ManagerConfirmation?>(null) }
    CompositionLocalProvider(LocalSystemUiEditorConfig provides session.config,
        LocalIosDark provides true, LocalManagerConfirmation provides { request ->
        pending = request
        session.dismissConfirmation = { pending = null; session.dismissConfirmation = null }
    }) {
        MiuixTheme(controller = theme) {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color.White, onSurfaceVariant = Color.White)) {
                Box(Modifier.fillMaxSize()) {
                    ControlCenterBoard(session.config, PaddingValues(0.dp), settings, session::save, session)
                    pending?.let { dialog ->
                        EditorDetailViewport(session, detail = false) {
                            val shape = remember { BottomBarSquircleShape(CornerSize(24.dp), -1f) }
                            val button = remember { BottomBarSquircleShape(CornerSize(50), -1f) }
                            Box(Modifier.align(Alignment.Center).padding(24.dp)
                                .then(systemUiEditorSurface(shape, session.config, Color(0x80303034)))) {
                                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(dialog.title, color = Color.White, style = MaterialTheme.typography.titleLarge)
                                    Text(dialog.body, color = Color.White)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlineActionButton("取消", Modifier.weight(1f).height(48.dp), null,
                                            button, Color(0xFFE2E2E2), Color(0xFF222222), session.config) { session.back() }
                                        OutlineActionButton("确定", Modifier.weight(1f).height(48.dp), null,
                                            button, Color(0xFF1261CD), Color.White, session.config) {
                                            session.back()
                                            dialog.confirm()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// Only transform the board. Dialogs, the native catalogue and the window
// header retain their own measurements. No offscreen bitmap is needed.
internal fun Modifier.editorBoard(viewport: ControlCenterEditorViewport): Modifier = layout { measurable, constraints ->
    val height = kotlin.math.ceil(viewport.boardDistance(constraints.maxHeight.toFloat())).toInt()
    val child = measurable.measure(Constraints.fixed(viewport.logicalWidth, height))
    layout(constraints.maxWidth, constraints.maxHeight) {
        child.placeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = viewport.scale
            scaleY = viewport.scale
            translationX = viewport.translationX
        }
    }
}

@Composable
internal fun EditorDetailViewport(session: SystemUiEditSession?, detail: Boolean = true,
                                  content: @Composable BoxScope.() -> Unit) {
    if (session == null) {
        Box(Modifier.fillMaxSize(), content = content)
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().then(if (detail) Modifier else Modifier.background(Color.Black.copy(alpha = .36f)))
        .pointerInput(session) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    session.disallowIntercept(event.changes.any { it.pressed })
                }
            }
        }) {
        val density = LocalDensity.current
        val top = if (detail) session.detailOffset() else session.topOffset()
        val visible = (session.visibleBottom(constraints.maxHeight) - top).coerceAtLeast(1)
        Box(Modifier.fillMaxWidth().offset { IntOffset(0, top) }.height(with(density) { visible.toDp() }),
            content = content)
    }
}

@Composable
internal fun NativeRemoveBadge(name: String, modifier: Modifier, onRemove: () -> Unit) {
    Canvas(modifier.size(32.dp).semantics { contentDescription = "移除$name" }
        .clickable(role = Role.Button, onClick = onRemove)) {
        drawCircle(Color(0xFFFF3B30), radius = 11.dp.toPx())
        val half = Offset(4.5.dp.toPx(), 0f)
        drawLine(Color.White, center - half, center + half, 2.dp.toPx(), StrokeCap.Round)
    }
}
