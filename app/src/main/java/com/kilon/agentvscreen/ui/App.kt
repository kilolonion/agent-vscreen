package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.S
import androidx.compose.material.icons.outlined.AddLink
import top.yukonga.miuix.kmp.basic.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.StateRevision
import com.kilon.agentvscreen.core.refreshPulses
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.Liveness
import com.kilon.agentvscreen.host.Prefs
import com.kilon.agentvscreen.host.Privileged
import com.kilon.agentvscreen.host.ServiceControl
import com.kilon.agentvscreen.host.ShizukuManager
import com.kilon.agentvscreen.host.VScreenAccessibilityService
import com.kilon.agentvscreen.host.Setup
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.Recent
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.nav.core.NavBackStack
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

/*
 * 1.4: the app is organised the way miuix apps are, not as the 1.3 home page with new widgets on it.
 *
 *  - Four tabs at the bottom, by what the user came for: 现在 (how it is now, does anything need me), 接入 (connected
 *    agents and remote access), 记录 (what the agent did, booked, watches and learned), 设置 (permissions and screen).
 *  - Every second-level page is a real page on a stack (miuix-nav): its own large title that folds into the bar, swipe
 *    and predictive back. Nothing swaps content inside one page any more.
 *  - Each page's content scrolls BEHIND its glass top bar: the bar blurs the page's own layer, which starts with the
 *    page colour. (beta1 put the content below the bar and blurred an empty layer: the grey block behind the title.)
 *  - Rows are miuix preference rows in cards under small titles. A row says its current value; explanations live on
 *    the Help page, not behind a "?" on every row. Results are said in a snackbar or on the row, never a system toast.
 */

/** Every page of the app. Saved with the back stack, so a page survives the activity being recreated. */
@Serializable
sealed interface Route : NavKey {
    @Serializable data object Main : Route
    @Serializable data object Setup : Route
    @Serializable data object Connect : Route
    @Serializable data object NewAgent : Route
    @Serializable data class Agent(val id: String) : Route
    @Serializable data object Remote : Route
    @Serializable data class Networks(val key: String) : Route
    @Serializable data class NetworkGuide(val key: String, val besideVpn: Boolean = false) : Route
    @Serializable data object PublicAccess : Route
    @Serializable data class PublicGuide(val channel: String) : Route
    @Serializable data object Security : Route
    @Serializable data object FloatingWindow : Route
    @Serializable data object Lifecycle : Route
    @Serializable data object Storage : Route
    @Serializable data object Language : Route
    @Serializable data object Thermal : Route
    @Serializable data object Tokens : Route
    @Serializable data object ConnectionStatus : Route
    @Serializable data object Rules : Route
    @Serializable data object Schedules : Route
    @Serializable data object Lessons : Route
    @Serializable data class AppRoutines(val pkg: String) : Route
    @Serializable data object KeptShare : Route
    @Serializable data object Sound : Route
    @Serializable data object LiveHistory : Route
    @Serializable data object Log : Route
    @Serializable data object Diag : Route
    @Serializable data object Feedback : Route
    @Serializable data object Help : Route
    @Serializable data class Task(val id: Long) : Route
}

/** Shared trigger allowing Settings › About › What's new to open the same changelog sheet hosted in [AppRoot]. */
internal object ChangesSheetHost {
    val replay = kotlinx.coroutines.flow.MutableStateFlow<List<com.kilon.agentvscreen.Changes.Release>?>(null)
    fun show(releases: List<com.kilon.agentvscreen.Changes.Release>) {
        if (releases.isNotEmpty()) replay.value = releases
    }
}

/** What a page may ask of the activity. */
interface AppHost {
    fun copy(label: String, text: String, sensitive: Boolean = false)
    fun say(text: String)
    fun grantShizuku()
    fun diagnostics(
        items: List<Setup.Item>,
        request: com.kilon.agentvscreen.host.DiagRequest,
    ): com.kilon.agentvscreen.host.DiagReport
    fun recreateForLanguage()
}

/** Moving between pages. */
@Stable
class Nav(val stack: NavBackStack, private val selectTab: (Int) -> Unit) {
    /** 1.4.0-beta8: 接入 is a tab of its own (rainbow: the way in was too deep); its old route opens the tab. */
    fun go(r: Route) { if (r == Route.Connect) { tab(TAB_CONNECT); return }; if (r !in stack) stack.add(r) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    /** Back to the main tabs, on tab [i]. */
    fun tab(i: Int) { while (stack.size > 1) stack.removeAt(stack.lastIndex); selectTab(i) }
}

/** Setup items that never count as "left to do": accessibility (only the user can turn it on) and the detector (optional, AGPL notice). */
private val NOT_COUNTED = setOf("accessibility", "detector")

/** The shared setup check, service switch and background problem used by the pages. */
@Stable
class AppState {
    var items by mutableStateOf(emptyList<Setup.Item>())
    var serviceOn by mutableStateOf(false)
    var liveProblem by mutableStateOf<String?>(null)
    /** Bumped after an action so lists read their store again. */
    var tick by mutableIntStateOf(0)
    val allOk get() = items.isNotEmpty() && items.filter { it.key !in NOT_COUNTED }.all { it.ok }
    val left get() = items.count { !it.ok && it.key !in NOT_COUNTED }
    private val manualChanges = StateRevision()
    internal val revision = manualChanges.changes
    fun bump() { tick++; manualChanges.changed() }
}

const val TAB_CONNECT = 1
const val TAB_RECORDS = 2
const val TAB_LIVE = 3
const val TAB_SETTINGS = 4

/** The tabs in the bar, left to right. Realtime control can be switched off (Settings > Experimental). */
internal fun tabsShown(live: Boolean): List<Int> = if (live) listOf(0, TAB_CONNECT, TAB_RECORDS, TAB_LIVE, TAB_SETTINGS) else listOf(0, TAB_CONNECT, TAB_RECORDS, TAB_SETTINGS)

val LocalHost = staticCompositionLocalOf<AppHost> { error("no host") }
val LocalNav = staticCompositionLocalOf<Nav> { error("no nav") }
val LocalApp = staticCompositionLocalOf<AppState> { error("no state") }

/** The whole app: the page stack over the tabs, and one snackbar for short results. */
@Composable
fun AppRoot(host: AppHost, firstPage: Route?, snack: SnackbarHostState, firstTab: Int = 0) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val app = remember { AppState() }
    val scope = rememberCoroutineScope()
    val fallback = remember(scope) {
        // Some OEM settings changes have no reliable callbacks. One foreground pulse only
        // resamples each visible source; unchanged snapshots do not invalidate any page.
        refreshPulses(OEM_REFRESH_MS).shareIn(scope, SharingStarted.WhileSubscribed())
    }
    CompositionLocalProvider(LocalOemRefresh provides fallback) {
    val appPrefs = remember(ctx) { ctx.getSharedPreferences("agent_vscreen", android.content.Context.MODE_PRIVATE) }
    val detectorPrefs = remember(ctx) { ctx.getSharedPreferences("vscreen_detector", android.content.Context.MODE_PRIVATE) }
    ObserveUiUpdates(ctx, sources = listOf(
        Privileged.snapshot, ShizukuManager.snapshot, VScreenAccessibilityService.connected,
        Liveness.revision, app.revision,
        preferenceChanges(detectorPrefs, "license_ok", "license_skipped"),
    )) {
        val items = withContext(Dispatchers.IO) {
            runCatching { BackgroundOperation.refreshStatus(); Setup.check(ctx) }.getOrNull()
        }
        if (items != null) app.items = items
    }
    ObserveUiUpdates(ctx, sources = listOf(preferenceChanges(appPrefs, "service_on", "agents_blocked"))) {
        app.serviceOn = Prefs.serviceOn(ctx)
        ServiceControl.now(ctx)
    }
    ObserveUiUpdates(sources = listOf(HostService.alive, Liveness.revision)) {
        app.liveProblem = Liveness.problem()
    }
    val live by com.kilon.agentvscreen.live.LivePrefs.enabled.collectAsState()
    val tabs = tabsShown(live)
    val pager = rememberPagerState(initialPage = tabs.indexOf(firstTab).coerceAtLeast(0), pageCount = { tabs.size })
    val shownTabs by androidx.compose.runtime.rememberUpdatedState(tabs)
    val stack = rememberNavBackStack<Route>(Route.Main)
    // 1.4.0-beta11 (rainbow: from the first tab straight to the third or fourth stuttered): animating across several
    // pages composed and drew every page in between. Jump next to the target at once, then slide the last page only.
    val toTab: (Int) -> Unit = { tab -> scope.launch {
        val i = shownTabs.indexOf(tab).coerceAtLeast(0)
        val from = pager.currentPage
        if (kotlin.math.abs(i - from) > 1) pager.scrollToPage(if (i > from) i - 1 else i + 1)
        pager.animateScrollToPage(i)
    } }
    val nav = remember(stack) { Nav(stack) { i -> toTab(i) } }
    var firstPageApplied by remember { mutableStateOf(firstPage == null || firstPage == Route.Main) }
    LaunchedEffect(firstPage) {
        if (firstPage != null && firstPage != Route.Main) nav.go(firstPage)
        firstPageApplied = true
    }
    // 1.4.0-beta11: a notification tapped while the app is open goes to its page (tab, then the page if it has one).
    val asked by MainActivity.pageRequests.collectAsState()
    LaunchedEffect(asked) {
        val name = asked?.second ?: return@LaunchedEffect
        if (name == "UPDATE") UpdateSheetHost.open.value = true
        nav.tab(MainActivity.tabOf(name))
        MainActivity.routeOf(name)?.takeIf { it != Route.Connect }?.let { nav.go(it) }
        MainActivity.pageRequests.value = null
    }
    CompositionLocalProvider(LocalHost provides host, LocalNav provides nav, LocalApp provides app) {
        // 1.4.1-beta1 (rainbow: the Headscale "advanced" sheet would not open): miuix overlays (OverlayBottomSheet,
        // OverlayDialog, dropdowns) only show under a Scaffold, which hosts them. The tabs had one, but a pushed page
        // that put its sheet next to its MiuixPage (the remote page) had none, so the sheet was queued and never drawn.
        // One Scaffold at the root hosts every overlay of every page; the pages' own Scaffolds pass theirs up to it.
        Scaffold(contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0), containerColor = Color.Transparent) { _ ->
        Box(Modifier.fillMaxSize()) {
            NavDisplay(backStack = stack, onBack = { nav.back() }) {
                val swipe = NavSwipeDirection.LeftToRight
                entry<Route.Main> { MainTabs(pager, tabs, stack.lastOrNull() == Route.Main) }
                entry<Route.Setup>(swipeDismiss = swipe) { SetupFlowPage() }
                entry<Route.Connect>(swipeDismiss = swipe) { ConnectPage() }
                entry<Route.Remote>(swipeDismiss = swipe) { RemotePage() }
                entry<Route.Networks>(swipeDismiss = swipe) { NetworkPage(it.key) }
                entry<Route.NetworkGuide>(swipeDismiss = swipe) { NetworkGuidePage(it.key, it.besideVpn) }
                entry<Route.PublicAccess>(swipeDismiss = swipe) { PublicAccessPage() }
                entry<Route.PublicGuide>(swipeDismiss = swipe) { PublicGuidePage(it.channel) }
                entry<Route.Security>(swipeDismiss = swipe) { SecurityPage() }
                entry<Route.FloatingWindow>(swipeDismiss = swipe) { FloatingWindowPage() }
                entry<Route.Lifecycle>(swipeDismiss = swipe) { LifecyclePage() }
                entry<Route.Storage>(swipeDismiss = swipe) { StoragePage() }
                entry<Route.Language>(swipeDismiss = swipe) { LanguagePage() }
                entry<Route.Thermal>(swipeDismiss = swipe) { ThermalPage() }
                entry<Route.NewAgent>(swipeDismiss = swipe) { NewAgentPage() }
                entry<Route.Agent>(swipeDismiss = swipe) { r -> AgentPage(r.id) }
                entry<Route.Tokens>(swipeDismiss = swipe) { TokensPage() }
                entry<Route.ConnectionStatus>(swipeDismiss = swipe) { ConnectionStatusPage() }
                entry<Route.Rules>(swipeDismiss = swipe) { RulesPage() }
                entry<Route.Schedules>(swipeDismiss = swipe) { SchedulesPage() }
                entry<Route.Lessons>(swipeDismiss = swipe) { LessonsPage() }
                entry<Route.AppRoutines>(swipeDismiss = swipe) { r -> AppRoutinesPage(r.pkg) }
                entry<Route.KeptShare>(swipeDismiss = swipe) { KeptSharePage() }
                entry<Route.Sound>(swipeDismiss = swipe) { SoundPage() }
                entry<Route.LiveHistory>(swipeDismiss = swipe) { LiveHistoryPage() }
                entry<Route.Log>(swipeDismiss = swipe) { LogPage() }
                entry<Route.Diag>(swipeDismiss = swipe) { DiagPage() }
                entry<Route.Feedback>(swipeDismiss = swipe) { FeedbackPage() }
                entry<Route.Help>(swipeDismiss = swipe) { HelpPage() }
                entry<Route.Task>(swipeDismiss = swipe) { r -> TaskPage(r.id) }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 84.dp))
        }
        // 2.0.0-beta8 (H): post-upgrade changelog bottom sheet on entering home (and replay from Settings › About › What's new).
        var autoChanges by remember { mutableStateOf<List<com.kilon.agentvscreen.Changes.Release>?>(null) }
        var checkedAutoChanges by remember { mutableStateOf(false) }
        val replayChanges by ChangesSheetHost.replay.collectAsState()
        val topRoute = stack.lastOrNull()
        LaunchedEffect(firstPageApplied, topRoute) {
            if (!checkedAutoChanges && firstPageApplied && topRoute == Route.Main) {
                checkedAutoChanges = true
                val shown = withContext(Dispatchers.IO) { com.kilon.agentvscreen.Changes.consumeLaunchAutoShow(ctx) }
                if (shown.isNotEmpty()) autoChanges = shown
            }
        }
        UpdateSheet()
        val activeChanges = replayChanges ?: autoChanges
        val isAuto = replayChanges == null && autoChanges != null
        ChangesBottomSheet(
            releases = activeChanges,
            onDismiss = {
                if (isAuto) com.kilon.agentvscreen.Changes.markSeen(ctx)
                autoChanges = null
                ChangesSheetHost.replay.value = null
            },
            onNavigate = { route ->
                if (isAuto) com.kilon.agentvscreen.Changes.markSeen(ctx)
                autoChanges = null
                ChangesSheetHost.replay.value = null
                nav.go(route)
            },
        )
        }
    }
    }
}

@Composable
private fun ChangesBottomSheet(
    releases: List<com.kilon.agentvscreen.Changes.Release>?,
    onDismiss: () -> Unit,
    onNavigate: (Route) -> Unit,
) {
    val shown = releases.orEmpty()
    val title = shown.firstOrNull()?.versionName ?: ""
    top.yukonga.miuix.kmp.overlay.OverlayBottomSheet(
        show = shown.isNotEmpty(),
        title = title,
        onDismissRequest = onDismiss,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                shown.forEach { rel ->
                    if (shown.size > 1) {
                        Text(
                            rel.versionName,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    val newItems = rel.items.filter { it.kind == com.kilon.agentvscreen.Changes.Kind.NEW }
                    val improvedItems = rel.items.filter { it.kind == com.kilon.agentvscreen.Changes.Kind.IMPROVED }
                    if (newItems.isNotEmpty()) {
                        Text(
                            tr(S.app_new),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        newItems.forEach { item ->
                            ChangeItemRow(item, onNavigate)
                        }
                    }
                    if (improvedItems.isNotEmpty()) {
                        Text(
                            tr(S.app_improved),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = if (newItems.isNotEmpty()) 4.dp else 0.dp),
                        )
                        improvedItems.forEach { item ->
                            ChangeItemRow(item, onNavigate)
                        }
                    }
                }
            }
            PrimaryButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                color = MiuixTheme.colorScheme.primary,
            ) {
                Text(tr(S.app_ok), color = MiuixTheme.colorScheme.onPrimary)
            }
        }
    }
}

@Composable
private fun ChangeItemRow(
    item: com.kilon.agentvscreen.Changes.Item,
    onNavigate: (Route) -> Unit,
) {
    val route = item.route
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .then(if (route != null) Modifier.clickable { onNavigate(route) } else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                item.detail,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        if (route != null) {
            Icon(
                androidx.compose.material.icons.Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The tabs, swiped or picked in the floating bar; the bar blurs the tab behind it. */
@Composable
private fun MainTabs(pager: androidx.compose.foundation.pager.PagerState, shown: List<Int>, top: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val surface = MiuixTheme.colorScheme.surface
    val backdrop = if (Glass.blurOk) rememberLayerBackdrop { drawRect(surface); drawContent() } else null
    val app = LocalApp.current
    val liveTitle = remember { com.kilon.agentvscreen.live.LivePrefs.provider(ctx).title }
    val tabs = listOf(
        Triple(tr(S.app_now), MiuixIcons.Home, 0),
        Triple(tr(S.app_connect), androidx.compose.material.icons.Icons.Outlined.AddLink, TAB_CONNECT),
        Triple(tr(S.app_records), MiuixIcons.Recent, TAB_RECORDS),
        Triple(liveTitle, LiveIcon, TAB_LIVE),
        Triple(tr(S.app_settings), MiuixIcons.Settings, TAB_SETTINGS),
    ).filter { it.third in shown }
    Scaffold(
        bottomBar = {
            FloatingNavigationBar(
                modifier = if (backdrop != null) Modifier.textureBlur(
                    backdrop = backdrop, shape = RoundedCornerShape(50), blurRadius = 25f,
                    colors = BlurDefaults.blurColors(blendColors = listOf(BlendColorEntry(color = MiuixTheme.colorScheme.surfaceContainer.copy(0.6f)))),
                ) else Modifier,
                color = if (backdrop != null) Color.Transparent else MiuixTheme.colorScheme.surfaceContainer,
            ) {
                tabs.forEach { (label, icon, i) ->
                    val needs = i == 0 && (pendingAsks().isNotEmpty() || (app.items.isNotEmpty() && !app.allOk))
                    val badge: (@Composable () -> Unit)? = if (needs) { { Dot(Palette.stopped) } } else null
                    FloatingNavigationBarItem(
                        selected = shown.getOrNull(pager.currentPage) == i, onClick = { nav.tab(i) },
                        icon = icon, label = label,
                        // A dot on 现在 while something there needs the user.
                        badge = badge,
                    )
                }
            }
        },
    ) { pad ->
        // 1.4.0-beta13 (rainbow: switching tabs still stutters). Two costs met in the frames of a switch: a tab composed
        // for the first time mid-slide (only the neighbours were kept), and every tab's top bar blurring its page live
        // while three pages move under the bar's own blur. All tabs are now composed once the app has drawn its
        // first page, and a tab's bar blurs only when content is scrolled under it and the pager is still (MiuixPage).
        var keep by remember { mutableIntStateOf(1) }
        val moving = remember(pager) { { pager.isScrollInProgress } }
        LaunchedEffect(Unit) { delay(700); keep = 4 }
        // 2.0.0-beta8 (K.4): guarantee every tab clears the FloatingNavigationBar height uniformly.
        val navInset = androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val bottom = maxOf(pad.calculateBottomPadding() + 16.dp, navInset + 96.dp)
        Box(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            CompositionLocalProvider(LocalPagerMoving provides moving) {
            HorizontalPager(
                state = pager, beyondViewportPageCount = keep, verticalAlignment = Alignment.Top,
                flingBehavior = PagerDefaults.flingBehavior(state = pager), key = { shown.getOrElse(it) { -1 } },
            ) { page ->
                CompositionLocalProvider(LocalUiVisible provides (top && pager.settledPage == page)) {
                    when (shown.getOrNull(page)) {
                        0 -> OverviewTab(bottom)
                        TAB_CONNECT -> ConnectPage(tab = true, bottom = bottom)
                        TAB_RECORDS -> RecordsTab(bottom)
                        TAB_LIVE -> LiveTab(bottom)
                        else -> SettingsTab(bottom)
                    }
                }
            }
            }
        }
    }
}

/** Whether the tabs are sliding (read lazily): pages skip their bar's live blur meanwhile. */
val LocalPagerMoving = androidx.compose.runtime.staticCompositionLocalOf<() -> Boolean> { { false } }

@Composable
fun Dot(c: Color, size: Dp = 8.dp) = Box(Modifier.size(size).clip(CircleShape).background(c))

/**
 * One page: a glass top bar with a large title that folds as the page scrolls under it, the content in a scrolling
 * column. [back] shows the back arrow (every page but the four tabs). [bottom] keeps the last group clear of the
 * floating bar on a tab. [resetScrollKey] expands the large header and scrolls back to top when page state flips (F.4).
 */
@Composable
fun MiuixPage(
    title: String,
    back: Boolean = true,
    bottom: Dp = 0.dp,
    subtitle: String = "",
    /**
     * Top-left of the bar when there is no back arrow (the home page's state pill). It is given how far the large
     * title has folded into the bar (0..1), so it can step aside for the folded title (2.0.1-beta2).
     */
    lead: (@Composable (folded: () -> Float) -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    marqueeTitle: Boolean = false,
    resetScrollKey: Any? = null,
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val nav = LocalNav.current
    val surface = MiuixTheme.colorScheme.surface
    val backdrop: LayerBackdrop? = if (Glass.blurOk) rememberLayerBackdrop { drawRect(surface); drawContent() } else null
    val bar = MiuixScrollBehavior()
    val scroll = rememberScrollState()
    if (resetScrollKey != null) {
        LaunchedEffect(resetScrollKey) {
            scroll.scrollTo(0)
            bar.state.heightOffset = 0f
        }
    }
    val moving = LocalPagerMoving.current
    // 1.4.0-beta13: blur only what is there to blur: content scrolled under the bar, and not while the tabs slide.
    val blurNow by remember(backdrop) { androidx.compose.runtime.derivedStateOf { backdrop != null && scroll.value > 0 && !moving() } }
    Scaffold(
        topBar = {
            Box(if (blurNow && backdrop != null) Modifier.textureBlur(backdrop = backdrop, shape = RectangleShape, blurRadius = 25f,
                colors = BlurDefaults.blurColors(blendColors = listOf(BlendColorEntry(color = surface.copy(0.8f))))) else Modifier) {
                val navigation: @Composable () -> Unit = {
                    if (back) IconButton(onClick = { nav.back() }, modifier = Modifier.padding(start = 16.dp)) {
                        Icon(MiuixIcons.Back, tr(S.app_back))
                    } else lead?.invoke { bar.state.collapsedFraction }
                }
                val barColor = if (blurNow) Color.Transparent else surface
                if (marqueeTitle) TaskTitleBar(title, subtitle, bar, barColor, navigation, actions)
                else TopAppBar(title = title, subtitle = subtitle, scrollBehavior = bar,
                    color = barColor, navigationIcon = navigation, actions = actions)
            }
        },
        floatingActionButton = floatingActionButton,
    ) { pad ->
        Box(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            Column(
                Modifier.fillMaxSize().overScrollVertical().nestedScroll(bar.nestedScrollConnection).verticalScroll(scroll)
                    .padding(top = pad.calculateTopPadding(), bottom = maxOf(bottom, pad.calculateBottomPadding()) + 24.dp),
            ) { content() }
        }
    }
}

/**
 * 2.0.0-beta9 (feedback 6): [MiuixPage] for pages whose lists grow with use (agents, tokens, records, the log).
 * The same bar, blur and paddings, but the content is a [androidx.compose.foundation.lazy.LazyColumn]: only the rows
 * on screen are composed, so hundreds of entries cost what a dozen did. Rows that belong to one card use [cardItems].
 */
@Composable
fun MiuixLazyPage(
    title: String,
    back: Boolean = true,
    bottom: Dp = 0.dp,
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val nav = LocalNav.current
    val surface = MiuixTheme.colorScheme.surface
    val backdrop: LayerBackdrop? = if (Glass.blurOk) rememberLayerBackdrop { drawRect(surface); drawContent() } else null
    val bar = MiuixScrollBehavior()
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val moving = LocalPagerMoving.current
    val blurNow by remember(backdrop) { androidx.compose.runtime.derivedStateOf { backdrop != null && (list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0) && !moving() } }
    Scaffold(
        topBar = {
            Box(if (blurNow && backdrop != null) Modifier.textureBlur(backdrop = backdrop, shape = RectangleShape, blurRadius = 25f,
                colors = BlurDefaults.blurColors(blendColors = listOf(BlendColorEntry(color = surface.copy(0.8f))))) else Modifier) {
                val navigation: @Composable () -> Unit = {
                    if (back) IconButton(onClick = { nav.back() }, modifier = Modifier.padding(start = 16.dp)) { Icon(MiuixIcons.Back, tr(S.app_back)) }
                }
                val barColor = if (blurNow) Color.Transparent else surface
                TopAppBar(title = title, scrollBehavior = bar, color = barColor, navigationIcon = navigation, actions = actions)
            }
        },
        floatingActionButton = floatingActionButton,
    ) { pad ->
        Box(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            androidx.compose.foundation.lazy.LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().overScrollVertical().nestedScroll(bar.nestedScrollConnection),
                contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = maxOf(bottom, pad.calculateBottomPadding()) + 24.dp),
                content = content,
            )
        }
    }
}

/**
 * The rows of one [Group]-like card as separate lazy items: a small title, then each row on the card's background,
 * the first and last with the card's rounded corners. [key] must be stable (an id), so rows keep their state.
 */
fun <T> androidx.compose.foundation.lazy.LazyListScope.cardItems(
    title: String?, rows: List<T>, key: (T) -> Any, fold: Fold? = null, row: @Composable (T) -> Unit,
) {
    if (rows.isEmpty()) return
    // 2.0.0 (rainbow: 过长列表自动折叠): with [fold], a long list shows its first rows and one row to show the rest.
    val folds = fold != null && fold.folds(rows.size)
    val shown = if (folds && !fold!!.open.value) rows.take(fold.keep) else rows
    item(key = "title:$title:${rows.size}") { if (title != null) SmallTitle(title) else Spacer(Modifier.height(12.dp)) }
    items(shown.size, key = { i -> key(shown[i]) }) { i ->
        val top = if (i == 0) 16.dp else 0.dp
        val bottomR = if (i == shown.lastIndex && !folds) 16.dp else 0.dp
        Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth()
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottomR, bottomEnd = bottomR))
            .background(MiuixTheme.colorScheme.surfaceContainer)) { row(shown[i]) }
    }
    if (folds) item(key = "fold:$title") {
        Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)) { FoldToggle(fold!!, rows.size) }
    }
    item(key = "gap:$title") { Spacer(Modifier.height(6.dp)) }
}

/**
 * 2.0.0 (rainbow: 过长列表自动折叠): a list longer than [keep] + 1 rows shows [keep] of them and one row that shows the
 * rest ("还有 N 个"); expanded, the same row folds it again. A list only one row too long is shown whole (folding one
 * row away saves nothing). Remembered across rotation, not across visits: a page opens folded.
 */
class Fold(val keep: Int, val open: androidx.compose.runtime.MutableState<Boolean>) {
    fun folds(size: Int) = size > keep + 1
}

@Composable
fun rememberFold(keep: Int = 4): Fold = Fold(keep, androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) })

/** The row that opens or folds a [Fold]ed list of [size] rows. */
@Composable
fun FoldToggle(fold: Fold, size: Int) {
    Row(Modifier.fillMaxWidth().clickable { fold.open.value = !fold.open.value }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(if (fold.open.value) tr(S.app_collapse) else tr(S.app_more, size - fold.keep),
            modifier = Modifier.weight(1f), fontSize = 15.sp, color = MiuixTheme.colorScheme.primary)
        top.yukonga.miuix.kmp.basic.Icon(
            if (fold.open.value) androidx.compose.material.icons.Icons.Outlined.KeyboardArrowUp else androidx.compose.material.icons.Icons.Outlined.KeyboardArrowDown,
            contentDescription = null, tint = MiuixTheme.colorScheme.primary)
    }
}

/** Inside a card ([Group]): the rows of [items], folded as [cardItems] folds them. */
@Composable
fun <T> FoldedRows(items: List<T>, keep: Int = 3, row: @Composable (T) -> Unit) {
    val fold = rememberFold(keep)
    val folds = fold.folds(items.size)
    (if (folds && !fold.open.value) items.take(keep) else items).forEach { row(it) }
    if (folds) FoldToggle(fold, items.size)
}

/** Miuix's string-only TopAppBar wraps the expanded title and truncates the collapsed one. Task titles
 * need a composable in both slots, but keep the same scroll state, paddings and navigation. */
@Composable
internal fun TaskTitleBar(
    title: String,
    subtitle: String,
    scrollBehavior: ScrollBehavior,
    color: Color,
    navigation: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val state = scrollBehavior.state
    val collapsed by remember(state) { androidx.compose.runtime.derivedStateOf { state.collapsedFraction >= 0.5f } }
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    Column(Modifier.fillMaxWidth().background(color)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        // The folded title is in the middle of the screen, not of what the buttons leave; a long one gives way to them.
        androidx.compose.ui.layout.Layout(content = {
            Box { navigation() }
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
            Box(Modifier.padding(horizontal = 8.dp)) {
                if (collapsed) Text(title, modifier = Modifier.scrollIfLong(), maxLines = 1, softWrap = false,
                    fontSize = styles.title3.fontSize, color = colors.onSurface, fontWeight = FontWeight.Medium)
            }
        }, modifier = Modifier.fillMaxWidth().height(TopAppBarDefaults.CollapsedHeight)) { parts, c ->
            val free = c.copy(minWidth = 0, minHeight = 0)
            val start = parts[0].measure(free); val end = parts[1].measure(free)
            val mid = parts[2].measure(free.copy(maxWidth = (c.maxWidth - start.width - end.width).coerceAtLeast(0)))
            layout(c.maxWidth, c.maxHeight) {
                fun y(h: Int) = (c.maxHeight - h) / 2
                start.placeRelative(0, y(start.height))
                end.placeRelative(c.maxWidth - end.width, y(end.height))
                mid.placeRelative(((c.maxWidth - mid.width) / 2).coerceIn(start.width, maxOf(start.width, c.maxWidth - end.width - mid.width)), y(mid.height))
            }
        }
        // Keep the large slot measured while collapsed so it can expand again. Only the active title animates.
        Column(Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
            val child = measurable.measure(constraints.copy(minHeight = 0))
            val limit = -child.height.toFloat()
            if (state.heightOffsetLimit != limit) {
                state.heightOffsetLimit = limit
                state.heightOffset = state.heightOffset
            }
            layout(child.width, (child.height + state.heightOffset.toInt()).coerceAtLeast(0)) { child.placeRelative(0, 0) }
        }.padding(horizontal = TopAppBarDefaults.TitlePadding).padding(bottom =
            if (subtitle.isEmpty()) TopAppBarDefaults.LargeTitleBottomPadding else TopAppBarDefaults.SubtitleBottomPadding)) {
            // Keep the same line height when hidden; empty "" drops CJK fallback font metrics and shrinks heightOffsetLimit.
            Text(
                title,
                modifier = Modifier.fillMaxWidth().then(if (collapsed) Modifier.clearAndSetSemantics {} else Modifier.scrollIfLong()),
                color = if (collapsed) Color.Transparent else colors.onSurface,
                fontSize = styles.title1.fontSize,
                maxLines = 1,
                softWrap = false,
            )
            if (subtitle.isNotEmpty()) Text(subtitle, color = colors.onSurfaceVariantSummary, style = styles.body2)
        }
    }
}

/** A group on a page: a small title, then a card of rows. Rows bring their own padding ([padded] for free content). */
@Composable
fun Group(title: String? = null, padded: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    if (title != null) SmallTitle(title) else Spacer(Modifier.height(12.dp))
    Card(
        Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp).fillMaxWidth(),
        insideMargin = if (padded) PaddingValues(16.dp) else PaddingValues(0.dp),
    ) {
        if (padded) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { content() } else content()
    }
}
