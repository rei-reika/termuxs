package com.android.termuxs.terminal

import android.content.ClipboardManager
import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import com.termux.shared.termux.data.TermuxUrlUtils
import com.termux.terminal.TerminalBuffer
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/**
 * Custom TerminalView wrapper around upstream termux-app's final TerminalView with:
 * 1. Shadow command buffer tracking for inline autocomplete suggestions (soft & hardware keyboards).
 * 2. Wrapped multi-line URL detection on single tap -> triggers UrlActionBottomSheet.
 * 3. Smart clipboard inspection on focus gain or tap -> triggers SmartClipboardBar.
 */
class EnhancedTerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    val terminalView: TerminalView = TerminalView(context, attrs)

    interface EnhancedTerminalListener {
        fun onCommandBufferChanged(currentBuffer: String)
        fun onUrlTapped(fullUrl: String, wasWrappedAcrossLines: Boolean)
        fun onClipboardDetected(content: String, lineCount: Int)
    }

    var enhancedListener: EnhancedTerminalListener? = null

    private val commandBuffer = StringBuilder()
    private var lastReportedClipboard: String? = null

    init {
        addView(
            terminalView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        terminalView.isFocusable = true
        terminalView.isFocusableInTouchMode = true
        terminalView.setTypeface(android.graphics.Typeface.MONOSPACE)
        terminalView.setTextSize(32)
        terminalView.setBackgroundColor(android.graphics.Color.parseColor("#141729"))

        terminalView.onFocusChangeListener = OnFocusChangeListener { _, focused ->
            if (focused) inspectClipboard()
        }
    }

    fun attachSession(session: TerminalSession): Boolean {
        commandBuffer.clear()
        notifyBuffer()
        return terminalView.attachSession(session)
    }

    fun setTerminalViewClient(client: TerminalViewClient) {
        terminalView.setTerminalViewClient(client)
    }

    fun getCurrentSession(): TerminalSession? = terminalView.getCurrentSession()

    fun onScreenUpdated() {
        terminalView.onScreenUpdated()
    }

    fun setTerminalTextSizePx(px: Int) {
        terminalView.setTextSize(px.coerceIn(18, 64))
    }

    fun setTerminalThemeColors(bgColor: Int, fgColor: Int, cursorColor: Int) {
        terminalView.setBackgroundColor(bgColor)
        val emulator = terminalView.mEmulator ?: return
        val colors = emulator.mColors.mCurrentColors
        colors[com.termux.terminal.TextStyle.COLOR_INDEX_BACKGROUND] = bgColor
        colors[com.termux.terminal.TextStyle.COLOR_INDEX_FOREGROUND] = fgColor
        colors[com.termux.terminal.TextStyle.COLOR_INDEX_CURSOR] = cursorColor
        terminalView.onScreenUpdated()
    }

    fun showSoftKeyboard() {
        terminalView.requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT)
    }

    /**
     * Called from TerminalViewClient.onSingleTapUp(MotionEvent):
     * inspects clipboard and checks whether the tapped cell belongs to a (possibly wrapped) URL.
     */
    fun handleSingleTap(event: MotionEvent): Boolean {
        inspectClipboard()
        val detected = detectUrlAtTouch(event)
        if (detected != null) {
            enhancedListener?.onUrlTapped(detected.first, detected.second)
            return true
        }
        showSoftKeyboard()
        return false
    }

    /**
     * Called from TerminalViewClient.onCodePoint(codePoint, ctrlDown, session)
     * so soft-keyboard input feeds the inline autocomplete engine accurately.
     */
    fun onCharacterTyped(codePoint: Int, ctrlDown: Boolean) {
        if (ctrlDown) {
            val ch = codePoint.toChar().lowercaseChar()
            if (ch == 'c' || ch == 'u' || ch == 'd') {
                commandBuffer.clear()
                notifyBuffer()
            }
            return
        }
        when (codePoint) {
            '\n'.code, '\r'.code -> commandBuffer.clear()
            0x08, 0x7F -> if (commandBuffer.isNotEmpty()) commandBuffer.deleteCharAt(commandBuffer.length - 1)
            else -> if (codePoint >= 0x20 && Character.isValidCodePoint(codePoint)) {
                commandBuffer.appendCodePoint(codePoint)
            }
        }
        notifyBuffer()
    }

    /**
     * Called from TerminalViewClient.onKeyDown for Enter, Backspace, and Ctrl+C/U.
     */
    fun onHardwareKeyDown(keyCode: Int, event: KeyEvent) {
        when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                commandBuffer.clear()
                notifyBuffer()
            }
            KeyEvent.KEYCODE_DEL -> {
                if (commandBuffer.isNotEmpty()) {
                    commandBuffer.deleteCharAt(commandBuffer.length - 1)
                    notifyBuffer()
                }
            }
            KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_U -> {
                if (event.isCtrlPressed) {
                    commandBuffer.clear()
                    notifyBuffer()
                }
            }
        }
    }

    /**
     * Injects the remaining suffix of an autocomplete suggestion directly into the active PTY.
     */
    fun injectAutocompleteSuffix(suffix: String) {
        val session = getCurrentSession() ?: return
        if (suffix.isEmpty()) return
        session.write(suffix)
        commandBuffer.append(suffix)
        notifyBuffer()
    }

    /**
     * Injects raw text or a full snippet into the active TerminalSession,
     * sanitizing escape/C1 control sequences like Termux TerminalEmulator.paste (0x00aeb4).
     */
    fun injectCommand(command: String, executeImmediately: Boolean) {
        val session = getCurrentSession() ?: return
        val sanitized = command.replace(Regex("(\\x1b|[\\x80-\\x9f])"), "")
        val payload = if (executeImmediately) "$sanitized\n" else sanitized
        session.write(payload)
        if (executeImmediately) {
            commandBuffer.clear()
        } else {
            commandBuffer.append(sanitized)
        }
        notifyBuffer()
    }

    /**
     * Sends raw VT100/ANSI control sequence (for Extra Keys like ESC, TAB, Arrows, Home, End, PgUp/PgDn).
     */
    fun sendRawSequence(seq: String) {
        val session = getCurrentSession() ?: return
        session.write(seq)
        if (seq == "\u0003" || seq == "\r" || seq == "\n") {
            commandBuffer.clear()
            notifyBuffer()
        }
    }

    /**
     * Reads Android ClipboardManager when terminal gains focus or user taps the input surface.
     */
    fun inspectClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(context)?.toString()?.trim().orEmpty()
        if (text.isEmpty() || text == lastReportedClipboard) return

        lastReportedClipboard = text
        val lineCount = text.replace("\r\n", "\n").split('\n').count { it.isNotBlank() }.coerceAtLeast(1)
        enhancedListener?.onClipboardDetected(text, lineCount)
    }

    /**
     * Maps tap (x, y) to terminal grid (row, col), walks soft-wrapped line continuations
     * in TerminalBuffer, and extracts any URL under the tap point.
     */
    private fun detectUrlAtTouch(event: MotionEvent): Pair<String, Boolean>? {
        val emulator = terminalView.mEmulator ?: return null
        val screen: TerminalBuffer = emulator.screen
        val coords = terminalView.getColumnAndRow(event, true)
        val tappedCol = coords[0]
        val tappedRow = coords[1]

        var startRow = tappedRow
        while (startRow > -screen.activeTranscriptRows && screen.getLineWrap(startRow - 1)) {
            startRow--
        }

        var endRow = tappedRow
        while (endRow < emulator.mRows - 1 && screen.getLineWrap(endRow)) {
            endRow++
        }

        val joined = StringBuilder()
        var tappedCharOffset = 0
        for (r in startRow..endRow) {
            val rowText = screen.getSelectedText(0, r, emulator.mColumns - 1, r)
            if (r == tappedRow) {
                tappedCharOffset = joined.length + tappedCol.coerceIn(0, rowText.length)
            }
            joined.append(rowText)
        }

        val fullLogicalLine = joined.toString()
        val urls = TermuxUrlUtils.extractUrls(fullLogicalLine)
        for (rawUrl in urls) {
            val url = rawUrl.toString()
            val startIdx = fullLogicalLine.indexOf(url)
            if (startIdx >= 0 && tappedCharOffset in startIdx..(startIdx + url.length)) {
                return Pair(url, endRow > startRow)
            }
        }
        return null
    }

    private fun notifyBuffer() {
        enhancedListener?.onCommandBufferChanged(commandBuffer.toString())
    }
}
