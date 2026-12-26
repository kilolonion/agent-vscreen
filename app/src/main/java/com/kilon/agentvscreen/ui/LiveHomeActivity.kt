package com.kilon.agentvscreen.ui

import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.core.AppCatalog
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.host.quiet
import com.kilon.agentvscreen.live.Live
import com.kilon.agentvscreen.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The home of the background screen for a model that watches it live: the phone's apps with a search box. The phone's own
 * launcher cannot run there (it would come up on the user's screen instead), and without a home the model would be shut in
 * the first app. Only ever shown on a background screen.
 */
class LiveHomeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if ((display?.displayId ?: Display.DEFAULT_DISPLAY) == Display.DEFAULT_DISPLAY) { finishAndRemoveTask(); return }
        setContent { AvsTheme { key(visit) { LiveHome { Live.open(this, it) } } } }
    }

    /** Each visit starts with an empty box: the page is kept, what was typed in it is not. */
    private var visit by mutableIntStateOf(0)
    override fun onStop() { super.onStop(); visit++ }
}

@Composable
internal fun LiveHome(open: (String) -> Unit) {
    val own = LocalContext.current.packageName
    val apps by produceState(emptyList<AppCatalog.App>()) {
        value = withContext(Dispatchers.IO) { AppCatalog.launchable().filter { it.pkg != own && VScreenStore.ruleFor(it.pkg) != VScreenStore.Rule.BLOCK } }
    }
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()
    val shown = if (q.isEmpty()) apps else apps.filter { it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q) }
        .sortedBy { !it.label.lowercase().startsWith(q) }
    // A hand (or a model) that touches the box has to see that it did: the box lights up and offers a way back.
    var searching by remember { mutableStateOf(false) }
    val lit = searching || query.isNotEmpty()
    fun leave() { query = ""; searching = false }
    // Back leaves the search, never the home: under it there is nothing.
    BackHandler { leave() }
    val focus = remember { FocusRequester() }
    // Typing goes to the box from the start, touched or not.
    LaunchedEffect(lit) { quiet("live-home-focus") { focus.requestFocus() } }
    val c = MiuixTheme.colorScheme
    Column(Modifier.fillMaxSize().background(c.surface).systemBarsPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            AvsField(query, { query = it }, tr(if (lit) S.live_home_type else S.app_picker_search_name_or_package), Modifier.weight(1f).focusRequester(focus)
                .border(if (lit) 2.dp else 0.dp, if (lit) c.primary else Color.Transparent, RoundedCornerShape(14.dp))
                .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); searching = true } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), onSubmit = { shown.firstOrNull()?.takeIf { q.isNotEmpty() }?.let { open(it.pkg) } })
            if (lit) Text(tr(S.app_picker_cancel), fontSize = 16.sp, color = c.primary, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { leave() }.padding(horizontal = 14.dp, vertical = 10.dp))
        }
        if (q.isNotEmpty() && shown.isEmpty()) Text(tr(S.live_no_such_app, query.trim()), fontSize = 15.sp, color = c.onSurfaceVariantSummary, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp))
        LazyVerticalGrid(GridCells.Adaptive(76.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown, key = { it.pkg }) { a ->
                Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable { open(a.pkg) }.padding(vertical = 8.dp, horizontal = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val icon by produceState<ImageBitmap?>(null, a.pkg) { value = withContext(Dispatchers.IO) { AppCatalog.icon(a.pkg)?.asImageBitmap() } }
                    icon?.let { Image(it, null, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))) } ?: Spacer(Modifier.size(48.dp))
                    Text(a.label, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
