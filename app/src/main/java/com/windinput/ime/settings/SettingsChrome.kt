package com.windinput.ime.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页的外框零件：标题栏的「恢复默认」、对话框按钮行、返回后恢复滚动位置。
 */

/** 一屏标题栏右侧的「恢复默认」：页面内容用 [ResetInTitle] 挂上，离开时自动摘掉 */
internal class TitleActions {
    var reset by mutableStateOf<(() -> Unit)?>(null)
}

internal val LocalTitleActions = staticCompositionLocalOf { TitleActions() }

/**
 * 在本屏标题栏放「恢复默认」。安卓设置没有「应用 / 保存」，改了即生效，所以不在每行标「已自定义」
 * （行高随之变、界面抖），而是每页一个恢复入口。点了由 [onReset] 自己决定确认与提示。
 */
@Composable
internal fun ResetInTitle(onReset: () -> Unit) {
    val holder = LocalTitleActions.current
    val latest by rememberUpdatedState(onReset)
    DisposableEffect(holder) {
        holder.reset = { latest() }
        onDispose { holder.reset = null }
    }
}

/** 标题栏右侧的文字按钮：图标（回转箭头）容易被看成「返回」，直接写字 */
@Composable
internal fun TitleTextAction(text: String, onClick: () -> Unit) {
    Text(
        text,
        modifier = Modifier
            .padding(end = 12.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        color = MiuixTheme.colorScheme.primary,
        fontSize = 16.sp,
    )
}

/** 子页底部固定按钮栏的挂点：设置页每屏一个，子页用 [FlowPage] 挂上按钮，离开时自动摘掉 */
internal class PageBar {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
}

/** 当前屏的 [PageBar]；不在设置页的屏里（如底部弹层）为空，按钮随内容排 */
internal val LocalPageBar = staticCompositionLocalOf<PageBar?> { null }

/** 子页按钮栏上的一个按钮 */
internal data class PageAction(
    val text: String,
    val enabled: Boolean = true,
    /** 危险操作（清除、重置）：用警示色 */
    val danger: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * 子页骨架：页顶一行短说明（长说明进 ⓘ）、内容、底部固定按钮栏。
 *
 * 按钮栏贴在屏幕底部（软键盘弹起时让到键盘上方），内容多时在它上方滚动；只有一个主按钮（主题色，
 * 危险操作用警示色），可再带一个次按钮（如「上一步」）。不放「取消」：返回即取消。
 * 没有按钮的子页只用页顶说明这一部分。
 */
@Composable
internal fun FlowPage(
    intro: String? = null,
    info: String? = null,
    infoTitle: String = "说明",
    /** 说明上方一行加重的标题（向导的「第 N/5 步 · 步骤名」） */
    heading: String? = null,
    primary: PageAction? = null,
    secondary: PageAction? = null,
    /** 按钮栏正上方的一行（进度、错误）：长表单滚动时也看得见 */
    note: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (heading != null) PageHeading(heading)
    if (intro != null) PageIntro(intro, infoTitle, info)
    content()
    if (primary == null && secondary == null) {
        note?.invoke()
        return
    }
    val bar = LocalPageBar.current
    if (bar == null) {
        PageButtons(primary, secondary, note)
        return
    }
    val p by rememberUpdatedState(primary)
    val s by rememberUpdatedState(secondary)
    val n by rememberUpdatedState(note)
    DisposableEffect(bar) {
        bar.content = { PageButtons(p, s, n) }
        onDispose { bar.content = null }
    }
}

@Composable
private fun PageHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(start = 16.dp),
        style = MiuixTheme.textStyles.headline1,
        fontWeight = FontWeight.Medium,
    )
}

/** 子页页顶的说明：小字一行，与卡片内文对齐；有长说明时 ⓘ 跟在后面 */
@Composable
private fun PageIntro(text: String, infoTitle: String, info: String?) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = text,
            modifier = Modifier.weight(1f, fill = false),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        if (info != null) InfoButton(infoTitle, info)
    }
}

/** 按钮栏：次按钮在左、主按钮在右，等宽；底色同页面，内容从它下面滚过 */
@Composable
private fun PageButtons(primary: PageAction?, secondary: PageAction?, note: (@Composable () -> Unit)?) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MiuixTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(top = 4.dp),
    ) {
        note?.invoke()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            secondary?.let { PageButton(it, main = false) }
            primary?.let { PageButton(it, main = true) }
        }
    }
}

@Composable
private fun RowScope.PageButton(a: PageAction, main: Boolean) {
    val colors = when {
        !main -> ButtonDefaults.textButtonColors()
        a.danger -> ButtonDefaults.textButtonColors(
            color = MiuixTheme.colorScheme.error,
            textColor = MiuixTheme.colorScheme.onError,
        )
        else -> ButtonDefaults.textButtonColorsPrimary()
    }
    TextButton(text = a.text, onClick = a.onClick, enabled = a.enabled, colors = colors, modifier = Modifier.weight(1f))
}

/** 列表对话框：标题 + 一列可点的行，点一项即关（安卓「长按菜单 / 操作列表」的样子） */
@Composable
internal fun ActionListDialog(title: String, items: List<Pair<String, () -> Unit>>, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(vertical = 12.dp)) {
                Text(
                    title,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                )
                for ((label, run) in items) {
                    BasicComponent(
                        title = label,
                        onClick = {
                            onDismiss()
                            run()
                        },
                    )
                }
            }
        }
    }
}

/** 对话框底部按钮行：靠右，按钮之间留空（miuix 按钮自带底色，贴在一起像一整块） */
@Composable
internal fun DialogButtons(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
        content = content,
    )
}

/** 确认对话框：标题、一段说明、取消 / [confirmText]；[danger]（删除、清空、重置、离开）时确认键用警示色，否则主题色 */
@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false,
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Text(text)
                Spacer(Modifier.height(16.dp))
                DialogButtons {
                    TextButton(text = "取消", onClick = onDismiss)
                    TextButton(
                        text = confirmText,
                        onClick = onConfirm,
                        colors = if (danger) {
                            ButtonDefaults.textButtonColors(color = MiuixTheme.colorScheme.error, textColor = MiuixTheme.colorScheme.onError)
                        } else {
                            ButtonDefaults.textButtonColorsPrimary()
                        },
                    )
                }
            }
        }
    }
}

/**
 * 设置项的 ⓘ：短说明常驻一行，原理、例子、例外这些放进来，点开才看（与电脑版悬停看完整说明对应）。
 * 图标小、颜色跟说明文字一样淡，不跟开关抢眼；点按区域仍有 36dp。
 */
@Composable
internal fun InfoButton(title: String, detail: String) {
    var open by remember { mutableStateOf(false) }
    Icon(
        imageVector = MiuixIcons.Info,
        contentDescription = "$title 的说明",
        modifier = Modifier
            .clip(CircleShape)
            .clickable { open = true }
            .padding(8.dp)
            .size(20.dp),
        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
    if (open) InfoDialog(title, detail) { open = false }
}

/**
 * 给 miuix 的开关行 / 下拉行补上「标题后面的 ⓘ」：这两个组件的标题只能是字符串、没有标题后插槽，
 * 只能把 ⓘ 叠在行上，位置按标题文字的实测宽度算（标题样式与 miuix 的 BasicComponent 一致：
 * headline1 + Medium，行内边距 16dp）。这样开关、下拉、数值、文本几类行的 ⓘ 都紧跟在标题后面。
 * [detail] 为空时原样画 [content]。
 */
@Composable
internal fun WithTitleInfo(title: String, detail: String?, content: @Composable () -> Unit) {
    if (detail == null) {
        content()
        return
    }
    val measurer = rememberTextMeasurer()
    val style = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.Medium)
    val size = remember(title, style) { measurer.measure(title, style).size }
    val density = LocalDensity.current
    Box {
        content()
        val x = with(density) { 16.dp + size.width.toDp() }
        // 图标点按区 36dp，纵向对齐第一行标题的中线
        val y = with(density) { 16.dp + (size.height / 2).toDp() - 18.dp }
        Box(Modifier.offset(x = x, y = y)) { InfoButton(title, detail) }
    }
}

/** 只读说明框：一个「知道了」 */
@Composable
internal fun InfoDialog(title: String, text: String, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Text(text)
                Spacer(Modifier.height(16.dp))
                DialogButtons { TextButton(text = "知道了", onClick = onDismiss) }
            }
        }
    }
}

/** 恢复滚动最多等内容加载这么久；再久就按当时的高度能滚多少算多少 */
private const val RESTORE_WAIT_MS = 2000L

/**
 * 返回上一级后停在离开时的位置。`rememberScrollState` 自己也会存位置，但内容异步加载的页
 * （方案设置读核心）回来那一刻还是空的，存下的位置被截成 0，加载完已回不去了。
 * 这里另存一份目标位置，等内容高到够滚过去再滚，滚到之前不拿截断后的值覆盖它。
 */
@Composable
internal fun rememberRestoringScrollState(): ScrollState {
    val scroll = remember { ScrollState(0) }
    var target by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(scroll) {
        if (target > 0) {
            val want = target
            // 未测量时 maxValue 是 Int.MAX_VALUE，不算数
            withTimeoutOrNull(RESTORE_WAIT_MS) {
                snapshotFlow { scroll.maxValue }.first { it != Int.MAX_VALUE && it >= want }
            }
            scroll.scrollTo(want)
        }
        snapshotFlow { scroll.value }.collect { target = it }
    }
    return scroll
}
