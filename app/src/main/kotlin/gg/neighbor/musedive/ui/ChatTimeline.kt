package gg.neighbor.musedive.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import gg.neighbor.musedive.ChatLine
import gg.neighbor.musedive.R
import gg.neighbor.musedive.ui.theme.*
import java.util.Date

@Composable
internal fun ClearChat(onClear: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.chat_clear)) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.chat_clear_title)) },
        text = { Text(stringResource(R.string.chat_retention)) },
        confirmButton = { TextButton(onClick = { confirm = false; onClear() }) {
            Text(stringResource(R.string.chat_clear), color = MaterialTheme.colorScheme.error)
        } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) } })
}

@Composable
internal fun ChatTimeline(lines: List<ChatLine>, name: String, limit: Dp, modifier: Modifier) {
    val palette = LocalPalette.current
    val state = rememberLazyListState()
    val context = LocalContext.current
    val time = remember(context) { DateFormat.getTimeFormat(context) }
    val latest = lines.lastOrNull()
    LaunchedEffect(latest?.id) {
        if (latest?.mine == true || state.firstVisibleItemIndex <= 1) state.animateScrollToItem(0)
    }
    LazyColumn(modifier, state = state, reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
        contentPadding = PaddingValues(vertical = 10.dp)) {
        items(lines.size, key = { lines[lines.lastIndex - it].id }) { position ->
            val index = lines.lastIndex - position
            val line = lines[index]
            val prev = lines.getOrNull(index - 1)
            val gap = prev == null || line.at - prev.at >= 5 * 60_000
            val mine = line.mine
            Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                if (gap && line.at > 0) Text(time.format(Date(line.at)),
                    Modifier.align(Alignment.CenterHorizontally).padding(vertical = 6.dp),
                    style = MuseType.small, color = palette.ink2)
                if (line.notice) {
                    Text(line.text, Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 4.dp),
                        style = MuseType.note, color = palette.ink2)
                } else {
                    if (!mine && (gap || prev?.mine == true || prev?.notice == true))
                        Text(name, Modifier.padding(start = 12.dp, bottom = 4.dp), style = MuseType.small, color = palette.ink2)
                    Text(line.text, Modifier.widthIn(max = limit)
                        .background(if (mine) palette.ink else palette.surface,
                            RoundedCornerShape(20.dp, 20.dp, if (mine) 5.dp else 20.dp, if (mine) 20.dp else 5.dp))
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                        style = MuseType.body, color = if (mine) palette.paper else palette.ink)
                }
            }
        }
    }
}
