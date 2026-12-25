package com.zsz.studyassistant.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ConversationScrollButton(atTop: Boolean, onTop: () -> Unit, onBottom: () -> Unit) {
    val s = LocalStrings.current
    val top by rememberUpdatedState(onTop)
    val bottom by rememberUpdatedState(onBottom)
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    var armed by remember { mutableStateOf(false) }
    val interactions = remember { MutableInteractionSource() }
    val scheme = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = scheme.secondaryContainer, contentColor = scheme.onSecondaryContainer,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        shadowElevation = 3.dp, modifier = Modifier.size(44.dp).semantics {
            role = Role.Button
            contentDescription = s[if (atTop || armed) "solve.jumpBottom" else "solve.jumpTop"]
            onClick { if (atTop) bottom() else top(); true }
            if (!atTop) onLongClick(label = s["solve.jumpBottom"]) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                bottom(); true
            }
        }.pointerInput(atTop) {
            coroutineScope {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val press = PressInteraction.Press(down.position)
                    interactions.tryEmit(press)
                    var released = false
                    var cancelled = false
                    armed = false
                    val timer = if (!atTop) launch {
                        delay(1_000)
                        if (!cancelled) {
                            armed = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    } else null
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.singleOrNull { it.id == down.id }
                            if (change == null || event.changes.size != 1 || change.isConsumed ||
                                change.position.x < 0 || change.position.x >= size.width ||
                                change.position.y < 0 || change.position.y >= size.height) {
                                cancelled = true
                                break // Leaving once cancels, even if the finger returns before release.
                            }
                            change.consume()
                            if (!change.pressed) {
                                released = true
                                if (atTop || armed) bottom() else top()
                                break
                            }
                        }
                    } finally {
                        interactions.tryEmit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                        cancelled = true
                        timer?.cancel()
                        armed = false
                    }
                }
            }
        }) {
        Box(Modifier.fillMaxSize().indication(interactions, ripple()), contentAlignment = Alignment.Center) {
            Text(if (atTop || armed) "↓" else "↑", fontSize = 19.sp)
        }
    }
}
