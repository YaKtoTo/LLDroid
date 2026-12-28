package com.lldroid.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.graphics.BitmapFactory
import android.util.LruCache

/**
 * Markdown (GFM) renderer for agent messages: headings, lists, tables,
 * fenced code, quotes, links, task lists and inline styles.
 */
@Composable
fun MarkdownMessage(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { MarkdownBlocks.parse(text) }
    SelectionContainer {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MarkdownBlockList(blocks)
        }
    }
}

/**
 * Стабильные ключи блоков по содержимому: вставка нового блока в начало при
 * стриме не переносит scroll/«Скопировано» на соседний блок.
 */
@Composable
private fun MarkdownBlockList(blocks: List<MdBlock>) {
    val keyed = remember(blocks) {
        val seen = HashMap<String, Int>()
        blocks.map { block ->
            val base = when (block) {
                // Код не ключуем по тексту: при стриме он растёт каждый токен,
                // и scroll/«Скопировано» не должны сбрасываться.
                is MdBlock.Code ->
                    "code:${block.language.trim().lowercase(java.util.Locale.ROOT)}"
                else -> "${block::class.simpleName}:${block.hashCode()}"
            }
            val occurrence = seen.getOrDefault(base, 0)
            seen[base] = occurrence + 1
            "$base:$occurrence" to block
        }
    }
    keyed.forEach { (blockKey, block) ->
        key(blockKey) {
            MarkdownBlockView(block)
        }
    }
}

@Composable
private fun MarkdownBlockView(block: MdBlock) {
    when (block) {
        is MdBlock.Paragraph -> Text(
            text = markdownAnnotated(block.inlines),
            style = MaterialTheme.typography.bodyMedium,
        )
        is MdBlock.Heading -> {
            val style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall
                2 -> MaterialTheme.typography.titleLarge
                3 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall
            }
            Text(
                text = markdownAnnotated(block.inlines),
                style = style.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(top = if (block.level <= 2) 6.dp else 2.dp),
            )
        }
        is MdBlock.ListBlock -> MarkdownListView(block)
        is MdBlock.Quote -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                        RoundedCornerShape(2.dp),
                    ),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MarkdownBlockList(block.blocks)
            }
        }
        is MdBlock.Code -> MarkdownCodeView(block)
        is MdBlock.Table -> MarkdownTableView(block)
        is MdBlock.Image -> MarkdownImageView(block)
        MdBlock.Rule -> HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        is MdBlock.Html -> Text(
            text = block.text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MarkdownListView(block: MdBlock.ListBlock) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val seen = HashMap<Int, Int>()
        block.items.forEach { item ->
            val hash = item.hashCode()
            val occurrence = seen.getOrDefault(hash, 0)
            seen[hash] = occurrence + 1
            key("item:$hash:$occurrence") {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = item.marker,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        modifier = Modifier
                            .widthIn(min = 22.dp)
                            .padding(end = 6.dp, top = 1.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        MarkdownBlockList(item.blocks)
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownCodeView(block: MdBlock.Code) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(block.code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = block.language.ifBlank { "code" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(block.code))
                        copied = true
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = AppText.t(if (copied) "Скопировано" else "Копировать"),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            Text(
                text = markdownCode(block.code, block.language),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 17.sp,
                ),
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 12.dp),
            )
        }
    }
}

@Composable
private fun MarkdownTableView(block: MdBlock.Table) {
    val scroll = rememberScrollState()
    val border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val columns = maxOf(
            block.header.size,
            block.rows.maxOfOrNull { it.size } ?: 0,
        ).coerceAtLeast(1)
        val cellWidth = if (columns <= 3) maxWidth / columns.toFloat() else 168.dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scroll),
        ) {
            Row {
                block.header.forEachIndexed { index, cell ->
                    MarkdownTableCell(
                        cell = cell,
                        header = true,
                        align = block.align.getOrElse(index) { TextAlign.Start },
                        border = border,
                        width = cellWidth,
                    )
                }
            }
            block.rows.forEach { row ->
                Row {
                    row.forEachIndexed { index, cell ->
                        MarkdownTableCell(
                            cell = cell,
                            header = false,
                            align = block.align.getOrElse(index) { TextAlign.Start },
                            border = border,
                            width = cellWidth,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownTableCell(
    cell: List<MdInline>,
    header: Boolean,
    align: TextAlign,
    border: BorderStroke,
    width: Dp,
) {
    Surface(
        color = if (header) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        } else {
            Color.Transparent
        },
        border = border,
        modifier = Modifier.width(width),
    ) {
        Text(
            text = markdownAnnotated(cell),
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
            ),
            textAlign = align,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun markdownAnnotated(inlines: List<MdInline>): AnnotatedString {
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    return remember(inlines, linkColor, codeBackground) {
        buildAnnotatedString {
            appendInlineList(
                inlines = inlines,
                base = SpanStyle(),
                linkColor = linkColor,
                codeBackground = codeBackground,
            )
        }
    }
}

private fun AnnotatedString.Builder.appendInlineList(
    inlines: List<MdInline>,
    base: SpanStyle,
    linkColor: Color,
    codeBackground: Color,
) {
    for (inline in inlines) {
        when (inline) {
            is MdInline.Text -> append(inline.text)
            is MdInline.Strong -> withStyle(
                base.merge(SpanStyle(fontWeight = FontWeight.Bold)),
            ) {
                appendInlineList(inline.children, base.merge(SpanStyle(fontWeight = FontWeight.Bold)), linkColor, codeBackground)
            }
            is MdInline.Emph -> withStyle(
                base.merge(SpanStyle(fontStyle = FontStyle.Italic)),
            ) {
                appendInlineList(inline.children, base.merge(SpanStyle(fontStyle = FontStyle.Italic)), linkColor, codeBackground)
            }
            is MdInline.Strike -> withStyle(
                base.merge(SpanStyle(textDecoration = TextDecoration.LineThrough)),
            ) {
                appendInlineList(inline.children, base.merge(SpanStyle(textDecoration = TextDecoration.LineThrough)), linkColor, codeBackground)
            }
            is MdInline.Code -> withStyle(
                SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = codeBackground,
                ),
            ) {
                append(inline.text)
            }
            is MdInline.Link -> {
                val url = normalizeUrl(inline.url)
                if (url == null) {
                    appendInlineList(inline.children, base, linkColor, codeBackground)
                } else {
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ),
                        ),
                    ) {
                        appendInlineList(inline.children, base, linkColor, codeBackground)
                    }
                }
            }
            is MdInline.Image -> {
                val label = inline.alt.ifBlank { inline.url }
                val url = normalizeUrl(inline.url)
                if (url == null) {
                    append(label)
                } else {
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ),
                        ),
                    ) {
                        append(label)
                    }
                }
            }
            MdInline.SoftBreak, MdInline.HardBreak -> append('\n')
        }
    }
}

@Composable
private fun markdownCode(code: String, language: String): AnnotatedString {
    val spans = remember(code, language) { CodeHighlighter.spans(code, language) }
    val scheme = MaterialTheme.colorScheme
    return remember(spans, code, scheme.primary, scheme.tertiary, scheme.secondary) {
        buildAnnotatedString {
            append(code)
            for (span in spans) {
                val style = when (span.kind) {
                    CodeTokenKind.KEYWORD -> SpanStyle(
                        color = scheme.primary,
                        fontWeight = FontWeight.Medium,
                    )
                    CodeTokenKind.STRING, CodeTokenKind.VARIABLE -> SpanStyle(
                        color = scheme.tertiary,
                    )
                    CodeTokenKind.COMMENT -> SpanStyle(
                        color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                        fontStyle = FontStyle.Italic,
                    )
                    CodeTokenKind.NUMBER, CodeTokenKind.ANNOTATION,
                    CodeTokenKind.PROPERTY -> SpanStyle(color = scheme.secondary)
                }
                addStyle(
                    style,
                    span.start.coerceIn(0, code.length),
                    span.end.coerceIn(0, code.length),
                )
            }
        }
    }
}

@Composable
private fun MarkdownImageView(image: MdBlock.Image) {
    val uriHandler = LocalUriHandler.current
    val url = normalizeUrl(image.url)
    if (url == null) {
        Text(
            text = image.alt.ifBlank { image.url },
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    val cache = MarkdownImageCache.cache
    var bitmap by remember(url) { mutableStateOf(cache.get(url)) }
    var failed by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        if (bitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.Default) {
            val bytes = runCatching { WebTools.fetchImage(url) }.getOrNull()
                ?: return@withContext null
            decodeImage(bytes)
        }
        if (loaded == null) {
            failed = true
        } else {
            cache.put(url, loaded)
            bitmap = loaded
        }
    }
    val current = bitmap
    when {
        current != null -> Column {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val ratio = current.width.toFloat() / current.height.coerceAtLeast(1)
                val height = (maxWidth / ratio).coerceAtMost(360.dp)
                Image(
                    bitmap = current,
                    contentDescription = image.alt.ifBlank { null },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(height)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            runCatching { uriHandler.openUri(url) }
                        },
                )
            }
            if (image.alt.isNotBlank()) {
                Text(
                    text = image.alt,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        failed -> Text(
            text = markdownAnnotated(
                listOf(
                    MdInline.Link(
                        children = listOf(MdInline.Text(image.alt.ifBlank { url })),
                        url = url,
                    ),
                ),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        else -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.width(22.dp),
                strokeWidth = 2.dp,
            )
        }
    }
}

private fun decodeImage(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    if (bounds.outWidth > 12000 || bounds.outHeight > 12000) return null
    var sample = 1
    while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

private object MarkdownImageCache {
    val cache = object : LruCache<String, ImageBitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }
}

private fun normalizeUrl(url: String): String? {
    val value = url.trim()
    if (value.isEmpty()) return null
    if (value.startsWith("www.")) return "https://$value"
    if (value.contains('@') && !value.contains('/')) return "mailto:$value"
    return when {
        value.startsWith("https://") -> value
        value.startsWith("http://") -> value
        value.startsWith("mailto:") -> value
        else -> null
    }
}

internal sealed interface MdBlock {
    data class Paragraph(val inlines: List<MdInline>) : MdBlock
    data class Heading(val level: Int, val inlines: List<MdInline>) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class ListBlock(val items: List<MdItem>) : MdBlock
    data class Table(
        val header: List<List<MdInline>>,
        val rows: List<List<List<MdInline>>>,
        val align: List<TextAlign>,
    ) : MdBlock
    data object Rule : MdBlock
    data class Html(val text: String) : MdBlock
    data class Image(val alt: String, val url: String) : MdBlock
}

internal data class MdItem(
    val marker: String,
    val blocks: List<MdBlock>,
)

internal sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Strong(val children: List<MdInline>) : MdInline
    data class Emph(val children: List<MdInline>) : MdInline
    data class Strike(val children: List<MdInline>) : MdInline
    data class Code(val text: String) : MdInline
    data class Link(val children: List<MdInline>, val url: String) : MdInline
    data class Image(val alt: String, val url: String) : MdInline
    data object SoftBreak : MdInline
    data object HardBreak : MdInline
}

