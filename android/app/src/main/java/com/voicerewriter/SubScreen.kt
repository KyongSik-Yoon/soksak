package com.voicerewriter

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * The frame of a screen opened from the Settings list that is its own activity (dictionary,
 * learned words, contacts, Compare, licences). These used to open as a bare title on a blank
 * page: no way back on screen, and nothing in common with the Settings pages one tap away.
 * Same dusk header as a Settings page — the whole title row goes back — over the page colour.
 */
@Composable
internal fun SubScreen(title: String, content: @Composable ColumnScope.() -> Unit) {
    val activity = LocalContext.current as? Activity
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        HeroHeader(title, onBack = { activity?.finish() })
        Column(
            Modifier.weight(1f).fillMaxWidth().navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}
