package com.felishash.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.felishash.app.engine.CrackedEntry
import com.felishash.app.engine.FelisHashViewModel
import com.felishash.app.ui.theme.FelisColors

@Composable
fun ResultsScreen(
    vm: FelisHashViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val crackedThisRunRaw by vm.crackedThisRun.collectAsState()
    val potfileEntriesRaw by vm.potfileEntries.collectAsState()

    // Deduplicate before touching LazyColumn: duplicate entries in the
    // potfile (hashcat + app both appending, or a session that finished
    // naturally) used to crash Compose with "Key was already used".
    val crackedThisRun = crackedThisRunRaw.distinctBy { "${it.hash}:${it.plaintext}" }
    val potfileEntries = potfileEntriesRaw.distinctBy { "${it.hash}:${it.plaintext}" }

    val copyText: (String, String) -> Unit = { label, value ->
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
    }

    val allToExport = (crackedThisRun + potfileEntries)
        .distinctBy { "${it.hash}:${it.plaintext}" }
    val activeKeys = crackedThisRun.map { "${it.hash}:${it.plaintext}" }.toSet()
    val historyOnly = potfileEntries.filterNot { activeKeys.contains("${it.hash}:${it.plaintext}") }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = FelisColors.SlateCard),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = CircleShape,
                            color = FelisColors.CrackEmeraldBg,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LockOpen,
                                contentDescription = null,
                                tint = FelisColors.CrackEmerald,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Cracked Vault",
                                style = MaterialTheme.typography.headlineMedium,
                                color = FelisColors.TextPrimary
                            )
                            Text(
                                text = "${crackedThisRun.size} active session • ${potfileEntries.size} saved in potfile",
                                style = MaterialTheme.typography.bodyMedium,
                                color = FelisColors.TextSecondary
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            enabled = allToExport.isNotEmpty(),
                            onClick = {
                                val text = allToExport.joinToString("\n") { "${it.hash}:${it.plaintext}" }
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, text)
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "Export FelisHash Potfile"))
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export All")
                        }
                        FilledTonalButton(
                            enabled = potfileEntries.isNotEmpty(),
                            onClick = { vm.clearPotfile() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Clear Potfile")
                        }
                    }
                }
            }
        }

        if (crackedThisRun.isNotEmpty()) {
            item {
                Text(
                    text = "THIS SESSION",
                    style = MaterialTheme.typography.labelLarge,
                    color = FelisColors.CrackEmerald,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            items(crackedThisRun, key = { "cur_${it.hash}_${it.plaintext}" }) { entry ->
                CrackedEntryCard(entry = entry, highlight = true, onCopy = copyText)
            }
        }

        if (historyOnly.isNotEmpty()) {
            item {
                Text(
                    text = "POTFILE HISTORY",
                    style = MaterialTheme.typography.labelLarge,
                    color = FelisColors.LynxGold,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            items(historyOnly, key = { "pot_${it.hash}_${it.plaintext}" }) { entry ->
                CrackedEntryCard(entry = entry, highlight = false, onCopy = copyText)
            }
        } else if (crackedThisRun.isEmpty()) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = FelisColors.ObsidianElevated,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = FelisColors.TextMuted,
                            modifier = Modifier.size(38.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "No recovered plaintexts yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = FelisColors.TextPrimary
                        )
                        Text(
                            text = "Launch an attack from the Forge tab with the built-in MD5 sample and starter wordlist to verify live OpenCL recovery.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = FelisColors.TextSecondary,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CrackedEntryCard(
    entry: CrackedEntry,
    highlight: Boolean,
    onCopy: (String, String) -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (highlight) FelisColors.CrackEmeraldBg.copy(alpha = 0.72f) else FelisColors.SlateCard
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.plaintext,
                    style = MaterialTheme.typography.titleLarge,
                    color = FelisColors.CrackEmerald,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = entry.hash,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = FelisColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = { onCopy("Plaintext", entry.plaintext) }) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy plaintext", tint = FelisColors.LynxGold)
            }
        }
    }
}
