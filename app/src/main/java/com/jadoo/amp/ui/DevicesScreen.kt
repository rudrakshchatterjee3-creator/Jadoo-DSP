package com.jadoo.amp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jadoo.amp.R
import com.jadoo.amp.ui.components.FeatureGroup
import com.jadoo.amp.ui.components.GlassPinnedLayout
import com.jadoo.amp.ui.components.GlassTopBar
import com.jadoo.amp.ui.components.GroupDivider
import com.jadoo.amp.ui.components.GroupHeader
import com.jadoo.amp.ui.components.IconTile
import com.jadoo.amp.ui.components.JadooAlertDialog
import com.jadoo.amp.ui.components.JadooButton
import com.jadoo.amp.ui.components.JadooButtonStyle
import com.jadoo.amp.ui.components.ScreenTitle
import com.jadoo.amp.ui.components.glassContentSource
import com.jadoo.amp.ui.haptics.LocalJadooHaptics
import com.jadoo.amp.ui.theme.JadooTheme
import com.jadoo.amp.ui.theme.LocalUiStyle
import com.jadoo.amp.ui.theme.UiStyle

/**
 * Everything the Devices screen needs from the service. [profiles] is every
 * output with saved settings, key to last-seen label; [currentKey] is the
 * output playing now.
 */
data class DevicesUi(
    val profiles: List<Pair<String, String>>,
    val currentKey: String,
    val onUseHere: (String) -> Unit,
    val onForget: (String) -> Unit
)

private fun deviceIcon(key: String): ImageVector = when {
    key.startsWith("bt") -> Icons.Default.Bluetooth
    key.startsWith("usb") -> Icons.Default.Usb
    key == "wired" -> Icons.Default.Headset
    else -> Icons.AutoMirrored.Filled.VolumeUp
}

@Composable
private fun deviceName(label: String): String = when (label) {
    "Phone Speaker" -> stringResource(R.string.dash_device_phone_speaker)
    "Wired Headphones" -> stringResource(R.string.dash_device_wired_headphones)
    else -> label.removePrefix("Bluetooth: ").removePrefix("USB: ")
}

/**
 * Every output JadOO has settings for. Each keeps its own tuning and comes
 * back on its own when it reconnects; from here one output's tuning can be
 * put on the output in use now, or an output forgotten.
 */
@Composable
fun DevicesScreen(ui: DevicesUi, onNavigateBack: () -> Unit) {
    val haptics = LocalJadooHaptics.current
    var copyFrom by remember { mutableStateOf<Pair<String, String>?>(null) }
    var forget by remember { mutableStateOf<Pair<String, String>?>(null) }
    val current = ui.profiles.firstOrNull { it.first == ui.currentKey }
    val others = ui.profiles.filter { it.first != ui.currentKey }
    val currentName = current?.let { deviceName(it.second) } ?: stringResource(R.string.dev_this_output)

    val glass = LocalUiStyle.current == UiStyle.LiquidGlass
    val topBar: @Composable RowScope.() -> Unit = {
        IconButton(onClick = onNavigateBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.scr_cd_back))
        }
    }
    GlassPinnedLayout(Modifier.fillMaxSize(), header = { if (glass) GlassTopBar(content = topBar) }) { headerTop ->
        val dimens = JadooTheme.dimens
        Column(
            modifier = (if (glass) Modifier.fillMaxSize().glassContentSource() else Modifier.fillMaxSize())
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = dimens.screenPadding)
                .padding(top = headerTop, bottom = dimens.xxxl),
            verticalArrangement = Arrangement.spacedBy(dimens.md)
        ) {
            if (!glass) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = topBar)
            ScreenTitle(title = stringResource(R.string.dev_title), subtitle = stringResource(R.string.dev_subtitle))

            GroupHeader(stringResource(R.string.dev_now_playing))
            FeatureGroup {
                DeviceRow(
                    icon = deviceIcon(ui.currentKey),
                    name = currentName,
                    status = stringResource(R.string.dev_in_use),
                    accent = true
                )
            }

            GroupHeader(stringResource(R.string.dev_others))
            if (others.isEmpty()) {
                Text(
                    stringResource(R.string.dev_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            } else {
                FeatureGroup {
                    others.forEachIndexed { i, entry ->
                        if (i > 0) GroupDivider()
                        DeviceRow(
                            icon = deviceIcon(entry.first),
                            name = deviceName(entry.second),
                            status = stringResource(R.string.dev_saved),
                            accent = false
                        ) {
                            IconButton(onClick = { haptics.select(); copyFrom = entry }) {
                                Icon(Icons.Default.ContentCopy, stringResource(R.string.dev_use_here))
                            }
                            IconButton(onClick = { haptics.select(); forget = entry }) {
                                Icon(Icons.Default.Delete, stringResource(R.string.dev_forget),
                                     tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.dev_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }

    copyFrom?.let { entry ->
        val name = deviceName(entry.second)
        JadooAlertDialog(
            onDismissRequest = { copyFrom = null },
            title = { Text(stringResource(R.string.dev_use_here_title, name)) },
            text = { Text(stringResource(R.string.dev_use_here_body, name, currentName)) },
            confirmButton = {
                JadooButton(stringResource(R.string.dev_use_here), onClick = {
                    ui.onUseHere(entry.first); copyFrom = null
                }, style = JadooButtonStyle.Primary)
            },
            dismissButton = { TextButton(onClick = { copyFrom = null }) { Text(stringResource(R.string.dev_cancel)) } }
        )
    }
    forget?.let { entry ->
        val name = deviceName(entry.second)
        JadooAlertDialog(
            onDismissRequest = { forget = null },
            title = { Text(stringResource(R.string.dev_forget_title, name)) },
            text = { Text(stringResource(R.string.dev_forget_body)) },
            confirmButton = {
                JadooButton(stringResource(R.string.dev_forget), onClick = {
                    ui.onForget(entry.first); forget = null
                }, style = JadooButtonStyle.Primary, destructive = true)
            },
            dismissButton = { TextButton(onClick = { forget = null }) { Text(stringResource(R.string.dev_cancel)) } }
        )
    }
}


@Composable
private fun DeviceRow(
    icon: ImageVector,
    name: String,
    status: String,
    accent: Boolean,
    actions: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(icon, on = accent)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                 maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.bodySmall,
                 color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (actions != null) Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}
