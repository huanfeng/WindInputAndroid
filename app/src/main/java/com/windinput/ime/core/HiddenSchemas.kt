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
     * 把可见方案拖出的新顺序 [newVisible] 并回完整的启用顺序 [order]：隐藏的方案留在原位，
     * 其余位置按 [newVisible] 依次回填。数量对不上（列表在拖动期间变了）时原样返回。
     */
    fun mergeVisibleOrder(order: List<String>, hidden: Set<String>, newVisible: List<String>): List<String> {
        val slots = order.count { it !in hidden }
        if (newVisible.size != slots || newVisible.toSet() != order.filter { it !in hidden }.toSet()) return order
        val it = newVisible.iterator()
        return order.map { id -> if (id in hidden) id else it.next() }
    }
}
