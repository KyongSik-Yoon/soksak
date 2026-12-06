package com.voicerewriter

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.voicerewriter.textproc.VocabEntry
import kotlinx.coroutines.launch

/**
 * Reviews words Soksak auto-learned from inline edits ([VocabRepository.learnFromEdit])
 * and lets the user undo any one. This is the guard against the learn loop mis-aligning an
 * edit and storing a bad alias (e.g. an ordinary word snapped to a name). Manual and
 * contact entries are not shown here — only the auto-learned aliases.
 */
class LearnedVocabActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // dark status/nav bar icons in the light theme (the XML theme leaves them white)
        super.onCreate(savedInstanceState)
        val repo = VocabRepository(applicationContext)
        setContent {
            com.voicerewriter.ui.SoksakTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LearnedScreen(repo)
                }
            }
        }
    }

    /** Aliases on [e] that were auto-learned. Legacy entries (created as source "learned"
     *  before per-alias tracking) fall back to treating all their aliases as learned. */
    private fun learnedAliasesOf(e: VocabEntry): List<String> =
        (e.learnedAliases + if (e.source == "learned") e.aliases else emptyList())
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    @Composable
    private fun LearnedScreen(repo: VocabRepository) {
        val scope = rememberCoroutineScope()
        val entries = remember { mutableStateListOf<VocabEntry>() }

        suspend fun reload() { entries.clear(); entries.addAll(repo.get()) }
        LaunchedEffect(Unit) { reload() }

        fun undo(entry: VocabEntry, alias: String) {
            val i = entries.indexOf(entry)
            if (i < 0) return
            val newAliases = entry.aliases.filterNot { it.equals(alias, ignoreCase = true) }
            val newLearned = entry.learnedAliases.filterNot { it.equals(alias, ignoreCase = true) }
            // If a purely-learned entry loses its last alias, it has nothing left to match — drop it.
            if (entry.source == "learned" && !entry.isSnippet && newAliases.isEmpty()) {
                entries.removeAt(i)
            } else {
                entries[i] = entry.copy(aliases = newAliases, learnedAliases = newLearned)
            }
            scope.launch { repo.save(entries.toList()) }
        }

        val rows by remember(entries) {
            derivedStateOf { entries.flatMap { e -> learnedAliasesOf(e).map { e to it } } }
        }

        // systemBarsPadding() matches the other list screens (VocabActivity, StyleMemoryActivity):
        // edge-to-edge is enforced with no opt-out from targetSdk 36, so the title would otherwise
        // sit under the status bar and the last row under the nav bar.
        Column(modifier = Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr("Learned words"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                tr("When you fix a name while reviewing dictation, Soksak remembers it so it's right next time. Tap ✕ to undo anything it learned by mistake."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Divider()

            if (rows.isEmpty()) {
                Text(tr("No auto-learned words yet."), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(rows, key = { (e, alias) -> e.canonical + "\u0000" + alias }) { (e, alias) ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("$alias  →  ${e.canonical}", style = MaterialTheme.typography.bodyLarge)
                                Text(trf("heard \"%s\", inserts \"%s\"", alias, e.canonical),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { undo(e, alias) }) {
                                Icon(Icons.Default.Close, contentDescription = tr("Undo"), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
