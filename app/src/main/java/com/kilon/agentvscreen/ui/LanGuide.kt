package com.kilon.agentvscreen.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.api.ApiConfig
import com.kilon.agentvscreen.core.Net
import com.kilon.agentvscreen.host.Tailnet
import com.kilon.agentvscreen.host.label
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.delay

private const val GIT_URL = "https://git-scm.com/downloads/win"

/** How to connect over the local network, step by step, for someone who has not done it before. */
@Composable
internal fun LanGuidePage() = MiuixPage(title = tr(S.public_guide_setup_guide), subtitle = Net.LAN.label) {
    val nav = LocalNav.current
    val open = openUrl()
    var nets by remember { mutableStateOf(ApiConfig.nets) }
    LaunchedEffect(Unit) { while (true) { nets = ApiConfig.nets; delay(1_000) } }
    val ways = rememberRemoteWays(Tailnet.Mode.OFF, nets).filter { it.net == Net.LAN }
    Group(tr(S.public_guide_steps)) {
        Step(1, tr(S.guide_lan_same), tr(S.guide_lan_same_body))
        Step(2, tr(S.connect_allow_connections), tr(S.guide_allow_body))
        Step(3, tr(S.guide_lan_check), tr(S.guide_lan_check_body) + ways.joinToString("") { "\n" + it.name.substringAfter(" · ") + "  " + it.base.removePrefix("http://").substringBefore(':') },
            code = ways.firstOrNull()?.let { it.base + "/v2/ping" }, codeLabel = tr(S.connect_address))
        Step(4, tr(S.guide_connect_agent), tr(S.guide_connect_agent_body, Net.LAN.label),
            buttons = listOf(Btn(tr(S.connect_connect_a_new_agent)) { nav.go(Route.NewAgent) }, Btn("Git for Windows") { open(GIT_URL) }))
    }
    Group(tr(S.public_guide_common_problems)) {
        Problem(tr(S.guide_lan_p_open), tr(S.guide_lan_p_open_fix))
        Problem(tr(S.guide_lan_p_moved), tr(S.guide_lan_p_moved_fix))
        Problem(tr(S.guide_lan_p_mcp), tr(S.guide_lan_p_mcp_fix))
    }
}
