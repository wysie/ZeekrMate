package com.openzeekr.app.ui

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openzeekr.app.R
import io.aawireless.wirelessaamanipulator.helpers.ssl.ProjectionPeerStore

@Composable
internal fun ProjectionCertificates() {
    val context = LocalContext.current
    val store = remember(context) { ProjectionPeerStore(context) }
    var entries by remember(store) { mutableStateOf(store.preferences.all) }
    DisposableEffect(store) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ -> entries = prefs.all }
        store.preferences.registerOnSharedPreferenceChangeListener(listener)
        entries = store.preferences.all
        onDispose { store.preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    for (key in entries.keys.map { it.substringAfter('/') }.distinct().sorted()) {
        val trusted = entries["trusted/$key"] as? String
        val seen = entries["seen/$key"] as? String
        val displayed = seen ?: trusted ?: continue
        val channel = if (key.substringAfter('/') == ProjectionPeerStore.Channel.WIRELESS_SETUP.name)
            R.string.aa_peer_setup else R.string.aa_peer_projection
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(channel, key.substringBefore('/')), style = MaterialTheme.typography.titleMedium)
            val explanation = when {
                seen == null -> R.string.aa_peer_saved
                trusted != null -> R.string.aa_peer_changed
                else -> R.string.aa_peer_review
            }
            Text(stringResource(explanation), style = MaterialTheme.typography.bodyMedium)
            SelectionContainer {
                Text(displayed.chunked(2).joinToString(":").uppercase(), style = MaterialTheme.typography.bodySmall)
            }
            if (trusted != null) {
                TextButton(onClick = { store.forget(key, trusted) }) { Text(stringResource(R.string.aa_peer_forget)) }
            } else if (seen != null) {
                TextButton(onClick = { store.approve(key, seen) }) { Text(stringResource(R.string.aa_peer_approve)) }
            }
        }
    }
}
