package com.jadoo.amp.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jadoo.amp.ui.theme.JadooTheme

/*
 * Photographs. All are CC0 from StockSnap (no attribution required):
 *   photo_hero_onboarding  Greg Weaver       stocksnap.io/photo/people-man-07I27E5Z8W
 *   photo_hero_hearprint   Burst             stocksnap.io/photo/woman-headphones-NOLZXJLYKF
 *   photo_hero_taste       Lee Campbell      stocksnap.io/photo/vinyl-music-UDGX4CW0GN
 *   photo_dt_general       Mr Cup / F. Barral stocksnap.io/photo/vinyl-music-DPMX3QCLBT
 *   photo_dt_iem           Fernando Arcos    stocksnap.io/photo/laptop-computer-BLB9166VZ0
 *   photo_dt_onear         Lee Campbell      stocksnap.io/photo/headphones-music-PQ1UK3LGOA
 *   photo_dt_overear       Corey Blaz        (same photo as photo_help_header)
 *   photo_dt_compact       Matthew Henry     stocksnap.io/photo/speaker-device-ONJQUPNPNL
 *   photo_dt_home          K. Puszczyński    stocksnap.io/photo/speaker-music-WKV40ATLIY
 *   photo_dt_phone         Negative Space    stocksnap.io/photo/iphone-smartphone-AQZQ7RGC7R
 *   photo_help_header      Corey Blaz        stocksnap.io/photo/headphones-audio-1Y69ONYCCZ
 * Cropped and re-encoded as WebP, 960 px wide at most.
 */

/**
 * A photograph as a banner: cropped to fill, a slow drift (off when motion
 * is reduced) and a scrim at the bottom into [scrim], so text laid over the
 * lower part, or right below it, always sits on dark ground.
 */
@Composable
fun PhotoBanner(
    @DrawableRes res: Int,
    modifier: Modifier = Modifier,
    shape: Shape? = null,
    scrim: Color = MaterialTheme.colorScheme.surface,
    scrimFrom: Float = 0.45f,
    alignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit = {}
) {
    val motion = JadooTheme.motion.enabled
    val drift = if (motion) {
        val t = rememberInfiniteTransition(label = "photo_drift")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(18_000, easing = LinearEasing), RepeatMode.Reverse), label = "drift")
    } else null
    Box(modifier.then(if (shape != null) Modifier.clip(shape) else Modifier)) {
        Image(
            painter = painterResource(res),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = alignment,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val d = drift?.value ?: 0f
                    val s = 1.04f + 0.05f * d
                    scaleX = s; scaleY = s
                }
                .drawWithContent {
                    drawContent()
                    drawRect(Brush.verticalGradient(
                        scrimFrom to Color.Transparent, 1f to scrim,
                        startY = 0f, endY = size.height))
                }
        )
        content()
    }
}

/** A short photo strip for the top of a card or sheet. */
@Composable
fun PhotoStrip(@DrawableRes res: Int, height: Dp, modifier: Modifier = Modifier, shape: Shape? = null,
               scrim: Color = MaterialTheme.colorScheme.surface, alignment: Alignment = Alignment.Center) =
    PhotoBanner(res, modifier.fillMaxWidth().height(height), shape, scrim, alignment = alignment)
