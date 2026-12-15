package com.voicerewriter

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 직전 받아쓰기에서 잘못 인식된 단어를 여러 개 골라 고친 뒤 한꺼번에 단어장에 학습하는 화면.
 * 저장 시 [LastDictation.setFixed]에도 반영해 다시 열어도 수정된 문장이 유지되며,
 * 버블 되돌리기(Undo)가 사용하는 원본 삽입 텍스트([LastDictation.get])는 그대로 보존한다.
 */
class FixDictationActivity : ComponentActivity() {

    private var text by mutableStateOf("")
    private var sessionKey by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        // The panel sits at the top, under the status bar, and the XML theme leaves the bar's
        // icons white: on the light panel the clock and battery vanished. The status bar follows
        // the theme; the navigation bar stays light, it lies over the dimmed app behind.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val repo = VocabRepository(applicationContext)
        text = LastDictation.getForFix(applicationContext)
        setContent {
            com.voicerewriter.ui.SoksakTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    key(sessionKey) { FixScreen(repo, text) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 닫지 않고 백그라운드로 보낸 뒤 다시 열렸을 때 최신 받아쓰기 문장과 깨끗한 편집 상태로 갱신한다.
        text = LastDictation.getForFix(applicationContext)
        sessionKey++
    }

    /** 메인 앱 태스크와 분리된 플로팅 창이므로 종료 시 태스크 자체도 함께 정리한다. */
    private fun closeSheet() {
        finishAndRemoveTask()
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun FixScreen(repo: VocabRepository, text: String) {
        val scope = rememberCoroutineScope()
        var editing by remember { mutableStateOf<String?>(null) }
        var correction by remember { mutableStateOf("") }
        var pendingFixes by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        var saving by remember { mutableStateOf(false) }
        val words = remember(text) { LastDictation.extractWords(text).distinct() }

        fun applyCurrentEdit(wrong: String) {
            val fixed = correction.trim()
            pendingFixes = if (fixed.isEmpty() || fixed.equals(wrong, ignoreCase = true)) {
                pendingFixes - wrong
            } else {
                pendingFixes + (wrong to fixed)
            }
            editing = null
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(tr("Fix a word"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (words.isEmpty()) {
                Text(tr("No recent dictation to fix."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { closeSheet() }) { Text(tr("Close")) }
                return@Column
            }
            Text(
                tr("Tap each wrong word to edit it, then tap Save to remember them for next time."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                words.forEach { w ->
                    val fixed = pendingFixes[w]
                    val edited = fixed != null
                    AssistChip(
                        onClick = {
                            editing = w
                            correction = fixed ?: w
                        },
                        label = { Text(if (edited) "$w → $fixed" else w) },
                        colors = if (edited) {
                            AssistChipDefaults.assistChipColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        } else {
                            AssistChipDefaults.assistChipColors()
                        },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End),
            ) {
                if (pendingFixes.isEmpty()) {
                    TextButton(onClick = { closeSheet() }) { Text(tr("Close")) }
                } else {
                    TextButton(enabled = !saving, onClick = { closeSheet() }) { Text(tr("Cancel")) }
                    Button(
                        enabled = !saving,
                        onClick = {
                            val pairs = pendingFixes.entries.map { it.key to it.value }
                            if (pairs.isEmpty()) {
                                closeSheet()
                                return@Button
                            }
                            saving = true
                            scope.launch {
                                try {
                                    repo.learnAliases(pairs)
                                    val updated = LastDictation.applyWordCorrections(text, pendingFixes)
                                    LastDictation.setFixed(applicationContext, updated)
                                    val msg = if (pairs.size == 1) {
                                        trf("Learned: %s → %s", pairs[0].first, pairs[0].second)
                                    } else {
                                        trf("Learned %s words", pairs.size)
                                    }
                                    Toast.makeText(this@FixDictationActivity, msg, Toast.LENGTH_SHORT).show()
                                    closeSheet()
                                } finally {
                                    saving = false
                                }
                            }
                        },
                    ) {
                        Text(trf("Save (%s)", pendingFixes.size))
                    }
                }
            }
        }

        val wrong = editing
        if (wrong != null) {
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text(trf("Correct \"%s\"", wrong)) },
                text = {
                    OutlinedTextField(
                        value = correction,
                        onValueChange = { correction = it },
                        label = { Text(tr("Correct spelling")) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { applyCurrentEdit(wrong) }),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { applyCurrentEdit(wrong) }) { Text(tr("Apply")) }
                },
                dismissButton = {
                    TextButton(onClick = { editing = null }) { Text(tr("Cancel")) }
                },
            )
        }
    }
}
