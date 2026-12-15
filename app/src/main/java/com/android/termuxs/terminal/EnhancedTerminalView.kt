package com.android.termuxs.terminal

import android.content.ClipboardManager
import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.termux.shared.termux.data.TermuxUrlUtils
import com.termux.terminal.TerminalBuffer
import com.termux.view.TerminalView

/**
 * Custom TerminalView subclass wrapping upstream termux-app's TerminalView with:
 * 1. Shadow command buffer tracking for inline autocomplete suggestions.
 * 2. Wrapped multi-line URL detection on single tap -> triggers UrlActionBottomSheet.
 * 3. Smart clipboard inspection on focus gain or tap -> triggers SmartClipboardBar.
 */
class EnhancedTerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : TerminalView(context, attrs) {

    interface EnhancedTerminalListener {
        fun onCommandBufferChanged(currentBuffer: String)
        fun onUrlTapped(fullUrl: String, wasWrappedAcrossLines: Boolean)
        fun onClipboardDetected(content: String, lineCount: Int)
    }

    var enhancedListener: EnhancedTerminalListener? = null

    private val commandBuffer = StringBuilder()
    private var lastReportedClipboard: String? = null

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (focused) inspectClipboard()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            inspectClipboard()
            detectUrlAtTouch(event)?.let { (url, wrapped) ->
                enhancedListener?.onUrlTapped(url, wrapped)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        val baseConnection = super.onCreateInputConnection(outAttrs)
        return object : BaseInputConnection(this, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (!text.isNullOrEmpty()) {
                    trackCommittedText(text.toString())
                }
                return baseConnection.commitText(text, newCursorPosition)
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && commandBuffer.isNotEmpty()) {
                    val deleteCount = beforeLength.coerceAtMost(commandBuffer.length)
                    commandBuffer.delete(commandBuffer.length - deleteCount, commandBuffer.length)
                    notifyBuffer()
                }
                return baseConnection.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) trackKeyEvent(event)
                return baseConnection.sendKeyEvent(event)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        trackKeyEvent(event)
        return super.onKeyDown(keyCode, event)
    }

    /**
     * Injects the remaining suffix of an autocomplete suggestion directly into the active PTY.
     */
    fun injectAutocompleteSuffix(suffix: String) {
        val session = currentSession ?: return
        if (suffix.isEmpty()) return
        session.write(suffix)
        commandBuffer.append(suffix)
        notifyBuffer()
    }

    /**
     * Injects raw text or a full snippet into the active TerminalSession.
     */
    fun injectCommand(command: String, executeImmediately: Boolean) {
        val session = currentSession ?: return
        val payload = if (executeImmediately) "$command\n" else command
        session.write(payload)
        if (executeImmediately) {
            commandBuffer.clear()
        } else {
            commandBuffer.append(command)
        }
        notifyBuffer()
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
        val emulator = mEmulator ?: return null
        val screen: TerminalBuffer = emulator.screen
        val coords = getColumnAndRow(event, true)
        val tappedCol = coords[0]
        val tappedRow = coords[1]

        // Walk up to the first row of the logical wrapped line
        var startRow = tappedRow
        while (startRow > -screen.activeTranscriptRows && screen.getLineWrap(startRow - 1)) {
            startRow--
        }

        // Walk down across all wrapped continuation rows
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

    private fun trackCommittedText(text: String) {
        for (ch in text) {
            when (ch) {
                '\n', '\r' -> commandBuffer.clear()
                '\u0008', '\u007F' -> if (commandBuffer.isNotEmpty()) commandBuffer.deleteCharAt(commandBuffer.length - 1)
                else -> if (!ch.isISOControl()) commandBuffer.append(ch)
            }
        }
        notifyBuffer()
    }

    private fun trackKeyEvent(event: KeyEvent) {
        when (event.keyCode) {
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

    private fun notifyBuffer() {
        enhancedListener?.onCommandBufferChanged(commandBuffer.toString())
    }
}
