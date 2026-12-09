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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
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
    val formatted = remember(body) { formatChatBody(body) }
    val links = remember(formatted) { chatWebLinks(formatted.text) }
    val heightLimit = with(LocalDensity.current) { (LocalConfiguration.current.screenHeightDp * .70f).dp.roundToPx() }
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
        val more = "… Read more"
        val cutoff = remember(formatted, width, heightLimit, renderedStyle, collapse, links, measurer) {
            val text = formatted.text
            val shortLineWithLink = links.isNotEmpty() && '\n' !in text &&
                text.length - links.sumOf { it.end - it.start } <= 220
            if (!collapse || shortLineWithLink || width == Constraints.Infinity || width <= 0 || heightLimit <= 0)
                return@remember text.length
            val bounds = Constraints(maxWidth = width, maxHeight = heightLimit)
            if (!measurer.measure(formatted, renderedStyle, constraints = bounds).didOverflowHeight)
                return@remember text.length
            fun safeEnd(end: Int): Int =
                if (end > 0 && text[end - 1].isHighSurrogate()) end - 1 else end
            var low = 0
            var high = text.length
            while (low < high) {
                val middle = (low + high + 1) / 2
                val candidate = buildAnnotatedString {
                    append(formatted.subSequence(0, safeEnd(middle)))
                    append(more)
                }
                if (measurer.measure(candidate, renderedStyle, constraints = bounds).didOverflowHeight) high = middle - 1
                else low = middle
            }
            val linkStart = links.firstOrNull { low > it.start && low < it.end }?.start ?: low
            val wordEnd = text.take(linkStart).indexOfLast(Char::isWhitespace)
            val end = if (wordEnd > 0 && linkStart - wordEnd < 35) wordEnd else linkStart
            safeEnd(end)
        }
        val long = cutoff < formatted.length
        val annotated = remember(formatted, cutoff, expanded, linkColor) {
            buildAnnotatedString {
                val end = if (long && !expanded) formatted.text.take(cutoff).trimEnd().length else formatted.length
                append(formatted.subSequence(0, end))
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
