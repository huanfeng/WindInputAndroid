package com.windinput.ime.settings

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import uniffi.wind_android.ConfigException
import uniffi.wind_android.PhraseGroupInfo
import uniffi.wind_android.PhraseInfo
import uniffi.wind_android.PhraseLibInfo
import uniffi.wind_android.WindCore

/** 「命令短语」页的第三层：某个系统短语组、某个用户短语分库（路由的 detail 值） */
private const val PHRASE_GROUP_PREFIX = "phrase-group:"
private const val PHRASE_LIB_PREFIX = "phrase-lib:"

/** 「默认」库（核心里名字是空串）的显示名 */
private const val DEFAULT_LIB = "默认"

internal fun phraseGroupDetail(id: String) = PHRASE_GROUP_PREFIX + id

internal fun phraseLibDetail(name: String) = PHRASE_LIB_PREFIX + name

/** detail 是不是短语组 / 分库的页面 */
internal fun isPhraseSetDetail(detail: String?): Boolean =
    detail != null && (detail.startsWith(PHRASE_GROUP_PREFIX) || detail.startsWith(PHRASE_LIB_PREFIX))

internal fun phraseLibLabel(name: String) = name.ifEmpty { DEFAULT_LIB }

/** 组 / 分库一行的副标题：「24 条」「已关闭 · 24 条」「文件有误」 */
internal fun phraseSetSummary(entries: UInt, enabled: Boolean, broken: Boolean): String = when {
    broken -> "文件有误，读不出内容"
    enabled -> "$entries 条"
    else -> "已关闭 · $entries 条"
}

/** 要不要列出分库：有分库，或「默认」库被整库关掉（电脑上关的，得有地方开回来） */
internal fun showPhraseLibs(libs: List<PhraseLibInfo>): Boolean =
    libs.size > 1 || libs.any { !it.enabled }

/** 本页的读写：写操作放后台，失败报核心给的原因（只读模式等），成功后重读 */
private class PhraseOps(private val context: Context, private val scope: CoroutineScope) {
    /** 变一次就重读一次列表 */
    var reload by mutableIntStateOf(0)

    /** [op] 返回非空即作为失败原因 */
    fun write(done: String?, onSuccess: () -> Unit = {}, op: (WindCore) -> String?) {
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                val core = CoreAccess.obtainCore(context) ?: return@withContext "输入法核心未就绪"
                try {
                    op(core)
                } catch (e: ConfigException) {
                    (e as? ConfigException.Rejected)?.reason ?: e.toString()
                } catch (e: Exception) {
                    "操作失败：${e.message ?: e}"
                }
            }
            (error ?: done)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
            if (error == null) onSuccess()
            reload++
        }
    }
}

@Composable
private fun rememberPhraseOps(): PhraseOps {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember { PhraseOps(context, scope) }
}

/** 按 [PhraseOps.reload] 重读；null = 还没读到 */
@Composable
private fun <T : Any> rememberLoaded(ops: PhraseOps, read: (WindCore) -> T): Result<T>? {
    val context = LocalContext.current
    var data by remember { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(ops.reload) {
        data = withContext(Dispatchers.IO) {
            runCatching { read(CoreAccess.obtainCore(context) ?: error("输入法核心未就绪")) }
        }
    }
    return data
}

private class PhraseData(
    val phrases: List<PhraseInfo>,
    val groups: List<PhraseGroupInfo>,
    val libs: List<PhraseLibInfo>,
)

/**
 * 命令短语：打编码出一段固定文字（地址、常用回复）或模板（日期、时间）。
 *
 * 与电脑版短语管理同一份数据。系统短语按组列（「日期时间」「符号」…），点进去整组开关或逐条开关；
 * 自己加的直接列在本页，可删。电脑上建的分库同步过来后另列一张卡，点进去看（手机上不建、不改名）。
 */
@Composable
internal fun PhrasesSection(onOpen: (id: String, name: String) -> Unit) {
    val ops = rememberPhraseOps()
    var query by remember { mutableStateOf("") }
    var confirmRestore by remember { mutableStateOf(false) }
    val loaded = rememberLoaded(ops) { PhraseData(it.phrases(), it.phraseGroups(), it.phraseLibs()) }
    val data = loaded?.getOrNull()
    if (data == null) {
        // 核心拿不到就一直是 null：给出原因，别让人以为还在加载
        SectionTitle(loaded?.exceptionOrNull()?.let { "读取失败：${it.message}" } ?: "正在读取…")
        return
    }

    AddPhraseCard { code, text, clear ->
        ops.write("已添加「$text」", onSuccess = clear) { it.phraseAdd(code, text); null }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            TextField(
                value = query,
                onValueChange = { query = it },
                label = "按编码或内容搜索",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
    }
    val q = query.trim()
    val shown = if (q.isEmpty()) data.phrases else data.phrases.filter { q in it.code || q in it.text }
    val (system, mine) = shown.partition { it.isSystem }

    SectionTitle("我的短语 · ${mine.size} 条")
    PhraseList(
        phrases = mine,
        empty = if (q.isEmpty()) "还没有自己加的短语" else "没有找到",
        onToggle = { p, on -> ops.write(null) { it.phraseSetEnabled(p.code, p.text, on); null } },
        onDelete = { p -> ops.write("已删除「${p.text}」") { it.phraseRemove(p.code, p.text); null } },
    )

    if (q.isNotEmpty()) {
        // 搜索时不分组，命中的直接列出来
        SectionTitle("系统短语 · ${system.size} 条")
        SystemPhraseList(system, ops)
        return
    }

    if (showPhraseLibs(data.libs)) {
        SectionTitle("短语分库")
        Card(modifier = Modifier.fillMaxWidth()) {
            for (l in data.libs) {
                val label = phraseLibLabel(l.name)
                NavRow(label, phraseSetSummary(l.entries, l.enabled, l.broken)) { onOpen(phraseLibDetail(l.name), label) }
            }
        }
    }

    SectionTitle("系统短语 · ${system.size} 条")
    Card(modifier = Modifier.fillMaxWidth()) {
        for (g in data.groups) {
            NavRow(g.label, phraseSetSummary(g.entries, g.enabled, g.broken)) { onOpen(phraseGroupDetail(g.id), g.label) }
        }
        NavRow("系统短语恢复默认", "开关回到默认设定，自己加的不动") { confirmRestore = true }
    }
    if (confirmRestore) {
        ConfirmDialog(
            title = "系统短语恢复默认",
            text = "自带各组与其中每条短语的开关回到默认设定，默认关闭的仍关闭。自己加的短语不动。",
            confirmText = "恢复",
            onConfirm = {
                confirmRestore = false
                // 核心同步系统短语失败时只记日志、返回 0（成功时是系统短语条数，不会是 0）
                ops.write("已恢复默认") { if (it.phrasesRestoreDefaults() == 0uL) "恢复失败，系统短语没有改动" else null }
            },
            onDismiss = { confirmRestore = false },
        )
    }
}

private class PhraseSetData(
    val label: String,
    val enabled: Boolean,
    val broken: Boolean,
    /** 不生效的方案（显示名） */
    val offSchemas: List<String>,
    val phrases: List<PhraseInfo>,
)

/** 一个系统短语组或分库的页面：整组开关在顶上，下面逐条列出；分库还能加、能删。 */
@Composable
internal fun PhraseSetScreen(detail: String, onLoaded: (title: String) -> Unit) {
    val ops = rememberPhraseOps()
    val isGroup = detail.startsWith(PHRASE_GROUP_PREFIX)
    val id = detail.removePrefix(if (isGroup) PHRASE_GROUP_PREFIX else PHRASE_LIB_PREFIX)
    val loaded = rememberLoaded(ops) { core -> if (isGroup) loadGroup(core, id) else loadLib(core, id) }
    val d = loaded?.getOrNull()
    if (d == null) {
        SectionTitle(loaded?.exceptionOrNull()?.let { "读取失败：${it.message}" } ?: "正在读取…")
        return
    }
    // 转屏、进程回收后路由还在、标题表没了，读到后补上
    LaunchedEffect(d.label) { onLoaded(d.label) }

    Card(modifier = Modifier.fillMaxWidth()) {
        ToggleLine(
            "启用「${d.label}」",
            if (d.offSchemas.isEmpty()) "关闭后本组短语都不出现" else "这些方案不生效：${d.offSchemas.joinToString("、")}",
            d.enabled,
        ) { on ->
            ops.write(null) { if (isGroup) it.phraseGroupSetEnabled(id, on) else it.phraseLibSetEnabled(id, on); null }
        }
    }
    if (d.broken) {
        SectionTitle("文件有误，读不出内容")
        return
    }
    if (isGroup) {
        SectionTitle("${d.phrases.size} 条")
        SystemPhraseList(d.phrases, ops, d.enabled)
        return
    }
    // 默认库的条目走 phrase*，分库走 phraseLib*
    val default = id.isEmpty()
    AddPhraseCard { code, text, clear ->
        ops.write("已添加「$text」", onSuccess = clear) {
            if (default) it.phraseAdd(code, text) else it.phraseLibAdd(id, code, text)
            null
        }
    }
    SectionTitle("${d.phrases.size} 条")
    PhraseList(
        phrases = d.phrases,
        empty = "还没有短语",
        enabled = d.enabled,
        onToggle = { p, on ->
            ops.write(null) {
                if (default) it.phraseSetEnabled(p.code, p.text, on) else it.phraseLibEntrySetEnabled(id, p.code, p.text, on)
                null
            }
        },
        onDelete = { p ->
            ops.write("已删除「${p.text}」") {
                if (default) it.phraseRemove(p.code, p.text) else it.phraseLibRemove(id, p.code, p.text)
                null
            }
        },
    )
}

private fun schemaNames(core: WindCore, ids: List<String>): List<String> {
    if (ids.isEmpty()) return ids
    val names = core.schemas().associate { it.id to it.name }
    return ids.map { names[it]?.ifEmpty { null } ?: it }
}

private fun loadGroup(core: WindCore, id: String): PhraseSetData {
    val g = core.phraseGroups().firstOrNull { it.id == id } ?: error("这组短语已不存在")
    return PhraseSetData(
        g.label, g.enabled, g.broken, schemaNames(core, g.offSchemas),
        core.phrases().filter { it.isSystem && it.group == id },
    )
}

private fun loadLib(core: WindCore, name: String): PhraseSetData {
    val l = core.phraseLibs().firstOrNull { it.name == name } ?: error("这个分库已不存在")
    val phrases = if (name.isEmpty()) core.phrases().filter { !it.isSystem } else core.phraseLibEntries(name)
    return PhraseSetData(phraseLibLabel(name), l.enabled, l.broken, schemaNames(core, l.offSchemas), phrases)
}

/** 添加短语：[onAdd] 收 (编码, 内容, 成功后清空输入框) */
@Composable
private fun AddPhraseCard(onAdd: (code: String, text: String, clear: () -> Unit) -> Unit) {
    var newCode by remember { mutableStateOf("") }
    var newText by remember { mutableStateOf("") }
    SectionTitle("添加短语")
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(
                value = newText,
                onValueChange = { newText = it },
                label = "内容（如地址、常用回复）",
                modifier = Modifier.fillMaxWidth(),
            )
            TextField(
                value = newCode,
                onValueChange = { newCode = it },
                label = "编码（打这个编码时出现在候选里）",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            TextButton(
                text = "添加",
                enabled = newCode.isNotBlank() && newText.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                onClick = { onAdd(newCode.trim(), newText.trim()) { newCode = ""; newText = "" } },
            )
        }
    }
}

@Composable
private fun SystemPhraseList(phrases: List<PhraseInfo>, ops: PhraseOps, enabled: Boolean = true) =
    PhraseList(
        phrases = phrases,
        empty = "没有找到",
        enabled = enabled,
        onToggle = { p, on -> ops.write(null) { it.phraseSetEnabled(p.code, p.text, on); null } },
        onDelete = null,
    )

/** 一卡短语；[enabled] 为假（整组关着）时各条的开关灰显 */
@Composable
private fun PhraseList(
    phrases: List<PhraseInfo>,
    empty: String,
    enabled: Boolean = true,
    onToggle: (PhraseInfo, Boolean) -> Unit,
    onDelete: ((PhraseInfo) -> Unit)?,
) {
    var selected by remember { mutableStateOf<PhraseInfo?>(null) }
    Card(modifier = Modifier.fillMaxWidth()) {
        if (phrases.isEmpty()) NavRow(empty, null, null)
        for (p in phrases) {
            PhraseRow(
                phrase = p,
                enabled = enabled,
                selected = selected == p,
                onClick = if (onDelete == null) null else ({ selected = if (selected == p) null else p }),
                onToggle = { on -> selected = null; onToggle(p, on) },
                onDelete = onDelete?.let { { selected = null; it(p) } },
            )
        }
    }
}

/**
 * 一条短语：编码 + 内容 + 开关。用户短语点一下行尾出「删除」（同「我的词条」）；
 * 系统短语删不掉，只能关。
 */
@Composable
private fun PhraseRow(
    phrase: PhraseInfo,
    enabled: Boolean,
    selected: Boolean,
    onClick: (() -> Unit)?,
    onToggle: (Boolean) -> Unit,
    onDelete: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 先给打出来的样子（「2026年10月21日」「好的 · 收到 · …」），模板原文（`$Y年$M月$D日`）
        // 只在两者不同时小字附在下面——只有原文的话，普通用户看不懂这条是干什么的
        val preview = phrase.preview.ifEmpty { phrase.text }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = phrase.code)
            Text(
                text = preview,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
            )
            if (preview != phrase.text) {
                Text(
                    text = phrase.text,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.6f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected && onDelete != null) {
            Text(
                text = "删除",
                modifier = Modifier
                    .clickable(onClick = onDelete)
                    .padding(horizontal = 12.dp),
                color = MiuixTheme.colorScheme.primary,
            )
        }
        Switch(checked = phrase.enabled, onCheckedChange = onToggle, enabled = enabled)
    }
}
