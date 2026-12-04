package com.windinput.ime.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.windinput.ime.WindInputApp
import com.windinput.ime.core.HiddenSchemas
import com.windinput.ime.core.UserConfig
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs

/**
 * 「在手机上隐藏」的方案集合（[HiddenSchemas]）。设置页各处共用一份可观察状态，
 * 在方案的设置页里改了，方案页 / 高级页回来就是新的。
 */
internal object HiddenSchemaState {
    private var state: MutableState<Set<String>>? = null

    fun state(context: android.content.Context): MutableState<Set<String>> =
        state ?: mutableStateOf(HiddenSchemas.parse(config(context).getString(HiddenSchemas.KEY, ""))).also { state = it }

    fun set(context: android.content.Context, id: String, hide: Boolean) {
        val s = state(context)
        s.value = if (hide) s.value + id else s.value - id
        config(context).put(HiddenSchemas.KEY, HiddenSchemas.format(s.value))
    }

    private fun config(context: android.content.Context) =
        UserConfig((context.applicationContext as WindInputApp).dataDirs.keyboardConfigFile)
}

/** 方案设置页最下方的「在手机上隐藏」开关 */
@Composable
internal fun HideOnPhoneCard(id: String) {
    val context = LocalContext.current
    val hidden by HiddenSchemaState.state(context)
    Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        SwitchPreference(
            checked = id in hidden,
            onCheckedChange = { HiddenSchemaState.set(context, id, it) },
            title = "在手机上隐藏",
            summary = "不在方案列表和键盘切换里显示，可在方案页「高级」里找回；电脑端不受影响",
        )
    }
}

/**
 * 竖排列表，长按一行后上下拖动排序（照电脑端方案列表的拖拽）。只有 [canDrag] 的行能拖、能被换位；
 * 松手时按新顺序回调 [onCommit]。拖动期间列表自己维护顺序，不依赖外部刷新。
 */
@Composable
internal fun <T> DragReorderColumn(
    items: List<T>,
    id: (T) -> String,
    canDrag: (T) -> Boolean,
    onCommit: (List<T>) -> Unit,
    row: @Composable (T, Modifier) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val latest = rememberUpdatedState(items)
    val commit = rememberUpdatedState(onCommit)
    var order by remember { mutableStateOf(items.map(id)) }
    var dragId by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableStateMapOf<String, Int>() }
    val lastY = remember { HashMap<String, Float>() }
    LaunchedEffect(items) { if (dragId == null) order = items.map(id) }

    val byId = items.associateBy(id)
    val shown = order.mapNotNull(byId::get) + items.filter { id(it) !in order }
    Column {
        for (item in shown) {
            val k = id(item)
            key(k) {
                val dragging = dragId == k
                // 换位动画：别的行被挤开时，从旧位置滑到新位置；松手的那一行从落点滑进槽位
                val slide = remember { Animatable(0f) }
                val scope = rememberCoroutineScope()
                var mod: Modifier = Modifier
                    .onSizeChanged { heights[k] = it.height }
                    .onGloballyPositioned { c ->
                        val y = c.positionInParent().y
                        val last = lastY[k]
                        lastY[k] = y
                        if (last != null && dragId != k && abs(last - y) > 1f) {
                            scope.launch {
                                slide.snapTo(slide.value + last - y)
                                slide.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
                            }
                        }
                    }
                if (canDrag(item)) {
                    mod = mod.pointerInput(k) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                dragId = k
                                offset = 0f
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                offset += amount.y
                                val i = order.indexOf(k)
                                val j = if (offset > 0) i + 1 else i - 1
                                val neighbour = order.getOrNull(j)?.let { n -> latest.value.firstOrNull { id(it) == n } }
                                if (neighbour != null && canDrag(neighbour)) {
                                    val h = heights[order[j]] ?: 0
                                    if (abs(offset) > h / 2f) {
                                        order = order.toMutableList().also { java.util.Collections.swap(it, i, j) }
                                        offset += if (j > i) -h else h
                                    }
                                }
                            },
                            onDragEnd = {
                                val drop = offset
                                dragId = null
                                offset = 0f
                                scope.launch {
                                    slide.snapTo(drop)
                                    slide.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
                                }
                                val map = latest.value.associateBy(id)
                                commit.value(order.mapNotNull(map::get))
                            },
                            onDragCancel = {
                                dragId = null
                                offset = 0f
                                order = latest.value.map(id)
                            },
                        )
                    }
                }
                mod = mod.graphicsLayer { translationY = slide.value + if (dragging) offset else 0f }
                if (dragging) {
                    mod = mod
                        .zIndex(1f)
                        .shadow(8.dp, RoundedCornerShape(16.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                } else if (slide.isRunning) {
                    mod = mod.zIndex(0.5f)
                }
                row(item, mod)
            }
        }
    }
}

/** 拖动条：三道横线，放在可拖动行的最前面，提示这一行能长按拖动 */
@Composable
internal fun DragHandle(enabled: Boolean) {
    val color = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Canvas(Modifier.padding(end = 10.dp).size(width = 12.dp, height = 9.dp)) {
        if (!enabled) return@Canvas
        val stroke = 1.5.dp.toPx()
        for (i in 0..2) {
            val y = stroke / 2 + i * (size.height - stroke) / 2
            drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}
