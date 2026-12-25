package gg.neighbor.musedive.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun AvatarButton(modifier: Modifier, label: String, enabled: Boolean, press: () -> Unit,
                          renderSize: Dp, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val held by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val pulse = remember { Animatable(0f) }
    val depth = animateFloatAsState(if (held && enabled) 1f else 0f,
        if (held) tween(85) else spring(dampingRatio = 0.76f, stiffness = 420f), label = "avatarPress")

    Box(modifier) {
        // Keep the TextureView buffer stable while the keyboard changes the available height.
        Box(Modifier.matchParentSize().layout { measurable, constraints ->
            val side = renderSize.roundToPx().coerceAtLeast(1)
            val face = measurable.measure(Constraints.fixed(side, side))
            val target = constraints.maxWidth
            layout(target, target) {
                face.placeWithLayer(0, 0) {
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                    scaleX = target.toFloat() / side
                    scaleY = scaleX
                }
            }
        }.graphicsLayer {
            val scale = 1f - maxOf(depth.value * .045f, pulse.value * .032f)
            scaleX = scale
            scaleY = scale
        }) { content() }

        // Keep the target fixed above the video while the portrait moves.
        val action = if (!enabled) Modifier else Modifier.clickable(
            interactionSource = source, indication = null, role = Role.Button, onClickLabel = label
        ) {
            haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap)
            // A quick tap in a scrolling parent can skip the held state.
            scope.launch {
                pulse.snapTo(1f)
                pulse.animateTo(0f, tween(360, easing = LinearOutSlowInEasing))
            }
            press()
        }
        Box(Modifier.matchParentSize().testTag("home-avatar")
            .drawBehind {
                val strength = maxOf(depth.value, pulse.value, if (focused && enabled) .8f else 0f)
                if (strength > 0f) {
                    val radius = size.minDimension / 2
                    drawCircle(Color(0xFF46B59B), radius + 1.dp.toPx() + (1f - strength) * radius * .09f,
                        alpha = .65f * strength, style = Stroke(2.dp.toPx()))
                    drawCircle(Color.White, radius * .955f, alpha = .10f * strength)
                }
            }
            .clip(CircleShape).semantics { contentDescription = label }.then(action))
    }
}
