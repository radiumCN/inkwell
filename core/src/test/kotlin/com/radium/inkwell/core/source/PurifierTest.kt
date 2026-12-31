package com.radium.inkwell.core.source

import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.BookParagraphStyle
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.core.model.TextColorSpan
import com.radium.inkwell.core.model.TextLink
import com.radium.inkwell.core.model.textOrNull
import com.radium.inkwell.core.parser.html.HtmlToElements
import org.jsoup.Jsoup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 净化器的**时间上限**。
 *
 * 这里测的不是"净化对不对"，而是"净化会不会永远不返回"。区别很要紧：Java 正则的灾难性回溯
 * 不抛异常、不响应线程中断，`runCatching` 接不住它，`withTimeout` 也打断不了它 ——
 * 它就是不返回。而净化是在 `ReaderViewModel` 的 engineMutex 里跑的，一旦空转，
 * 锁死的是此后**所有**章节的加载，不只当前这一章。
 *
 * 所以下面的用例必须用真正会指数级回溯的规则来跑：如果保护失效，测试的表现是**挂住**
 * （而不是断言失败）—— 这正是它要防的那个症状。
 *
 * **选这条规则是实测出来的，别随手换成教科书上那些。** JDK 21 已经把经典例子
 * （`(a+)+$`、`(x+x+)+y`、`(a*)*b`、`^(\w+\s?)*$`）全优化掉了，实测一律 0~2ms 返回 ——
 * 拿它们当用例，测试会绿得毫无意义（保护根本没被触发过）。下面这条实测仍是指数级：
 * 输入每加 4 个字符耗时约 ×8（n=22→282ms，n=26→2278ms）。
 */
class PurifierTest {
    @Test fun simplifiedRulesReuseOnlyUnchangedInputWithinOneRun() {
        val purifier = Purifier.strict(listOf("无关", "广告", "后来", "最后").map {
            PurifyRule(it, if (it == "后来") "最後" else "", isRegex = false, matchSimplified = true)
        })
        val calls = mutableListOf<String>()
        fun project(s: String): Purifier.TextProjection {
            calls += s
            return Purifier.TextProjection(s.replace("後", "后")) { it }
        }
        repeat(2) {
            assertEquals("正文", purifier.apply("後来正文", ::project))
        }
        assertEquals(listOf("後来正文", "最後正文", "後来正文", "最後正文"), calls)
    }

    @Test
    fun `rich text ranges and anchors follow prefix removal in headings and paragraphs`() {
        val link = TextLink(3, 5, LinkTarget.Internal(1, "a"))
        val color = TextColorSpan(3, 4, 0xffaa0000.toInt())
        val note = FootnoteRef(5, 6, "other#n", fallbackTarget = LinkTarget.Internal(2, "n"))
        val paragraph = ContentElement.Paragraph(
            "广告 文字①", colorSpans = listOf(color), links = listOf(link), footnotes = listOf(note),
        )
        val heading = ContentElement.Heading(2, "广告 文字", colorSpans = listOf(color), links = listOf(link))
        val input = ChapterContent(
            listOf(heading, paragraph), anchors = mapOf("a" to 1, "h" to 0), anchorOffsets = mapOf("a" to 4, "h" to 4),
        )
        val shiftedColors = listOf(color.copy(start = 0, endExclusive = 1))
        val shiftedLinks = listOf(link.copy(start = 0, endExclusive = 2))
        for (rule in listOf(PurifyRule("广告", "", isRegex = false), PurifyRule("(?s)广告", ""))) {
            val cleaned = Purifier.strict(listOf(rule)).apply(input)
            assertEquals(heading.copy(text = "文字", colorSpans = shiftedColors, links = shiftedLinks), cleaned.elements[0])
            assertEquals(
                paragraph.copy(
                    text = "文字①", colorSpans = shiftedColors, links = shiftedLinks,
                    footnotes = listOf(note.copy(start = 2, endExclusive = 3)),
                ),
                cleaned.elements[1],
            )
            assertEquals(mapOf("a" to 1, "h" to 1), cleaned.anchorOffsets)
        }
        assertEquals(input, Purifier.strict(listOf(PurifyRule("(?s)无匹配", ""))).apply(input))
    }

    @Test
    fun `nested colored links annotations and anchors follow captures across new lines`() {
        val target = LinkTarget.External("https://example.com")
        val paragraph = ContentElement.Paragraph(
            "甲乙丙①", ruby = listOf(RubyAnnotation(1, 2, "yǐ")),
            links = listOf(TextLink(0, 3, target)), colorSpans = listOf(TextColorSpan(1, 2, 123)),
            footnotes = listOf(FootnoteRef(3, 4, "fn")),
        )
        val rule = PurifyRule("(?s)(甲)(乙丙①)", "\$1\n新\$2")
        for (elements in listOf(listOf(paragraph), listOf(paragraph, ContentElement.Code("code")))) {
            val input = ChapterContent(elements, anchors = mapOf("a" to 0), anchorOffsets = mapOf("a" to 2))
            val result = Purifier.strict(listOf(rule)).apply(input)
            assertEquals(ContentElement.Paragraph("甲", links = listOf(TextLink(0, 1, target))), result.elements[0])
            assertEquals(paragraph.copy(text = "新乙丙①", links = listOf(TextLink(1, 3, target))), result.elements[1])
            assertEquals(1, result.anchors["a"])
            assertEquals(2, result.anchorOffsets["a"])
        }
    }

    @Test
    fun `partial edits keep a clickable link intact when paragraphs merge`() {
        val target = LinkTarget.Internal(0, "a")
        val input = ChapterContent(
            listOf(
                ContentElement.Paragraph("前段"),
                ContentElement.Paragraph("甲广告乙", links = listOf(TextLink(0, 4, target))),
            ),
            anchors = mapOf("a" to 1),
        )
        val cleaned = Purifier.strict(listOf(PurifyRule("\n", ""), PurifyRule("广告", ""), PurifyRule("甲乙", "正文"))).apply(input)
        assertEquals(ContentElement.Paragraph("前段正文", links = listOf(TextLink(2, 4, target))), cleaned.elements.single())
        assertEquals(0, cleaned.anchors["a"])
        assertEquals(2, cleaned.anchorOffsets["a"])
    }

    @Test
    fun `anchor on deleted text stays with the following passage`() {
        val input = ChapterContent(
            listOf(ContentElement.Paragraph("前文广告下文", links = listOf(TextLink(2, 4, LinkTarget.Internal(1))))),
            anchors = mapOf("a" to 0),
            anchorOffsets = mapOf("a" to 2),
        )
        val cleaned = Purifier.strict(listOf(PurifyRule("广告", ""), PurifyRule("前文", "前面的文字"))).apply(input)
        assertEquals(ContentElement.Paragraph("前面的文字下文"), cleaned.elements.single())
        assertEquals(5, cleaned.anchorOffsets["a"])
    }

    @Test
    fun `icon note follows image after removal of another note`() {
        val image = InlineImage(3, ContentElement.Image("icon.png"))
        val icon = FootnoteRef(3, 3, "icon", inlineImageIndex = 0)
        val paragraph = ContentElement.Paragraph(
            "①正文", inlineImages = listOf(image), footnotes = listOf(FootnoteRef(0, 1, "fn"), icon),
        )
        val result = Purifier.strict(listOf(PurifyRule("①", ""))).apply(listOf(paragraph)).single()
        assertEquals(
            ContentElement.Paragraph(
                "正文", inlineImages = listOf(image.copy(offset = 2)),
                footnotes = listOf(icon.copy(start = 2, endExclusive = 2)),
            ),
            result,
        )
    }

    @Test
    fun `captured bases move with readings and new text never inherits unrelated pinyin`() {
        val p = ContentElement.Paragraph(
            "春风",
            ruby = listOf(RubyAnnotation(0, 1, "chūn"), RubyAnnotation(1, 2, "fēng")),
            bookStyle = BookParagraphStyle(fontScale = 1.45f),
        )
        val rules = listOf(PurifyRule("(?s)(春)(风)", "\$2来了，\$1"), PurifyRule("春", "夏", isRegex = false))
        val purifier = Purifier.strict(rules)
        for (input in listOf(listOf(p), listOf(p, ContentElement.Code("val a = 1")))) {
            val result = purifier.apply(input).first() as ContentElement.Paragraph
            assertEquals("风来了，夏", result.text)
            assertEquals(listOf(RubyAnnotation(0, 1, "fēng")), result.ruby)
            assertEquals(p.bookStyle, result.bookStyle)
        }
    }

    @Test
    fun `legacy ruby and removed code line numbers retain their own ranges through multiline edits`() {
        val before = listOf(
            ContentElement.Paragraph("前春chūn", legacyRubyRanges = listOf(2..5)),
            ContentElement.Paragraph("1print", legacyLineNumbers = listOf(0..0)),
        )
        val after = Purifier.strict(listOf(PurifyRule("(?s)前", "序言"))).apply(before)
        assertEquals(before[0].copy(text = "序言春chūn", legacyRubyRanges = listOf(3..6)), after[0])
        assertEquals(before[1], after[1])
    }


    @Test
    fun multilineRulesCleanEpubHeadingsIndividuallyAndKeepAnchorTargets() {
        val book = parseBook(
            """<p id="a">起</p><h1 id="b">删掉的标题</h1><p id="c">止</p><h2 id="d">标题【广告】</h2><p id="e">正文</p>""",
        )
        val cleaned = Purifier.strict(listOf(
            PurifyRule("(?s)起.*?止", ""),
            PurifyRule("^删掉的标题$", ""),
            PurifyRule("【广告】", "", isRegex = false),
        )).apply(book)

        assertEquals(
            listOf(ContentElement.Paragraph("起"), ContentElement.Paragraph("止"), ContentElement.Heading(2, "标题"), ContentElement.Paragraph("正文")),
            cleaned.elements,
        )
        assertEquals(mapOf("a" to 0, "b" to 1, "c" to 1, "d" to 2, "e" to 3), cleaned.anchors)
    }

    @Test
    fun multilineRulesCrossFromBodyIntoTableAndKeepAnchors() {
        val book = parseBook("""<p>正文 START</p><table><tr><th id="end">END 保留</th></tr></table>""")
        val cleaned = Purifier.strict(listOf(PurifyRule("(?s)START.*?END", ""))).apply(book)

        assertEquals(listOf("正文", "保留"), cleaned.elements.map { it.textOrNull })
        assertEquals(book.anchors, cleaned.anchors)
        assertTrue(cleaned.elements[1] is ContentElement.TableCell)

        val chained = Purifier.strict(listOf(
            PurifyRule("(?s)START.*?END", "中继"),
            PurifyRule("(?s)中继 保留", "续"),
        )).apply(book)
        assertEquals(listOf("正文 续", ""), chained.elements.map { it.textOrNull })
        assertEquals(book.anchors, chained.anchors)
    }

    @Test
    fun multilineRulesCrossFromBodyIntoCodeWithoutLosingCodeFormatting() {
        val book = parseBook("""<p id="body">正文 START</p><pre id="code"><code class="language-kotlin">END 保留

    next</code></pre><p id="after">后文</p>""")
        val originalCode = book.elements.filterIsInstance<ContentElement.Code>().single()
        val cleaned = Purifier.strict(listOf(PurifyRule("(?s)START.*?END", ""))).apply(book)

        assertEquals(listOf(ContentElement.Paragraph("正文"), originalCode.copy(text = " 保留\n\n    next"),
            ContentElement.Paragraph("后文")), cleaned.elements)
        assertEquals(book.anchors, cleaned.anchors)
    }

    @Test
    fun ordinaryParagraphsBesideTablesKeepTheContinuousBlockMatchScope() {
        val book = parseBook("""<p>正文开头</p><p id="body">广告</p>
            <table><tr><th>标签</th><td id="cell"><p>广告</p><p>保留</p></td></tr></table><p>后文</p>""")
        val rules = listOf(PurifyRule("(?s)不存在", ""), PurifyRule("^广告$", ""), PurifyRule("标签", "标签+"))
        val cleaned = Purifier.strict(rules).apply(book)

        assertEquals(listOf("正文开头", "广告", "标签+", "保留", "后文"), cleaned.elements.map { it.textOrNull })
        assertEquals(book.anchors, cleaned.anchors)
    }

    @Test
    fun paddingCellsDoNotAddSeparatorsToMultilineRules() {
        val book = parseBook("""<table><tr><th id="start">START</th></tr>
            <tr><td id="end">END</td><td>保留</td></tr></table>""")
        val cleaned = Purifier.strict(listOf(PurifyRule("START\\nEND", ""))).apply(book)

        assertEquals(listOf("", "", "", "保留"), cleaned.elements.map { it.textOrNull })
        assertEquals(book.anchors, cleaned.anchors)
        assertEquals(4, cleaned.elements.filterIsInstance<ContentElement.TableCell>().size)
    }

    @Test
    fun singleLineRuleMatchesIndividualParagraphsWithinCell() {
        val book = parseBook("""<table><tr><th>标签</th><td id="cell"><p>AD</p><p>保留</p></td></tr></table>""")
        val cleaned = Purifier.strict(listOf(PurifyRule("^AD$", ""))).apply(book)

        assertEquals(listOf("标签", "保留"), cleaned.elements.map { it.textOrNull })
        assertEquals(book.anchors, cleaned.anchors)
        assertTrue(cleaned.elements[1] is ContentElement.TableCell)
    }

    private fun parseBook(html: String): ChapterContent =
        HtmlToElements().convertBook(Jsoup.parse(html).body(), trackAnchors = true)

    @Test
    fun multilineRulesRemoveTextAcrossTableCellsWithoutChangingTheirPositions() {
        val first = ContentElement.TableCell("正文前 附注开始", 0, 2, startsTable = true)
        val second = ContentElement.TableCell("附注结束 正文后", 1, 2)
        val after = ContentElement.Paragraph("表后")
        val anchors = mapOf("first" to 0, "second" to 1, "after" to 2, "end" to 3)
        val input = ChapterContent(
            listOf(first, second, after),
            anchors,
            listOf(ContentElement.Paragraph(first.text), ContentElement.Paragraph(second.text), after),
        )
        val output = Purifier.strict(listOf(PurifyRule("(?s)附注开始.*?附注结束", ""))).apply(input)

        assertEquals(listOf(first.copy(text = "正文前"), second.copy(text = "正文后"), after), output.elements)
        assertEquals(listOf("正文前  正文后", after.text), output.legacyElements?.map { it.textOrNull })
        assertEquals(anchors, output.anchors)
    }

    @Test
    fun multilineTableReplacementKeepsItsStartCellAndSubsequentCellRules() {
        val first = ContentElement.TableCell("保留 删除起点", 0, 2, startsTable = true)
        val second = ContentElement.TableCell("删除终点", 1, 2)
        val third = ContentElement.TableCell("单格", 0, 2)
        val padding = ContentElement.TableCell("", 1, 2)
        val rules = listOf(PurifyRule("(?s)删除起点.*?删除终点", "替换"), PurifyRule("^单格$", "已净化"))

        assertEquals(
            listOf(first.copy(text = "保留 替换"), second.copy(text = ""), third.copy(text = "已净化"), padding),
            Purifier.strict(rules).apply(listOf(first, second, third, padding)),
        )
    }

    @Test
    fun multilineRulesRemapAnchorsAcrossRemovedAndInsertedParagraphs() {
        fun p(text: String) = ContentElement.Paragraph(text)
        val image = ContentElement.Image("pic")
        val input = ChapterContent(
            listOf(p("甲"), p("广告上"), p("广告下"), p("同名"), image, p("同名")),
            mapOf("first" to 0, "ad" to 1, "second" to 3, "image" to 4, "last" to 5, "end" to 6),
        )
        val rules = listOf(
            PurifyRule("广告上\\n广告下\\n", ""),
            PurifyRule("(甲)", "\$1\n乙\n丙"),
        )
        val output = Purifier.strict(rules).apply(input)
        assertEquals(listOf(p("甲"), p("乙"), p("丙"), p("同名"), image, p("同名")), output.elements)
        assertEquals(mapOf("first" to 0, "ad" to 3, "second" to 3, "image" to 4, "last" to 5, "end" to 6), output.anchors)
    }

    @Test
    fun failedMultilineReplacementPreservesPositionsForSubsequentRules() {
        val input = ChapterContent(
            listOf(ContentElement.Paragraph("a"), ContentElement.Paragraph("b"), ContentElement.Paragraph("c")),
            mapOf("c" to 2),
        )
        val rules = listOf(PurifyRule("a\\nb", "\$8"), PurifyRule("a\n", "", isRegex = false))
        assertEquals(1, Purifier.lenient(rules).apply(input).anchors["c"])
        assertEquals(1, Purifier.legado(rules).apply(input).anchors["c"])
    }

    /** 计数重复套 `.*`：JDK 21 上仍会指数级回溯（见类注释的实测数据） */
    private fun pathological() = listOf(PurifyRule(pattern = "(.*,){11}P", replacement = ""))

    /** 无保护时这个规模要跑十几秒；有保护则 1 秒内中止 */
    private val evilText = "a,".repeat(30)

    @Test
    fun `病态正则在预算内中止，而不是永远空转`() {
        val started = System.nanoTime()
        assertFailsWith<PurifyTimeoutException> {
            Purifier.lenient(pathological()).apply(evilText)
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        // 预算 1 秒，给一倍余量兜住 CI 上的抖动；真正的失败模式是跑不到这行
        assertTrue(elapsedMs < 2 * Purifier.BUDGET_MS, "应在预算内中止，实测 ${elapsedMs}ms")
    }

    @Test
    fun `超时不被宽松模式吞掉 —— 否则整章静默变成未净化`() {
        // lenient 的本意是"某条规则写错就跳过它"，但超时是整章级别的降级信号：
        // 若被当成"跳过这条"，后面每条规则都会立刻再超时一次，最后静默返回原文。
        val rules = pathological() + PurifyRule(pattern = "广告", replacement = "")
        assertFailsWith<PurifyTimeoutException> {
            Purifier.lenient(rules).apply(evilText)
        }
    }

    @Test
    fun `预算覆盖整章，不是每段各发一份`() {
        // 每段一份预算的话，总耗时 = 预算 × 段数，等于没有上限。
        val elements = List(20) { ContentElement.Paragraph(evilText) }
        val started = System.nanoTime()
        assertFailsWith<PurifyTimeoutException> {
            Purifier.lenient(pathological()).apply(elements)
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs < 2 * Purifier.BUDGET_MS, "20 段也只该烧一份预算，实测 ${elapsedMs}ms")
    }

    @Test
    fun `正常规则不受影响 —— 那层取字符的关卡必须是透明的`() {
        val rules = listOf(
            PurifyRule(pattern = "本站首发.*?完", replacement = ""),
            PurifyRule(pattern = "【广告】", replacement = "", isRegex = false),
        )
        val elements = listOf(
            ContentElement.Paragraph("第一段本站首发请勿转载完正文开始"),
            ContentElement.Paragraph("【广告】第二段"),
            ContentElement.Heading(1, "标题【广告】"),
        )
        val out = Purifier.lenient(rules).apply(elements)
        assertEquals(
            listOf("第一段正文开始", "第二段", "标题"),
            out.map {
                when (it) {
                    is ContentElement.Paragraph -> it.text
                    is ContentElement.Heading -> it.text
                    else -> ""
                }
            },
        )
    }

    @Test
    fun `替换后整段变空则丢弃该段`() {
        val rules = listOf(PurifyRule(pattern = "整段都是广告", replacement = "", isRegex = false))
        val out = Purifier.lenient(rules).apply(
            listOf(
                ContentElement.Paragraph("整段都是广告"),
                ContentElement.Paragraph("正文"),
            )
        )
        assertEquals(1, out.size)
        assertEquals("正文", (out[0] as ContentElement.Paragraph).text)
    }

    // ---- 书源 replaceRegex（Legado 语义）----

    @Test
    fun `legado 模式：编译不过的正则退回字面替换`() {
        val p = Purifier.legado(
            listOf(
                PurifyRule(pattern = "(广告", replacement = ""),
                PurifyRule(pattern = "*推荐*", replacement = ""),
                PurifyRule(pattern = "本站.*?完", replacement = ""),
            ),
        )
        assertEquals("正文接着正文", p.apply("正文(广告*推荐*本站首发完接着正文"))
    }

    @Test
    fun `legado 模式：替换串里的非法组引用退回字面替换`() {
        val p = Purifier.legado(listOf(PurifyRule(pattern = "钟响", replacement = "\$x")))
        assertEquals("一声\$x。", p.apply("一声钟响。"))
    }

    @Test
    fun `legado 模式不放松超时 —— 病态正则照样在预算内中止`() {
        assertFailsWith<PurifyTimeoutException> {
            Purifier.legado(pathological()).apply(evilText)
        }
    }

    @Test
    fun `strict 照旧：坏正则就是硬错（规则编辑器的校验靠它）`() {
        assertFailsWith<SourceException> { Purifier.strict(listOf(PurifyRule(pattern = "(广告"))) }
    }
}
