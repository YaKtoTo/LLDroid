package com.lldroid.agent

import androidx.compose.ui.text.style.TextAlign
import org.commonmark.Extension
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

/**
 * CommonMark + GFM AST -> presentation blocks. Runs off the Android framework,
 * so it can be unit tested on the JVM.
 */
internal object MarkdownBlocks {
    private val parser: Parser = Parser.builder()
        .extensions(
            listOf<Extension>(
                AutolinkExtension.create(),
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create(),
            ),
        )
        .build()

    private const val MAX_DEPTH = 64

    fun parse(text: String): List<MdBlock> {
        if (text.isBlank()) return emptyList()
        val document = parser.parse(text.replace("\r\n", "\n").replace('\r', '\n'))
        return blocks(document, 0)
    }

    private fun blocks(parent: Node, depth: Int): List<MdBlock> {
        if (depth > MAX_DEPTH) return emptyList()
        val out = ArrayList<MdBlock>()
        var child = parent.firstChild
        while (child != null) {
            block(child, depth + 1)?.let { out += it }
            child = child.next
        }
        return out
    }

    private fun block(node: Node, depth: Int): MdBlock? = when (node) {
        is Heading -> MdBlock.Heading(
            level = node.level,
            inlines = trimTrailingBreaks(inlines(node, depth)),
        )
        is Paragraph -> {
            val items = trimTrailingBreaks(inlines(node, depth))
            val image = items.singleOrNull() as? MdInline.Image
            when {
                image != null -> MdBlock.Image(alt = image.alt, url = image.url)
                items.isEmpty() -> null
                else -> MdBlock.Paragraph(items)
            }
        }
        is BulletList -> list(node, ordered = false, start = 1, depth = depth)
        is OrderedList -> list(node, ordered = true, start = node.markerStartNumber ?: 1, depth = depth)
        is BlockQuote -> MdBlock.Quote(blocks(node, depth + 1))
        is FencedCodeBlock -> MdBlock.Code(
            language = node.info?.trim()?.substringBefore(' ').orEmpty(),
            code = node.literal.removeSuffix("\n"),
        )
        is IndentedCodeBlock -> MdBlock.Code(
            language = "",
            code = node.literal.removeSuffix("\n"),
        )
        is ThematicBreak -> MdBlock.Rule
        is HtmlBlock -> MdBlock.Html(node.literal.trim())
        is TableBlock -> table(node, depth)
        else -> null
    }

    private fun list(node: Node, ordered: Boolean, start: Int, depth: Int): MdBlock.ListBlock {
        val items = ArrayList<MdItem>()
        var number = start
        var child = node.firstChild
        while (child != null) {
            if (child is ListItem) {
                var checked: Boolean? = null
                var markerNode = child.firstChild
                while (markerNode != null) {
                    if (markerNode is TaskListItemMarker) checked = markerNode.isChecked
                    markerNode = markerNode.next
                }
                val marker = when {
                    checked == true -> "☑"
                    checked == false -> "☐"
                    ordered -> "$number."
                    else -> "•"
                }
                number++
                val itemBlocks = ArrayList<MdBlock>()
                var itemChild = child.firstChild
                while (itemChild != null) {
                    if (itemChild !is TaskListItemMarker) {
                        block(itemChild, depth + 1)?.let { itemBlocks += it }
                    }
                    itemChild = itemChild.next
                }
                items += MdItem(marker = marker, blocks = itemBlocks)
            }
            child = child.next
        }
        return MdBlock.ListBlock(items)
    }

    private fun table(node: TableBlock, depth: Int): MdBlock.Table? {
        if (depth > MAX_DEPTH) return null
        var header = emptyList<List<MdInline>>()
        var align = emptyList<TextAlign>()
        val rows = ArrayList<List<List<MdInline>>>()
        var section = node.firstChild
        while (section != null) {
            var row = section.firstChild
            while (row != null) {
                if (row is TableRow) {
                    val cells = ArrayList<TableCell>()
                    var cell = row.firstChild
                    while (cell != null) {
                        if (cell is TableCell) cells += cell
                        cell = cell.next
                    }
                    if (cells.isNotEmpty() && cells.first().isHeader) {
                        header = cells.map { inlines(it, depth + 1) }
                        align = cells.map { it.alignment.toTextAlign() }
                    } else if (cells.isNotEmpty()) {
                        rows += cells.map { inlines(it, depth + 1) }
                    }
                }
                row = row.next
            }
            section = section.next
        }
        if (header.isEmpty()) return null
        return MdBlock.Table(header = header, rows = rows, align = align)
    }

    private fun inlines(parent: Node, depth: Int = 0): List<MdInline> {
        if (depth > MAX_DEPTH) return emptyList()
        val out = ArrayList<MdInline>()
        var child = parent.firstChild
        while (child != null) {
            when (child) {
                is Text -> out += MdInline.Text(child.literal)
                is Emphasis -> out += MdInline.Emph(inlines(child, depth + 1))
                is StrongEmphasis -> out += MdInline.Strong(inlines(child, depth + 1))
                is Strikethrough -> out += MdInline.Strike(inlines(child, depth + 1))
                is Code -> out += MdInline.Code(child.literal)
                is Link -> out += MdInline.Link(
                    children = inlines(child, depth + 1),
                    url = child.destination.orEmpty(),
                )
                is Image -> out += MdInline.Image(
                    alt = collectText(child),
                    url = child.destination.orEmpty(),
                )
                is SoftLineBreak, is HardLineBreak -> out += MdInline.SoftBreak
                is HtmlInline -> out += MdInline.Text(child.literal)
                else -> if (child.firstChild != null) out += inlines(child, depth + 1)
            }
            child = child.next
        }
        return out
    }

    private fun collectText(node: Node): String {
        val sb = StringBuilder()
        val stack = ArrayDeque<Pair<Node, Int>>()
        node.firstChild?.let { stack.add(it to 0) }
        while (stack.isNotEmpty()) {
            val (cur, depth) = stack.removeLast()
            if (depth > MAX_DEPTH) continue
            when (cur) {
                is Text -> sb.append(cur.literal)
                is Code -> sb.append(cur.literal)
                else -> {
                    var child = cur.firstChild
                    while (child != null) {
                        stack.add(child to depth + 1)
                        child = child.next
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun TableCell.Alignment?.toTextAlign(): TextAlign = when (this) {
        TableCell.Alignment.CENTER -> TextAlign.Center
        TableCell.Alignment.RIGHT -> TextAlign.End
        else -> TextAlign.Start
    }

    private fun trimTrailingBreaks(inlines: List<MdInline>): List<MdInline> {
        var end = inlines.size
        while (end > 0) {
            val last = inlines[end - 1]
            if (last is MdInline.SoftBreak || last is MdInline.HardBreak) end-- else break
        }
        return if (end == inlines.size) inlines else inlines.subList(0, end)
    }
}
