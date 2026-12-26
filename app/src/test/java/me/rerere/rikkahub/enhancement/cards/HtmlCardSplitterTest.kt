package me.rerere.rikkahub.enhancement.cards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlCardSplitterTest {
    @Test
    fun streamsClosedFencesBeforeProseOrAnIncompleteSecondCard() {
        val html = "<div class='card'>Ready</div>"
        val svg = "<svg><circle r='5'/></svg>"
        for ((language, body) in listOf(
            "rikka-card" to html, "html-card" to html, "rikka-status" to html,
            "svg" to svg, "svg-card" to svg, "html" to html, "htm" to html,
        )) {
            val closed = "```$language\n$body\n```"
            val expected = HtmlCardSplitter.split(closed, autoRenderFencedHtml = true).single()
            assertTrue(expected is MessagePiece.HtmlCard)
            for (tail in listOf("", "\nMore text", "\n```rikka-card\n$html", "\n<div class='loading'>")) {
                val pieces = HtmlCardSplitter.split(closed + tail, autoRenderFencedHtml = true, streaming = true)
                assertEquals(expected, pieces.first())
                assertEquals(if (tail.isEmpty()) emptyList() else listOf(MessagePiece.Markdown(tail)), pieces.drop(1))
            }
        }
    }

    @Test
    fun leavesIncompleteCardsInStreamingMarkdown() {
        for (content in listOf("```rikka-card\n<div class='card'>Ready</div>", "<div class='card'>Loading")) {
            assertEquals(listOf(MessagePiece.Markdown(content)), HtmlCardSplitter.split(content, streaming = true))
        }
    }

    @Test
    fun holdsInnerCardsUntilTheStreamingDetailsCloses() {
        val prefix = "```rikka-card\n<div>Earlier card</div>\n```"
        val openDetails = "\n\n<details open><summary>Preview</summary>\n\n"
        for (body in listOf("```rikka-card\n<div>Nested card</div>\n```", "<svg><circle r='5'/></svg>")) {
            val tail = "$openDetails$body\n"
            val firstCard = HtmlCardSplitter.split(prefix, streaming = true).single()
            assertTrue(firstCard is MessagePiece.HtmlCard)
            assertEquals(listOf(firstCard, MessagePiece.Markdown(tail)), HtmlCardSplitter.split(prefix + tail, streaming = true))

            val closed = HtmlCardSplitter.split("$prefix$tail</details>", streaming = true)
            assertEquals(firstCard, closed.first())
            assertEquals("Preview", (closed.last() as MessagePiece.HtmlCard).title)
        }
    }

    @Test
    fun holdsStreamingHtmlInsideAnUnclosedInlineCodeSpan() {
        val open = "Use ``<svg><circle r='5'/></svg>"
        assertEquals(listOf(MessagePiece.Markdown(open)), HtmlCardSplitter.split(open, streaming = true))
        assertTrue(HtmlCardSplitter.split(open).any { it is MessagePiece.HtmlCard })

        val closed = "$open``\n\n"
        val fence = "```rikka-card\n<div>Ready</div>\n```"
        val pieces = HtmlCardSplitter.split(closed + fence, streaming = true)
        assertEquals(MessagePiece.Markdown(closed), pieces.first())
        assertTrue(pieces.last() is MessagePiece.HtmlCard)
    }

    @Test
    fun holdsLeadingAssetsUntilTheirStreamingBodyIsComplete() {
        val style = "<style>.card { color: red; }</style>"
        val script = "<script>document.title = 'Ready';</script>"
        val body = "<div class='card'><button>Ready</button>"
        for (assets in listOf(style, script, style + script)) {
            assertEquals(listOf(MessagePiece.Markdown(assets)), HtmlCardSplitter.split(assets, streaming = true))

            val open = assets + body
            assertEquals(listOf(MessagePiece.Markdown(open)), HtmlCardSplitter.split(open, streaming = true))

            val closed = "$open</div>"
            val expected = HtmlCardSplitter.split(closed).single()
            assertTrue(expected is MessagePiece.HtmlCard)
            assertEquals(
                listOf(expected, MessagePiece.Markdown("\nMore text")),
                HtmlCardSplitter.split("$closed\nMore text", streaming = true),
            )
        }
    }

    @Test
    fun waitsForAdjacentScriptOrStyleBeforeStreamingABareCard() {
        val html = "<div class='card'><button>Ready</button></div>"
        val script = "<script type='text/javascript'>document.title = 'Ready';</script>"
        val style = "<style>.card { color: red; }</style>"
        for (tail in listOf("", "\n  ", "<", "<s", "<SC", "<scr", "<scri", "<scrip", "<script", "<script ", "<script>wait", "<st", "<sty", "<styl", "<style", "<style/", "<style>.card", script, style)) {
            val content = html + tail
            assertEquals(tail, listOf(MessagePiece.Markdown(content)), HtmlCardSplitter.split(content, streaming = true))
        }
        for (assets in listOf("", script, style, style + script)) {
            val card = HtmlCardSplitter.split(html + assets).single()
            assertTrue(card is MessagePiece.HtmlCard)
            assertEquals(
                listOf(card, MessagePiece.Markdown("\nMore text")),
                HtmlCardSplitter.split("$html$assets\nMore text", streaming = true),
            )
        }
        for (tail in listOf("<scripture>", "<styles>")) {
            assertTrue(HtmlCardSplitter.split(html + tail, streaming = true).first() is MessagePiece.HtmlCard)
        }
    }

    @Test
    fun streamsClosedDetailsAndDocumentsAtTheEndOfTheMessage() {
        val html = "<div class='card'>Ready</div>"
        for (content in listOf("<details><summary>Preview</summary>$html</details>", "<!doctype html><html><body>$html</body></html>")) {
            val card = HtmlCardSplitter.split(content).single()
            assertTrue(card is MessagePiece.HtmlCard)
            assertEquals(card, HtmlCardSplitter.split(content, streaming = true).single())
        }
        val svg = "<svg><circle r='5'/></svg>"
        assertEquals(listOf(MessagePiece.Markdown(svg)), HtmlCardSplitter.split(svg, streaming = true))
        assertEquals(HtmlCardSplitter.split(svg).single(), HtmlCardSplitter.split("$svg\nMore text", streaming = true).first())
    }

    @Test
    fun keepsEarlierCardAtTheSamePieceIndexAsContentIsAppended() {
        val firstCard = "Before\n\n```rikka-card\n<div>First</div>\n```"
        val firstPieces = HtmlCardSplitter.split(firstCard, streaming = true)
        assertTrue(firstPieces[1] is MessagePiece.HtmlCard)
        for (tail in listOf("\n\nMore", "\n\nMore\n\n```html-card\n<div>Second</div>", "\n\nMore\n\n```html-card\n<div>Second</div>\n```")) {
            val pieces = HtmlCardSplitter.split(firstCard + tail, streaming = true)
            assertEquals(firstPieces, pieces.take(2))
        }
    }

    @Test
    fun promotesFencedSvgWithoutEnablingFencedHtml() {
        val titled = "<svg><title>Chart</title><path d='M0 0'/></svg>"
        val untitled = "<SVG viewBox='0 0 10 10'/>"
        assertEquals(
            MessagePiece.HtmlCard(titled, "Chart", sourceLanguage = "svg"),
            HtmlCardSplitter.split("```svg\n$titled\n```").single(),
        )
        assertEquals(
            MessagePiece.HtmlCard(untitled, "SVG 卡片", sourceLanguage = "svg"),
            HtmlCardSplitter.split("~~~svg-card\n$untitled\n~~~").single(),
        )
    }

    @Test
    fun keepsSvgFencesWithoutAnSvgElementAsMarkdown() {
        val examples = listOf(
            "<div class='chart'>example</div>",
            "<svg-icon></svg-icon>",
            "<svg><circle/>",
            "<svg><svg/></svg",
            "<svg><svg></svg>",
            "<svg></svg><svg>",
            "</svg><svg></svg>",
            "<!-- <svg/> -->",
            "<script>const example = '<svg/>';</script>",
        )
        for (body in examples) {
            val fenced = "```svg\n$body\n```"
            assertEquals(
                listOf(MessagePiece.Markdown(fenced)),
                HtmlCardSplitter.split(fenced, autoRenderFencedHtml = true)
            )
        }
    }

    @Test
    fun promotesStandaloneSvgWithAViewBoxOrGraphicElement() {
        val withViewBox = "<svg viewBox='0 0 10 10'></svg>"
        val withCircle = "<svg><circle r='5'/></svg>"
        for (svg in listOf(withViewBox, withCircle)) {
            assertEquals(
                MessagePiece.HtmlCard(svg, "SVG 卡片", sourceLanguage = "svg"),
                HtmlCardSplitter.split(svg).single(),
            )
        }
        assertEquals(
            MessagePiece.HtmlCard(withCircle, "Diagram", sourceLanguage = "svg"),
            HtmlCardSplitter.split("<!-- title: Diagram -->\n$withCircle").single(),
        )
        val mixedWithScript = "$withViewBox<script>console.log(1)</script>"
        assertEquals(
            MessagePiece.HtmlCard(mixedWithScript, "HTML 卡片", sourceLanguage = "html"),
            HtmlCardSplitter.split(mixedWithScript).single(),
        )
    }

    @Test
    fun detailsUsesSvgSourceLanguageOnlyWhenEveryCardIsSvg() {
        val svg = "<svg><circle r='5'/></svg>"
        val html = "<div class='chart'>Legend</div>"
        assertEquals(
            MessagePiece.HtmlCard(svg, "Diagram", collapsedByDefault = true, sourceLanguage = "svg"),
            HtmlCardSplitter.split("<details><summary>Diagram</summary>\n```svg\n$svg\n```\n</details>").single(),
        )
        assertEquals(
            MessagePiece.HtmlCard("$svg\n$svg", "Diagram", sourceLanguage = "html"),
            HtmlCardSplitter.split("<details open><summary>Diagram</summary>$svg$svg</details>").single(),
        )
        assertEquals(
            MessagePiece.HtmlCard("$svg\n$html", "Diagram"),
            HtmlCardSplitter.split("<details open><summary>Diagram</summary>$svg$html</details>").single(),
        )
    }

    @Test
    fun protectsNestedFencesAndIndentedExamplesBeforeRealCards() {
        val example = "<div class='example'>Sample</div>"
        val card = "<div class='card'>Card</div>"
        val examples = listOf(
            "> ~~~html\n> $example\n> ~~~",
            "  - ```html\n    $example\n    ```",
            "- Item\n\n  ```html\n  $example\n  ```",
            "- Item\n\n    > ~~~html\n    > $example\n    > ~~~",
            ">     $example",
            "    $example",
            "\t$example",
        )
        for (code in examples) {
            val prose = "$code\n\n"
            assertEquals(
                listOf(MessagePiece.Markdown(prose), MessagePiece.HtmlCard(card, "HTML 卡片")),
                HtmlCardSplitter.split(prose + card),
            )
        }
    }

    @Test
    fun codeExamplesCannotSupplyClosingTagsForRawCards() {
        val text = "<div class='card'>\n\n> ~~~html\n> </div>\n> ~~~"
        assertEquals(listOf(MessagePiece.Markdown(text)), HtmlCardSplitter.split(text))
    }

    @Test
    fun doesNotExecuteAnIndentedMarkdownExampleBetweenRawHtmlTags() {
        val text = "<div class='card'>\n\n    <script>document.title = 'Sample'</script>\n\n</div>"
        assertEquals(listOf(MessagePiece.Markdown(text)), HtmlCardSplitter.split(text))
    }

    @Test(timeout = 2000)
    fun repeatedDoctypesWithoutBodiesRemainMarkdown() {
        for (prefix in listOf("<!doctype html>\n", "<!doctype html\n")) {
            val text = prefix.repeat(15_000)
            assertEquals(listOf(MessagePiece.Markdown(text)), HtmlCardSplitter.split(text))
        }
        val document = "<!doctype html><head></head><body>Card</body>"
        assertEquals(MessagePiece.HtmlCard(document, "HTML 卡片"), HtmlCardSplitter.split(document).single())
    }

    @Test
    fun groupsTrailingScriptsAndStylesWithTheContainer() {
        val style = "<style>.card{color:red}</style>"
        val container = """<div class="card">A</div>"""
        val script = "<script>document.title = 'A'</script>"
        val html = style + container + script + style
        assertEquals(html, (HtmlCardSplitter.split(html).single() as MessagePiece.HtmlCard).html)

        val first = style + "<div>A</div>"
        val second = style + "<div>B</div>"
        val pieces = HtmlCardSplitter.split(first + second).filterIsInstance<MessagePiece.HtmlCard>()
        assertEquals(listOf(first, second), pieces.map { it.html })
    }

    @Test
    fun inlineCodeTagMentionsBeforeCardDoNotBreakStyleOrScriptIndexing() {
        val prose = "Uses `<style>` + `<div>` + `<script>` tags:\n\n"
        val card = "<style>.hud{color:red}</style><div class=\"hud\">OK</div><script>console.log(1)</script>"
        val pieces = HtmlCardSplitter.split(prose + card)
        assertEquals(
            listOf(
                MessagePiece.Markdown(prose),
                MessagePiece.HtmlCard(card, "HTML 卡片"),
            ),
            pieces,
        )
    }

    @Test
    fun leavesDetailsWithMixedContentInMarkdown() {
        val mixed = "<details><summary>Demo</summary><div class=\"box\" style=\"color:red\">hi</div>" +
            "\n\n```html\n<div>code example</div>\n```\n</details>"
        assertEquals(listOf(MessagePiece.Markdown(mixed)), HtmlCardSplitter.split(mixed))
        assertEquals(listOf(MessagePiece.Markdown(mixed)), HtmlCardSplitter.split(mixed, autoRenderFencedHtml = true))
    }

    @Test(timeout = 500)
    fun handlesRepeatedUnclosedContainersWithoutRescanning() {
        val malformed = "<div>".repeat(2_000)
        assertEquals(listOf(MessagePiece.Markdown(malformed)), HtmlCardSplitter.split(malformed))
    }

    @Test
    fun splitsConsecutiveCardsAndPreservesProse() {
        val first = "<style>.x { color: red }</style><div><h2>First</h2></div>"
        val second = "<style>.y { color: blue }</style><section><h3>Second</h3></section>"
        assertEquals(
            listOf(
                MessagePiece.Markdown("Before\n"),
                MessagePiece.HtmlCard(first, "First"),
                MessagePiece.HtmlCard(second, "Second"),
                MessagePiece.Markdown("\nAfter")
            ),
            HtmlCardSplitter.split("Before\n$first$second\nAfter"),
        )
    }

    @Test
    fun keepsProgrammingExamplesInMarkdown() {
        val examples = listOf(
            "```xml\n<div class='example'>Example</div>\n```",
            "```html\n<div class='example'>Example</div>\n```",
            "A `<div class='example'>Example</div>` example",
            "<br><span style='color:red'>Hi</span><b>bold</b>",
            "<details><summary>Note</summary>plain text</details>",
        )
        examples.forEach { assertEquals(listOf(MessagePiece.Markdown(it)), HtmlCardSplitter.split(it)) }
        assertTrue(HtmlCardSplitter.split(examples[1], autoRenderFencedHtml = true).single() is MessagePiece.HtmlCard)
        assertTrue(HtmlCardSplitter.split(examples[1].replace("html", "html-card")).single() is MessagePiece.HtmlCard)
    }

    @Test
    fun detailsUseTitleAndRespectFencedHtmlPolicy() {
        val body = "```html\n<div>Example</div>\n```"
        val wrapped = "<details><summary>Status &amp; totals</summary>\n$body\n</details>"
        assertEquals(listOf(MessagePiece.Markdown(wrapped)), HtmlCardSplitter.split(wrapped))
        val card = HtmlCardSplitter.split(wrapped, true).single() as MessagePiece.HtmlCard
        assertEquals("Status & totals", card.title)
        assertTrue(card.collapsedByDefault)
        assertFalse((HtmlCardSplitter.split(wrapped.replace("<details>", "<details open>"), true).single()
            as MessagePiece.HtmlCard).collapsedByDefault)
    }

    @Test
    fun escapedDocumentsAndFragmentsRestoreHtml() {
        val html = "<!DOCTYPE html><html><head><title>Widget</title></head><body>Hi</body></html>"
        val escaped = html.replace("<", "&lt;").replace(">", "&gt;")
        val pieces = HtmlCardSplitter.split("$escaped\nDone")
        assertEquals(MessagePiece.HtmlCard(html, "Widget"), pieces.first())
        assertEquals(MessagePiece.Markdown("\nDone"), pieces.last())
        val fragment = "&lt;style&gt;h2 { color: red }&lt;/style&gt;&lt;div&gt;&lt;h2&gt;Status&lt;/h2&gt;&lt;/div&gt;"
        assertEquals("Status", (HtmlCardSplitter.split(fragment).single() as MessagePiece.HtmlCard).title)
        assertEquals(2, HtmlCardSplitter.split("$escaped$fragment").filterIsInstance<MessagePiece.HtmlCard>().size)
    }

    @Test
    fun recognizesNestedUiAndReadsOnlyActualAttributes() {
        val html = "<div><h2>Title</h2><ul><li>Item</li></ul></div>"
        assertEquals(MessagePiece.HtmlCard(html, "Title"), HtmlCardSplitter.split(html).single())
        val plain = "<div data-note='something class=sample'>Example</div>"
        assertEquals(MessagePiece.Markdown(plain), HtmlCardSplitter.split(plain).single())
        val wrapped = "<details data-note=' open '><summary>Status</summary>$html</details>"
        assertTrue((HtmlCardSplitter.split(wrapped).single() as MessagePiece.HtmlCard).collapsedByDefault)
    }

    @Test
    fun streamingHoldsWidgetsInsideUnclosedContainersAndDocuments() {
        val unclosedContainer = """<div class="card"><button>Ready</button>"""
        assertEquals(
            listOf(MessagePiece.Markdown(unclosedContainer)),
            HtmlCardSplitter.split(unclosedContainer, streaming = true),
        )
        val unclosedForm = """<form><button>Submit</button>"""
        assertEquals(
            listOf(MessagePiece.Markdown(unclosedForm)),
            HtmlCardSplitter.split(unclosedForm, streaming = true),
        )
        val unclosedDoc = """<!doctype html><html><body><button>Ready</button>"""
        assertEquals(
            listOf(MessagePiece.Markdown(unclosedDoc)),
            HtmlCardSplitter.split(unclosedDoc, streaming = true),
        )
    }

    @Test
    fun streamingStandaloneStyleSeparatedByProseDoesNotBlockFollowingClosedCard() {
        val text = "<style>.x { color:red }</style>\n\n后续说明\n\n```rikka-card\n<div>Ready</div>\n```"
        val pieces = HtmlCardSplitter.split(text, streaming = true)
        assertEquals(
            listOf(
                MessagePiece.Markdown("<style>.x { color:red }</style>\n\n后续说明\n\n"),
                MessagePiece.HtmlCard("<div>Ready</div>", "HTML 卡片"),
            ),
            pieces,
        )
    }
}
