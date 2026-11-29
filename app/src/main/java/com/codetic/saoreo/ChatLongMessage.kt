package com.codetic.saoreo

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints

@Composable
internal fun ChatLongMessage(body: String, style: TextStyle, accent: Color, bubble: Color,
    modifier: Modifier = Modifier, interactive: Boolean = true, collapse: Boolean = true,
    onSelect: (() -> Unit)? = null, onReact: (() -> Unit)? = null, onExpansion: () -> Unit = {}) {
    val context = LocalContext.current
    val measurer = rememberTextMeasurer()
    val foreground = LocalContentColor.current
    val contrast = (maxOf(accent.luminance(), bubble.luminance()) + .05f) /
        (minOf(accent.luminance(), bubble.luminance()) + .05f)
    val linkColor = if (contrast >= 4.5f) accent else foreground
    val renderedStyle = style.copy(color = foreground)
    val links = remember(body) { chatWebLinks(body) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val currentSelect by rememberUpdatedState(onSelect)
    val currentReact by rememberUpdatedState(onReact)
    val currentExpansion by rememberUpdatedState(onExpansion)
    fun expand() {
        currentExpansion()
        expanded = !expanded
    }
    fun open(destination: String) {
        val url = validateChatWebLink(destination) ?: return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme())
                .apply { selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER) })
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No browser is available", Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, "Couldn’t open this link", Toast.LENGTH_SHORT).show()
        }
    }

    BoxWithConstraints(modifier.animateContentSize(tween(220))) {
        val width = constraints.maxWidth
        val limit = 8
        val more = "… Read more"
        val cutoff = remember(body, width, renderedStyle, collapse, measurer) {
            if (!collapse || width == Constraints.Infinity || width <= 0) return@remember body.length
            fun measure(value: String) = measurer.measure(value, renderedStyle, maxLines = limit, constraints = Constraints(maxWidth = width))
            val layout = measure(body)
            if (!layout.didOverflowHeight) return@remember body.length
            var low = 0
            var high = layout.getLineEnd(limit - 1, visibleEnd = true)
            while (low < high) {
                val middle = (low + high + 1) / 2
                if (measure(body.take(middle).trimEnd() + more).didOverflowHeight) high = middle - 1
                else low = middle
            }
            // Avoid making a truncated destination actionable.
            val end = links.firstOrNull { low > it.start && low < it.end }?.start ?: low
            if (end > 0 && body[end - 1].isHighSurrogate()) end - 1 else end
        }
        val long = cutoff < body.length
        val annotated = remember(body, cutoff, expanded, linkColor) {
            buildAnnotatedString {
                append(if (long && !expanded) body.take(cutoff).trimEnd() else body)
                for (link in links) {
                    if (link.end > length) break
                    addStringAnnotation("web", link.destination, link.start, link.end)
                    addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), link.start, link.end)
                }
                if (long) {
                    val from = length
                    append(if (expanded) " Read less" else more)
                    addStringAnnotation("expand", "", from, length)
                    addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), from, length)
                }
            }
        }
        var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
        val actionable = interactive && (long || links.isNotEmpty())
        val input = if (!actionable) Modifier else Modifier.semantics {
            customActions = buildList {
                if (long) add(CustomAccessibilityAction(if (expanded) "Read less" else "Read more") {
                    expand()
                    true
                })
                annotated.getStringAnnotations("web", 0, annotated.length).forEach { link ->
                    add(CustomAccessibilityAction("Open ${annotated.text.substring(link.start, link.end)}") {
                        open(link.item)
                        true
                    })
                }
            }
        }.pointerInput(annotated) {
            detectTapGestures(onLongPress = { currentSelect?.invoke() },
                onDoubleTap = if (onReact == null) null else { { currentReact?.invoke() } },
                onTap = { position ->
                    val current = layout ?: return@detectTapGestures
                    val line = current.getLineForVerticalPosition(position.y)
                    if (position.x < current.getLineLeft(line) || position.x > current.getLineRight(line) ||
                        position.y < 0 || position.y > current.size.height) return@detectTapGestures
                    val offset = current.getOffsetForPosition(position)
                    annotated.getStringAnnotations(offset, offset).firstOrNull { offset in it.start until it.end }?.let {
                        if (it.tag == "expand") expand() else if (it.tag == "web") open(it.item)
                    }
                })
        }
        BasicText(annotated, input, renderedStyle, onTextLayout = { layout = it })
    }
}
