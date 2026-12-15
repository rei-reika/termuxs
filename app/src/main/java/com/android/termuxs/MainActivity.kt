package com.android.termuxs

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.termuxs.autocomplete.CommandAutocompleteEngine
import com.android.termuxs.autocomplete.SuggestionItem
import com.android.termuxs.terminal.EnhancedTerminalView
import com.android.termuxs.ui.SmartClipboardBar
import com.android.termuxs.ui.UrlActionBottomSheet
import kotlinx.coroutines.launch
import java.io.File

/**
 * Main launcher Activity for com.android.termuxs.
 * Hosts EnhancedTerminalView wrapped in a Material 3 dark UI with:
 * - Inline command autocomplete bar
 * - Interactive wrapped-URL bottom sheet
 * - Smart clipboard quick-paste pill with multi-line safety warning
 */
class MainActivity : ComponentActivity() {

    private val autocompleteEngine = CommandAutocompleteEngine(
        termuxHomeDir = File("/data/data/com.android.termuxs/files/home")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = Color(0xFF141729),
                surface = Color(0xFF1B1F38),
                primary = Color(0xFF21B568)
            )) {
                TermuxSScreen()
            }
        }
    }

    @Composable
    private fun TermuxSScreen() {
        val scope = rememberCoroutineScope()
        var terminalRef by remember { mutableStateOf<EnhancedTerminalView?>(null) }
        var suggestions by remember { mutableStateOf<List<SuggestionItem>>(emptyList()) }
        var detectedUrl by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
        var clipboardBanner by remember { mutableStateOf<Pair<String, Int>?>(null) }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF141729))
                .imePadding()
        ) {
            AndroidView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                factory = { ctx ->
                    EnhancedTerminalView(ctx).also { view ->
                        terminalRef = view
                        view.enhancedListener = object : EnhancedTerminalView.EnhancedTerminalListener {
                            override fun onCommandBufferChanged(currentBuffer: String) {
                                scope.launch {
                                    suggestions = autocompleteEngine.getSuggestions(
                                        currentInput = currentBuffer,
                                        cwd = File("/data/data/com.android.termuxs/files/home"),
                                        savedSnippets = listOf(
                                            "Update Packages" to "pkg update && pkg upgrade -y",
                                            "Install OpenSSH" to "pkg install openssh git -y"
                                        )
                                    )
                                }
                            }

                            override fun onUrlTapped(fullUrl: String, wasWrappedAcrossLines: Boolean) {
                                detectedUrl = Pair(fullUrl, wasWrappedAcrossLines)
                            }

                            override fun onClipboardDetected(content: String, lineCount: Int) {
                                clipboardBanner = Pair(content, lineCount)
                            }
                        }
                    }
                }
            )

            clipboardBanner?.let { (text, lines) ->
                SmartClipboardBar(
                    clipboardText = text,
                    lineCount = lines,
                    onInsert = { terminalRef?.injectCommand(it, executeImmediately = false) },
                    onExecute = { terminalRef?.injectCommand(it, executeImmediately = true) },
                    onDismiss = { clipboardBanner = null }
                )
            }

            if (suggestions.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1B1F38))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(suggestions) { item ->
                        AssistChip(
                            onClick = { terminalRef?.injectAutocompleteSuffix(item.remainingSuffix) },
                            label = { Text(item.fullCommand, color = Color(0xFFE2E3E8)) }
                        )
                    }
                }
            }
        }

        detectedUrl?.let { (url, wrapped) ->
            UrlActionBottomSheet(
                url = url,
                wasWrappedAcrossLines = wrapped,
                onDismiss = { detectedUrl = null }
            )
        }
    }
}
