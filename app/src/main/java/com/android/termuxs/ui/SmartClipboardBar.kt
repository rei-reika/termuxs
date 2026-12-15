package com.android.termuxs.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Floating "Paste from clipboard" chip/pill rendered above the soft keyboard / extra-keys bar.
 * Displays a safety confirmation dialog whenever newlines are detected in the clipboard payload.
 */
@Composable
fun SmartClipboardBar(
    clipboardText: String,
    lineCount: Int,
    onInsert: (String) -> Unit,
    onExecute: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val isMultiLine = lineCount > 1 || clipboardText.contains('\n') || clipboardText.contains('\r')
    var showMultiLineWarning by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        color = Color(0xFF1B1F38),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (isMultiLine) Color(0xFFECA855) else Color(0xFF343851)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isMultiLine) Icons.Default.Warning else Icons.Default.ContentPaste,
                contentDescription = null,
                tint = if (isMultiLine) Color(0xFFECA855) else Color(0xFF44A7FF),
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isMultiLine) "Paste clipboard ($lineCount lines — safety check)" else "Paste from clipboard",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isMultiLine) Color(0xFFECA855) else Color(0xFF8D91A5)
                )
                Text(
                    text = clipboardText.replace("\r\n", " ↵ ").replace("\n", " ↵ "),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = Color(0xFFE2E3E8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            TextButton(onClick = { onInsert(clipboardText.replace(Regex("[\r\n]+"), " ").trim()) }) {
                Text("Insert", color = Color(0xFFE2E3E8))
            }

            Button(
                onClick = {
                    if (isMultiLine) showMultiLineWarning = true
                    else onExecute(clipboardText.trim())
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF21B568),
                    contentColor = Color(0xFF0A1318)
                )
            ) {
                Text("Run", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }

            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = Color(0xFF8D91A5))
            }
        }
    }

    if (showMultiLineWarning) {
        AlertDialog(
            onDismissRequest = { showMultiLineWarning = false },
            containerColor = Color(0xFF1B1F38),
            title = { Text("Multi-Line Paste Warning", color = Color(0xFFECA855)) },
            text = {
                Column {
                    Text(
                        "This clipboard text contains $lineCount lines. Executing it will immediately run each line in your active shell:",
                        color = Color(0xFFE2E3E8),
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = clipboardText.take(600),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = Color(0xFF44A7FF)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showMultiLineWarning = false
                        onExecute(clipboardText)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF21B568))
                ) { Text("Run All Lines", color = Color(0xFF0A1318)) }
            },
            dismissButton = {
                TextButton(onClick = { showMultiLineWarning = false }) {
                    Text("Cancel", color = Color(0xFF8D91A5))
                }
            }
        )
    }
}
