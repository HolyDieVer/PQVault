package org.pqvault.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

internal val vaultEnterSpec = tween<Float>(220, easing = FastOutSlowInEasing)

@Composable
internal fun Modifier.enterMotion(destination: Any): Modifier {
    val progress = remember(destination) { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, vaultEnterSpec) }
    // Animate only the current layer; outgoing secret compositions must dispose immediately.
    return graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 12.dp.toPx()
    }
}

@Composable
internal fun Modifier.pressMotion(source: InteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.97f else 1f,
        animationSpec = tween(120, easing = FastOutSlowInEasing), label = "press")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}
