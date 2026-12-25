package com.windinput.ime.settings

import android.widget.Toast
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import com.windinput.ime.WindInputApp
import com.windinput.ime.core.EngineCmd
import com.windinput.ime.core.HiddenSchemas
import com.windinput.ime.core.ImeSession
import com.windinput.ime.core.LayoutEntry
import com.windinput.ime.core.SchemaEntry
import com.windinput.ime.core.UserConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonLocation
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.io.File

/**
 * 设置页：由设置清单（assets/data/settings_manifest.toml）驱动生成，结构见
 * docs/mobile-ux-reference.md §6。
 *
 * 层级：首页四组（开始使用 / 清风引擎 / 手机键盘 / 其他），每行带图标；点进去是一页。
 * 项多的页（方案、输入，清单里 `subpages = true`）再分一层：页内每个 section 一个二级入口，
 * 点进去才是那组开关——首页和一级页都在一屏内看完，不用在一条长列表里找。
 * 方案列表、统计、词库、关于是代码画的专属区块，其余全部来自清单。
 *
 * 用到的新版系统能力：edge-to-edge（内容画到系统栏下，标题栏与底部留出 insets）、
 * 预测性返回（Android 13+ 侧滑返回时当前页跟手右移，松手才真正返回）、
 * 莫奈取色（Android 12+ 跟随壁纸主色，低版本回落 miuix 默认色）。
 */
class SettingsActivity : ComponentActivity() {

    companion object {
        /** 直接打开某一页（输入法里的入口用，如九宫格左列的「自定义」）：一级页 id */
        const val EXTRA_PAGE = "page"

        /** 同上：一级页下的二级页名（可缺） */
        const val EXTRA_SUB = "sub"
        const val EXTRA_DETAIL = "detail"

        /** 「键盘布局」页的 id（设置清单） */
        const val PAGE_KEYBOARD = "keyboard"
        const val PAGE_SCHEMA = "schema"
    }

    /**
     * 输入法启用 / 当前状态。回到本页时重查：去系统设置启用后按返回是 onResume，
     * 而「切换输入法」弹的是系统对话框，本页不 pause、只失焦——两处都要查。
     */
    private val imeSetup = mutableStateOf(ImeSetup.ENABLE)

    private fun refreshImeSetup() {
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        val enabled = imm?.enabledInputMethodList.orEmpty().any { it.packageName == packageName }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith("$packageName/") == true
        imeSetup.value = ImeSetup.of(enabled, current)
    }

    override fun onResume() {
        super.onResume()
        refreshImeSetup()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshImeSetup()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // 方案导入的缓存文件：上次进程被杀可能留下，只清早于十分钟的（不碰别处正在进行的导入）
        Thread { SchemeImportFiles.clearStale(applicationContext) }.start()
        val dirs = (application as WindInputApp).dataDirs
        val userConfig = UserConfig(dirs.keyboardConfigFile)
        val manifest = SettingsManifest.load(this)
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty()
        // miuix 推荐的默认配色，深浅色跟系统。不用莫奈取色（MonetSystem）：系统壁纸取出来的
        // 主色在不少机型上与 miuix 组件不协调（维护者要求用 miuix 默认风格）
        val theme = ThemeController(ColorSchemeMode.System)

        setContent {
            MiuixTheme(controller = theme) {
                SettingsApp(
                    setup = imeSetup.value,
                    manifest = manifest,
                    userConfig = userConfig,
                    versionName = versionName,
                    initialRoute = Route(
                        intent.getStringExtra(EXTRA_PAGE),
                        intent.getStringExtra(EXTRA_SUB),
                        intent.getStringExtra(EXTRA_DETAIL),
                    ),
                    actions = SettingsActions(
                        enableIme = { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                        // 国内系统把「切换输入法」藏得很深（导航栏没有键盘图标，要进好几层设置），
                        // 系统选择框本身却人人可调，这里直接弹
                        switchIme = {
                            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                                ?.showInputMethodPicker()
                        },
                        openTestPad = { startActivity(Intent(this, TestPadActivity::class.java)) },
                    ),
                )
            }
        }
    }
}

/** 首页「开始使用」的三个动作 */
private class SettingsActions(
    val enableIme: () -> Unit,
    val switchIme: () -> Unit,
    val openTestPad: () -> Unit,
)

/** 首页「开始使用」处在哪一步（docs/mobile-ux-reference.md §6.3） */
enum class ImeSetup {
    /** 第 1 步：去系统设置里启用 */
    ENABLE,

    /** 第 2 步：已启用，还没切成当前输入法 */
    SWITCH,

    /** 已在使用 */
    READY;

    companion object {
        fun of(enabled: Boolean, current: Boolean): ImeSetup = when {
            current -> READY // 能是当前输入法就一定已启用（个别系统的启用列表查询会漏）
            enabled -> SWITCH
            else -> ENABLE
        }
    }
}

/**
 * 导航位置：首页（[page] 为 null）→ 一级页 → 二级页（[sub]）→ 详情页（[detail]，目前只有
 * 「启用的方案」里某个方案的设置页，值是方案 id）。最多三层，用三个字符串存住即可（转屏、
 * 进程回收后 rememberSaveable 能恢复），不必上导航库。
 */
private data class Route(
    val page: String? = null,
    val sub: String? = null,
    val detail: String? = null,
    /** 从某个二级页（如方案页的「高级」）进入的 [sub]：多算一层，返回回到它而不是一级页 */
    val via: String? = null,
) {
    val depth: Int get() = when {
        page == null -> 0
        sub == null -> 1
        detail == null -> 2 + (if (via != null) 1 else 0)
        else -> 3 + (if (via != null) 1 else 0)
    }

    fun up(): Route = when {
        detail != null -> copy(detail = null)
        sub != null && via != null -> Route(page, sub = via)
        sub != null -> copy(sub = null)
        else -> Route()
    }

    /** 存页面状态用的键（SaveableStateHolder 要求可放进 Bundle） */
    val key: String get() = "$page/$sub/$detail/$via"
}

/** 词库页的二级页（不来自清单，代码画）；名字即路由，DictSection 的入口用同一份 */
internal const val DICT_WORDS = "我的词条"
internal const val DICT_ADD = "添加词条"
internal const val DICT_PHRASES = "命令短语"
internal const val DICT_STATS = "词库统计"


/** 键盘布局页里代码画的二级页：数字框九宫格左列的符号 */
internal const val SUB_NUMPAD_SYMBOLS = "数字键盘符号"


/** 关于页里代码画的二级页 */
internal const val SUB_PRIVACY = "隐私政策"

/** 关于页的「检查更新」二级页：检查、自动检查、更新通道 */
internal const val SUB_UPDATE = "检查更新"

/** 方案页的「高级」二级页：导入方案、已隐藏的方案 */
internal const val SUB_SCHEME_ADVANCED = "高级"

/** 输入页的「快捷输入」组：清单项之后，代码画「快捷候选来源」入口 */
private const val SECTION_QUICK_INPUT = "快捷输入"


/** 代码画的二级页名：清单里的 section 不能叫这些，否则会被遮住（SettingsManifestTest 核对） */
internal val RESERVED_SUBPAGES =
    setOf(DICT_WORDS, DICT_ADD, DICT_PHRASES, DICT_STATS, SUB_NUMPAD_SYMBOLS, SUB_KEYMAP_EDITOR, SUB_PRIVACY, SUB_UPDATE, SUB_SCHEME_ADVANCED)

/**
 * 方案与双拼布局的显示态，挂在设置页顶层（不随某一页的组合进出而丢）。
 *
 * **只在后台线程碰核心**：第一次切到某方案时核心要现编词库（白霜拼音模拟器上近 5 秒），
 * 这期间主线程若去取方案列表，可能等在核心的锁上——切完方案马上进出别的页、回首页看摘要，
 * 都会走到这里。[switching] 也放在这一层：页面重进后照样知道「正在切」，不会再排一次切换。
 */
private class SchemaState(private val core: ImeSession, private val scope: kotlinx.coroutines.CoroutineScope) {
    var schemas by mutableStateOf<List<SchemaEntry>>(emptyList())
    var layouts by mutableStateOf<List<LayoutEntry>>(emptyList())
    var switching by mutableStateOf<String?>(null)

    /**
     * 切换已超过 [SLOW_SWITCH_MS] 还没完（首次要编词库）：此时才在那一行写「正在准备词库…」。
     * 快的切换（几十毫秒）一闪而过的提示只会让页面跳一下（真机反馈「界面一抖一抖的」）。
     */
    var slowSwitching by mutableStateOf<String?>(null)

    suspend fun refresh() {
        val (s, l) = withContext(Dispatchers.IO) { core.schemas() to core.shuangpinLayouts() }
        schemas = s
        layouts = l
    }

    /**
     * 切方案 / 换双拼布局，做完回读真值（切换可能被引擎拒绝，本地不先行打勾）。
     * 在设置页顶层的作用域里跑：发起切换的那一页离开了，切换照样做完、状态照样复位。
     */
    fun switchTo(label: String, cmd: EngineCmd) {
        if (switching != null) return
        switching = label
        val slow = scope.launch {
            kotlinx.coroutines.delay(SLOW_SWITCH_MS)
            if (switching == label) slowSwitching = label
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) { core.runCommand(cmd) }
                refresh()
            } finally {
                slow.cancel()
                switching = null
                slowSwitching = null
            }
        }
    }

    val activeName: String? get() = schemas.firstOrNull { it.active }?.let { it.name.ifEmpty { it.id } }

    private companion object {
        const val SLOW_SWITCH_MS = 300L
    }
}

@Composable
private fun SettingsApp(
    setup: ImeSetup,
    manifest: SettingsManifestData,
    userConfig: UserConfig,
    versionName: String,
    initialRoute: Route,
    actions: SettingsActions,
) {
    val context = LocalContext.current
    // 振动参数的显隐要看本机振动器能力，首帧前就得查好
    remember { com.windinput.ime.keyboard.KeyHaptics.init(context) }
    var session by remember { mutableStateOf<ImeSession?>(null) }
    var values by remember { mutableStateOf(SettingsValues(userConfig, null)) }
    // 起始路由来自 intent（输入法里直达某页）；只在首次创建时用，转屏 / 重建后按保存的走
    var routePage by rememberSaveable { mutableStateOf(initialRoute.page) }
    var routeSub by rememberSaveable { mutableStateOf(initialRoute.sub) }
    var routeDetail by rememberSaveable { mutableStateOf(initialRoute.detail) }
    var routeVia by rememberSaveable { mutableStateOf(initialRoute.via) }
    // 同步页子页的草稿不跨重建：直达或恢复到子页时回到同步页主页面（只在首次组合时看一次）
    remember {
        if (routePage == PAGE_SYNC) {
            routeSub = null
            routeDetail = null
        }
    }
    val route = Route(routePage, routeSub, routeDetail, routeVia)
    // 大屏分栏（SettingsLayout）：平板宽窗口左栏首页、右栏当前页。路由在首页时右栏显示默认页，
    // 只是显示（shown），不写进路由——变窄后仍回到首页
    val configuration = LocalConfiguration.current
    val widthDp = configuration.screenWidthDp
    val split = SettingsLayout.split(configuration.smallestScreenWidthDp >= SettingsLayout.SPLIT_MIN_WIDTH, widthDp)
    val defaultPage = remember(manifest) { SettingsLayout.defaultPage(manifest.pages) }
    val shownPage = SettingsLayout.displayPage(split, route.page, defaultPage)
    val shown = if (shownPage == route.page) route else Route(shownPage)
    // 详情页标题（方案名）：进页前由入口填上，页内读到核心的方案名后再校正；转屏丢了就先显示 id
    val detailTitles = remember { androidx.compose.runtime.mutableStateMapOf<String, String>() }
    // 每一层的可保存状态（滚动位置、标题栏收起、搜索词…）按路由存住：进下一级再返回，
    // 上一级停在离开时的位置，而不是回到顶上
    val stateHolder = rememberSaveableStateHolder()
    val appScope = rememberCoroutineScope()
    // 同步页的界面状态跨它的主页面与各子页，挂在这一层（进同步页时建、离开时丢）
    lateinit var syncHolder: SyncHolder
    fun go(r: Route) {
        val old = Route(routePage, routeSub, routeDetail, routeVia)
        // 退出的各层不再留状态：下次进来从顶上开始，只有「还在栈里」的上级保持原位
        var popped = old
        while (popped.depth > r.depth) {
            stateHolder.removeState(popped.key)
            popped = popped.up()
        }
        routePage = r.page
        routeSub = r.sub
        routeDetail = r.detail
        routeVia = r.via
        syncHolder.onRoute(old.page, SyncFlow.current(old.sub, old.detail), r.page, SyncFlow.current(r.sub, r.detail))
    }
    syncHolder = remember {
        val nav = SyncNav(
            sub = { routeSub.takeIf { routePage == PAGE_SYNC } },
            detail = { routeDetail.takeIf { routePage == PAGE_SYNC } },
            go = { s, d -> go(Route(PAGE_SYNC, s, d)) },
        )
        SyncHolder(context.applicationContext, appScope, nav).also {
            if (routePage == PAGE_SYNC) it.onRoute(null, null, PAGE_SYNC, null)
        }
    }
    LaunchedEffect(syncHolder.ui) { syncHolder.ui?.pollLoop() }
    DisposableEffect(syncHolder) { onDispose { syncHolder.dispose() } }

    // 核心构造在后台线程（首次约 1 秒）。未就绪时键盘项照常可改，引擎项先不显示
    LaunchedEffect(Unit) {
        val (s, v) = withContext(Dispatchers.IO) {
            val core = CoreAccess.obtainCore(context)
            CoreAccess.obtain(context) to SettingsValues(userConfig, core).also { it.load() }
        }
        session = s
        values = v
    }

    // 打开设置时自动检查更新（用户在关于页打开才查；24 小时内最多一次，见 UpdateAuto）
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                UpdateAuto.runIfDue(UserConfig((context.applicationContext as WindInputApp).dataDirs.keyboardConfigFile), versionName)
            }
        }
    }

    val schemaState = remember(session) { session?.let { SchemaState(it, appScope) } }
    LaunchedEffect(schemaState) { schemaState?.refresh() }

    // 页面切换走可拖动的过渡：平时 animateTo 正常播放；预测性返回时按手势进度 seekTo 上一层，
    // 侧滑过程中上一层就画在下面、跟手滑出来（系统返回预览的样子），松手才真正退一层，
    // 中途放弃就弹回当前页。
    //
    // # 曲线只加在「进度」这一层
    //
    // 过渡里的子动画一律线性、不要尺寸动画，缓动由 animateTo 的进度曲线给。不这样做的两个坑
    // （都是真机录屏逐帧看出来的）：
    // - 子动画自带缓动时，侧滑进度经 seekTo 映射到动画时间，手指拖到一半页面才挪开一成，
    //   松手剩下一大截猛甩出去；
    // - 不给进度曲线时，animateTo 按「过渡总时长」推进；页面内容中途变化（码表页下半截异步
    //   加载出来）总时长被重算，进度随之重排，快到位的页面又往回跳一截再滑进来
    //   （「点进下一级会再弹一下」）。进度单调了，位置就只会往前走。
    val transitionState = remember { SeekableTransitionState(shown) }
    // 顶栏返回箭头与系统返回走同一条分发链：页面内的 BackHandler（如同步页未保存密钥时拦住关闭）对两者都生效
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    // 放弃手势后的收尾协程：新手势、路由变化时先取消它，免得两边抢同一个 transitionState
    val cancelBackJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    // 宽窄切换（拖窗口、分屏）引起的换页直接落定，不播层叠动画
    val lastSplit = remember { booleanArrayOf(split) }
    LaunchedEffect(shown, split) {
        cancelBackJob[0]?.cancel()
        val splitChanged = lastSplit[0] != split
        lastSplit[0] = split
        if (splitChanged) {
            transitionState.snapTo(shown)
        } else {
            transitionState.animateTo(shown, tween(300, easing = FastOutSlowInEasing))
        }
    }
    // 分栏时右栏根页（深度 1）不接管返回：系统返回直接退出设置，与手机首页一致
    PredictiveBackHandler(enabled = shown.depth > (if (split) 1 else 0)) { events ->
        cancelBackJob[0]?.cancel()
        val target = shown.up()
        try {
            events.collect { transitionState.seekTo(it.progress, target) }
        } catch (e: CancellationException) {
            // 手势放弃：本协程已取消，回弹另起一个。不能 animateTo(route)：那是把过渡反过来
            // （上一级 → 当前页），被放弃的那次 seek 会作为「初始值动画」沿原方向接着跑完一整段
            // 线性时长，当前页先被带出去一截再拉回来（「回弹到位后又往回弹一点」）。
            // 系统（API 34+）在 onBackCancelled 前已把进度弹回 0，这里通常只剩 snapTo；
            // 仍有残余进度时沿同一方向 seek 回 0。途中路由被点走（targetState 变了）就不再插手
            val from = transitionState.fraction
            cancelBackJob[0] = appScope.launch {
                if (from < 0.001f) {
                    // 系统已把进度弹回 0：页面就在原位，直接落定，不空跑 200ms
                    if (transitionState.targetState == target) transitionState.snapTo(shown)
                    return@launch
                }
                val back = TargetBasedAnimation(
                    tween(200, easing = LinearOutSlowInEasing), Float.VectorConverter, from, 0f,
                )
                val start = withFrameNanos { it }
                var t = 0L
                while (!back.isFinishedFromNanos(t)) {
                    t = withFrameNanos { it } - start
                    if (transitionState.targetState != target) return@launch
                    transitionState.seekTo(back.getValueFromNanos(t), target)
                }
                if (transitionState.targetState == target) transitionState.snapTo(shown)
            }
            throw e
        }
        // 先在这里把过渡放完、再改路由（官方示例的顺序）：反过来的话路由一变，过渡按新的
        // 一对起止重算一次，已经拖开的页从另一侧再滑回来一截。
        // 放在 try 外：收尾这 220ms 里点了露出来的上一级页面，新路由的动画会打断这里——
        // 那是用户换了去处，不是放弃手势，不能回弹到旧页（会盖掉新路由）
        transitionState.animateTo(target, tween(220, easing = LinearOutSlowInEasing))
        go(target)
    }
    val transition = rememberTransition(transitionState, label = "settings-route")

    /** 分栏左栏点一页：右栏换成那一页的根（不叠层）；同步子页关不得时与返回同样拦下并说明 */
    fun selectPage(id: String) {
        syncHolder.ui?.takeIf { it.closeBlocked }?.let {
            it.closeFlow()
            return
        }
        if (id != shown.page) {
            // 换到别的一级页：原页各层状态都丢掉，再点回来从顶上开始
            var p = route
            while (p.depth > 0) {
                stateHolder.removeState(p.key)
                p = p.up()
            }
        }
        go(Route(id))
    }

    val routeContent: @Composable () -> Unit = {
    transition.AnimatedContent(
        transitionSpec = {
            // 分栏左栏切一级页：两页同层，淡入淡出，不做层叠滑动
            if (split && initialState.depth == 1 && targetState.depth == 1 && initialState.page != targetState.page) {
                return@AnimatedContent (fadeIn(tween(200)) togetherWith fadeOut(tween(200))) using null
            }
            // 层叠式（HyperOS / 系统设置同款）：深的一层总压在上面、整页从右边进出，
            // 浅的一层在下面只带一点视差。侧滑返回时就是当前页被手指拖开、露出下面的上一级
            val linear = tween<androidx.compose.ui.unit.IntOffset>(300, easing = LinearEasing)
            val forward = targetState.depth > initialState.depth
            val slide = if (forward) {
                (slideInHorizontally(linear) { it } togetherWith slideOutHorizontally(linear) { -it / 4 })
                    .apply { targetContentZIndex = 1f }
            } else {
                (slideInHorizontally(linear) { -it / 4 } togetherWith slideOutHorizontally(linear) { it })
                    .apply { targetContentZIndex = -1f }
            }
            slide using null // 整页同尺寸，不要尺寸动画（默认弹簧，时长不定，会改过渡总时长）
        },
    ) { r ->
        // 各屏记住进来时的同步页状态：离开同步页的动画里，滑出的那一屏照样画得出来
        val syncUi = if (r.page == PAGE_SYNC) remember { syncHolder.ui } else null
        stateHolder.SaveableStateProvider(r.key) {
        Screen(
            route = r,
            title = r.detail?.let { detailTitles[it] ?: it } ?: screenTitle(manifest, r, detailTitles),
            onBack = if (SettingsLayout.showBack(split, r.depth)) ({ backDispatcher?.onBackPressed() ?: go(r.up()) }) else null,
        ) {
            val page = manifest.pages.firstOrNull { it.id == r.page }
            val schemeId = schemeIdOf(r.sub)
            fun openScheme(id: String, name: String) {
                detailTitles[schemeSub(id)] = name
                // 从「高级」页进的方案设置页多算一层：动画方向向前，返回回到「高级」
                val via = if (r.sub == SUB_SCHEME_ADVANCED) SUB_SCHEME_ADVANCED else r.via
                go(Route(SettingsActivity.PAGE_SCHEMA, schemeSub(id), via = via))
            }
            when {
                r.page == SettingsLayout.START_PAGE -> StartScreen(setup, actions)
                page == null -> HomeScreen(setup, manifest, values, schemaState, versionName, actions) { go(Route(it)) }
                r.sub == null -> PageScreen(manifest, page, values, session, schemaState, versionName, syncUi, ::openScheme) { go(r.copy(sub = it)) }
                r.page == PAGE_SYNC -> SyncFlow.current(r.sub, r.detail)?.let { f -> syncUi?.let { SyncFlowScreen(it, f) } }
                schemeId != null -> SchemeSettingsScreen(
                    schemeId = schemeId,
                    group = r.detail,
                    manifest = manifest,
                    global = values,
                    onOpenGroup = { go(r.copy(detail = it)) },
                    onOpenScheme = ::openScheme,
                    onLoaded = { detailTitles[schemeSub(schemeId)] = it },
                    onRemoved = { backDispatcher?.onBackPressed() ?: go(r.up()) },
                )
                r.detail == DETAIL_QUICK_SOURCES -> QuickSourcesSection(values)
                r.sub == DICT_PHRASES && isPhraseSetDetail(r.detail) ->
                    PhraseSetScreen(r.detail!!) { detailTitles[r.detail] = it }
                moreSectionOf(r.detail) != null -> MoreScreen(manifest, page, moreSectionOf(r.detail)!!, values)
                else -> SubScreen(manifest, page, r.sub, values, session, schemaState, versionName, ::openScheme) { id, name ->
                    detailTitles[id] = name
                    go(r.copy(detail = id))
                }
            }
        }
        }
    }
    }

    if (!split) {
        routeContent()
        return
    }
    Row(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
        Box(Modifier.width(SettingsLayout.navWidth(widthDp).dp).fillMaxHeight()) {
            // 左栏用自己的 key：若宽窄切换不重建 Activity，切换那一帧右栏可能仍画着首页（Route().key），同 key 登记两次会抛异常
            stateHolder.SaveableStateProvider(SPLIT_NAV_KEY) {
                Screen(route = Route(), title = "清风输入法", onBack = null) {
                    HomeScreen(setup, manifest, values, schemaState, versionName, actions, selectedPage = shown.page, compactStart = true) {
                        selectPage(it)
                    }
                }
            }
        }
        VerticalDivider()
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = SettingsLayout.CONTENT_MAX_WIDTH.dp).fillMaxSize()) { routeContent() }
        }
    }
}

/** 分栏左栏（首页）的可保存状态 key，与路由 key 不重 */
private const val SPLIT_NAV_KEY = "split-nav-home"

private fun screenTitle(manifest: SettingsManifestData, r: Route, titles: Map<String, String>): String =
    if (r.page == SettingsLayout.START_PAGE) SettingsLayout.START_TITLE else r.sub?.let { sub -> titles[sub] ?: schemeIdOf(sub) ?: sub }
        ?: manifest.pages.firstOrNull { it.id == r.page }?.title ?: "清风输入法"


/** 分组页下「更多设置」页的路由：`Route(page, sub = <组名>, detail = "more:<组名>")` */
private const val MORE_DETAIL_PREFIX = "more:"
internal const val MORE_TITLE = "更多设置"

internal fun moreDetail(section: String) = MORE_DETAIL_PREFIX + section

internal fun moreSectionOf(detail: String?): String? =
    detail?.takeIf { it.startsWith(MORE_DETAIL_PREFIX) }?.removePrefix(MORE_DETAIL_PREFIX)

/** 「更多设置」入口的副标题：前三项标题，多了写总数 */
internal fun moreSummary(items: List<SettingItem>): String {
    val head = items.take(3).joinToString(" · ") { it.title }
    return if (items.size > 3) "$head 等 ${items.size} 项" else head
}

/** 方案设置页的路由：`Route(page = "schema", sub = "scheme:<方案 id>", detail = <组名>)` */
private const val SCHEME_SUB_PREFIX = "scheme:"

internal fun schemeSub(id: String) = SCHEME_SUB_PREFIX + id

internal fun schemeIdOf(sub: String?): String? = sub?.takeIf { it.startsWith(SCHEME_SUB_PREFIX) }?.removePrefix(SCHEME_SUB_PREFIX)

/**
 * 一屏：miuix 大标题栏（随滚动收成小标题）+ 可滚动内容。内容画到导航栏下（edge-to-edge），
 * 末尾垫一段导航栏高度，最后一行不会被手势条挡住。
 */
@Composable
private fun Screen(
    route: Route,
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val titleActions = remember { TitleActions() }
    val pageBar = remember { PageBar() }
    Scaffold(
        modifier = modifier,
        // 子页的固定按钮栏（[FlowPage] 挂上）：贴底，软键盘弹起时自己让到键盘上方
        bottomBar = { pageBar.content?.invoke() },
        topBar = {
            TopAppBar(
                title = title,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.padding(start = 12.dp)) {
                            Icon(MiuixIcons.Back, contentDescription = "返回")
                        }
                    }
                },
                actions = {
                    titleActions.reset?.let { reset -> TitleTextAction("恢复默认", reset) }
                },
            )
        },
    ) { padding ->
        // 有按钮栏时可滚区域止于栏上沿（栏高已含导航栏与软键盘），否则滚到底再垫导航栏高度
        val hasBar = pageBar.content != null
        key(route) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .padding(top = padding.calculateTopPadding(), bottom = if (hasBar) padding.calculateBottomPadding() else 0.dp)
                    .verticalScroll(rememberRestoringScrollState())
                    // 「添加词条」等有输入框的页：软键盘弹起时内容让出来，按钮不被挡
                    .then(if (hasBar) Modifier else Modifier.imePadding())
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CompositionLocalProvider(LocalTitleActions provides titleActions, LocalPageBar provides pageBar) { content() }
                if (hasBar) Spacer(Modifier.height(4.dp)) else Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        }
    }
}

// ── 首页 ─────────────────────────────────────────────────────────

private val SEGMENT_TITLES = listOf(
    "shared" to "清风引擎",
    "android" to "手机键盘",
    "tail" to "其他",
)

/** 「启用输入法」「切换输入法」两行：单栏首页与分栏的开始使用页共用 */
@Composable
private fun ImeSetupRows(setup: ImeSetup, actions: SettingsActions) {
    val enabled = setup != ImeSetup.ENABLE
    NavRow(
        title = "启用输入法",
        summary = if (enabled) "已启用 ✓" else "下一步：在系统的输入法列表里打开「清风输入法」",
        icon = if (enabled) SettingsIcons.enabled else SettingsIcons.enable,
        highlight = !enabled,
        onClick = actions.enableIme,
    )
    NavRow(
        title = "切换输入法",
        summary = when (setup) {
            ImeSetup.READY -> "当前正在使用清风输入法 ✓"
            ImeSetup.SWITCH -> "下一步：在弹出的选择框里选「清风输入法」"
            ImeSetup.ENABLE -> "启用后再切换"
        },
        icon = SettingsIcons.switchIme,
        highlight = setup == ImeSetup.SWITCH,
        onClick = actions.switchIme,
    )
}

/**
 * 分栏右栏的「开始使用」页：启用 / 切换两行 + 直接嵌一个测试台，不必再开盖满窗口的试一试页。
 * 测试台定高（页面整体可滚动，里面的对话列表要有界），不抢焦点，点输入框才弹键盘。
 */
@Composable
private fun StartScreen(setup: ImeSetup, actions: SettingsActions) {
    Card(modifier = Modifier.fillMaxWidth()) { ImeSetupRows(setup, actions) }
    SmallTitle("试一试")
    Card(modifier = Modifier.fillMaxWidth()) {
        TestPadBody(autoFocus = false, modifier = Modifier.fillMaxWidth().height(START_PAD_HEIGHT.dp).padding(top = 12.dp))
    }
}

/** 开始使用页里测试台的高度：放得下场景分段、说明、几条对话与输入栏 */
private const val START_PAD_HEIGHT = 400

@Composable
private fun HomeScreen(
    setup: ImeSetup,
    manifest: SettingsManifestData,
    values: SettingsValues,
    schemaState: SchemaState?,
    versionName: String,
    actions: SettingsActions,
    /** 分栏左栏：当前右栏的一级页，那一行显示选中 */
    selectedPage: String? = null,
    /** 分栏左栏：「开始使用」收成一行，点进右栏的开始使用页（[SettingsLayout.START_PAGE]） */
    compactStart: Boolean = false,
    onOpen: (String) -> Unit,
) {
    // 「统计」一行写今日字数：比列卡片名（只有一张「统计设置」）有用。统计走 JNI，后台取
    val context = LocalContext.current
    val todayChars by androidx.compose.runtime.produceState<UInt?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching { CoreAccess.obtainCore(context)?.statsSummary()?.todayChars }.getOrNull()
        }
    }
    // 开始使用：三行常在——装好了也要能再跳（换了系统设置、想在别的框里试打）。
    // 没完成的那一步用强调色写「下一步」，新用户不用猜自己卡在哪。分栏时收成一行，三项放进右栏
    if (compactStart) {
        Card(modifier = Modifier.fillMaxWidth()) {
            NavRow(
                title = SettingsLayout.START_TITLE,
                summary = SettingsLayout.startSummary(setup),
                icon = if (setup == ImeSetup.READY) SettingsIcons.enabled else SettingsIcons.enable,
                highlight = SettingsLayout.startHighlight(setup),
                selected = selectedPage == SettingsLayout.START_PAGE,
            ) { onOpen(SettingsLayout.START_PAGE) }
        }
    } else {
        SmallTitle("开始使用")
        Card(modifier = Modifier.fillMaxWidth()) {
            ImeSetupRows(setup, actions)
            NavRow(
                title = "试一试",
                summary = "普通 / 搜索 / 数字 / 密码 / 句子五种场景的输入框",
                icon = SettingsIcons.tryIt,
                onClick = actions.openTestPad,
            )
        }
    }
    for ((segment, title) in SEGMENT_TITLES) {
        val pages = manifest.pages.filter { it.segment == segment }
        if (pages.isEmpty()) continue
        SmallTitle(title)
        Card(modifier = Modifier.fillMaxWidth()) {
            for (p in pages) {
                NavRow(
                    title = p.title,
                    summary = if (p.id == "stats" && statsOff(manifest, values)) {
                        "统计已关闭"
                    } else if (p.id == "stats" && todayChars != null) {
                        "今日已输入 $todayChars 字"
                    } else {
                        pageSummary(manifest, p, values, schemaState, versionName)
                    },
                    icon = SettingsIcons.page(p.icon),
                    selected = p.id == selectedPage,
                ) { onOpen(p.id) }
            }
        }
    }
}

/**
 * 首页每一行的摘要：几个页面给出当前状态（方案名、版本），
 * 其余列出前几张卡片的名字，让人知道点进去有什么。
 */
private fun pageSummary(
    manifest: SettingsManifestData,
    page: SettingPage,
    values: SettingsValues,
    schemaState: SchemaState?,
    versionName: String,
): String {
    @Suppress("UNUSED_EXPRESSION") values.version // 值变了摘要跟着变
    return when (page.id) {
        "schema" -> schemaState?.slowSwitching?.let { "正在切换到「$it」…" }
            ?: schemaState?.let { schemaHomeSummary(it.activeName, it.schemas.size) }
            ?: sectionList(manifest, page.id)
        "dict" -> "我的词条 · 添加词条 · 命令短语 · 词库统计"
        "sync" -> "数据同步 · 设备互联 · 同步密钥"
        "about" -> "版本 $versionName" + (UpdateAuto.found?.let { " · 发现新版本 ${it.version}" } ?: "")
        else -> sectionList(manifest, page.id)
    }
}

/** 输入统计关着时首页不写「今日 0 字」——那读起来像「今天没打字」 */
private fun statsOff(manifest: SettingsManifestData, values: SettingsValues): Boolean =
    manifest.items.firstOrNull { it.key == "stats.enabled" }
        ?.takeIf { values.available(it) }
        ?.let { !values.bool(it) } ?: false

private fun sectionList(manifest: SettingsManifestData, pageId: String): String =
    manifest.sectionsOf(pageId).map { it.first }.filter { it.isNotEmpty() }.take(4).joinToString(" · ")

// ── 一级页面 ─────────────────────────────────────────────────────

@Composable
private fun PageScreen(
    manifest: SettingsManifestData,
    page: SettingPage,
    values: SettingsValues,
    session: ImeSession?,
    schemaState: SchemaState?,
    versionName: String,
    syncUi: SyncUiState?,
    onOpenScheme: (id: String, name: String) -> Unit,
    onOpenSub: (String) -> Unit,
) {
    when (page.id) {
        "schema" -> SchemaSection(schemaState, onOpenScheme)
        "stats" -> StatsSection()
        "dict" -> DictOverview(session, onOpen = onOpenSub)
        PAGE_SYNC -> syncUi?.let { SyncSection(it) }
        "about" -> AboutSection(versionName, onOpenSub)
    }
    @Suppress("UNUSED_EXPRESSION") values.version // 开关变了，依赖它的项跟着显示 / 隐藏
    val sections = visibleSections(manifest, page.id, values)
    if (sections.isEmpty() && !values.engineReady && manifest.itemsOf(page.id).isNotEmpty()) {
        Text(text = "正在启动输入法核心…", modifier = Modifier.padding(start = 4.dp))
    }
    if (page.subpages) {
        // 每组一个入口，副标题列出组里前几项，点进去才是开关
        if (sections.isNotEmpty()) {
            SmallTitle(if (page.id == "schema") "所有拼音方案共用" else "分类")
            Card(modifier = Modifier.fillMaxWidth()) {
                for ((name, items) in sections) {
                    NavRow(
                        title = name,
                        summary = sectionSummary(name, items, values, schemaState),
                        icon = SettingsIcons.section(name),
                    ) { onOpenSub(name) }
                }
            }
        }
    } else {
        if (manifest.itemsOf(page.id).isNotEmpty()) {
            PageResetInTitle(values) { manifest.sectionsOf(page.id).flatMap { it.second } }
        }
        for ((name, items) in sections) SettingsCard(name, items, values)
        // 长按候选的提示卡显示哪几段：与候选显示相关，接在外观页「候选字体」之后
        if (page.id == "ui") SkinSection()
        if (page.id == "ui") TooltipSectionsSection()
        if (page.id == SettingsActivity.PAGE_KEYBOARD) NumpadSymbolsEntry { onOpenSub(SUB_NUMPAD_SYMBOLS) }
        if (page.id == SettingsActivity.PAGE_KEYBOARD) KeymapEditorEntry { onOpenSub(SUB_KEYMAP_EDITOR) }
        if (page.id == "advanced") ResetSection(values)
    }
    // 隐藏的方案收在方案页的最末尾
    if (page.id == "schema") {
        Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
            NavRow(SUB_SCHEME_ADVANCED, "导入方案、已隐藏的方案", icon = SettingsIcons.import) { onOpenSub(SUB_SCHEME_ADVANCED) }
        }
    }
}

/**
 * 二级入口的摘要。组里打头是与组同名的总开关（如「模糊音」）时写**现在的状态**：关着写
 * 「未开启」，开着列出打开了的子项——只列子项标题（「zh ↔ z · ch ↔ c」）读起来像这几项已经开了。
 */
private fun sectionSummary(
    name: String,
    items: List<SettingItem>,
    values: SettingsValues,
    schemaState: SchemaState?,
): String {
    val master = items.firstOrNull()?.takeIf { it.type == "toggle" && it.title == name }
    if (master != null) {
        if (!values.bool(master)) return "未开启"
        val on = items.drop(1).filter { it.type == "toggle" && values.bool(it) }
        if (on.isEmpty()) return "已开启"
        val head = on.take(3).joinToString(" · ") { it.title }
        return if (on.size > 3) "$head 等 ${on.size} 项" else head
    }
    return items.take(3).joinToString(" · ") { it.title }
}

private fun visibleSections(
    manifest: SettingsManifestData,
    pageId: String,
    values: SettingsValues,
): List<Pair<String, List<SettingItem>>> =
    manifest.sectionsOf(pageId)
        .map { (name, items) -> name to items.filter { values.available(it) && values.visible(it, manifest.items) } }
        .filter { it.second.isNotEmpty() }

// ── 二级页面 ─────────────────────────────────────────────────────

@Composable
private fun SubScreen(
    manifest: SettingsManifestData,
    page: SettingPage,
    sub: String,
    values: SettingsValues,
    session: ImeSession?,
    schemaState: SchemaState?,
    versionName: String,
    onOpenScheme: (id: String, name: String) -> Unit,
    /** 打开本组下的第三层页面（[DETAIL_QUICK_SOURCES]、「更多设置」、短语组），name 作标题 */
    onOpenDetail: (id: String, name: String) -> Unit,
) {
    when {
        page.id == "dict" && sub == DICT_WORDS -> DictWords(session)
        page.id == "dict" && sub == DICT_ADD -> DictAdd(session)
        page.id == "dict" && sub == DICT_PHRASES -> PhrasesSection(onOpenDetail)
        page.id == "dict" && sub == DICT_STATS -> DictStatsSection(session)
        page.id == SettingsActivity.PAGE_KEYBOARD && sub == SUB_NUMPAD_SYMBOLS -> NumpadSymbolsSection()
        page.id == SettingsActivity.PAGE_KEYBOARD && sub == SUB_KEYMAP_EDITOR -> KeymapEditorSection()
        page.id == "about" && sub == SUB_PRIVACY -> PrivacySection()
        page.id == "about" && sub == SUB_UPDATE -> UpdateSection(versionName)
        page.id == "schema" && sub == SUB_SCHEME_ADVANCED -> SchemeAdvancedSection(schemaState, onOpenScheme)
        else -> {
            // 恢复本组看得见的这层（进阶项归「更多设置」页）；随开关收起的项也算在内
            PageResetInTitle(values) { sectionItems(manifest, page.id, sub).filterNot { it.advanced } }
            @Suppress("UNUSED_EXPRESSION") values.version
            val all = visibleSections(manifest, page.id, values).firstOrNull { it.first == sub }?.second.orEmpty()
            val (more, items) = all.partition { it.advanced }
            // 组内再按 card 分卡（模糊音：总开关 / 声母 / 韵母；纠错与提示：总开关 / 纠错规则 / 正确拼音提示）
            for ((card, cardItems) in items.groupBy { it.card }) {
                val title = card ?: ""
                if (cardItems.all { it.grid }) ToggleGridCard(title, cardItems, values)
                else SettingsCard(title, cardItems, values)
            }
            if (sub == "联想输入") AssocLearningSection()
            if (sub == "纠错与提示") TouchHabitSection()
            if (page.id == SettingsActivity.PAGE_KEYBOARD && sub == KEYMAP_SECTION) KeymapStatusNote()
            if (page.id == "input" && sub == SECTION_QUICK_INPUT) {
                QuickSourcesEntry { onOpenDetail(DETAIL_QUICK_SOURCES, DETAIL_QUICK_SOURCES) }
            }
            // Emoji 开着才列附加模块（同电脑版的 enabled_when）
            if (sub == EMOJI_SECTION &&
                manifest.items.firstOrNull { it.key == EMOJI_ENABLED_KEY }?.let(values::bool) == true
            ) {
                EmojiModulesSection()
            }
            if (more.isNotEmpty()) MoreSettingsEntry(more) { onOpenDetail(moreDetail(sub), MORE_TITLE) }
        }
    }
}

/** 「更多设置」页：一个分组的进阶项 */
@Composable
private fun MoreScreen(manifest: SettingsManifestData, page: SettingPage, section: String, values: SettingsValues) {
    PageResetInTitle(values) { sectionItems(manifest, page.id, section).filter { it.advanced } }
    @Suppress("UNUSED_EXPRESSION") values.version
    val items = visibleSections(manifest, page.id, values).firstOrNull { it.first == section }?.second.orEmpty()
        .filter { it.advanced }
    SettingsCard("", items, values)
}

/** 一组的全部清单项（不看依赖开关，看不看得见都算） */
private fun sectionItems(manifest: SettingsManifestData, pageId: String, section: String): List<SettingItem> =
    manifest.sectionsOf(pageId).firstOrNull { it.first == section }?.second.orEmpty()

/** 本页恢复默认时最多列出几项的名字 */
private const val RESET_LIST_MAX = 5

/**
 * 全局设置页的标题栏「恢复默认」：[items] 里改过的项回到出厂值。点了先数改过几项，
 * 一项没改直接提示，否则确认后恢复。
 */
@Composable
private fun PageResetInTitle(values: SettingsValues, items: () -> List<SettingItem>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf<List<SettingItem>?>(null) }
    ResetInTitle {
        scope.launch {
            val changed = withContext(Dispatchers.IO) { values.customized(items().filter { values.available(it) }) }
            if (changed.isEmpty()) Toast.makeText(context, "本页都是默认设置", Toast.LENGTH_SHORT).show() else ask = changed
        }
    }
    ask?.let { changed ->
        val names = changed.take(RESET_LIST_MAX).joinToString("、") { it.title } +
            if (changed.size > RESET_LIST_MAX) " 等" else ""
        ConfirmDialog(
            title = "恢复默认",
            text = "本页改过的 ${changed.size} 项回到默认值：$names。",
            confirmText = "恢复",
            onDismiss = { ask = null },
            onConfirm = {
                ask = null
                scope.launch {
                    val err = withContext(Dispatchers.IO) { values.reset(changed) }
                    if (err != null) Toast.makeText(context, "恢复失败：$err", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

/** 一张卡片：逐行列出（进阶项不在这里画，见 [MoreSettingsEntry]） */
@Composable
private fun SettingsCard(title: String, items: List<SettingItem>, values: ItemValues) {
    if (title.isNotEmpty()) SmallTitle(title)
    Card(modifier = Modifier.fillMaxWidth()) {
        // 按键名定身份：enabled_when 让中间某行出现 / 消失时，各行记住的状态（滑块草稿等）
        // 不能按位置串到别的行上
        for (item in items) key(item.key) { ItemRow(item, values) }
    }
}

/** 分组页底部「更多设置」入口：进阶项（工程参数）不折叠，放进下一层页面 */
@Composable
private fun MoreSettingsEntry(items: List<SettingItem>, onOpen: () -> Unit) {
    Spacer(Modifier.height(16.dp))
    Card(modifier = Modifier.fillMaxWidth()) {
        NavRow(title = MORE_TITLE, summary = moreSummary(items), onClick = onOpen)
    }
}

/** 两列勾选网格：短标题的一组开关（模糊音的拼音对），一行一个开关太稀、一屏看不全 */
@Composable
private fun ToggleGridCard(title: String, items: List<SettingItem>, values: ItemValues) {
    val scope = rememberCoroutineScope()
    @Suppress("UNUSED_EXPRESSION") values.version
    if (title.isNotEmpty()) SmallTitle(title)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (row in items.chunked(2)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (item in row) key(item.key) {
                        val on = values.bool(item)
                        GridChip(item.title, on, Modifier.weight(1f)) {
                            scope.launch { withContext(Dispatchers.IO) { values.set(item, !on) } }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun GridChip(text: String, checked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .background(if (checked) colors.primary.copy(alpha = 0.12f) else colors.secondaryContainer)
            .border(1.dp, if (checked) colors.primary else Color.Transparent, shape)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onClick() }),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (checked) colors.primary else colors.onSurface,
            fontSize = 15.sp,
        )
    }
}

@Composable
/** [enabled] = false：依赖的开关关着，照电脑版灰着显示、不能改（不藏起来，免得看着像少了项） */
internal fun ItemRow(raw: SettingItem, values: ItemValues, enabled: Boolean = true) {
    val scope = rememberCoroutineScope()
    @Suppress("UNUSED_EXPRESSION") values.version // 写入后重组
    val item = raw.copy(summary = values.summary(raw))
    val context = LocalContext.current
    val view = LocalView.current
    fun write(v: Any) {
        scope.launch {
            withContext(Dispatchers.IO) { values.set(raw, v) }
            // 振动相关项：改完立刻按新设置振一下，不用再去打字试
            if (raw.key.startsWith("ui.android.haptic")) {
                com.windinput.ime.keyboard.KeyHaptics.preview(context, view)
            }
        }
    }
    when (item.type) {
        "toggle" -> ToggleLine(item.title, item.summary, values.bool(item), enabled, item.detail) { write(it) }
        "int" -> IntRow(item, values.int(item), enabled) { write(it) }
        "select" -> SelectRow(item, values.choice(item), enabled) { write(it) }
        "text" -> TextRow(item, values.text(item)) { v ->
            withContext(Dispatchers.IO) { values.set(item, v) }
        }
    }
}

// ── 方案页的专属区块：方案列表与双拼布局 ─────────────────────────

/**
 * 方案与双拼布局：**数据全部来自核心**，本页不留一份自己的清单。
 *
 * 装了什么方案由文件系统说了算（核心扫 `data/schemas` 下的 `.schema.toml`），双拼有哪些布局
 * 同理（扫 `schemas/shuangpin` 下的 `.toml`）。K 侧写死清单的后果是用户往目录里放的东西看不见，
 * 以及删掉某个方案后设置页还列着一个选不动的死项。
 */
@Composable
private fun SchemaSection(state: SchemaState?, onOpenScheme: (id: String, name: String) -> Unit) {
    val st = state ?: return
    if (st.schemas.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hidden by HiddenSchemaState.state(context)
    val (installed, reload) = rememberInstalledSchemas()
    val activeId = st.schemas.firstOrNull { it.active }?.id
    val enabledOrder = installed.filter { it.enabled }.map { it.id }

    SmallTitle("输入方案 · 长按拖动排序")
    Card(modifier = Modifier.fillMaxWidth()) {
        DragReorderColumn(
            items = installed.filter { it.id !in hidden },
            id = { it.id },
            canDrag = { it.enabled },
            onCommit = { visible ->
                val next = HiddenSchemas.mergeVisibleOrder(enabledOrder, hidden, visible.filter { it.enabled }.map { it.id })
                if (next != enabledOrder) {
                    scope.launch {
                        val error = withContext(Dispatchers.IO) { setSchemaOrder(context, next) }
                        if (error != null) android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_SHORT).show()
                        reload()
                        st.refresh()
                    }
                }
            },
        ) { s, modifier ->
            InstalledSchemaRow(s, activeId, modifier, onOpenScheme, sortable = true) { reload(); scope.launch { st.refresh() } }
        }
    }
}

/** 已装方案列表（后台线程读核心）；返回 (列表, 重新读取) */
@Composable
private fun rememberInstalledSchemas(): Pair<List<uniffi.wind_android.InstalledSchemaInfo>, () -> Unit> {
    val context = LocalContext.current
    var installed by remember { mutableStateOf<List<uniffi.wind_android.InstalledSchemaInfo>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        installed = withContext(Dispatchers.IO) {
            runCatching { CoreAccess.obtainCore(context)?.installedSchemas() }.getOrNull().orEmpty()
        }
    }
    return installed to { reload++ }
}

/** 方案列表里的一行：开关启用 / 停用，点行或齿轮进该方案的设置 */
@Composable
private fun InstalledSchemaRow(
    s: uniffi.wind_android.InstalledSchemaInfo,
    activeId: String?,
    modifier: Modifier,
    onOpenScheme: (id: String, name: String) -> Unit,
    sortable: Boolean = false,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val label = s.name.ifEmpty { s.id }
    SchemaListRow(
        draggable = if (sortable) s.enabled else null,
        title = label,
        summary = schemaRowSummary(s, activeId),
        enabled = s.enabled,
        modifier = modifier,
        onEnabledChange = { on ->
            scope.launch {
                val error = withContext(Dispatchers.IO) { setSchemaEnabled(context, s.id, on) }
                if (error != null) android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_SHORT).show()
                onChanged()
            }
        },
        onOpen = { onOpenScheme(s.id, label) },
    )
}

/** 方案页「高级」：导入方案；已隐藏的方案（与方案页同样的行，进设置页把「在手机上隐藏」关掉就回到列表） */
@Composable
private fun SchemeAdvancedSection(state: SchemaState?, onOpenScheme: (id: String, name: String) -> Unit) {
    val st = state ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = remember(context) { context.findComponentActivity() } ?: return
    val importer = remember(owner) { ViewModelProvider(owner)[SchemeImportController::class.java] }
    val (installed, reload) = rememberInstalledSchemas()
    DisposableEffect(importer) {
        importer.onChanged = { scope.launch { st.refresh(); reload() } }
        onDispose { importer.onChanged = {} }
    }
    // .wpkg 没有标准 MIME，和 .zip 一起放行：application/octet-stream 兜底
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !importer.begin(uri)) {
            android.widget.Toast.makeText(context, "正在导入上一个方案包，请稍候", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    SchemeImportDialogs(importer)
    val hidden by HiddenSchemaState.state(context)
    val activeId = st.schemas.firstOrNull { it.active }?.id

    Card(modifier = Modifier.fillMaxWidth()) {
        NavRow(
            title = "导入方案",
            summary = "安装电脑版或文档站分发的方案包（.wpkg / .zip）",
            icon = SettingsIcons.import,
        ) { picker.launch(arrayOf("application/zip", "application/octet-stream")) }
    }
    SmallTitle("已隐藏的方案")
    Card(modifier = Modifier.fillMaxWidth()) {
        val rows = installed.filter { it.id in hidden }
        if (rows.isEmpty()) {
            BasicComponent(title = "没有隐藏的方案", summary = "在方案的设置页最下方打开「在手机上隐藏」")
        }
        for (s in rows) {
            InstalledSchemaRow(s, activeId, Modifier, onOpenScheme) { reload(); scope.launch { st.refresh() } }
        }
    }
}

/** 调整启用方案的顺序并重载（后台线程）。生效后键盘里的切换顺序随之改变 */
private fun setSchemaOrder(context: android.content.Context, order: List<String>): String? {
    val core = CoreAccess.obtainCore(context) ?: return "输入法核心未就绪"
    return try {
        core.setSchemaOrder(order)
        core.runCommand(uniffi.wind_android.EngineCommand.ReloadConfig)
        null
    } catch (e: uniffi.wind_android.ConfigException) {
        (e as? uniffi.wind_android.ConfigException.Rejected)?.reason ?: e.toString()
    } catch (e: Exception) {
        "操作失败：${e.message ?: e}"
    }
}

/** 启用 / 停用一个方案并重载（后台线程）。英文与最后一个中文方案关不掉，原因由核心给 */
private fun setSchemaEnabled(context: android.content.Context, id: String, on: Boolean): String? {
    val core = CoreAccess.obtainCore(context) ?: return "输入法核心未就绪"
    return try {
        core.setSchemaEnabled(id, on)
        core.runCommand(uniffi.wind_android.EngineCommand.ReloadConfig)
        null
    } catch (e: uniffi.wind_android.ConfigException) {
        (e as? uniffi.wind_android.ConfigException.Rejected)?.reason ?: e.toString()
    } catch (e: Exception) {
        "操作失败：${e.message ?: e}"
    }
}

/**
 * 方案列表的一行：方案名（副标题写「正在使用」等）　开关 | 齿轮。
 * 点行或齿轮进该方案的设置页；开关只管启用 / 停用（停用的方案也能设置）。
 */
@Composable
private fun SchemaListRow(
    title: String,
    summary: String?,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    /** null = 不排序（没有拖动条）；true / false = 有拖动条位置，false 时留空对齐 */
    draggable: Boolean? = null,
) {
    BasicComponent(
        modifier = modifier,
        startAction = draggable?.let { { DragHandle(it) } },
        title = title,
        summary = summary,
        onClick = onOpen,
        endActions = {
            Switch(checked = enabled, onCheckedChange = onEnabledChange)
            VerticalDivider(modifier = Modifier.align(Alignment.CenterVertically).padding(horizontal = 10.dp).height(24.dp))
            IconButton(onClick = onOpen) {
                Icon(SettingsIcons.schemaSettings, contentDescription = "「$title」的设置")
            }
        },
    )
}

/** 列表行副标题：当前在用的写「正在使用」，锁定的写原因 */
internal fun schemaRowSummary(s: uniffi.wind_android.InstalledSchemaInfo, activeId: String?): String? =
    listOfNotNull(
        "正在使用".takeIf { s.id == activeId },
        "中英键切换要用，不能关".takeIf { s.locked },
    ).joinToString(" · ").ifEmpty { null }

/** 首页「方案」行的摘要 */
internal fun schemaHomeSummary(activeName: String?, enabledCount: Int): String =
    listOfNotNull(activeName?.let { "正在使用：$it" }, "已启用 $enabledCount 个").joinToString(" · ")

/** 沿 ContextWrapper 链找宿主 Activity；Compose 的 LocalContext 在某些包装下不是 Activity 本身 */
private fun android.content.Context.findComponentActivity(): ComponentActivity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is ComponentActivity) return c
        c = c.baseContext
    }
    return null
}

/** Emoji 候选总开关（附加模块卡片跟着它显示）与它所在的二级页 */
private const val EMOJI_ENABLED_KEY = "input.emoji.enabled"
private const val EMOJI_SECTION = "Emoji/OpenCC"

// ── 关于 ─────────────────────────────────────────────────────────

@Composable
private fun AboutSection(versionName: String, onOpenSub: (String) -> Unit) {
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    var diagnostics by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        BasicComponent(
            title = "清风输入法",
            summary = "版本 $versionName",
            startAction = { WindInputLogo(Modifier.padding(end = 14.dp).size(40.dp)) },
        )
        NavRow(SUB_PRIVACY, "数据只存本机，联网只有更新与同步", icon = SettingsIcons.privacy) {
            onOpenSub(SUB_PRIVACY)
        }
        NavRow(
            SUB_UPDATE,
            UpdateAuto.found?.let { "发现新版本 ${it.version}" } ?: "自动检查、更新通道",
            icon = SettingsIcons.website,
            highlight = UpdateAuto.found != null,
        ) { onOpenSub(SUB_UPDATE) }
        NavRow("反馈问题", "在 GitHub 提交问题或建议", icon = SettingsIcons.feedback) {
            Diagnostics.openIssues(context)
        }
        NavRow("诊断信息", "导出日志，附在反馈里", icon = SettingsIcons.diagnostics) { diagnostics = true }
        NavRow(
            if (showLicenses) "开源许可 ▴" else "开源许可 ▾",
            "词库与程序库的来源和许可证",
            icon = SettingsIcons.licenses,
        ) { showLicenses = !showLicenses }
    }
    if (showLicenses) LicensesSection()
    if (diagnostics) DiagnosticsDialog(versionName) { diagnostics = false }
}

// ── 通用行（miuix-preference）────────────────────────────────────

@Composable
internal fun SectionTitle(text: String) = SmallTitle(text)

/** 行首图标：统一大小与色调 */
@Composable
private fun RowIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.padding(end = 14.dp).size(24.dp),
        tint = MiuixTheme.colorScheme.onBackground,
    )
}

/**
 * 标题 + 摘要的行。[onClick] 为 null 时是纯展示行（无箭头、不可点）；
 * [highlight] 把摘要染成强调色（「开始使用」里没完成的那一步）。
 */
@Composable
internal fun NavRow(
    title: String,
    summary: String?,
    icon: ImageVector? = null,
    highlight: Boolean = false,
    /** 分栏左栏的当前页：常显按下态 */
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val start: (@Composable () -> Unit)? = icon?.let { { RowIcon(it) } }
    val summaryColor = if (highlight) {
        top.yukonga.miuix.kmp.basic.BasicComponentDefaults.summaryColor(color = MiuixTheme.colorScheme.primary)
    } else {
        top.yukonga.miuix.kmp.basic.BasicComponentDefaults.summaryColor()
    }
    if (onClick != null) {
        ArrowPreference(
            title = title,
            summary = summary?.ifEmpty { null },
            summaryColor = summaryColor,
            startAction = start,
            onClick = onClick,
            holdDownState = selected,
        )
    } else {
        BasicComponent(title = title, summary = summary?.ifEmpty { null }, summaryColor = summaryColor, startAction = start)
    }
}

/** 单选的一行：选中项右侧打勾（方案、双拼布局） */
@Composable
private fun ChoiceRow(title: String, selected: Boolean, onClick: () -> Unit, summary: String? = null) {
    RadioButtonPreference(
        title = title,
        summary = summary,
        selected = selected,
        onClick = onClick,
        radioButtonLocation = RadioButtonLocation.End,
    )
}

/**
 * 单选设置项：一行，右侧显示当前值，点开是下拉菜单。此前把选项全部摊开成多行打勾，
 * 一个三选一就占四行，二级页一屏装不下；下拉保持一项一行。
 */
@Composable
private fun SelectRow(item: SettingItem, value: String, enabled: Boolean = true, onValueChange: (String) -> Unit) {
    val labels = item.options.map { it.second }
    val index = item.options.indexOfFirst { it.first == value }.coerceAtLeast(0)
    // 下拉组件的标题没有后插槽，ⓘ 由 WithTitleInfo 叠在标题后面
    WithTitleInfo(item.title, item.detail) {
        WindowDropdownPreference(
            items = labels,
            selectedIndex = index,
            title = item.title,
            summary = item.summary,
            enabled = enabled,
            onSelectedIndexChange = { i -> item.options.getOrNull(i)?.let { onValueChange(it.first) } },
        )
    }
}

/**
 * 数值项：标题与当前值一行，下面一条滑块。拖动时只改本地草稿（预览跟着变），
 * 松手才写入——拖一下就写几十次配置文件没有意义。
 * 带 [SettingItem.preview] 的项在拖动后显示预览：行高画出四行键，字号写一行候选。
 */
@Composable
private fun IntRow(item: SettingItem, value: Int, enabled: Boolean = true, onValueChange: (Int) -> Unit) {
    val min = item.min ?: 0
    val max = item.max ?: 100
    var draft by remember(value) { mutableIntStateOf(value) }
    var touched by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp).alpha(if (enabled) 1f else DISABLED_ALPHA)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                TitleWithInfo(item)
                item.summary?.let {
                    Text(
                        text = it,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Text(text = if (item.unit != null) "$draft ${item.unit}" else draft.toString())
        }
        Slider(
            value = draft.toFloat(),
            onValueChange = {
                draft = snapToStep(it, min, max, item.step)
                touched = true
            },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            enabled = enabled,
            valueRange = min.toFloat()..max.toFloat(),
            steps = ((max - min) / item.step - 1).coerceAtLeast(0),
            onValueChangeFinished = { if (draft != value) onValueChange(draft) },
        )
        when (item.preview) {
            "keyboard_rows" -> if (touched) KeyboardRowsPreview(draft)
            "candidate_text" -> CandidateTextPreview(draft)
        }
    }
}

/** 滑块值吸附到步长网格上（min 起算） */
internal fun snapToStep(raw: Float, min: Int, max: Int, step: Int): Int {
    val s = step.coerceAtLeast(1)
    val snapped = min + Math.round((raw - min) / s) * s
    return snapped.coerceIn(min, max)
}

/** 按所选行高（dp，真实尺寸）画四行键：10 / 9 / 9 / 5 个，只为让人看出键盘有多高 */
@Composable
private fun KeyboardRowsPreview(rowHeightDp: Int) {
    val keyColor = MiuixTheme.colorScheme.dividerLine
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .height((rowHeightDp * PREVIEW_ROWS.size).dp),
    ) {
        val rowH = size.height / PREVIEW_ROWS.size
        val gap = 3.dp.toPx()
        PREVIEW_ROWS.forEachIndexed { r, keys ->
            val slot = size.width / 10f
            val indent = (10 - keys) * slot / 2
            for (k in 0 until keys) {
                drawRoundRect(
                    color = keyColor,
                    topLeft = Offset(indent + k * slot + gap, r * rowH + gap),
                    size = Size(slot - gap * 2, rowH - gap * 2),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }
        }
    }
}

private val PREVIEW_ROWS = listOf(10, 9, 9, 5)

@Composable
private fun CandidateTextPreview(textSp: Int) {
    Text(
        text = "清风 输入法 候选 示例",
        modifier = Modifier.padding(top = 12.dp),
        fontSize = textSp.sp,
    )
}

/** 标题 + 说明 + 开关的一行；整行可点 */
@Composable
internal fun ToggleLine(
    title: String,
    summary: String?,
    checked: Boolean,
    enabled: Boolean = true,
    detail: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    // ⓘ 叠在标题后面（点它只看说明，不会顺带拨动开关）
    WithTitleInfo(title, detail) {
        SwitchPreference(
            checked = checked,
            onCheckedChange = onCheckedChange,
            title = title,
            summary = summary,
            enabled = enabled,
        )
    }
}

/** 自己画标题的行（数值、文本框）：标题后面紧跟 ⓘ */
@Composable
internal fun TitleWithInfo(item: SettingItem) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // 字体照 miuix 的 BasicComponent（标题 headline1 + Medium、说明 body2），与开关行、下拉行一致
        Text(text = item.title, style = MiuixTheme.textStyles.headline1, fontWeight = FontWeight.Medium)
        item.detail?.let { InfoButton(item.title, it) }
    }
}

/** 不可用行（数值行自己画，没有组件自带的灰态）的透明度 */
private const val DISABLED_ALPHA = 0.4f
