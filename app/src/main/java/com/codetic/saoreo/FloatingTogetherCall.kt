package com.codetic.saoreo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun FloatingTogetherCall(call: TogetherCall, calling: TogetherCallState, partner: String,
    visible: Boolean, remoteVideoOn: Boolean, chatLimitPx: Float?, expand: () -> Unit) {
    var x by rememberSaveable { mutableFloatStateOf(1f) }
    var y by rememberSaveable { mutableFloatStateOf(0f) }
    if (!visible) return
    var topInRootPx by remember { mutableStateOf<Float?>(null) }
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
        .padding(start = 12.dp, end = 12.dp, top = 68.dp, bottom = 12.dp)) {
        BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { topInRootPx = it.positionInRoot().y }) {
            val density = LocalDensity.current
            val topPx = topInRootPx
            val usableHeight = if (chatLimitPx != null && topPx != null) {
                minOf(maxHeight, with(density) { (chatLimitPx - topPx).toDp() } - 8.dp)
            } else maxHeight - 106.dp
            if (usableHeight < 100.dp) return@BoxWithConstraints
            val width = minOf(104.dp, maxWidth, usableHeight * .70f)
            val height = (width * 1.4f).coerceAtMost(usableHeight)
            val across = (maxWidth - width).coerceAtLeast(0.dp)
            val down = (usableHeight - height).coerceAtLeast(0.dp)
            val acrossPx = with(density) { across.toPx().coerceAtLeast(1f) }
            val downPx = with(density) { down.toPx().coerceAtLeast(1f) }
            Box(Modifier.absoluteOffset(x = across * x, y = down * y)
                .size(width, height).clip(RoundedCornerShape(15.dp))
                .pointerInput(acrossPx, downPx) {
                    detectDragGestures(onDragEnd = {
                        x = if (x < .5f) 0f else 1f
                        y = if (y < .5f) 0f else 1f
                    }) { event, drag ->
                        event.consume()
                        x = (x + drag.x / acrossPx).coerceIn(0f, 1f)
                        y = (y + drag.y / downPx).coerceIn(0f, 1f)
                    }
                }.clickable(onClickLabel = "Return to video call", onClick = expand)) {
                CameraTile(partner, calling.remoteVideo, remoteVideoOn, call, false,
                    Modifier.fillMaxSize(), fill = !calling.remoteSharing, showLabel = false, rounded = false, clipVideo = true)
                if (calling.partnerMicMuted) {
                    Surface(Modifier.align(Alignment.BottomEnd).padding(6.dp), shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(R.drawable.ic_mic_off), "Partner is muted", Modifier.padding(4.dp).size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun PartnerMutedPill(modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .90f)) {
        Row(Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_mic_off), null, Modifier.size(13.dp))
            Text("Partner is muted", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun PartnerActivityPill(call: TogetherCallState) {
    androidx.compose.animation.AnimatedVisibility(presentPartnerActivity(call.connection == "Connected", call.remoteBackground)) {
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .82f)) {
            Row(Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_room_fullscreen), null, Modifier.size(13.dp))
                Text("Partner is away from the call", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
