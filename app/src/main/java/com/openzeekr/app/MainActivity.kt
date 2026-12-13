package com.openzeekr.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.openzeekr.app.ui.AppRoot
import com.openzeekr.app.ui.theme.Brand
import com.openzeekr.app.ui.theme.OpenZeekrTheme

internal data class WidgetSheetRequest(val selection: String, val name: String)

class MainActivity : ComponentActivity() {
    private var findCarSelection by mutableStateOf<String?>(null)

    private var widgetSheet by mutableStateOf<WidgetSheetRequest?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveWidgetIntent(intent)
    }

    private fun receiveWidgetIntent(intent: Intent) {
        findCarSelection = intent.getStringExtra(EXTRA_FIND_CAR_SELECTION)
        intent.removeExtra(EXTRA_FIND_CAR_SELECTION)
        val key = intent.getStringExtra(EXTRA_SHORTCUT_SELECTION)
        val name = intent.getStringExtra(EXTRA_SHORTCUT_NAME)
        widgetSheet = if (key != null && name != null) WidgetSheetRequest(key, name) else null
        intent.removeExtra(EXTRA_SHORTCUT_NAME)
        intent.removeExtra(EXTRA_SHORTCUT_SELECTION)
        setIntent(intent)
    }

    companion object {
        internal const val EXTRA_SHORTCUT_SELECTION = "com.openzeekr.app.SHORTCUT_SELECTION"
        internal const val EXTRA_SHORTCUT_NAME = "com.openzeekr.app.SHORTCUT_NAME"
        internal const val EXTRA_FIND_CAR_SELECTION = "com.openzeekr.app.FIND_CAR_SELECTION"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        receiveWidgetIntent(intent)
        val deps = (application as App).deps
        setContent {
            val cfg by deps.config.config.collectAsState()
            OpenZeekrTheme(cfg.theme) {
                val recovery = com.openzeekr.app.config.SecurePreferences
                var showRecovery by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(recovery.needsNotice(this)) }
                if (showRecovery) {
                    val dismiss = { recovery.acknowledge(this); showRecovery = false }
                    androidx.compose.material3.AlertDialog(onDismissRequest = {},
                        title = { androidx.compose.material3.Text(getString(R.string.recovery_title)) },
                        text = { androidx.compose.material3.Text(getString(R.string.storage_recovery_notice)) },
                        confirmButton = { androidx.compose.material3.TextButton(onClick = dismiss) {
                            androidx.compose.material3.Text(getString(android.R.string.ok))
                        } })
                }
                // The system bars are transparent and the app draws behind them, so their icons must suit the
                // APP's ground (which may differ from the phone's own light/dark setting), and the system must
                // not lay its own contrast scrim over our bottom bar.
                val dark = Brand.isDark
                DisposableEffect(dark) {
                    val clear = android.graphics.Color.TRANSPARENT
                    val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                    // "auto" keeps the system's contrast protection for 3-button navigation, so its buttons stay
                    // readable over whatever is behind them; with gesture navigation the bar is fully clear.
                    val nav = SystemBarStyle.auto(
                        android.graphics.Color.argb(0xE6, 0xFF, 0xFF, 0xFF), android.graphics.Color.argb(0x80, 0x1B, 0x1B, 0x1B),
                    ) { dark }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = nav)
                    onDispose {}
                }
                AppRoot(deps, findCarSelection, onFindCarRequestConsumed = { findCarSelection = null },
                    widgetSheet = widgetSheet, consumeWidgetSheet = { widgetSheet = null })
            }
        }
    }
}
