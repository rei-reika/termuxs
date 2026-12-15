package com.android.termuxs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.termuxs.autocomplete.CommandAutocompleteEngine
import com.android.termuxs.autocomplete.SuggestionItem
import com.android.termuxs.bridge.HostEntity
import com.android.termuxs.bridge.HostSnippetBridge
import com.android.termuxs.bridge.SnippetEntity
import com.android.termuxs.terminal.EnhancedTerminalView
import com.android.termuxs.ui.SmartClipboardBar
import com.android.termuxs.ui.UrlActionBottomSheet
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase
import com.termux.terminal.TerminalSession
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

private data class SessionTab(
    val id: String,
    val title: String,
    val session: TerminalSession
)

private data class PalettePreset(
    val name: String,
    val bg: Long,
    val surface: Long,
    val accent: Long
)

/**
 * Main launcher Activity for com.android.termuxs.
 * Spawns live POSIX/Termux TerminalSessions, attaches TerminalViewClient,
 * and renders the Termius-inspired dark Material 3 UI with multi-tab management,
 * inline autocomplete, wrapped URL bottom sheet, smart clipboard bar,
 * 2-row Termux extra-keys bar, Hosts, Snippets, and Themes.
 */
class MainActivity : ComponentActivity() {

    private val bridge = HostSnippetBridge()
    private val sessions = mutableStateListOf<SessionTab>()
    private var activeSessionId by mutableStateOf<String?>(null)
    private var ctrlSticky by mutableStateOf(false)
    private var altSticky by mutableStateOf(false)
    private var terminalRef by mutableStateOf<EnhancedTerminalView?>(null)
    private var fontSizePx by mutableStateOf(32)

    private lateinit var homeDir: File
    private lateinit var prefixDir: File
    private lateinit var autocompleteEngine: CommandAutocompleteEngine

    private val palettes = listOf(
        PalettePreset("Midnight Dark", 0xFF141729, 0xFF1B1F38, 0xFF21B568),
        PalettePreset("Dracula", 0xFF282A36, 0xFF21222C, 0xFF50FA7B),
        PalettePreset("Solarized Dark", 0xFF002B36, 0xFF073642, 0xFF2AA198),
        PalettePreset("Monokai", 0xFF0C0C0C, 0xFF171717, 0xFFA6F12F),
        PalettePreset("Nord Dark", 0xFF2E3440, 0xFF262B36, 0xFF88C0D0),
        PalettePreset("Tokyo Night", 0xFF1A1B26, 0xFF16161E, 0xFF7DCFFF)
    )
    private var activePalette by mutableStateOf(palettes[0])

    private val savedHosts = mutableStateListOf(
        HostEntity("local", "Local TermuxS Shell", "Local", "LOCAL", "localhost", 0, "u0_termuxs", null, "echo 'TermuxS ready (\$PREFIX)'"),
        HostEntity("prod1", "prod-api-01", "Production", "SSH", "10.24.0.12", 22, "deploy", null, null),
        HostEntity("gw1", "edge-mosh-gw", "Production", "MOSH", "gw.example.internal", 2222, "ops", null, null)
    )

    private val savedSnippets = mutableStateListOf(
        SnippetEntity("s1", "System & Env Info", "Termux / pkg", "uname -a && env | head -n 12", true),
        SnippetEntity("s2", "Update Termux Packages", "Termux / pkg", "pkg update && pkg upgrade -y", true),
        SnippetEntity("s3", "List Files Detailed", "System", "ls -la", true),
        SnippetEntity("s4", "Check Storage Usage", "System", "df -h", true),
        SnippetEntity("s5", "Test Wrapped URL Popup", "Tools", "echo https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-aarch64/Packages", true)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        homeDir = File(filesDir, "home").apply { mkdirs() }
        prefixDir = File(filesDir, "usr").apply { mkdirs() }
        File(prefixDir, "tmp").mkdirs()
        autocompleteEngine = CommandAutocompleteEngine(termuxHomeDir = homeDir)

        // Start initial live terminal session immediately so the screen is never blank
        createNewSession("Local #1")

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(activePalette.bg),
                    surface = Color(activePalette.surface),
                    primary = Color(activePalette.accent)
                )
            ) {
                TermuxSAppRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        terminalRef?.inspectClipboard()
    }

    override fun onDestroy() {
        sessions.forEach { runCatching { it.session.finishIfRunning() } }
        super.onDestroy()
    }

    private fun createNewSession(title: String): SessionTab {
        val termuxBash = File(prefixDir, "bin/bash")
        val termuxSh = File(prefixDir, "bin/sh")
        val shellPath = when {
            termuxBash.canExecute() -> termuxBash.absolutePath
            termuxSh.canExecute() -> termuxSh.absolutePath
            else -> "/system/bin/sh"
        }

        val shellArgs = arrayOf(shellPath, "-i")
        val env = arrayOf(
            "HOME=${homeDir.absolutePath}",
            "PREFIX=${prefixDir.absolutePath}",
            "TMPDIR=${File(prefixDir, "tmp").absolutePath}",
            "TERM=xterm-256color",
            "LANG=en_US.UTF-8",
            "PS1=termuxs:\\w\\$ ",
            "PATH=${File(prefixDir, "bin").absolutePath}:/system/bin:/system/xbin"
        )

        val sessionClient = object : TermuxTerminalSessionClientBase() {
            override fun onTextChanged(changedSession: TerminalSession) {
                runOnUiThread { terminalRef?.onScreenUpdated() }
            }

            override fun onTitleChanged(changedSession: TerminalSession) {
                runOnUiThread { terminalRef?.onScreenUpdated() }
            }

            override fun onSessionFinished(finishedSession: TerminalSession) {
                runOnUiThread { terminalRef?.onScreenUpdated() }
            }

            override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
                if (text.isNullOrEmpty()) return
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("TermuxS", text))
            }

            override fun onPasteTextFromClipboard(session: TerminalSession?) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val paste = cm.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()
                if (!paste.isNullOrEmpty()) {
                    terminalRef?.injectCommand(paste, executeImmediately = false)
                }
            }
        }

        val session = TerminalSession(
            shellPath,
            homeDir.absolutePath,
            shellArgs,
            env,
            2000,
            sessionClient
        )
        val tab = SessionTab(UUID.randomUUID().toString().take(8), title, session)
        sessions.add(tab)
        activeSessionId = tab.id
        terminalRef?.attachSession(session)
        return tab
    }

    private fun buildTerminalViewClient(): TermuxTerminalViewClientBase {
        return object : TermuxTerminalViewClientBase() {
            override fun onScale(scale: Float): Float {
                val next = (fontSizePx * scale).toInt().coerceIn(20, 56)
                fontSizePx = next
                terminalRef?.setTerminalTextSizePx(next)
                return 1.0f
            }

            override fun onEmulatorSet() {
                runOnUiThread {
                    terminalRef?.setTerminalThemeColors(
                        bgColor = activePalette.bg.toInt(),
                        fgColor = 0xFFE2E3E8.toInt(),
                        cursorColor = activePalette.accent.toInt()
                    )
                    terminalRef?.onScreenUpdated()
                }
            }

            override fun onSingleTapUp(e: MotionEvent) {
                terminalRef?.handleSingleTap(e)
            }

            override fun readControlKey(): Boolean {
                val was = ctrlSticky
                if (ctrlSticky) ctrlSticky = false
                return was
            }

            override fun readAltKey(): Boolean {
                val was = altSticky
                if (altSticky) altSticky = false
                return was
            }

            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
                terminalRef?.onCharacterTyped(codePoint, ctrlDown)
                return false
            }

            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession?): Boolean {
                terminalRef?.onHardwareKeyDown(keyCode, e)
                return false
            }
        }
    }

    @Composable
    private fun TermuxSAppRoot() {
        val scope = rememberCoroutineScope()
        var currentNav by remember { mutableStateOf("Terminal") }
        var suggestions by remember { mutableStateOf<List<SuggestionItem>>(emptyList()) }
        var detectedUrl by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
        var clipboardBanner by remember { mutableStateOf<Pair<String, Int>?>(null) }

        val bg = Color(activePalette.bg)
        val surface = Color(activePalette.surface)
        val accent = Color(activePalette.accent)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Top Bar: Brand + Section Switcher
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surface)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("TermuxS", color = accent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.width(4.dp))
                listOf("Terminal", "Hosts", "Snippets", "Themes").forEach { tabName ->
                    val selected = currentNav == tabName
                    Surface(
                        color = if (selected) accent else bg,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.clickable { currentNav = tabName }
                    ) {
                        Text(
                            text = tabName,
                            color = if (selected) Color(0xFF0A1318) else Color(0xFFE2E3E8),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Multi-Tab Session Strip
            if (currentNav == "Terminal") {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(surface)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(sessions, key = { it.id }) { tab ->
                        val active = tab.id == activeSessionId
                        Surface(
                            color = if (active) bg else Color(0xFF232847),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (active) accent else Color(0xFF343851)),
                            modifier = Modifier.clickable {
                                activeSessionId = tab.id
                                terminalRef?.attachSession(tab.session)
                            }
                        ) {
                            Text(
                                text = tab.title,
                                color = if (active) Color.White else Color(0xFF8D91A5),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    item {
                        Surface(
                            color = Color(0xFF232847),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.clickable {
                                createNewSession("Local #${sessions.size + 1}")
                            }
                        ) {
                            Text(
                                text = "+ Tab",
                                color = accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }

            // Main Body
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // Keep Terminal mounted so PTY stays attached across tab switches
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        EnhancedTerminalView(ctx).also { view ->
                            terminalRef = view
                            view.setTerminalViewClient(buildTerminalViewClient())
                            view.enhancedListener = object : EnhancedTerminalView.EnhancedTerminalListener {
                                override fun onCommandBufferChanged(currentBuffer: String) {
                                    scope.launch {
                                        suggestions = autocompleteEngine.getSuggestions(
                                            currentInput = currentBuffer,
                                            cwd = homeDir,
                                            savedSnippets = savedSnippets.map { it.title to it.command }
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
                            sessions.firstOrNull { it.id == activeSessionId }?.let {
                                view.attachSession(it.session)
                            }
                        }
                    },
                    update = { view ->
                        view.visibility = if (currentNav == "Terminal") android.view.View.VISIBLE else android.view.View.GONE
                        view.setTerminalThemeColors(
                            bgColor = activePalette.bg.toInt(),
                            fgColor = 0xFFE2E3E8.toInt(),
                            cursorColor = activePalette.accent.toInt()
                        )
                    }
                )

                if (currentNav == "Hosts") {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().background(bg).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(savedHosts) { host ->
                            Surface(
                                color = surface,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, Color(0xFF343851)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(host.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                        Text(
                                            "${host.protocol} • ${host.username}@${host.hostname}:${host.port}",
                                            color = Color(0xFF8D91A5),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            val newTab = createNewSession(host.name)
                                            bridge.connectHostInSession(host, newTab.session)
                                            currentNav = "Terminal"
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = accent)
                                    ) {
                                        Text("Connect", color = Color(0xFF0A1318), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }

                if (currentNav == "Snippets") {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().background(bg).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(savedSnippets) { snip ->
                            Surface(
                                color = surface,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, Color(0xFF343851)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(snip.category.uppercase(), color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    Text(snip.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text(snip.command, color = Color(0xFF44A7FF), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = {
                                                terminalRef?.injectCommand(snip.command, executeImmediately = true)
                                                currentNav = "Terminal"
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = accent)
                                        ) { Text("Run", color = Color(0xFF0A1318), fontWeight = FontWeight.Bold) }
                                        OutlinedButton(onClick = {
                                            terminalRef?.injectCommand(snip.command, executeImmediately = false)
                                            currentNav = "Terminal"
                                        }) { Text("Insert", color = Color.White) }
                                    }
                                }
                            }
                        }
                    }
                }

                if (currentNav == "Themes") {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().background(bg).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(palettes) { preset ->
                            val selected = preset.name == activePalette.name
                            Surface(
                                color = Color(preset.bg),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(if (selected) 2.dp else 1.dp, Color(preset.accent)),
                                modifier = Modifier.fillMaxWidth().clickable { activePalette = preset }
                            ) {
                                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        preset.name + if (selected) "  ✓" else "",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Box(
                                        modifier = Modifier.size(22.dp).background(Color(preset.accent), RoundedCornerShape(6.dp))
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Interactive Bars (Terminal view)
            if (currentNav == "Terminal") {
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
                            .background(surface)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(suggestions) { item ->
                            AssistChip(
                                onClick = { terminalRef?.injectAutocompleteSuffix(item.remainingSuffix) },
                                label = { Text(item.fullCommand, color = Color(0xFFE2E3E8), fontSize = 12.sp) }
                            )
                        }
                    }
                }

                // 2-Row Termux Extra-Keys Bar
                Column(
                    modifier = Modifier.fillMaxWidth().background(surface).padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ExtraKeysRow(
                        keys = listOf("ESC" to "\u001b", "/" to "/", "-" to "-", "|" to "|", "HOME" to "\u001b[H", "UP" to "\u001b[A", "END" to "\u001b[F"),
                        accent = accent,
                        bg = bg
                    )
                    ExtraKeysRow(
                        keys = listOf("TAB" to "\t", "CTRL" to "CTRL", "ALT" to "ALT", "LEFT" to "\u001b[D", "DOWN" to "\u001b[B", "RIGHT" to "\u001b[C", "^C" to "\u0003"),
                        accent = accent,
                        bg = bg
                    )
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

    @Composable
    private fun ExtraKeysRow(keys: List<Pair<String, String>>, accent: Color, bg: Color) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            keys.forEach { (label, seq) ->
                val isStickyActive = (label == "CTRL" && ctrlSticky) || (label == "ALT" && altSticky)
                Surface(
                    color = if (isStickyActive) accent else bg,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, Color(0xFF343851)),
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clickable {
                            when (label) {
                                "CTRL" -> ctrlSticky = !ctrlSticky
                                "ALT" -> altSticky = !altSticky
                                else -> terminalRef?.sendRawSequence(seq)
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = label,
                            color = if (isStickyActive) Color(0xFF0A1318) else Color(0xFFE2E3E8),
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}
