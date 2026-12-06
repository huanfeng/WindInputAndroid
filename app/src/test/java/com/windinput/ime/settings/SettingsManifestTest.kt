package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsManifestTest {

    private val bundled by lazy {
        SettingsManifest.parse(File("src/main/assets/data/settings_manifest.toml").readText())
    }

    @Test
    fun homeHasThreeSegmentsInDesignOrder() {
        assertEquals(
            listOf("schema", "input", "ui", "stats", "dict", "keyboard", "keys", "toolbar", "advanced", "sync", "about"),
            bundled.homePages.map { it.id },
        )
        assertEquals(listOf("shared", "android", "tail"), bundled.homePages.map { it.segment }.distinct())
    }

    /** 键盘项的值只在 K 侧，没有默认值就显示成空 */
    @Test
    fun androidItemsHaveDefaults() {
        val missing = bundled.items.filter { it.source == SettingSource.ANDROID && it.defaultValue == null }
        assertTrue("键盘项缺默认值：${missing.map { it.key }}", missing.isEmpty())
    }

    /** 键的命名空间决定来源：ui.android.* 只有键盘读，其余都是核心注册表里的键 */
    @Test
    fun sourceMatchesKeyNamespace() {
        val wrong = bundled.items.filter {
            (it.source == SettingSource.ANDROID) != it.key.startsWith("ui.android.")
        }
        assertTrue("来源与键名不符：${wrong.map { it.key }}", wrong.isEmpty())
    }

    @Test
    fun selectItemsHaveOptionsAndKeysAreUnique() {
        val noOptions = bundled.items.filter { it.type == "select" && it.options.isEmpty() }
        assertTrue("select 没有选项：${noOptions.map { it.key }}", noOptions.isEmpty())
        val dup = bundled.items.groupBy { it.key }.filter { it.value.size > 1 }.keys
        assertTrue("键重复：$dup", dup.isEmpty())
    }

    @Test
    fun sectionsKeepFirstAppearanceOrder() {
        assertEquals(
            listOf("模糊音", "临时拼音", "临时英文"),
            bundled.sectionsOf("schema").map { it.first },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun itemOnUnknownPageIsRejected() {
        SettingsManifest.parse(
            """
            [[page]]
            id = "a"
            [[item]]
            page = "b"
            key = "x"
            source = "engine"
            """.trimIndent(),
        )
    }

    @Test
    fun heightAndFontSizeItemsCarryPreview() {
        val previews = bundled.items.filter { it.preview != null }.associate { it.key to it.preview }
        assertEquals(
            mapOf(
                "ui.android.candidate_text_sp" to "candidate_text",
                "ui.android.row_height_portrait" to "keyboard_rows",
                "ui.android.row_height_landscape" to "keyboard_rows",
            ),
            previews,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownPreviewIsRejected() {
        SettingsManifest.parse(
            """
            [[page]]
            id = "a"
            [[item]]
            page = "a"
            key = "ui.android.x"
            source = "android"
            type = "int"
            preview = "nope"
            """.trimIndent(),
        )
    }

    /** 滑块的浮点值吸附到 min 起算的步长网格，且不出范围 */
    @Test
    fun sliderSnapsToStepGrid() {
        assertEquals(56, snapToStep(56.9f, 40, 72, 2))
        assertEquals(58, snapToStep(57.1f, 40, 72, 2))
        assertEquals(40, snapToStep(30f, 40, 72, 2))
        assertEquals(72, snapToStep(80f, 40, 72, 2))
        assertEquals(19, snapToStep(19.4f, 15, 24, 1))
    }

    /** 简繁二选一要互相指向，否则只有一个方向会自动关掉另一个 */
    @Test
    fun exclusivePairsPointAtEachOther() {
        val pairs = bundled.items.filter { it.exclusiveWith != null }.associate { it.key to it.exclusiveWith }
        assertTrue("清单里应有二选一项", pairs.isNotEmpty())
        for ((a, b) in pairs) assertEquals("$a ↔ $b 应双向", a, pairs[b])
    }

    @Test(expected = IllegalArgumentException::class)
    fun enabledWhenMustReferToAToggle() {
        SettingsManifest.parse(
            """
            [[page]]
            id = "a"
            [[item]]
            page = "a"
            key = "input.x"
            source = "engine"
            type = "select"
            options = [{ value = "1" }]
            enabled_when = "input.no_such"
            """.trimIndent(),
        )
    }

    /** 每个页面都有图标，且名字在 SettingsIcons 里登记过（写错就是首页一行落回通用图标） */
    @Test
    fun everyPageIconResolves() {
        val m = bundled
        for (p in m.pages) {
            assertTrue("${p.id} 缺 icon", p.icon != null)
            assertTrue("${p.id} 的 icon「${p.icon}」没登记", p.icon in SettingsIcons.PAGE_ICON_NAMES)
        }
    }

    /** 实体键盘专属项靠「显示实体键盘设置」放出来：开关本身得在清单里、是键盘项、出厂关，且开关自己不能被藏起来 */
    @Test
    fun desktopItemsAreEngineKeysInTheirOwnSection() {
        val d = bundled.items.filter { it.desktop }
        assertTrue(d.map { it.key }.containsAll(listOf("ui.theme.name", "ui.candidate.layout", "ui.candidate.per_page")))
        for (it in d) {
            assertEquals(it.key, SettingSource.ENGINE, it.source)
            assertEquals(it.key, "电脑候选窗", it.section)
        }
    }

    @Test
    fun hardwareItemsAreGatedByAnAndroidToggle() {
        val m = bundled
        val hw = m.items.filter { it.hardware }
        assertTrue("至少有临时英文 / 临时拼音的触发键", hw.map { it.key }.containsAll(
            listOf("input.temp_english.trigger_keys", "input.temp_pinyin.trigger_keys"),
        ))
        val gate = m.items.firstOrNull { it.key == SettingsValues.HARDWARE_GATE }
        assertTrue("清单里缺开关 ${SettingsValues.HARDWARE_GATE}", gate != null)
        assertEquals(SettingSource.ANDROID, gate!!.source)
        assertEquals("toggle", gate.type)
        assertEquals(false, gate.defaultValue)
        assertTrue("开关自己不能是实体键盘项", !gate.hardware)
    }

    /** 分二级页的页：每组都有专属图标，且至少一项（空组会是一个点进去什么都没有的入口） */
    @Test
    fun subpageSectionsHaveIconsAndItems() {
        val m = bundled
        val subPages = m.pages.filter { it.subpages }
        assertTrue("至少方案、输入两页分二级", subPages.map { it.id }.containsAll(listOf("schema", "input")))
        for (p in subPages) {
            for ((name, items) in m.sectionsOf(p.id)) {
                assertTrue("${p.id} 有无名 section", name.isNotEmpty())
                assertTrue("${p.id}/$name 没有专属图标", name in SettingsIcons.SECTION_ICON_NAMES)
                assertTrue("${p.id}/$name 是空组", items.isNotEmpty())
                assertTrue("${p.id}/$name 与代码画的二级页撞名，会被遮住", name !in RESERVED_SUBPAGES)
            }
        }
    }

    /** 模糊音页：总开关一行，拼音对分声母 / 韵母两张网格卡；总开关关着全收起 */
    @Test
    fun fuzzyPageSplitsIntoCards() {
        val items = bundled.sectionsOf("schema").first { it.first == "模糊音" }.second
        assertEquals(listOf(null, "声母", "韵母"), items.map { it.card }.distinct())
        assertEquals("input.fuzzy.enabled", items.first().key)
        assertEquals(13, items.drop(1).size)
        assertTrue("拼音对都画成网格", items.drop(1).all { it.grid })
        assertTrue(
            "总开关关着时拼音对都收起",
            items.drop(1).all { it.enabledWhen == "input.fuzzy.enabled" },
        )
    }

    /**
     * 纠错与提示页：纠错总开关一行，规则随它收起；提示来源与带声调还管注释变量 `${correct_pinyin}`，
     * 不随「显示正确拼音」收起，只有提示范围跟它走
     */
    @Test
    fun correctionPageSplitsIntoCards() {
        val items = bundled.sectionsOf("input").first { it.first == "纠错与提示" }.second
        assertEquals(listOf(null, "纠错规则", "正确拼音提示"), items.map { it.card }.distinct())
        assertEquals("input.correction.enabled", items.first().key)
        val rules = items.filter { it.card == "纠错规则" }
        assertEquals(8, rules.size)
        assertTrue("规则随纠错总开关收起", rules.all { it.enabledWhen == "input.correction.enabled" })
        val hints = items.filter { it.card == "正确拼音提示" }.associateBy { it.key }
        assertEquals("input.correction.hint.enabled", hints.getValue("input.correction.hint.scope").enabledWhen)
        val free = hints.keys - "input.correction.hint.scope"
        assertTrue("其余提示项不收起", free.all { hints.getValue(it).enabledWhen == null })
    }

    @Test(expected = IllegalArgumentException::class)
    fun gridOnlyOnToggles() {
        SettingsManifest.parse(
            """
            [[page]]
            id = "a"
            [[item]]
            page = "a"
            key = "input.x"
            source = "engine"
            type = "select"
            grid = true
            options = [{ value = "1" }]
            """.trimIndent(),
        )
    }

    // ── 方案设置表单（scheme_form 页）──────────────────────────────

    private val schemeTypes = setOf("pinyin", "shuangpin", "codetable", "mixed", "english")

    @Test
    fun schemeFormItemsDeclareSchemes() {
        val form = bundled.itemsOf(SettingsManifest.SCHEME_FORM_PAGE)
        assertTrue("表单页不能是空的", form.isNotEmpty())
        val bad = form.filter { it.schemes.isEmpty() || !schemeTypes.containsAll(it.schemes) }
        assertTrue("schemes 缺失或取值不对：${bad.map { it.key }}", bad.isEmpty())
        val stray = bundled.items.filter { it.page != SettingsManifest.SCHEME_FORM_PAGE && it.schemes.isNotEmpty() }
        assertTrue("别的页不该写 schemes：${stray.map { it.key }}", stray.isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun schemesOutsideFormIsRejected() {
        SettingsManifest.parse(
            """
            [[page]]
            id = "a"
            [[item]]
            page = "a"
            key = "input.x"
            source = "engine"
            schemes = ["pinyin"]
            """.trimIndent(),
        )
    }

    /** 引擎项的键前缀与适用类型一致：给全拼的项就得是 schema.pinyin.*，否则核心按方案写不进去 */
    @Test
    fun schemeFormEngineKeysMatchType() {
        val prefix = mapOf(
            "pinyin" to "schema.pinyin.", "shuangpin" to "schema.pinyin.", "codetable" to "schema.codetable.",
            "mixed" to "schema.mix.", "english" to "schema.english.",
        )
        val bad = bundled.itemsOf(SettingsManifest.SCHEME_FORM_PAGE)
            .filter { it.source == SettingSource.ENGINE }
            .filter { item -> item.schemes.any { !item.key.startsWith(prefix.getValue(it)) } }
        assertTrue("键前缀与 schemes 不符：${bad.map { it.key }}", bad.isEmpty())
    }

    @Test
    fun schemeFormHasNoAdvanced() {
        val adv = bundled.itemsOf(SettingsManifest.SCHEME_FORM_PAGE).filter { it.advanced }
        assertTrue("方案表单不折叠：${adv.map { it.key }}", adv.isEmpty())
    }

    @Test
    fun pinyinGroupsInOrder() {
        assertEquals(
            listOf("基本", "九宫格键盘", "智能组词", "词组补全", "英文候选", "调频", "自动学习", "辅助码"),
            bundled.schemeGroups("pinyin").map { it.first },
        )
        val basic = bundled.schemeGroups("pinyin").first().second.map { it.key }
        assertTrue("双拼专有项不进全拼", "schema.pinyin.shuangpin.allow_full_pinyin" !in basic)
        val spBasic = bundled.schemeGroups("shuangpin").first().second.map { it.key }
        assertEquals("schema.pinyin.shuangpin.allow_full_pinyin", spBasic.first())
    }

    @Test
    fun otherTypesHaveGroups() {
        assertEquals(
            listOf("上屏", "匹配", "通配与 z 键", "调频", "自动造词", "英文候选", "整句输入（实验性）"),
            bundled.schemeGroups("codetable").map { it.first },
        )
        assertEquals(listOf("基本", "拼音部分", "英文部分"), bundled.schemeGroups("mixed").map { it.first })
        assertEquals(listOf("候选", "调频", "自动造词"), bundled.schemeGroups("english").map { it.first })
    }

    @Test
    fun schemaPageKeepsOnlyFuzzyAndTempModes() {
        // 与电脑版一致：全局的模糊音、临时拼音、临时英文在方案页（其余输入项在输入页）
        val keys = bundled.itemsOf("schema").map { it.key }
        assertTrue(
            "方案页只放模糊音与临时拼音 / 临时英文：$keys",
            keys.all { it.startsWith("input.fuzzy.") || it.startsWith("input.temp_pinyin.") || it.startsWith("input.temp_english.") },
        )
    }

    // ── 文案：短说明常驻一行，长的放进 ⓘ（docs/mobile-ux-reference.md「设置说明」）──────────

    /** 汉字算 1，ASCII 算半个：手机一行大约放得下 20 个汉字 */
    private fun width(s: String) = s.sumOf { if (it.code < 256) 0.5 else 1.0 }

    @Test
    fun summariesFitOneLine() {
        val long = bundled.items.filter { (it.summary?.let(::width) ?: 0.0) > SUMMARY_MAX }
        assertTrue("短说明超过 $SUMMARY_MAX 字（长的挪进 detail）：${long.map { it.key to it.summary }}", long.isEmpty())
        val period = bundled.items.filter { it.summary?.endsWith("。") == true }
        assertTrue("短说明不加句号：${period.map { it.key }}", period.isEmpty())
    }

    @Test
    fun detailsStayShortAndAddSomething() {
        val long = bundled.items.filter { (it.detail?.let(::width) ?: 0.0) > DETAIL_MAX }
        assertTrue("详细说明超过 $DETAIL_MAX 字：${long.map { it.key }}", long.isEmpty())
        val same = bundled.items.filter { it.detail != null && it.detail == it.summary }
        assertTrue("详细说明与短说明重复：${same.map { it.key }}", same.isEmpty())
    }

    @Test
    fun detailIsParsedAndBlankMeansNone() {
        val m = SettingsManifest.parse(
            """
            [[page]]
            id = "a"
            [[item]]
            page = "a"
            key = "input.x"
            source = "engine"
            title = "X"
            summary = "短"
            detail = "长说明"
            [[item]]
            page = "a"
            key = "input.y"
            source = "engine"
            title = "Y"
            detail = ""
            """.trimIndent(),
        )
        assertEquals("长说明", m.items[0].detail)
        assertEquals(null, m.items[1].detail)
    }

    /** 核心已退役或根本没注册的键：写了也不起作用，不能出现在清单里 */
    @Test
    fun deadEngineKeysAreGone() {
        val dead = setOf("schema.pinyin.code_hint_source", "schema.pinyin.english_merge.prefix_complete")
        assertTrue(bundled.items.none { it.key in dead })
    }

    private companion object {
        const val SUMMARY_MAX = 20.0
        const val DETAIL_MAX = 100.0
    }
}
