package ro.ak.vodunify.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import ro.ak.vodunify.R
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.theme.Accent

/**
 * Ecran de pornire (Splash) afișat câteva secunde la lansare până se încarcă în spate esențialul,
 * cu sigla aplicației pulsând lent în centru.
 */
@Composable
fun StartupSplashOverlay(visible: Boolean, modifier: Modifier = Modifier) {
    val spec = layoutSpec()
    val splashFocus = remember { FocusRequester() }
    LaunchedEffect(visible) {
        if (visible) runCatching { splashFocus.requestFocus() }
    }
    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(tween(durationMillis = 380, easing = FastOutSlowInEasing)),
        modifier = modifier.fillMaxSize(),
    ) {
        val transition = rememberInfiniteTransition(label = "splash-pulse")
        // Stările animate sunt citite doar în fazele de desenare/grafică pentru zero recompoziții pe cadru.
        val scaleState = transition.animateFloat(
            initialValue = 0.93f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_100, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "splash-icon-scale",
        )
        val glowAlphaState = transition.animateFloat(
            initialValue = 0.12f,
            targetValue = 0.34f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_100, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "splash-glow-alpha",
        )
        val iconSize = if (spec.isTv) 116.dp else 92.dp
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .focusRequester(splashFocus)
                .focusable()
                .onPreviewKeyEvent { true }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent()
                        }
                    }
                },
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(iconSize * 2.4f)
                    .drawWithCache {
                        val glowBrush = Brush.radialGradient(
                            colors = listOf(Accent, Color.Transparent),
                            radius = size.minDimension / 2f,
                        )
                        onDrawBehind {
                            drawCircle(brush = glowBrush, alpha = glowAlphaState.value)
                        }
                    },
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_brand_mark),
                    contentDescription = "AK VOD Unify",
                    modifier = Modifier
                        .size(iconSize)
                        .graphicsLayer {
                            val s = scaleState.value
                            scaleX = s
                            scaleY = s
                        },
                )
            }
        }
    }
}
