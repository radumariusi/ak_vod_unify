package ro.ak.vodunify.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.prefs.HomeRowPrefItem
import ro.ak.vodunify.core.prefs.HomeRowsConfig
import ro.ak.vodunify.core.prefs.labelForGroup
import ro.ak.vodunify.core.prefs.resolvedOrder
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.IconButton
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.ignoreHeldOk
import ro.ak.vodunify.ui.theme.GlassIdle
import ro.ak.vodunify.ui.theme.RowShape

internal fun buildHomeRowPrefItems(
    config: HomeRowsConfig,
    installedServices: List<StreamingService>,
): List<HomeRowPrefItem> {
    val installedGroupIds = installedServices.mapTo(HashSet()) { HomeRowsConfig.serviceGroupId(it.id) }
    val servicesById = installedServices.associate { it.id to it.displayName }
    return config.resolvedOrder(installedServices)
        .filter { id -> !id.startsWith("service_") || id in installedGroupIds }
        .map { id ->
            HomeRowPrefItem(
                id = id,
                label = config.labelForGroup(id, servicesById),
                visible = id !in config.hidden,
            )
        }
}

@Composable
fun HomeRowsDialog(
    config: HomeRowsConfig,
    installedServices: List<StreamingService>,
    onToggle: (groupId: String, visible: Boolean) -> Unit,
    onMove: (groupId: String, delta: Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val items = remember(config, installedServices) { buildHomeRowPrefItems(config, installedServices) }
    val closeFocus = remember { FocusRequester() }
    val toggleFocuses = remember { mutableStateMapOf<String, FocusRequester>() }
    val upFocuses = remember { mutableStateMapOf<String, FocusRequester>() }
    val downFocuses = remember { mutableStateMapOf<String, FocusRequester>() }
    var pendingFocus by remember { mutableStateOf<Pair<String, String>?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) {
            val firstId = items.firstOrNull()?.id
            val requester = firstId?.let { toggleFocuses[it] } ?: closeFocus
            runCatching { requester.requestFocus() }
        }
        LaunchedEffect(items, pendingFocus) {
            val target = pendingFocus ?: return@LaunchedEffect
            val requester = when (target.second) {
                "up" -> upFocuses[target.first]
                "down" -> downFocuses[target.first]
                else -> toggleFocuses[target.first]
            }
            if (requester != null) {
                runCatching { requester.requestFocus() }
                pendingFocus = null
            }
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().ignoreHeldOk(),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Personalizează rândurile de pe Acasă",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Pornește sau oprește rânduri și schimbă ordinea în care apar pe ecranul principal.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyColumn(
                    modifier = Modifier.heightIn(max = 400.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                        val toggleReq = remember(item.id) { toggleFocuses.getOrPut(item.id) { FocusRequester() } }
                        val upReq = remember(item.id) { upFocuses.getOrPut(item.id) { FocusRequester() } }
                        val downReq = remember(item.id) { downFocuses.getOrPut(item.id) { FocusRequester() } }
                        Surface(
                            shape = RowShape,
                            color = GlassIdle,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(
                                    onClick = { onToggle(item.id, !item.visible) },
                                    active = item.visible,
                                    compact = true,
                                    modifier = Modifier.focusRequester(toggleReq),
                                ) {
                                    Text(if (item.visible) "Pornit" else "Oprit")
                                }
                                IconButton(
                                    onClick = {
                                        if (index == 1) {
                                            pendingFocus = item.id to if (items.size > 1) "down" else "toggle"
                                        }
                                        onMove(item.id, -1)
                                    },
                                    enabled = index > 0,
                                    compact = true,
                                    modifier = Modifier.focusRequester(upReq),
                                ) {
                                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Mută sus")
                                }
                                IconButton(
                                    onClick = {
                                        if (index == items.lastIndex - 1) {
                                            pendingFocus = item.id to if (items.size > 1) "up" else "toggle"
                                        }
                                        onMove(item.id, 1)
                                    },
                                    enabled = index < items.lastIndex,
                                    compact = true,
                                    modifier = Modifier.focusRequester(downReq),
                                ) {
                                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Mută jos")
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onReset) { Text("Resetează ordinea") }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.focusRequester(closeFocus),
                    ) {
                        Text("Închide")
                    }
                }
            }
        }
    }
}
