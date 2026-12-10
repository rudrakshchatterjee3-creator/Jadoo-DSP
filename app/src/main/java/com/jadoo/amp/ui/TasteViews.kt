package com.jadoo.amp.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jadoo.amp.R
import com.jadoo.amp.audio.Taste
import com.jadoo.amp.ui.components.jadooMenuBorder
import com.jadoo.amp.ui.components.jadooMenuContainer
import com.jadoo.amp.ui.components.jadooMenuShape
import com.jadoo.amp.ui.haptics.LocalJadooHaptics
import com.jadoo.amp.ui.theme.JadooTheme
import androidx.compose.ui.res.stringResource

/** Every bar shares one scale, so a +4 on Bass and a +4 on Air look the same length. */
private const val BAR_RANGE_DB = 8f

/**
 * The four taste dimensions as bipolar bars around a centre line: boosts grow
 * right in the primary colour, cuts grow left in the tertiary one, each with
 * its value in dB. Replaces the old row of pills, which read as tags rather
 * than amounts.
 */
@Composable
internal fun TasteSummary(r: Taste.Profile, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth()
            .clip(JadooTheme.shapes.inner)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Taste.DIMS.forEach { d -> TasteBar(dimName(d), r[d]) }
    }
}

@Composable
private fun TasteBar(label: String, valueDb: Float) {
    val shown by animateFloatAsState(valueDb, JadooTheme.motion.standardSpec(), label = "taste_bar")
    val boost = MaterialTheme.colorScheme.primary
    val cut = MaterialTheme.colorScheme.tertiary
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val centre = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    val text = stringResource(R.string.tp_value, label, signedDb(valueDb))
    Row(Modifier.fillMaxWidth().semantics { contentDescription = text },
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(76.dp),
             maxLines = 1, overflow = TextOverflow.Ellipsis)
        Canvas(Modifier.weight(1f).height(14.dp)) {
            val h = 6.dp.toPx()
            val top = (size.height - h) / 2f
            val radius = CornerRadius(h / 2f)
            drawRoundRect(track, Offset(0f, top), Size(size.width, h), radius)
            val mid = size.width / 2f
            val len = (shown / BAR_RANGE_DB).coerceIn(-1f, 1f) * mid
            if (kotlin.math.abs(len) > 0.5f) {
                val left = if (len > 0f) mid else mid + len
                drawRoundRect(if (len > 0f) boost else cut, Offset(left, top), Size(kotlin.math.abs(len), h), radius)
            }
            drawRect(centre, Offset(mid - 1.dp.toPx() / 2f, 0f), Size(1.dp.toPx(), size.height))
        }
        Text(signedDb(valueDb) + " dB", style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
             textAlign = TextAlign.End, modifier = Modifier.width(64.dp))
    }
}

/**
 * The saved taste profiles as a list: tap one to use it; the active one is
 * marked and has a menu (retune, rename, delete).
 */
@Composable
internal fun TasteProfileList(
    library: Taste.Library,
    onSelect: (Int) -> Unit,
    onRetake: (Int) -> Unit,
    onRename: (Int) -> Unit,
    onDelete: (Int) -> Unit
) {
    val haptics = LocalJadooHaptics.current
    var menuFor by remember { mutableStateOf<Int?>(null) }
    Column(
        Modifier.fillMaxWidth()
            .clip(JadooTheme.shapes.inner)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), JadooTheme.shapes.inner)
    ) {
        library.items.forEachIndexed { i, item ->
            val selected = library.active == i
            val bg by animateColorAsState(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                JadooTheme.motion.fastSpec(), label = "taste_row")
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).background(bg)
                    .clickable { if (!selected) { haptics.select(); onSelect(i) } }
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(18.dp).clip(CircleShape)
                        .border(2.dp, if (selected) MaterialTheme.colorScheme.primary
                                       else MaterialTheme.colorScheme.outline, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    item.name.ifBlank { stringResource(R.string.tp_default_name, i + 1) },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                Box {
                    IconButton(onClick = { menuFor = i }) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.tp_menu_cd),
                             tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menuFor == i, onDismissRequest = { menuFor = null },
                                 shape = jadooMenuShape(), containerColor = jadooMenuContainer(),
                                 border = jadooMenuBorder()) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.tp_menu_retake)) },
                                         onClick = { menuFor = null; onRetake(i) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.tp_menu_rename)) },
                                         onClick = { menuFor = null; onRename(i) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.tp_menu_delete)) },
                                         onClick = { menuFor = null; onDelete(i) })
                    }
                }
            }
            if (i < library.items.lastIndex) {
                Box(Modifier.fillMaxWidth().padding(start = 44.dp).height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)))
            }
        }
    }
}
