package com.voicerewriter

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.voicerewriter.textproc.VocabEntry
import kotlinx.coroutines.launch

/**
 * Manages the personal vocabulary: names/terms the recognizer mishears, plus their
 * known mishearings (aliases). [VocabCorrector] snaps near-misses back to these
 * after transcription. Edits persist immediately via [VocabRepository].
 */
class VocabActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // dark status/nav bar icons in the light theme (the XML theme leaves them white)
        super.onCreate(savedInstanceState)
        val repo = VocabRepository(applicationContext)
        setContent {
            com.voicerewriter.ui.SoksakTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    VocabScreen(repo)
                }
            }
        }
    }

    @Composable
    private fun VocabScreen(repo: VocabRepository) {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val entries = remember { mutableStateListOf<VocabEntry>() }
        var searchQuery by remember { mutableStateOf("") }
        var canonical by remember { mutableStateOf("") }
        var aliases by remember { mutableStateOf("") }
        var expansion by remember { mutableStateOf("") }
        var editingEntry by remember { mutableStateOf<VocabEntry?>(null) }

        suspend fun reload() { entries.clear(); entries.addAll(repo.get()) }
        LaunchedEffect(Unit) { reload() }
        fun persist() = scope.launch { repo.save(entries.toList()) }

        // Reload after the contacts-import screen adds entries.
        val importLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { scope.launch { reload() } }

        editingEntry?.let { target ->
            var editCanonical by remember(target) { mutableStateOf(target.canonical) }
            var editAliases by remember(target) { mutableStateOf(target.aliases.joinToString(", ")) }
            var editExpansion by remember(target) { mutableStateOf(target.expansion.orEmpty()) }
            AlertDialog(
                onDismissRequest = { editingEntry = null },
                title = { Text(tr("Edit word")) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = editCanonical,
                            onValueChange = { editCanonical = it },
                            label = { Text(tr("Word, or phrase to expand")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = editAliases,
                            onValueChange = { editAliases = it },
                            label = { Text(tr("Aliases (optional, comma-separated)")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = editExpansion,
                            onValueChange = { editExpansion = it },
                            label = { Text(tr("Expands to (optional snippet, e.g. an email)")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = editCanonical.isNotBlank(),
                        onClick = {
                            val canon = editCanonical.trim()
                            val parsedAliases = editAliases.split(",")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .fold(mutableListOf<String>()) { acc, alias ->
                                    if (acc.none { it.equals(alias, ignoreCase = true) }) acc.add(alias)
                                    acc
                                }
                            val exp = editExpansion.trim().ifEmpty { null }
                            val idx = entries.indexOf(target)
                            if (idx >= 0) {
                                val dupIdx = entries.indexOfFirst {
                                    it !== target && it.canonical.equals(canon, ignoreCase = true)
                                }
                                if (dupIdx >= 0) {
                                    val other = entries[dupIdx]
                                    val mergedAliases = (other.aliases + parsedAliases).fold(mutableListOf<String>()) { acc, alias ->
                                        if (acc.none { it.equals(alias, ignoreCase = true) }) acc.add(alias)
                                        acc
                                    }
                                    entries[dupIdx] = other.copy(
                                        canonical = canon,
                                        aliases = mergedAliases,
                                        expansion = exp ?: other.expansion,
                                    )
                                    entries.removeAt(idx)
                                } else {
                                    entries[idx] = target.copy(
                                        canonical = canon,
                                        aliases = parsedAliases,
                                        expansion = exp,
                                        learnedAliases = target.learnedAliases.filter { la ->
                                            parsedAliases.any { it.equals(la, ignoreCase = true) }
                                        },
                                    )
                                }
                                persist()
                            }
                            editingEntry = null
                        },
                    ) { Text(tr("Save")) }
                },
                dismissButton = {
                    TextButton(onClick = { editingEntry = null }) { Text(tr("Cancel")) }
                },
            )
        }

        val query = searchQuery.trim().lowercase()
        val filtered by remember(entries, query) {
            derivedStateOf {
                if (query.isEmpty()) entries.toList() else entries.filter { e ->
                    e.canonical.lowercase().contains(query) ||
                        e.aliases.any { it.lowercase().contains(query) } ||
                        (e.expansion?.lowercase()?.contains(query) == true)
                }
            }
        }

        Column(modifier = Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr("Personal dictionary"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                tr("Names and terms the recognizer gets wrong. We snap near-misses back to the correct spelling after you speak, fully on-device. Add known mishearings as aliases (comma-separated) for the tricky ones."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text(tr("Search dictionary…")) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = tr("Clear"))
                        }
                    }
                } else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = canonical, onValueChange = { canonical = it },
                label = { Text(tr("Word, or phrase to expand")) },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = aliases, onValueChange = { aliases = it },
                label = { Text(tr("Aliases (optional, comma-separated)")) },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = expansion, onValueChange = { expansion = it },
                    label = { Text(tr("Expands to (optional snippet, e.g. an email)")) },
                    singleLine = true, modifier = Modifier.weight(1f),
                )
                IconButton(
                    enabled = canonical.isNotBlank(),
                    onClick = {
                        val canon = canonical.trim()
                        val newAliases = aliases.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        val exp = expansion.trim().ifEmpty { null }
                        // 동일 대표어(대소문자 무시)가 이미 있으면 중복 행 대신 별칭/스니펫을 병합한다.
                        val existingIdx = entries.indexOfFirst { it.canonical.equals(canon, ignoreCase = true) }
                        if (existingIdx >= 0) {
                            val existing = entries[existingIdx]
                            val mergedAliases = (existing.aliases + newAliases).fold(mutableListOf<String>()) { acc, alias ->
                                if (acc.none { it.equals(alias, ignoreCase = true) }) acc.add(alias)
                                acc
                            }
                            entries[existingIdx] = existing.copy(
                                canonical = canon,
                                aliases = mergedAliases,
                                expansion = exp ?: existing.expansion,
                            )
                        } else {
                            val dedupAliases = newAliases.fold(mutableListOf<String>()) { acc, alias ->
                                if (acc.none { it.equals(alias, ignoreCase = true) }) acc.add(alias)
                                acc
                            }
                            entries.add(0, VocabEntry(canon, dedupAliases, exp))
                        }
                        canonical = ""; aliases = ""; expansion = ""
                        persist()
                    },
                ) { Icon(Icons.Default.Add, contentDescription = tr("Add")) }
            }

            TextButton(onClick = {
                importLauncher.launch(android.content.Intent(context, ContactsImportActivity::class.java))
            }) { Text(tr("Import from contacts")) }

            Divider()

            when {
                entries.isEmpty() -> {
                    Text(
                        tr("No words yet."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                filtered.isEmpty() -> {
                    Text(
                        tr("No matching words."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        itemsIndexed(
                            filtered,
                            key = { index, e -> "$index:${e.canonical.lowercase()}:${e.expansion.orEmpty()}" },
                        ) { _, e ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { editingEntry = e }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        if (e.isSnippet) "${e.canonical}  ⇒  ${e.expansion}" else e.canonical,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    if (e.aliases.isNotEmpty()) Text(
                                        "↳ ${e.aliases.joinToString(", ")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { entries.remove(e); persist() }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = tr("Delete"),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
