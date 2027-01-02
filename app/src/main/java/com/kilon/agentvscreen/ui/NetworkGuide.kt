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
import com.kilon.agentvscreen.core.Nets
import com.kilon.agentvscreen.host.Tailnet
import com.kilon.agentvscreen.host.label
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.delay

/** How to connect over the local network or EasyTier, step by step, for someone who has not done it before. [besideVpn]: opened for that step. */
@Composable
internal fun NetworkGuidePage(key: String, besideVpn: Boolean) {
    val lan = key == Network.LAN.key
    MiuixPage(title = tr(S.public_guide_setup_guide), subtitle = (if (lan) Net.LAN else Net.EASYTIER).label) { if (lan) LanGuide() else EasyTierGuide(besideVpn) }
}

private const val GIT_URL = "https://git-scm.com/downloads/win"
private const val EASYTIER_URL = "https://easytier.cn/guide/download.html"
private const val EASYTIER_NODE_URL = "https://easytier.cn/guide/network/host-public-server.html"

@Composable
private fun AgentStep(n: Int, net: Net) {
    val nav = LocalNav.current
    val open = openUrl()
    Step(n, tr(S.guide_connect_agent), tr(S.guide_connect_agent_body, net.label),
        buttons = listOf(Btn(tr(S.connect_connect_a_new_agent)) { nav.go(Route.NewAgent) }, Btn("Git for Windows") { open(GIT_URL) }))
}

@Composable
private fun LanGuide() {
    var nets by remember { mutableStateOf(ApiConfig.nets) }
    LaunchedEffect(Unit) { while (true) { nets = ApiConfig.nets; delay(1_000) } }
    val ways = rememberRemoteWays(Tailnet.Mode.OFF, nets).filter { it.net == Net.LAN }
    Group(tr(S.public_guide_steps)) {
        Step(1, tr(S.guide_lan_same), tr(S.guide_lan_same_body))
        Step(2, tr(S.connect_allow_connections), tr(S.guide_allow_body))
        Step(3, tr(S.guide_lan_check), tr(S.guide_lan_check_body) + ways.joinToString("") { "\n" + it.name.substringAfter(" · ") + "  " + it.base.removePrefix("http://").substringBefore(':') },
            code = ways.firstOrNull()?.let { it.base + "/v2/ping" }, codeLabel = tr(S.connect_address))
        AgentStep(4, Net.LAN)
    }
    Group(tr(S.public_guide_common_problems)) {
        Problem(tr(S.guide_lan_p_open), tr(S.guide_lan_p_open_fix))
        Problem(tr(S.guide_lan_p_moved), tr(S.guide_lan_p_moved_fix))
        Problem(tr(S.guide_lan_p_mcp), tr(S.guide_lan_p_mcp_fix))
    }
}

@Composable
private fun EasyTierGuide(besideVpn: Boolean) {
    val nav = LocalNav.current
    val open = openUrl()
    var ip by remember { mutableStateOf(ApiConfig.easytierIp) }
    Footnote(tr(S.guide_et_who))
    Group(tr(S.public_guide_steps)) {
        Step(1, tr(S.guide_et_install), tr(S.guide_et_install_body), buttons = listOf(Btn(tr(S.guide_open_download)) { open(EASYTIER_URL) }))
        Step(2, tr(S.guide_et_node), tr(S.guide_et_node_body), buttons = listOf(Btn(tr(S.guide_et_node_how)) { open(EASYTIER_NODE_URL) },
            Btn(tr(S.connect_built_in_tailscale)) { nav.go(Route.Networks(Network.TAILSCALE.key)) }))
        Step(3, tr(S.guide_et_phone), tr(S.guide_et_phone_body))
        Step(4, tr(S.connect_easytier_beside_a_vpn), listOf(S.guide_et_optional, S.connect_easytier_step_no_tun, S.connect_easytier_step_exclude, S.connect_easytier_step_ip, S.connect_easytier_beside_a_vpn_note).map { tr(it) }.joinToString("\n\n"),
            field = {
                GuideField("10.126.126.2", ip) { text ->
                    val given = Nets.privateIp(text)
                    if (given == null) tr(S.connect_easytier_ip_problem) else { ApiConfig.easytierIp = given; ip = given; null }
                }
            }, opened = besideVpn)
        Step(5, tr(S.guide_et_computer), tr(S.guide_et_computer_body))
        Step(6, tr(S.connect_allow_connections), tr(S.guide_allow_body))
        AgentStep(7, Net.EASYTIER)
    }
    Group(tr(S.public_guide_common_problems)) {
        Problem(tr(S.guide_et_p_apart), tr(S.guide_et_p_apart_fix))
        Problem(tr(S.guide_et_p_proxy), tr(S.guide_et_p_proxy_fix))
    }
    Footnote(tr(S.guide_et_names))
}
