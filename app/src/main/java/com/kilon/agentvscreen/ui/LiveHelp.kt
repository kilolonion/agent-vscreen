package com.kilon.agentvscreen.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.live.LiveAllowance
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveNet
import com.kilon.agentvscreen.live.LiveWay
import com.kilon.agentvscreen.tr
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal const val SHELL_PACKAGE = "com.android.shell"

/** Failures where the shell may have to be let into the user's VPN. */
private val BY_WAY_OF_THE_SHELL = setOf(LiveFault.Kind.EXIT, LiveFault.Kind.NETWORK)

/** What the user can do about [f], step by step; empty when trying again is all there is. */
internal fun stepsFor(f: LiveFault, vpn: LiveNet.Vpn, title: String, left: List<LiveAllowance>? = null): List<String> = when (f.kind) {
    LiveFault.Kind.EXIT, LiveFault.Kind.NETWORK -> listOfNotNull(
        tr(S.live_help_open_your_proxy).takeIf { vpn == LiveNet.Vpn.NONE },
        tr(S.live_help_pick_a_node),
        tr(S.live_help_let_shell_through, SHELL_PACKAGE).takeIf { vpn == LiveNet.Vpn.OUT },
    )
    LiveFault.Kind.MEDIA -> listOfNotNull(tr(S.live_help_turn_on_udp), tr(S.live_help_pick_a_udp_node))
    LiveFault.Kind.NO_ACCESS -> listOf(tr(S.live_help_which_plans, title), tr(S.live_help_or_another_account))
    LiveFault.Kind.BUSY_ACCOUNT -> left?.filter { it.left < 1 }?.takeIf { it.isNotEmpty() }?.map(::allowanceWord)
        ?: listOf(tr(S.live_help_end_it_elsewhere), tr(S.live_help_or_wait_for_the_limit))
    else -> emptyList()
}

/** A failure as something to act on: what happened, what to do, one button that does the next thing. */
@Composable
internal fun Trouble(f: LiveFault, vpn: LiveNet.Vpn, title: String, action: Pair<String, () -> Unit>?, left: List<LiveAllowance>? = null) {
    val host = LocalHost.current
    val c = MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Mark(StepState.BAD, null)
            Text(f.text, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = Palette.stopped, modifier = Modifier.weight(1f))
        }
        val steps = stepsFor(f, vpn, title, left)
        steps.forEachIndexed { i, s ->
            Row(Modifier.padding(start = 34.dp)) {
                Text("${i + 1}.", fontSize = 13.5.sp, lineHeight = 19.sp, color = c.onSurfaceVariantSummary, modifier = Modifier.alignByBaseline().padding(end = 6.dp))
                Text(s, fontSize = 13.5.sp, lineHeight = 19.sp, color = c.onSurface, modifier = Modifier.alignByBaseline())
            }
        }
        // For whoever helps the user: exact, and one tap to take along.
        f.detail?.takeIf { f.kind != LiveFault.Kind.SCREEN }?.let { d ->
            Text(d, fontSize = 11.5.sp, color = c.onSurfaceVariantSummary, modifier = Modifier.padding(start = 34.dp).clickable { host.copy(tr(S.live_help_error_code), d) })
        }
        val package_ = f.kind in BY_WAY_OF_THE_SHELL && vpn == LiveNet.Vpn.OUT
        if (action != null || package_) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
            if (package_) SoftButton(onClick = { host.copy(tr(S.connect_package_name), SHELL_PACKAGE) }, modifier = Modifier.weight(1f)) { Text(tr(S.live_help_copy_shell), color = c.primary, maxLines = 1) }
            action?.let { (label, act) -> PrimaryButton(onClick = act, modifier = Modifier.weight(1f)) { Text(label, color = c.onPrimary, maxLines = 1) } }
        }
    }
}

internal enum class StepState { TODO, BUSY, DONE, BAD }

/** One thing that has to be in place: its number until it is done. */
@Composable
internal fun StepRow(n: Int, label: String, state: StepState, value: String? = null, onClick: (() -> Unit)? = null) {
    val c = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Mark(state, n)
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = if (state == StepState.TODO) c.onSurfaceVariantSummary else c.onSurface, modifier = Modifier.padding(start = 12.dp).weight(1f))
        value?.let { Value(it, if (state == StepState.BAD) Palette.stopped else c.onSurfaceVariantActions) }
    }
}

@Composable
private fun Mark(state: StepState, n: Int?) {
    val c = MiuixTheme.colorScheme
    val tint = when (state) { StepState.DONE -> Palette.takeover; StepState.BAD -> Palette.stopped; else -> c.primary }
    Box(Modifier.size(24.dp).clip(CircleShape).background(if (state == StepState.TODO) c.secondaryContainer else tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        when (state) {
            StepState.TODO -> Text("$n", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariantSummary)
            StepState.BUSY -> if (shouldAnimateLook()) InfiniteProgressIndicator(color = tint, size = 14.dp) else Icon(Icons.Filled.MoreHoriz, null, tint = tint, modifier = Modifier.size(14.dp))
            StepState.DONE -> Icon(Icons.Filled.Check, null, tint = tint, modifier = Modifier.size(14.dp))
            StepState.BAD -> Icon(Icons.Filled.PriorityHigh, null, tint = tint, modifier = Modifier.size(14.dp))
        }
    }
}

/** One limit in words: what it covers, what is left, when it starts over. */
internal fun allowanceWord(a: LiveAllowance): String {
    val span = when {
        a.spanSec <= 0 -> null
        a.spanSec % 86_400 == 0L -> tr(S.live_span_days, a.spanSec / 86_400)
        a.spanSec % 3_600 == 0L -> tr(S.live_span_hours, a.spanSec / 3_600)
        else -> tr(S.live_span_minutes, a.spanSec / 60)
    }
    val left = tr(S.live_allowance_left, if (a.left > 0 && a.left < 1) "<1" else a.left.toInt().toString())
    val again = a.resetsAt?.let { tr(S.live_allowance_again, java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(it))) }
    return listOfNotNull(span, left, again).joinToString(" · ")
}

/** The network step in a word: how the vendor is reached. */
internal fun netWord(s: LiveNet.State): String? = when (s) {
    LiveNet.State.Unknown -> null
    LiveNet.State.Checking -> tr(S.public_access_checking)
    is LiveNet.State.Good -> tr(if (s.vpn == LiveNet.Vpn.IN || s.vpn == LiveNet.Vpn.OUT && s.way == LiveWay.SHELL) S.live_net_through_the_vpn else S.live_net_direct)
    is LiveNet.State.Bad -> tr(S.live_net_not_reached)
}
