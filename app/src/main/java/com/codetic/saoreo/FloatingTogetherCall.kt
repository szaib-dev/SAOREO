package com.codetic.saoreo

import android.os.SystemClock
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun FloatingTogetherCall(call: TogetherCall, calling: TogetherCallState, partner: String,
    video: Boolean, remoteVideoOn: Boolean, expand: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp)) {
        if (!video) {
            var duration by remember(calling.connectedAtMs) { mutableLongStateOf(0L) }
            LaunchedEffect(calling.connectedAtMs) {
                while (calling.connectedAtMs > 0L) {
                    duration = (SystemClock.elapsedRealtime() - calling.connectedAtMs).coerceAtLeast(0)
                    delay(1000)
                }
            }
            Surface(onClick = expand, modifier = Modifier.align(Alignment.TopCenter),
                shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_call), null, Modifier.size(18.dp))
                    Text(partner, Modifier.widthIn(max = 140.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (calling.connectedAtMs == 0L) calling.connection else chatMediaDuration(duration),
                        style = MaterialTheme.typography.labelSmall)
                    Icon(painterResource(R.drawable.ic_room_fullscreen), "Return to call", Modifier.size(18.dp))
                }
            }
            return@BoxWithConstraints
        }
        if (maxHeight < 100.dp) return@BoxWithConstraints
        val width = minOf(118.dp, maxWidth, maxHeight * .70f)
        val height = (width * 1.4f).coerceAtMost(maxHeight)
        val across = (maxWidth - width).coerceAtLeast(0.dp)
        val down = (maxHeight - height).coerceAtLeast(0.dp)
        val density = LocalDensity.current
        val acrossPx = with(density) { across.toPx().coerceAtLeast(1f) }
        val downPx = with(density) { down.toPx().coerceAtLeast(1f) }
        var x by rememberSaveable { mutableFloatStateOf(1f) }
        var y by rememberSaveable { mutableFloatStateOf(.15f) }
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
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = .52f)),
                horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton(expand, Modifier.size(40.dp)) {
                    Icon(painterResource(R.drawable.ic_room_fullscreen), "Expand call", Modifier.size(17.dp), Color.White)
                }
                IconButton(call::hangUp, Modifier.size(40.dp)) {
                    Icon(painterResource(R.drawable.ic_call_end), "End call", Modifier.size(17.dp), Color.White)
                }
            }
        }
    }
}
