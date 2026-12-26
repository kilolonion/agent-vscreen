package com.kilon.agentvscreen.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.live.LiveLog
import com.kilon.agentvscreen.tr
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Earlier sessions: what was asked, what came of it. */
@Composable
fun LiveHistoryPage() {
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val all by LiveLog.entries.collectAsState()
    var open by remember { mutableStateOf<LiveLog.Entry?>(null) }
    var clearing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { LiveLog.load(ctx) }
    val entries = all.orEmpty()
    val days = entries.groupBy { day(it.at) }
    MiuixLazyPage(tr(S.live_history), actions = {
        if (entries.isNotEmpty()) IconButton(onClick = { clearing = true }, modifier = Modifier.padding(end = 12.dp)) { Icon(Icons.Outlined.DeleteOutline, tr(S.automation_clear)) }
    }) {
        if (all != null && entries.isEmpty()) item(key = "none") { Note(tr(S.live_history_empty), modifier = Modifier.padding(horizontal = Edge.text, vertical = 24.dp)) }
        days.forEach { (d, list) -> cardItems(d, list, key = { it.at }) { e -> EntryRow(e) { open = e } } }
    }
    OverlayBottomSheet(show = open != null, title = tr(S.live_history), onDismissRequest = { open = null }) {
        open?.let { e ->
            Column(Modifier.padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    e.lines.forEach { Bubble(it) }
                    e.fault?.let { Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.stopped, modifier = Modifier.padding(horizontal = 6.dp)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftButton(onClick = { LiveLog.remove(ctx, e.at); open = null }, modifier = Modifier.weight(1f)) { Text(tr(S.automation_delete), color = Palette.stopped) }
                    if (e.lines.any { it.who == com.kilon.agentvscreen.live.Live.Who.USER && it.text.isNotEmpty() }) PrimaryButton(onClick = { LiveDesk.text.value = e.title; open = null; nav.back() }, modifier = Modifier.weight(1f)) {
                        Text(tr(S.live_once_more), color = MiuixTheme.colorScheme.onPrimary)
                    }
                }
            }
        }
    }
    if (clearing) GlassDialog(onDismissRequest = { clearing = false }, title = { DialogTitle(tr(S.live_history_clear)) },
        confirmButton = { LinkButton(onClick = { LiveLog.clear(ctx); clearing = false }) { Text(tr(S.automation_clear), color = Palette.stopped) } },
        dismissButton = { LinkButton(onClick = { clearing = false }) { Text(tr(S.app_picker_cancel)) } })
}

/** One session: the task, its answer, and when. */
@Composable
internal fun EntryRow(e: LiveLog.Entry, onClick: () -> Unit) {
    val c = MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.title.ifEmpty { tr(S.live_spoken) }, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(clock(e.at), fontSize = 12.5.sp, color = c.onSurfaceVariantSummary, modifier = Modifier.padding(start = 12.dp))
        }
        (e.fault ?: e.answer.takeIf { it != e.title })?.let {
            Text(it, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (e.fault != null) Palette.stopped else c.onSurfaceVariantSummary)
        }
    }
}

private fun clock(at: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date(at))
private fun day(at: Long) = java.text.SimpleDateFormat("MM-dd", java.util.Locale.ROOT).format(java.util.Date(at))
