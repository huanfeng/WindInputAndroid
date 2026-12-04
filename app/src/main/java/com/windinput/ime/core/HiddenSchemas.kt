package com.windinput.ime.core

/**
 * 「在手机上隐藏」的方案：同步后方案可能很多，用不上的不想占键盘里的切换列表。
 *
 * 只存在手机键盘侧配置（`ui.android.hidden_schemas`，逗号分隔的方案 id），不写核心用户层——
 * 方案本身照常启用，电脑端与同步的数据不受影响。隐藏只影响手机上的两处显示：设置页方案列表与键盘里的
 * 切换列表（长按中英键、键盘选择面板）；当前正在用的方案不会被藏掉，免得选中态对不上。
 */
object HiddenSchemas {
    const val KEY = "ui.android.hidden_schemas"

    fun parse(raw: String): Set<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    fun format(ids: Set<String>): String = ids.sorted().joinToString(",")

    /** 切换列表里该显示的：未隐藏的 + 正在用的 */
    fun visible(schemas: List<SchemaEntry>, hidden: Set<String>): List<SchemaEntry> =
        schemas.filter { it.id !in hidden || it.active }

    /**
     * 在启用顺序 [order] 里把 [id] 往前（[delta] < 0）或往后（> 0）挪一位：与同方向最近的、
     * 没被隐藏的方案互换（隐藏的不在列表里看得见，跨过它们才算「挪了一位」）。挪不动返回原列表。
     */
    fun move(order: List<String>, hidden: Set<String>, id: String, delta: Int): List<String> {
        val from = order.indexOf(id)
        if (from < 0 || delta == 0) return order
        val step = if (delta < 0) -1 else 1
        var to = from + step
        while (to in order.indices && order[to] in hidden) to += step
        if (to !in order.indices) return order
        return order.toMutableList().also { java.util.Collections.swap(it, from, to) }
    }
}
