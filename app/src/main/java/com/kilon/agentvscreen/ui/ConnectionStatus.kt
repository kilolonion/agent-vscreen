package com.kilon.agentvscreen.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.api.Tokens
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.host.HostService
import com.kilon.agentvscreen.host.Privileged
import com.kilon.agentvscreen.host.Readiness
import com.kilon.agentvscreen.host.RootBackend
import com.kilon.agentvscreen.host.ServiceControl
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/*
 * 2.0.4-beta3 (rainbow: the six checks spread over the connect page and pushed the connected agents down). The connect
 * page shows one summary row and, only when something needs the user, the rows that do; every check, its state and
 * the manual verifications live on their own page behind that row.
 */

/** The connection checks, read off the main thread and refreshed when one of their sources changes. */
@Composable
internal fun rememberConnectionSteps(refresh: Int = 0): List<Readiness.Step>? {
    val ctx = LocalContext.current
    var steps by remember { mutableStateOf<List<Readiness.Step>?>(null) }
    val displayChanges = remember {
        BackgroundOperation.state.map { Triple(it.displayId, it.privilege, it.userStopped) }.distinctUntilChanged()
    }
    ObserveUiUpdates(ctx, refresh, sources = listOf(HostService.alive, ServiceControl.state,
        Privileged.snapshot, RootBackend.phaseFlow, displayChanges, Tokens.list, Readiness.pairingChanges)) {
        steps = withContext(Dispatchers.IO) { Readiness.connectionSteps(ctx) }
    }
    return steps
}

private fun levelColor(level: Readiness.Level, neutral: Color): Color = when (level) {
    Readiness.Level.OK -> Palette.takeover
    Readiness.Level.PROBLEM -> Palette.stopped
    Readiness.Level.WAITING -> Palette.standby
    Readiness.Level.IDLE -> neutral
}

/** Where a check's fix lives. Port settings open as a dialog on the page that asked, so that one is passed in. */
internal fun openNext(nav: Nav, next: Readiness.Next, editPort: () -> Unit) = when (next) {
    Readiness.Next.SERVICE -> nav.tab(0)
    Readiness.Next.THERMAL -> nav.go(Route.Thermal)
    Readiness.Next.PORT -> editPort()
    Readiness.Next.ADD_AGENT -> nav.go(Route.NewAgent)
    Readiness.Next.PAIRING -> nav.go(Route.Tokens)
    Readiness.Next.PRIVILEGE -> nav.go(Route.Setup)
}

/** The connect page's status card: one row, plus a row for each check that needs the user. */
@Composable
internal fun ConnectionSummary(steps: List<Readiness.Step>?, editPort: () -> Unit) {
    val nav = LocalNav.current
    val neutral = MiuixTheme.colorScheme.onSurfaceVariantActions
    Group {
        val (level, count) = steps?.let { Readiness.summary(it) } ?: (Readiness.Level.IDLE to 0)
        val value = when {
            steps == null -> tr(S.public_access_checking)
            level == Readiness.Level.PROBLEM -> tr(S.connection_status_problems, count)
            level == Readiness.Level.WAITING -> tr(S.connection_status_waiting)
            else -> tr(S.connection_status_ok)
        }
        ArrowPreference(title = tr(S.connection_status_title), endActions = { Value(value, levelColor(level, neutral)) },
            onClick = { nav.go(Route.ConnectionStatus) })
        steps.orEmpty().filter { it.level == Readiness.Level.PROBLEM }.forEach { step ->
            val next = step.next
            if (next == null) BasicComponent(title = tr(step.title), summary = tr(step.status))
            else ArrowPreference(title = tr(step.title), summary = tr(step.status),
                endActions = { Value(tr(next.label)) }, onClick = { openNext(nav, next, editPort) })
        }
    }
}

/** Every check with its state on the right, then the checks only a client can do. */
@Composable
fun ConnectionStatusPage() {
    val nav = LocalNav.current
    var refreshed by remember { mutableIntStateOf(0) }
    var editPort by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf<Int?>(null) }
    val steps = rememberConnectionSteps(refreshed)
    val neutral = MiuixTheme.colorScheme.onSurfaceVariantActions
    MiuixPage(tr(S.connection_status_title)) {
        HoldServiceWhileShown("status")
        Group {
            if (steps == null) BasicComponent(title = tr(S.public_access_checking))
            steps.orEmpty().forEach { step ->
                val next = step.next
                val status: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit =
                    { Value(tr(step.status), levelColor(step.level, neutral)) }
                if (next == null) BasicComponent(title = tr(step.title), endActions = status)
                else ArrowPreference(title = tr(step.title), endActions = status, onClick = { openNext(nav, next, { editPort = true }) })
            }
        }
        Group(tr(S.connection_status_verify)) {
            ArrowPreference(title = tr(S.connection_status_open_port_help), onClick = { help = S.connection_status_open_port_help })
            ArrowPreference(title = tr(S.connection_status_open_screen_help), onClick = { help = S.connection_status_open_screen_help })
        }
        Group {
            ArrowPreference(title = tr(S.connection_status_recheck), onClick = { refreshed++ })
        }
    }
    if (editPort) PortDialog(onDone = { editPort = false; refreshed++ })
    help?.let { key ->
        GlassDialog(
            onDismissRequest = { help = null },
            title = { DialogTitle(tr(key)) },
            text = { Text(tr(if (key == S.connection_status_open_port_help) S.connection_status_port_help else S.connection_status_screen_help)) },
            confirmButton = { LinkButton(onClick = { help = null }) { Text(tr(S.connect_done)) } },
            dismissButton = {},
        )
    }
}
