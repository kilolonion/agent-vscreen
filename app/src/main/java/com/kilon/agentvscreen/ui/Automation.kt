package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.S
import androidx.compose.material.icons.outlined.School

import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.ui.graphics.vector.ImageVector
import com.kilon.agentvscreen.cmd.Steps

import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import com.kilon.agentvscreen.core.VScreenMap
import com.kilon.agentvscreen.host.Wake
import com.kilon.agentvscreen.steps
import com.kilon.agentvscreen.tr
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/*
 * 1.3.0-beta15: the "定时与示教" page. Schedules look and work like alarms (a big time, a switch, tap to change it);
 * the lessons the user saved are listed by app, each opening to its steps.
 */

private fun hm(m: Int) = "%02d:%02d".format(java.util.Locale.ROOT, m / 60, m % 60)

private val DAY_KEYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
private fun dayLabels() = listOf(tr(S.automation_day_mon), tr(S.automation_day_tue), tr(S.automation_day_wed), tr(S.automation_day_thu), tr(S.automation_day_fri), tr(S.automation_day_sat), tr(S.automation_day_sun))

/** What the editor holds; [text] is the same words an agent would book with (`Wake.parse` reads it). */
private data class Draft(
    val kind: Int, // 0 = at these times, 1 = every N minutes, 2 = one day only
    val days: Int, val times: List<Int>, val every: Int, val from: Int, val to: Int,
    val date: LocalDate, val forMin: Int, val on: Boolean,
) {
    private fun dayWord() = if (days == 0x7F) "daily" else DAY_KEYS.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(",")
    fun text(): String = when (kind) {
        1 -> "${dayWord()} every ${every}m from ${hm(from)} to ${hm(to)}"
        2 -> "$date " + times.joinToString(",") { hm(it) }
        else -> "${dayWord()} " + times.joinToString(",") { hm(it) }
    }

    companion object {
        fun of(e: Wake.Entry): Draft {
            val s = e.spec
            val kind = if (s.date != null) 2 else if (s.everyMin > 0) 1 else 0
            return Draft(kind, s.days, s.times.ifEmpty { listOf(8 * 60) }, s.everyMin.takeIf { it > 0 } ?: 120, s.fromMin, s.toMin,
                s.date ?: LocalDate.now(), e.forMin, e.on)
        }
    }
}

private fun pickTime(ctx: Context, at: Int, done: (Int) -> Unit) =
    TimePickerDialog(ctx, { _, h, m -> done(h * 60 + m) }, (at / 60) % 24, at % 60, true).show()

/** The schedules, one alarm-like card each. */
@Composable
internal fun SchedulesCards(tick: Int, showEmpty: Boolean = true) {
    val ctx = LocalContext.current
    var cards by remember(ctx) { mutableStateOf(Wake.cards(ctx)) }
    var editing by remember { mutableStateOf<Wake.Entry?>(null) }
    ObserveUiUpdates(ctx, tick, fallbackMs = null) {
        // Keep the original on-entry and explicit refresh contract; a schedule change already arms its own alarm.
        withContext(Dispatchers.IO) { Wake.arm(ctx) }
    }
    ObserveUiUpdates(ctx, sources = listOf(Wake.revision)) {
        cards = withContext(Dispatchers.IO) { Wake.cards(ctx) }
    }
    val list = remember(cards) { cards.map { it.editorEntry() } }
    if (list.isEmpty()) {
        if (showEmpty) EmptyState(androidx.compose.material.icons.Icons.Outlined.Alarm, tr(S.automation_no_schedules_or_watches_yet),
            tr(S.automation_when_an_agent_books_a))
        return
    }
    list.forEach { e ->
        val next = e.json().optString("next_local").takeUnless { it.isBlank() || it == "null" }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f))
                .clickable { editing = e }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsIconBadge(Icons.Outlined.Alarm)
            Column(Modifier.weight(1f).alpha(if (e.on) 1f else 0.6f)) {
                Text(if (e.on) tr(S.automation_next, next ?: "—") else tr(S.automation_off),
                    fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("${e.name} · ${e.by}" + tr(S.automation_min, e.forMin),
                    fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Switch(checked = e.on, onCheckedChange = { v ->
                runCatching { Wake.edit(ctx, e.agentId, e.name, e.text, e.forMin, v) }
            })
        }
    }
    editing?.let { e -> ScheduleEditor(e, onClose = { editing = null }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleEditor(e: Wake.Entry, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var d by remember(e.agentId, e.name) { mutableStateOf(Draft.of(e)) }
    var error by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // 1.3.0-beta17: dim the page behind firmly so its words never mix with the editor's own.
        (LocalView.current.parent as? DialogWindowProvider)?.window?.let { w -> SideEffect { w.setDimAmount(0.55f) } }
        Column(
            Modifier.padding(horizontal = 18.dp).fillMaxWidth().glassSheet(RoundedCornerShape(28.dp))
                .verticalScroll(rememberScrollState()).padding(20.dp).animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr(S.automation_edit_schedule), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(e.name, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }

            // How it repeats.
            Segmented(listOf(tr(S.automation_at_times), tr(S.automation_interval), tr(S.automation_once)), d.kind) { d = d.copy(kind = it); error = null }

            when (d.kind) {
                1 -> {
                    EditGroup(tr(S.automation_every), Icons.Outlined.Timer) {
                        Stepper("${d.every} " + tr(S.automation_min_2), { d = d.copy(every = (d.every - 30).coerceAtLeast(Wake.MIN_EVERY_MIN)) }, { d = d.copy(every = (d.every + 30).coerceAtMost(24 * 60)) })
                    }
                    EditGroup(tr(S.automation_between), Icons.Outlined.Schedule) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            TimeChip(hm(d.from)) { pickTime(ctx, d.from) { d = d.copy(from = it) } }
                            Text("–", fontSize = 18.sp)
                            TimeChip(if (d.to >= 1440) "24:00" else hm(d.to)) { pickTime(ctx, d.to.coerceAtMost(1439)) { d = d.copy(to = if (it == 0) 1440 else it) } }
                        }
                    }
                }
                else -> EditGroup(tr(S.automation_times), Icons.Outlined.Schedule) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        d.times.forEachIndexed { i, t ->
                            TimeChip(hm(t), onRemove = if (d.times.size > 1) ({ d = d.copy(times = d.times.filterIndexed { k, _ -> k != i }) }) else null) {
                                pickTime(ctx, t) { n -> d = d.copy(times = (d.times.filterIndexed { k, _ -> k != i } + n).distinct().sorted()) }
                            }
                        }
                        if (d.times.size < 24) Box(
                            Modifier.clip(RoundedCornerShape(50)).border(1.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.4f), RoundedCornerShape(50))
                                .clickable { pickTime(ctx, (d.times.lastOrNull() ?: 480) + 60) { n -> d = d.copy(times = (d.times + n).distinct().sorted()) } }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) { Icon(Icons.Filled.Add, tr(S.automation_add_a_time), tint = MiuixTheme.colorScheme.primary, modifier = Modifier.size(20.dp)) }
                    }
                }
            }

            if (d.kind == 2) EditGroup(tr(S.automation_day), Icons.Outlined.CalendarMonth) {
                TimeChip("${d.date.monthValue}-${d.date.dayOfMonth}") {
                    DatePickerDialog(ctx, { _, y, m, day -> d = d.copy(date = LocalDate.of(y, m + 1, day)) }, d.date.year, d.date.monthValue - 1, d.date.dayOfMonth)
                        .apply { datePicker.minDate = System.currentTimeMillis() - 1000 }.show()
                }
            } else EditGroup(tr(S.automation_repeat), Icons.Outlined.Repeat) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    dayLabels().forEachIndexed { i, l ->
                        val on = d.days and (1 shl i) != 0
                        Box(
                            Modifier.size(36.dp).clip(CircleShape)
                                .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                                .clickable { val n = d.days xor (1 shl i); if (n != 0) d = d.copy(days = n) },
                            contentAlignment = Alignment.Center,
                        ) { Text(l, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurfaceVariantSummary) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(tr(S.automation_daily) to 0x7F, tr(S.automation_weekdays) to 0x1F, tr(S.automation_weekends) to 0x60).forEach { (w, m) ->
                        Text(w, fontSize = 12.sp, color = if (d.days == m) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            fontWeight = if (d.days == m) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.clip(RoundedCornerShape(50)).clickable { d = d.copy(days = m) }.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
            }

            EditGroup(tr(S.automation_keep_ready_for), Icons.Outlined.HourglassEmpty) {
                Stepper("${d.forMin} " + tr(S.automation_min_2), { d = d.copy(forMin = (d.forMin - 1).coerceAtLeast(1)) }, { d = d.copy(forMin = (d.forMin + 1).coerceAtMost(Wake.MAX_FOR_MIN)) })
            }

            SwitchRow(tr(S.automation_on), checked = d.on, icon = Icons.Outlined.PowerSettingsNew) { d = d.copy(on = it) }

            error?.let { Text(it, fontSize = 13.sp, color = Palette.stopped) }

            Row(verticalAlignment = Alignment.CenterVertically) {
                LinkButton(onClick = { askDelete = true }) { Text(tr(S.automation_delete), color = Palette.stopped) }
                Spacer(Modifier.weight(1f))
                LinkButton(onClick = onClose) { Text(tr(S.app_picker_cancel)) }
                Spacer(Modifier.width(6.dp))
                PrimaryButton(onClick = {
                    try { Wake.edit(ctx, e.agentId, e.name, d.text(), d.forMin, d.on); onClose() }
                    catch (x: Wake.BadSpec) { error = x.message }
                }) { Text(tr(S.automation_save), color = MiuixTheme.colorScheme.onPrimary, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
    if (askDelete) GlassDialog(
        onDismissRequest = { askDelete = false },
        title = { Text(tr(S.automation_delete_this_schedule)) },
        text = { Text(tr(S.automation_scheduled_by_will_be_deleted, e.by, e.name)) },
        confirmButton = { LinkButton(onClick = { Wake.remove(ctx, e.name, e.agentId); askDelete = false; onClose() }) { Text(tr(S.automation_delete), color = Palette.stopped) } },
        dismissButton = { LinkButton(onClick = { askDelete = false }) { Text(tr(S.app_picker_cancel)) } },
    )
}

@Composable
private fun EditGroup(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsIconBadge(icon)
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        content()
    }
}

@Composable
internal fun Segmented(items: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(MiuixTheme.colorScheme.secondaryContainer).padding(4.dp)) {
        items.forEachIndexed { i, s ->
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(50)).then(if (i == selected) Modifier.background(MiuixTheme.colorScheme.surface) else Modifier)
                    .clickable { onPick(i) }.padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) { Text(s, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (i == selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary) }
        }
    }
}

@Composable
private fun TimeChip(label: String, onRemove: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(MiuixTheme.colorScheme.secondaryContainer).clickable(onClick = onClick)
            .padding(start = 16.dp, end = if (onRemove != null) 6.dp else 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        if (onRemove != null) Box(Modifier.padding(start = 4.dp).size(28.dp).clip(CircleShape).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Close, tr(S.automation_remove), modifier = Modifier.size(16.dp), tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

@Composable
private fun Stepper(value: String, minus: () -> Unit, plus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RoundIcon(Icons.Filled.Remove, tr(S.automation_less), minus)
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.heightIn(min = 28.dp))
        RoundIcon(Icons.Filled.Add, tr(S.automation_more), plus)
    }
}

@Composable
private fun RoundIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(36.dp).clip(CircleShape).background(MiuixTheme.colorScheme.secondaryContainer).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = MiuixTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun catalogIcon(pkg: String): ImageBitmap? = produceState<ImageBitmap?>(null, pkg) {
    value = withContext(Dispatchers.IO) {
        com.kilon.agentvscreen.core.AppCatalog.icon(pkg)?.asImageBitmap()
    }
}.value

@Composable
internal fun PackageIcon(pkg: String) {
    androidx.compose.runtime.key(pkg) { AppBadge(catalogIcon(pkg), 32.dp) }
    Spacer(Modifier.width(12.dp))
}

private data class HabitItem(val pkg: String, val key: String, val title: String, val fullText: String, val count: Int? = null)

private fun visibleHabitItems(pkg: String, habits: Map<String, String>): List<HabitItem> = listOfNotNull(
    habits["before"]?.takeIf { it.isNotBlank() }?.let { HabitItem(pkg, "before", tr(S.automation_before), tr(S.automation_before_every_act, it), Steps.split(it).size) },
    habits["after"]?.takeIf { it.isNotBlank() }?.let { HabitItem(pkg, "after", tr(S.automation_after), tr(S.automation_after_every_act, it), Steps.split(it).size) },
    habits["human"]?.takeIf { it == "true" }?.let { HabitItem(pkg, "human", tr(S.automation_human), tr(S.automation_human_pacing)) },
)

private fun segKeyOf(pkg: String, seg: VScreenMap.Segment): String = "$pkg/${seg.name}"

/**
 * Saved routines, app notes/habits, and on-device queries grouped by app into compact Miuix summary cards.
 * Tapping an app pushes [Route.AppRoutines] so long agent notes never flatten the main list into walls of text;
 * tapping any routine/note/query opens its full detail in a Miuix [top.yukonga.miuix.kmp.overlay.OverlayBottomSheet].
 * Top-level selection mode preserves cross-app batch share/delete over a compact flat list of routines.
 */
@Composable
internal fun LessonsList(tick: Int) {
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var kept by remember { mutableStateOf<List<VScreenMap.Kept>>(emptyList()) }
    var query by rememberSaveable { mutableStateOf("") }
    var picking by rememberSaveable { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var askDeleteBatch by remember { mutableStateOf<List<Pair<String, VScreenMap.Segment>>?>(null) }
    var noteDetail by remember { mutableStateOf<Pair<String, VScreenMap.Note>?>(null) }
    var segDetail by remember { mutableStateOf<Pair<String, VScreenMap.Segment>?>(null) }

    LaunchedEffect(tick) {
        com.kilon.agentvscreen.core.VScreenMap.revision.collect {
            withContext(Dispatchers.IO) {
                kept = VScreenMap.allKept()
                loaded = true
            }
        }
    }

    if (!loaded) return
    if (kept.isEmpty()) {
        EmptyState(
            androidx.compose.material.icons.Icons.Outlined.School,
            tr(S.automation_no_routines_yet),
            tr(S.automation_routines_you_recorded_and_routines),
        )
        return
    }

    val allSegs = remember(kept) {
        kept.flatMap { k -> k.segments.map { k.pkg to it } }.sortedByDescending { it.second.at }
    }
    val keptOf = remember(kept) { kept.associateBy { it.pkg } }
    val allPkgs = remember(kept) {
        kept.map { it.pkg }.distinct().sortedWith(
            compareByDescending<String> { pkg ->
                val k = keptOf[pkg]
                maxOf(k?.segments?.maxOfOrNull { it.at } ?: 0L, k?.notes?.maxOfOrNull { it.at } ?: 0L)
            },
        )
    }
    val labels by produceState<Map<String, String>>(emptyMap(), allPkgs) {
        value = withContext(Dispatchers.IO) {
            allPkgs.associateWith { pkg ->
                com.kilon.agentvscreen.core.VScreenOwnership.label(ctx, pkg)
            }
        }
    }

    val q = query.trim()
    RoutineSearchBar(
        query = query,
        onQueryChange = { query = it },
        showPick = allSegs.isNotEmpty(),
        picking = picking,
        onTogglePick = { picking = !picking; picked = emptySet() },
    )

    if (picking) {
        val shownSegs = if (q.isEmpty()) allSegs else allSegs.filter { (p, s) -> lessonMatches(q, s.name, labels[p] ?: p, p, s.steps) }
        val visibleKeys = shownSegs.map { segKeyOf(it.first, it.second) }.toSet()
        val allOn = visibleKeys.isNotEmpty() && picked.containsAll(visibleKeys)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr(S.automation_selected, picked.size), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
            LinkButton(compact = true, onClick = { picked = if (allOn) picked - visibleKeys else picked + visibleKeys }) {
                Text(if (allOn) tr(S.automation_select_none) else tr(S.automation_select_all))
            }
            LinkButton(compact = true, enabled = picked.isNotEmpty(), onClick = {
                val chosen = allSegs.filter { segKeyOf(it.first, it.second) in picked }
                scope.launch { withContext(Dispatchers.IO) { shareSegments(ctx, chosen) } }
            }) {
                Text(tr(S.kept_share_share), color = if (picked.isNotEmpty()) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            LinkButton(compact = true, enabled = picked.isNotEmpty(), onClick = {
                askDeleteBatch = allSegs.filter { segKeyOf(it.first, it.second) in picked }
            }) {
                Text(tr(S.automation_delete), color = if (picked.isNotEmpty()) Palette.stopped else MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
        if (shownSegs.isEmpty()) {
            Note(tr(S.automation_no_routines_match, q))
        } else {
            val byPkg = remember(shownSegs) { shownSegs.groupBy { it.first } }
            byPkg.forEach { (pkg, items) ->
                SectionLabel(labels[pkg] ?: pkg)
                top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth(), insideMargin = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    items.forEach { (p, seg) ->
                        val k = segKeyOf(p, seg)
                        val on = k in picked
                        CompactRoutineRow(
                            pkg = p,
                            seg = seg,
                            picking = true,
                            checked = on,
                            onClick = { picked = if (on) picked - k else picked + k },
                        )
                    }
                }
            }
        }
    } else if (q.isEmpty()) {
        // Browsing mode: compact per-app directory card (tap app -> Route.AppRoutines).
        if (allPkgs.isNotEmpty()) {
            top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth(), insideMargin = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                FoldedRows(allPkgs, keep = 8) { pkg ->
                    androidx.compose.runtime.key(pkg) {
                        val k = keptOf[pkg]
                        val label = labels[pkg] ?: pkg
                        val icon = catalogIcon(pkg)
                        val summary = appKeptSummary(
                            routines = k?.segments?.size ?: 0,
                            notes = k?.notes?.size ?: 0,
                            habits = visibleHabitItems(pkg, k?.habits.orEmpty()).size,
                            icons = k?.icons?.size ?: 0,
                        )
                        Row(
                            Modifier.fillMaxWidth().clickable { nav.go(Route.AppRoutines(pkg)) }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppBadge(icon, 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(label, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(summary, fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                null,
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    } else {
        // Search mode: compact single-card hits across routines and notes; tapping opens a bottom sheet.
        val hitSegs = kept.flatMap { k ->
            k.segments.filter { s -> lessonMatches(q, s.name, labels[k.pkg] ?: k.pkg, k.pkg, s.steps) }.map { k.pkg to it }
        }.sortedByDescending { it.second.at }
        val hitNotes = kept.flatMap { k ->
            k.notes.filter { n -> lessonMatches(q, n.text, labels[k.pkg] ?: k.pkg, k.pkg) }.map { k.pkg to it }
        }.sortedByDescending { it.second.at }

        if (hitSegs.isEmpty() && hitNotes.isEmpty()) {
            Note(tr(S.automation_no_routines_match, q))
        } else {
            if (hitSegs.isNotEmpty()) {
                SectionLabel(tr(S.automation_app_routines))
                top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth(), insideMargin = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    FoldedRows(hitSegs, keep = 8) { (pkg, seg) ->
                        CompactRoutineRow(pkg, seg, showApp = labels[pkg] ?: pkg) { segDetail = pkg to seg }
                    }
                }
            }
            if (hitNotes.isNotEmpty()) {
                SectionLabel(tr(S.automation_app_notes))
                top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth(), insideMargin = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    FoldedRows(hitNotes, keep = 8) { (pkg, note) ->
                        CompactNoteRow(note, showApp = labels[pkg] ?: pkg) { noteDetail = pkg to note }
                    }
                }
            }
        }
    }

    RoutineDetailSheet(segDetail, onDismiss = { segDetail = null }, onChanged = { app.bump() })
    NoteDetailSheet(noteDetail, onDismiss = { noteDetail = null }, onChanged = { app.bump() })

    askDeleteBatch?.let { list ->
        val one = list.singleOrNull()?.second
        GlassDialog(
            onDismissRequest = { askDeleteBatch = null },
            title = { Text(if (one != null) tr(S.automation_delete_routine, one.name) else tr(S.automation_delete_these_routines, list.size)) },
            text = {
                Text(
                    if (one != null) tr(S.automation_agents_can_no_longer_replay, one.name)
                    else list.joinToString(tr(S.automation_list_sep)) { it.second.name }.take(200) + tr(S.automation_agents_can_no_longer_replay_2),
                )
            },
            confirmButton = {
                LinkButton(onClick = {
                    val del = list.map { it.first to it.second.name }
                    val keysToRemove = list.map { segKeyOf(it.first, it.second) }.toSet()
                    askDeleteBatch = null
                    scope.launch {
                        withContext(Dispatchers.IO) { VScreenMap.deleteSegments(del) }
                        picked = picked - keysToRemove
                        if (picked.isEmpty()) picking = false
                        app.bump()
                    }
                }) { Text(tr(S.automation_delete), color = Palette.stopped) }
            },
            dismissButton = { LinkButton(onClick = { askDeleteBatch = null }) { Text(tr(S.app_picker_cancel)) } },
        )
    }
}

/**
 * Second-level page for one app's saved queries, routines, habits and notes.
 * Long text (notes, routine steps, query revisions, app habits) never expands inline into walls of text; every item
 * stays a scannable compact row and opens its full view + actions in a Miuix bottom sheet.
 */
@Composable
fun AppRoutinesPage(pkg: String) {
    val ctx = LocalContext.current
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var loaded by remember(pkg) { mutableStateOf(false) }
    var kept by remember(pkg) { mutableStateOf<VScreenMap.Kept?>(null) }
    var query by rememberSaveable(pkg) { mutableStateOf("") }
    var picking by rememberSaveable(pkg) { mutableStateOf(false) }
    var picked by remember(pkg) { mutableStateOf(setOf<String>()) }
    var askDeleteBatch by remember { mutableStateOf<List<Pair<String, VScreenMap.Segment>>?>(null) }
    var segDetail by remember { mutableStateOf<Pair<String, VScreenMap.Segment>?>(null) }
    var noteDetail by remember { mutableStateOf<Pair<String, VScreenMap.Note>?>(null) }
    var habitDetail by remember { mutableStateOf<HabitItem?>(null) }
    var deleteIconTarget by remember { mutableStateOf<VScreenMap.IconMark?>(null) }
    var renameIconTarget by remember { mutableStateOf<VScreenMap.IconMark?>(null) }

    val appLabel by produceState(pkg, pkg) {
        value = withContext(Dispatchers.IO) {
            com.kilon.agentvscreen.core.VScreenOwnership.label(ctx, pkg)
        }
    }

    LaunchedEffect(pkg, app.tick) {
        com.kilon.agentvscreen.core.VScreenMap.revision.collect {
            withContext(Dispatchers.IO) {
                kept = VScreenMap.keptOf(pkg)
                loaded = true
            }
        }
    }

    val segments = kept?.segments.orEmpty()
    val notes = kept?.notes.orEmpty()
    val icons = kept?.icons.orEmpty()
    val habitItems = visibleHabitItems(pkg, kept?.habits.orEmpty())
    val summary = if (loaded) appKeptSummary(segments.size, notes.size, habitItems.size, icons.size) else ""

    val q = query.trim()
    val shownSegs = if (q.isEmpty()) segments else segments.filter { s -> lessonMatches(q, s.name, appLabel, pkg, s.steps) }
    val shownNotes = if (q.isEmpty()) notes else notes.filter { n -> lessonMatches(q, n.text, appLabel, pkg) }
    val shownIcons = if (q.isEmpty()) icons else icons.filter { ic -> lessonMatches(q, ic.name, ic.note, appLabel, pkg) }
    val shownHabits = if (q.isEmpty()) habitItems else habitItems.filter { h -> lessonMatches(q, h.title, h.fullText, appLabel, pkg) }

    MiuixPage(title = appLabel, subtitle = summary, marqueeTitle = true) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!loaded) return@Column
            if (segments.isEmpty() && notes.isEmpty() && icons.isEmpty() && habitItems.isEmpty()) {
                EmptyState(
                    androidx.compose.material.icons.Icons.Outlined.School,
                    tr(S.automation_no_routines_yet),
                    tr(S.automation_no_routines_for_app),
                )
                return@Column
            }

            RoutineSearchBar(
                query = query,
                onQueryChange = { query = it },
                showPick = segments.isNotEmpty(),
                picking = picking,
                onTogglePick = { picking = !picking; picked = emptySet() },
            )

            if (picking) {
                val keys = shownSegs.map { it.name }.toSet()
                val allOn = keys.isNotEmpty() && picked.containsAll(keys)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr(S.automation_selected, picked.size), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
                    LinkButton(compact = true, onClick = { picked = if (allOn) picked - keys else picked + keys }) {
                        Text(if (allOn) tr(S.automation_select_none) else tr(S.automation_select_all))
                    }
                    LinkButton(compact = true, enabled = picked.isNotEmpty(), onClick = {
                        val chosen = segments.filter { it.name in picked }.map { pkg to it }
                        scope.launch { withContext(Dispatchers.IO) { shareSegments(ctx, chosen) } }
                    }) {
                        Text(tr(S.kept_share_share), color = if (picked.isNotEmpty()) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    LinkButton(compact = true, enabled = picked.isNotEmpty(), onClick = {
                        askDeleteBatch = segments.filter { it.name in picked }.map { pkg to it }
                    }) {
                        Text(tr(S.automation_delete), color = if (picked.isNotEmpty()) Palette.stopped else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }

            val noVisible = if (picking) shownSegs.isEmpty()
            else shownSegs.isEmpty() && shownNotes.isEmpty() && shownIcons.isEmpty() && shownHabits.isEmpty()
            if (noVisible) {
                Note(tr(S.automation_no_routines_match, q))
            }

            if (shownSegs.isNotEmpty()) {
                SectionLabel(tr(S.automation_app_routines))
                top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth(), insideMargin = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    shownSegs.forEach { seg ->
                        val on = seg.name in picked
                        CompactRoutineRow(
                            pkg = pkg,
                            seg = seg,
                            picking = picking,
                            checked = on,
                            onClick = {
                                if (picking) picked = if (on) picked - seg.name else picked + seg.name
                                else segDetail = pkg to seg
                            },
                        )
                    }
                }
            }

            if (!picking && shownNotes.isNotEmpty()) {
                SectionLabel(tr(S.automation_app_notes))
                top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth(), insideMargin = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    FoldedRows(shownNotes, keep = 5) { n ->
                        CompactNoteRow(n) { noteDetail = pkg to n }
                    }
                }
            }

            if (!picking && shownIcons.isNotEmpty()) {
                SectionLabel(tr(S.automation_app_icons))
                top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth(), insideMargin = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    shownIcons.forEach { ic ->
                        val thumb by produceState<ImageBitmap?>(null, pkg, ic.name, ic.at) {
                            value = withContext(Dispatchers.IO) { VScreenMap.iconBitmap(pkg, ic.name)?.asImageBitmap() }
                        }
                        Row(
                            Modifier.fillMaxWidth().clickable { renameIconTarget = ic }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(MiuixTheme.colorScheme.secondaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                val bmp = thumb
                                if (bmp != null) androidx.compose.foundation.Image(bmp, ic.name, Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(ic.name, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val said = listOf(if (ic.stale) tr(S.automation_icon_stale) else "", ic.note).filter { it.isNotBlank() }.joinToString(" · ")
                                if (said.isNotEmpty()) {
                                    Text(said, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            LinkButton(compact = true, onClick = { deleteIconTarget = ic }) {
                                Text(tr(S.automation_delete), fontSize = 12.5.sp, color = Palette.stopped)
                            }
                        }
                    }
                }
            }

            if (!picking && shownHabits.isNotEmpty()) {
                SectionLabel(tr(S.automation_app_habits))
                top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth(), insideMargin = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    shownHabits.forEach { h ->
                        Row(
                            Modifier.fillMaxWidth().clickable { habitDetail = h }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SettingsIconBadge(when (h.key) {
                                "before" -> Icons.Outlined.PlayCircle
                                "after" -> Icons.Outlined.StopCircle
                                else -> Icons.Outlined.TouchApp
                            })
                            Text(h.title, modifier = Modifier.weight(1f), fontSize = 15.sp)
                            Value(h.count?.let { steps(it) } ?: tr(S.connect_on))
                            Spacer(Modifier.width(8.dp))
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }

    RoutineDetailSheet(segDetail, onDismiss = { segDetail = null }, onChanged = { app.bump() })
    NoteDetailSheet(noteDetail, onDismiss = { noteDetail = null }, onChanged = { app.bump() })
    HabitDetailSheet(habitDetail, onDismiss = { habitDetail = null }, onChanged = { app.bump() })

    renameIconTarget?.let { ic ->
        var to by remember(ic) { mutableStateOf(ic.name) }
        fun clean() = VScreenMap.iconName(to.filter { it !in ";；\"'“”{}|,，" })
        GlassDialog(
            onDismissRequest = { renameIconTarget = null },
            title = { DialogTitle(tr(S.automation_icon_name)) },
            text = { AvsField(value = to, onValueChange = { to = it }, placeholder = tr(S.automation_icon_name), singleLine = true) },
            confirmButton = {
                LinkButton(enabled = clean().isNotEmpty() && icons.none { it !== ic && it.name.equals(clean(), ignoreCase = true) }, onClick = {
                    val name = clean(); renameIconTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) { VScreenMap.renameIcon(pkg, ic.name, name) }
                        app.bump()
                    }
                }) { Text(tr(S.automation_save)) }
            },
            dismissButton = { LinkButton(onClick = { renameIconTarget = null }) { Text(tr(S.app_picker_cancel)) } },
        )
    }

    deleteIconTarget?.let { ic ->
        GlassDialog(
            onDismissRequest = { deleteIconTarget = null },
            title = { DialogTitle(tr(S.automation_delete_icon, ic.name)) },
            text = {
                val users = remember(ic) { VScreenMap.iconUsers(pkg, ic.name).map { when (it) { "before" -> tr(S.automation_before); "after" -> tr(S.automation_after); else -> it } } }
                Text(if (users.isEmpty()) ic.note.ifBlank { ic.name } else tr(S.automation_icon_used_by, users.joinToString(tr(S.automation_list_sep))), fontSize = 13.5.sp)
            },
            confirmButton = {
                LinkButton(onClick = {
                    deleteIconTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) { VScreenMap.deleteIcon(pkg, ic.name) }
                        app.bump()
                    }
                }) { Text(tr(S.automation_delete), color = Palette.stopped) }
            },
            dismissButton = { LinkButton(onClick = { deleteIconTarget = null }) { Text(tr(S.app_picker_cancel)) } },
        )
    }

    askDeleteBatch?.let { list ->
        val one = list.singleOrNull()?.second
        GlassDialog(
            onDismissRequest = { askDeleteBatch = null },
            title = { Text(if (one != null) tr(S.automation_delete_routine, one.name) else tr(S.automation_delete_these_routines, list.size)) },
            text = {
                Text(
                    if (one != null) tr(S.automation_agents_can_no_longer_replay, one.name)
                    else list.joinToString(tr(S.automation_list_sep)) { it.second.name }.take(200) + tr(S.automation_agents_can_no_longer_replay_2),
                )
            },
            confirmButton = {
                LinkButton(onClick = {
                    val del = list.map { it.first to it.second.name }
                    val namesToRemove = list.map { it.second.name }.toSet()
                    askDeleteBatch = null
                    scope.launch {
                        withContext(Dispatchers.IO) { VScreenMap.deleteSegments(del) }
                        picked = picked - namesToRemove
                        if (picked.isEmpty()) picking = false
                        app.bump()
                    }
                }) { Text(tr(S.automation_delete), color = Palette.stopped) }
            },
            dismissButton = { LinkButton(onClick = { askDeleteBatch = null }) { Text(tr(S.app_picker_cancel)) } },
        )
    }
}

private fun appKeptSummary(routines: Int, notes: Int, habits: Int, icons: Int = 0): String = listOfNotNull(
    routines.takeIf { it > 0 }?.let { tr(S.automation_count_routines, it) },
    icons.takeIf { it > 0 }?.let { tr(S.automation_count_icons, it) },
    notes.takeIf { it > 0 }?.let { tr(S.automation_count_notes, it) },
    habits.takeIf { it > 0 }?.let { tr(S.automation_count_habits, it) },
).joinToString(" · ")

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp),
    )
}

@Composable
private fun RoutineSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    showPick: Boolean = false,
    picking: Boolean = false,
    onTogglePick: () -> Unit = {},
) {
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(50))
                .background(MiuixTheme.colorScheme.surfaceContainer).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Search, null, Modifier.size(18.dp), tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Box(Modifier.weight(1f).padding(start = 8.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Text(tr(S.automation_search_name_app_or_steps), fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                androidx.compose.foundation.text.BasicTextField(
                    value = query,
                    onValueChange = { onQueryChange(it.take(40)) },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurface),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) Icon(
                Icons.Filled.Close,
                tr(S.automation_clear),
                Modifier.size(18.dp).clip(CircleShape).clickable { onQueryChange("") },
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        if (showPick) {
            Box(
                Modifier.size(42.dp).clip(CircleShape)
                    .background(if (picking) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f) else MiuixTheme.colorScheme.surfaceContainer)
                    .clickable(onClick = onTogglePick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (picking) Icons.Filled.Close else Icons.Filled.Checklist,
                    if (picking) tr(S.automation_cancel) else tr(S.automation_select),
                    Modifier.size(20.dp),
                    tint = if (picking) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

internal fun noteHeadline(text: String): Pair<String, String?> {
    val clean = text.trim()
    val nl = clean.indexOf('\n')
    if (nl in 1..48) {
        return clean.substring(0, nl).trim() to clean.substring(nl + 1).trim().takeIf { it.isNotEmpty() }
    }
    val colon = clean.indexOfAny(charArrayOf('：', ':'))
    if (colon in 1..28) {
        val head = clean.substring(0, colon).trim()
        val body = clean.substring(colon + 1).trim()
        if (head.isNotEmpty() && body.isNotEmpty()) return head to body
    }
    return clean to null
}

private fun noteMeta(n: VScreenMap.Note): String =
    (n.by?.let { tr(S.automation_noted_by, com.kilon.agentvscreen.api.Agents.name(it)) } ?: tr(S.automation_noted_by_an_agent)) +
        " · " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(n.at))

@Composable
private fun CompactNoteRow(note: VScreenMap.Note, showApp: String? = null, onClick: () -> Unit) {
    val (title, preview) = remember(note.text) { noteHeadline(note.text) }
    val meta = remember(note.id, note.at, note.by, showApp) {
        listOfNotNull(showApp, noteMeta(note)).joinToString(" · ")
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = if (preview == null) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (preview != null) {
                Text(
                    preview,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(meta, fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun CompactRoutineRow(
    pkg: String,
    seg: VScreenMap.Segment,
    showApp: String? = null,
    picking: Boolean = false,
    checked: Boolean = false,
    onClick: () -> Unit,
) {
    val stepsList = remember(seg.steps) { com.kilon.agentvscreen.cmd.Steps.outline(seg.steps) }
    val count = remember(stepsList) { stepsList.count { (_, t) -> t != "}" && !t.startsWith("} ") } }
    val meta = remember(pkg, seg.name, seg.at, seg.uses, count, showApp) {
        listOfNotNull(
            showApp,
            steps(count) + (if (seg.uses > 0) tr(S.automation_used, seg.uses) else ""),
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(seg.at)),
            segmentSource(pkg, seg),
        ).joinToString(" · ")
    }
    Row(
        Modifier.fillMaxWidth()
            .background(if (picking && checked) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (picking) {
            top.yukonga.miuix.kmp.basic.Checkbox(
                state = androidx.compose.ui.state.ToggleableState(checked),
                onClick = onClick,
            )
            Spacer(Modifier.width(6.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(seg.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!picking) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun HabitDetailSheet(
    target: HabitItem?,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val host = LocalHost.current
    val scope = rememberCoroutineScope()
    var askDelete by remember(target) { mutableStateOf(false) }
    top.yukonga.miuix.kmp.overlay.OverlayBottomSheet(
        show = target != null,
        title = tr(S.automation_app_habits),
        onDismissRequest = onDismiss,
    ) {
        val h = target ?: return@OverlayBottomSheet
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 360.dp)
                    .clip(RoundedCornerShape(16.dp)).background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .verticalScroll(rememberScrollState()).padding(14.dp),
            ) {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(h.fullText, fontSize = 14.sp, lineHeight = 21.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SoftButton(compact = true, onClick = { host.copy(tr(S.automation_app_habits), h.fullText) }) {
                    Text(tr(S.connect_copy), fontSize = 13.sp)
                }
                Spacer(Modifier.weight(1f))
                LinkButton(compact = true, onClick = { askDelete = true }) {
                    Text(tr(S.automation_delete), fontSize = 13.sp, color = Palette.stopped)
                }
            }
        }
    }
    if (askDelete && target != null) {
        val h = target
        GlassDialog(
            onDismissRequest = { askDelete = false },
            title = { DialogTitle(tr(S.automation_delete_habit)) },
            text = { Text(h.fullText.take(160), fontSize = 13.5.sp, lineHeight = 19.sp) },
            confirmButton = {
                LinkButton(onClick = {
                    askDelete = false
                    scope.launch {
                        withContext(Dispatchers.IO) { VScreenMap.setProfile(h.pkg, mapOf(h.key to "")) }
                        onDismiss()
                        onChanged()
                    }
                }) { Text(tr(S.automation_delete), color = Palette.stopped) }
            },
            dismissButton = { LinkButton(onClick = { askDelete = false }) { Text(tr(S.app_picker_cancel)) } },
        )
    }
}

@Composable
private fun NoteDetailSheet(
    target: Pair<String, VScreenMap.Note>?,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val host = LocalHost.current
    val scope = rememberCoroutineScope()
    var askDelete by remember(target) { mutableStateOf(false) }
    val head = target?.let { noteHeadline(it.second.text).first } ?: ""
    top.yukonga.miuix.kmp.overlay.OverlayBottomSheet(
        show = target != null,
        title = head.take(24).ifEmpty { tr(S.automation_app_notes) },
        onDismissRequest = onDismiss,
    ) {
        val pair = target ?: return@OverlayBottomSheet
        val (pkg, note) = pair
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                noteMeta(note) + (note.appVersion?.let { " · v$it" } ?: ""),
                fontSize = 12.5.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp)
                    .clip(RoundedCornerShape(16.dp)).background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .verticalScroll(rememberScrollState()).padding(14.dp),
            ) {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(note.text, fontSize = 14.sp, lineHeight = 21.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SoftButton(compact = true, onClick = { host.copy(tr(S.automation_app_notes), note.text) }) {
                    Text(tr(S.connect_copy), fontSize = 13.sp)
                }
                Spacer(Modifier.weight(1f))
                LinkButton(compact = true, onClick = { askDelete = true }) {
                    Text(tr(S.automation_delete), fontSize = 13.sp, color = Palette.stopped)
                }
            }
        }
    }
    if (askDelete && target != null) {
        val (pkg, note) = target
        GlassDialog(
            onDismissRequest = { askDelete = false },
            title = { DialogTitle(tr(S.automation_delete_note)) },
            text = { Text(note.text.take(120), fontSize = 13.5.sp, lineHeight = 19.sp) },
            confirmButton = {
                LinkButton(onClick = {
                    askDelete = false
                    scope.launch {
                        withContext(Dispatchers.IO) { VScreenMap.deleteNote(pkg, note.id) }
                        onDismiss()
                        onChanged()
                    }
                }) { Text(tr(S.automation_delete), color = Palette.stopped) }
            },
            dismissButton = { LinkButton(onClick = { askDelete = false }) { Text(tr(S.app_picker_cancel)) } },
        )
    }
}

@Composable
private fun RoutineDetailSheet(
    target: Pair<String, VScreenMap.Segment>?,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var askDelete by remember(target) { mutableStateOf(false) }
    top.yukonga.miuix.kmp.overlay.OverlayBottomSheet(
        show = target != null,
        title = target?.second?.name ?: "",
        onDismissRequest = onDismiss,
    ) {
        val pair = target ?: return@OverlayBottomSheet
        val (pkg, seg) = pair
        val stepsList = remember(seg.steps) { com.kilon.agentvscreen.cmd.Steps.outline(seg.steps) }
        val count = remember(stepsList) { stepsList.count { (_, t) -> t != "}" && !t.startsWith("} ") } }
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                steps(count) + (if (seg.uses > 0) tr(S.automation_used, seg.uses) else "") +
                    " · " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(seg.at)) +
                    " · " + segmentSource(pkg, seg),
                fontSize = 12.5.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp)
                    .clip(RoundedCornerShape(16.dp)).background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .verticalScroll(rememberScrollState()).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                var no = 0
                stepsList.forEach { (depth, st) ->
                    val closing = st == "}" || st.startsWith("} ")
                    Row(Modifier.padding(start = (depth * 18).dp), verticalAlignment = Alignment.Top) {
                        if (!closing) {
                            no++
                            Box(
                                Modifier.size(22.dp).clip(CircleShape)
                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = if (depth == 0) 1f else 0.55f)),
                                contentAlignment = Alignment.Center,
                            ) { Text("$no", fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold) }
                            Spacer(Modifier.width(10.dp))
                        } else Spacer(Modifier.width(32.dp))
                        Text(
                            st,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.weight(1f),
                            color = if (closing) MiuixTheme.colorScheme.onSurfaceVariantSummary else Color.Unspecified,
                        )
                    }
                }
            }
            Text(
                tr(S.automation_agents_run_it_with_act, seg.name),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SoftButton(compact = true, onClick = {
                    scope.launch { withContext(Dispatchers.IO) { shareSegments(ctx, listOf(pkg to seg)) } }
                }) {
                    Text(tr(S.kept_share_share), fontSize = 13.sp)
                }
                Spacer(Modifier.weight(1f))
                LinkButton(compact = true, onClick = { askDelete = true }) {
                    Text(tr(S.automation_delete), fontSize = 13.sp, color = Palette.stopped)
                }
            }
        }
    }
    if (askDelete && target != null) {
        val (pkg, seg) = target
        GlassDialog(
            onDismissRequest = { askDelete = false },
            title = { DialogTitle(tr(S.automation_delete_routine, seg.name)) },
            text = { Text(tr(S.automation_agents_can_no_longer_replay, seg.name)) },
            confirmButton = {
                LinkButton(onClick = {
                    askDelete = false
                    scope.launch {
                        withContext(Dispatchers.IO) { VScreenMap.deleteSegment(pkg, seg.name) }
                        onDismiss()
                        onChanged()
                    }
                }) { Text(tr(S.automation_delete), color = Palette.stopped) }
            },
            dismissButton = { LinkButton(onClick = { askDelete = false }) { Text(tr(S.app_picker_cancel)) } },
        )
    }
}

/** Who a segment came from: the user's lesson (it has a contact sheet) for an agent, or an agent's own. */
internal fun segmentSource(pkg: String, s: VScreenMap.Segment): String {
    if (s.imported) return if (s.taught) tr(S.kept_share_source_taught) else tr(S.kept_share_source_saved)
    val who = s.by?.let { com.kilon.agentvscreen.api.Agents.name(it) }
    return if (VScreenMap.isTaught(pkg, s)) tr(S.automation_taught_by_you) + (who?.let { tr(S.automation_for, it) } ?: "")
    else (who?.let { tr(S.automation_saved_by, it) } ?: tr(S.automation_saved_by_an_agent))
}

/** A lesson matches when every word of [q] is in its name, app, package or steps (case ignored). */
internal fun lessonMatches(q: String, vararg fields: String): Boolean {
    val hay = fields.joinToString("\n").lowercase()
    return q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.all { hay.contains(it) }
}
