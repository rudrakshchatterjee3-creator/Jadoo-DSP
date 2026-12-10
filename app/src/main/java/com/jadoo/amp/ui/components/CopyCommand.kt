package com.jadoo.amp.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.jadoo.amp.R
import com.jadoo.amp.ui.haptics.LocalJadooHaptics
import com.jadoo.amp.ui.theme.JadooTheme
import kotlinx.coroutines.delay

/**
 * A shell command in a monospace box; tapping anywhere on it copies the
 * command. The icon turns into a check for a moment so the copy is seen.
 * Android 13+ shows its own clipboard confirmation; older versions get a toast.
 */
@Composable
fun CopyCommandBox(command: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val haptics = LocalJadooHaptics.current
    var copied by remember { mutableStateOf(false) }
    val copyLabel = stringResource(R.string.cmd_copy)
    val copiedText = stringResource(R.string.cmd_copied)
    LaunchedEffect(copied) { if (copied) { delay(1800); copied = false } }
    val shape = JadooTheme.shapes.inner
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape)
            .clickable(role = Role.Button) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("command", command))
                haptics.confirm()
                copied = true
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                }
            }
            .semantics { contentDescription = "$copyLabel: $command" }
            .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            command,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(10.dp))
        AnimatedContent(copied, label = "copy_icon") { done ->
            Icon(
                if (done) Icons.Default.Check else Icons.Default.ContentCopy,
                contentDescription = null,
                tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
