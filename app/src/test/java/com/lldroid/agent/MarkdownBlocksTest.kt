package com.lldroid.agent

import androidx.compose.ui.text.style.TextAlign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownBlocksTest {
    @Test
    fun headings() {
        val blocks = MarkdownBlocks.parse("# One\n\n### Three")
        assertEquals(2, blocks.size)
        assertEquals(1, (blocks[0] as MdBlock.Heading).level)
        assertEquals(3, (blocks[1] as MdBlock.Heading).level)
    }

    @Test
    fun inlineStylesAndLink() {
        val paragraph = MarkdownBlocks.parse(
            "**bold** *italic* [site](https://example.com)",
        ).single() as MdBlock.Paragraph
        assertTrue(paragraph.inlines.any { it is MdInline.Strong })
        assertTrue(paragraph.inlines.any { it is MdInline.Emph })
        val link = paragraph.inlines.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://example.com", link.url)
    }

    @Test
    fun tableAlignment() {
        val table = MarkdownBlocks.parse(
            "| A | B |\n|:--|--:|\n| 1 | 2 |",
        ).single() as MdBlock.Table
        assertEquals(2, table.header.size)
        assertEquals(TextAlign.Start, table.align[0])
        assertEquals(TextAlign.End, table.align[1])
        assertEquals(1, table.rows.size)
    }

    @Test
    fun taskListMarkers() {
        val list = MarkdownBlocks.parse(
            "- [x] done\n- [ ] todo",
        ).single() as MdBlock.ListBlock
        assertEquals("☑", list.items[0].marker)
        assertEquals("☐", list.items[1].marker)
    }

    @Test
    fun fencedCode() {
        val code = MarkdownBlocks.parse(
            "```kotlin\nfun main() {}\n```",
        ).single() as MdBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals("fun main() {}", code.code)
    }

    @Test
    fun imageParagraphBecomesImageBlock() {
        val block = MarkdownBlocks.parse(
            "![alt](https://example.com/a.png)",
        ).single()
        assertTrue(block is MdBlock.Image)
        assertEquals("alt", (block as MdBlock.Image).alt)
        assertEquals("https://example.com/a.png", block.url)
    }

    @Test
    fun referenceLinkResolves() {
        val paragraph = MarkdownBlocks.parse(
            "[site][id]\n\n[id]: https://example.com",
        ).single() as MdBlock.Paragraph
        val link = paragraph.inlines.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://example.com", link.url)
    }

    @Test
    fun plainTextAndEmpty() {
        assertTrue(MarkdownBlocks.parse("").isEmpty())
        val paragraph = MarkdownBlocks.parse("hello").single() as MdBlock.Paragraph
        assertEquals("hello", (paragraph.inlines.single() as MdInline.Text).text)
    }
}
