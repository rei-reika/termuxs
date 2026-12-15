package com.android.termuxs.autocomplete

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class SuggestionItem(
    val fullCommand: String,
    val remainingSuffix: String,
    val source: Source,
    val hint: String
) {
    enum class Source { HISTORY, SNIPPET, COMMON_CMD, CWD_FILE }
}

/**
 * Multi-source inline autocomplete engine pulling from:
 * 1. ~/.bash_history and ~/.zsh_history inside Termux $HOME
 * 2. Saved Room Snippets
 * 3. Curated Linux / SSH / Termux pkg commands
 * 4. Current working directory files & directories
 */
class CommandAutocompleteEngine(
    private val termuxHomeDir: File = File("/data/data/com.android.termuxs/files/home")
) {
    private val commonCommands = listOf(
        "pkg update && pkg upgrade -y" to "Upgrade Termux packages",
        "pkg install " to "Install Termux package",
        "pkg search " to "Search Termux repository",
        "ssh -p 22 " to "Connect via SSH",
        "mosh " to "Connect via Mosh",
        "sftp " to "Start SFTP session",
        "git status -sb" to "Compact Git status",
        "docker ps" to "List active containers",
        "ls -la" to "Detailed directory listing",
        "tar -xzvf " to "Extract gzip archive",
        "chmod 600 " to "Restrict file permissions"
    )

    suspend fun getSuggestions(
        currentInput: String,
        cwd: File,
        savedSnippets: List<Pair<String, String>>, // (title, command)
        limit: Int = 6
    ): List<SuggestionItem> = withContext(Dispatchers.IO) {
        val trimmed = currentInput.trimStart()
        if (trimmed.isEmpty()) return@withContext emptyList()

        val results = LinkedHashMap<String, SuggestionItem>()

        // 1. Shell history (~/.bash_history & ~/.zsh_history)
        loadShellHistory().asReversed().forEach { cmd ->
            if (results.size >= limit) return@forEach
            if (cmd.startsWith(trimmed, ignoreCase = true) && !cmd.equals(trimmed, ignoreCase = true)) {
                results.putIfAbsent(
                    cmd,
                    SuggestionItem(cmd, cmd.substring(trimmed.length), SuggestionItem.Source.HISTORY, "Shell history")
                )
            }
        }

        // 2. Saved Snippets
        savedSnippets.forEach { (title, cmd) ->
            if (results.size >= limit) return@forEach
            if (cmd.startsWith(trimmed, ignoreCase = true)) {
                results.putIfAbsent(
                    cmd,
                    SuggestionItem(cmd, cmd.substring(trimmed.length), SuggestionItem.Source.SNIPPET, title)
                )
            }
        }

        // 3. Common Linux / SSH / Termux commands
        commonCommands.forEach { (cmd, desc) ->
            if (results.size >= limit) return@forEach
            if (cmd.startsWith(trimmed, ignoreCase = true) && !cmd.equals(trimmed, ignoreCase = true)) {
                results.putIfAbsent(
                    cmd,
                    SuggestionItem(cmd, cmd.substring(trimmed.length), SuggestionItem.Source.COMMON_CMD, desc)
                )
            }
        }

        // 4. Current directory files for last token
        val lastSpace = trimmed.lastIndexOf(' ')
        if (lastSpace >= 0 && cwd.isDirectory) {
            val basePrefix = trimmed.substring(0, lastSpace + 1)
            val partial = trimmed.substring(lastSpace + 1)
            cwd.listFiles()?.sortedBy { it.name }?.forEach { entry ->
                if (results.size >= limit) return@forEach
                if (entry.name.startsWith(partial, ignoreCase = true)) {
                    val token = if (entry.isDirectory) "${entry.name}/" else entry.name
                    val full = basePrefix + token
                    val suffix = token.removePrefix(partial)
                    results.putIfAbsent(
                        full,
                        SuggestionItem(full, suffix, SuggestionItem.Source.CWD_FILE, if (entry.isDirectory) "Dir" else "File")
                    )
                }
            }
        }

        results.values.take(limit)
    }

    private fun loadShellHistory(): List<String> {
        val out = ArrayList<String>()
        val bashHistory = File(termuxHomeDir, ".bash_history")
        if (bashHistory.canRead()) {
            bashHistory.readLines().takeLast(300).filter { it.isNotBlank() }.forEach(out::add)
        }
        val zshHistory = File(termuxHomeDir, ".zsh_history")
        if (zshHistory.canRead()) {
            zshHistory.readLines().takeLast(300).forEach { line ->
                // Strip zsh extended_history prefix ": 1710000000:0;"
                val cleaned = line.substringAfter(';', line).trim()
                if (cleaned.isNotBlank()) out.add(cleaned)
            }
        }
        return out
    }
}
