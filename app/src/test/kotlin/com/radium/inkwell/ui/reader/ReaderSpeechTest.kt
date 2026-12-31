package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.data.db.entity.ChapterEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSpeechTest {
    @Test
    fun `after the old last chapter, speech can continue into the updated toc`() {
        val first = ChapterEntity("book", 0, "第一章", url = "chapter/1")
        val last = ChapterEntity("book", 1, "第二章", url = "chapter/2", variable = "original")
        val third = ChapterEntity("book", 3, "第三章", url = "chapter/3")
        val speech = SpeechChapter(last.index, last.title, emptyList(), sourceChapter = last)

        assertNull(speech.nextIndexIn(listOf(first, last)))
        assertEquals(2, speech.nextIndexIn(listOf(first, last, third.copy(index = 2))))
        val duplicate = last.copy(variable = "inserted")
        assertEquals(3, speech.nextIndexIn(listOf(first, duplicate, last.copy(index = 2), third)))
    }

    @Test
    fun `speech finds the closest repeated chapter when the source changes its titles`() {
        val original = ChapterEntity("book", 2, "第二章", url = "chapter/repeated")
        val speech = SpeechChapter(original.index, original.title, emptyList(), sourceChapter = original)
        val distant = original.copy(index = 0, title = "重复章节")
        val closest = original.copy(index = 3, title = "第二章（修订）")

        assertEquals(3, speech.indexIn(listOf(distant, closest)))
        assertEquals(0, speech.copy(index = 1).indexIn(listOf(distant, closest)))
        assertNull(speech.indexIn(listOf(distant.copy(url = "chapter/new"))))
    }

    @Test
    fun `media time counts preceding spoken paragraphs and responds to playback rate`() {
        val chapter = SpeechChapter(0, "标题", listOf(
            SpeechParagraph(2, 1, "第一段"),
            SpeechParagraph(20, 4, "第二段朗读"),
        ))

        assertEquals(0L, chapter.estimatedTimeMs(0, 0, 1f))
        assertEquals(600L, chapter.estimatedTimeMs(1, 0, 1f))
        assertEquals(800L, chapter.estimatedTimeMs(1, 1, 1f))
        assertEquals(1_600L, chapter.estimatedDurationMs(1f))
        assertEquals(800L, chapter.estimatedDurationMs(2f))
        assertEquals(266L, chapter.estimatedDurationMs(6f))
        assertEquals(1_600L, chapter.estimatedTimeMs(1, 999, 1f))
    }

    @Test
    fun `reopening the reader attaches to the current speech position`() {
        val speech = ReaderSpeech("book")
        val previous = mutableListOf<Pair<Int, Int>>()
        val reopened = mutableListOf<Pair<Int, Int>>()
        val listener = ReaderSpeechListener({ chapter, offset -> previous.add(chapter to offset) }, {})
        val nextListener = ReaderSpeechListener({ chapter, offset -> reopened.add(chapter to offset) }, {})

        speech.attach(listener)
        speech.recordPosition(1, 12)
        speech.detach(listener)
        speech.recordPosition(2, 25)
        speech.attach(nextListener)
        speech.detach(listener)
        speech.recordPosition(2, 42)

        assertEquals(listOf(1 to 12), previous)
        assertEquals(listOf(2 to 25, 2 to 42), reopened)
    }

    @Test
    fun `speech anchors use the same offsets and element indices as pagination`() {
        val chapter = speechChapter(
            2,
            "第三章",
            ChapterContent(
                listOf(
                    ContentElement.Image("cover"),
                    ContentElement.Paragraph("  "),
                    ContentElement.Heading(2, "小标题"),
                    ContentElement.Divider,
                    ContentElement.Paragraph("正文第一段"),
                ),
            ),
        )

        assertEquals(listOf(0, 5, 9), chapter.paragraphs.map { it.offset })
        assertEquals(listOf(0, 3, 5), chapter.paragraphs.map { it.elementIndex })
        assertEquals(0, chapter.paragraphIndexAt(0))
        assertEquals(1, chapter.paragraphIndexAt(chapter.title.length))
        assertEquals(1, chapter.paragraphIndexAt(7))
        assertEquals(2, chapter.paragraphIndexAt(8))
        assertEquals(2, chapter.paragraphIndexAt(Int.MAX_VALUE))
    }

    @Test
    fun `seeking into a paragraph keeps the requested chapter offset`() {
        val paragraph = SpeechParagraph(120, 1, "前页😀后页")
        val chapter = SpeechChapter(2, "第三章", listOf(paragraph))
        val start = paragraph.startWithin(124)
        val paused = SpeechState(status = SpeechStatus.PAUSED, chapter = chapter, paragraphStart = start)

        assertEquals("后页", paragraph.text.substring(start))
        assertEquals(124, paused.chapterOffset)
        assertEquals(122, paused.copy(paragraphStart = paragraph.startWithin(123)).chapterOffset)
        assertEquals(120, paused.copy(paragraphStart = 0).chapterOffset)
        assertEquals(0, paragraph.startWithin(Int.MAX_VALUE))
    }

    @Test
    fun `speech restores spaces between inline images without changing chapter offsets`() {
        val image = ContentElement.Image("formula.png")
        val chapter = speechChapter(0, "题", ChapterContent(listOf(
            ContentElement.Paragraph("aboat😀sails", listOf(
                InlineImage(1, image, spaceBefore = true),
                InlineImage(1, image, spaceAfter = true),
                InlineImage(7, image, spaceAfter = true),
            )),
            ContentElement.Paragraph("next"),
        )))
        val paragraph = chapter.paragraphs[1]

        assertEquals("a boat😀 sails", paragraph.spokenText)
        assertEquals(1, paragraph.toOriginalOffset(1))
        assertEquals(1, paragraph.toOriginalOffset(2))
        assertEquals("sails", paragraph.spokenText.substring(paragraph.toSpokenOffset(7)))
        for (offset in 0..paragraph.text.length) {
            assertEquals(offset, paragraph.toOriginalOffset(paragraph.toSpokenOffset(offset)))
        }
        assertEquals(1 + paragraph.text.length, chapter.paragraphs[2].offset)
    }

    @Test
    fun `image-only chapters have no playable anchor`() {
        val chapter = speechChapter(0, "图", ChapterContent(listOf(ContentElement.Image("cover"))))

        assertEquals(-1, chapter.paragraphIndexAt(0))
    }

    @Test
    fun `long utterances never split a surrogate pair`() {
        val text = "甲😀乙"

        assertEquals(1, speechChunkEnd(text, 0, 2))
        assertEquals(3, speechChunkEnd(text, 1, 2))
        assertEquals(4, speechChunkEnd(text, 3, 2))
    }

    @Test
    fun `an unlisted Chinese default is offered without automatically selecting it`() {
        assertTrue(isChineseSpeechLanguage("zho"))
        val state = SpeechState(hasDefaultVoice = true, engineConnection = 4)
        assertTrue(state.offersVoice(SpeechVoiceChoice(), 4))
        assertNull(chooseOfflineSpeechVoice(state.voices, preferred = null, current = null) {
            error("No voice was advertised")
        })
    }

    @Test
    fun `system default voice fills a missing current voice`() {
        val systemDefault = SpeechVoice("system-default", false, "zh-CN")

        assertEquals(systemDefault, chooseInitialSpeechVoice(current = null, systemDefault = systemDefault))
    }

    @Test
    fun `current voice remains preferred over system default`() {
        val current = SpeechVoice("current", false, "zh-CN")
        val systemDefault = SpeechVoice("system-default", false, "zh-CN")

        assertEquals(current, chooseInitialSpeechVoice(current, systemDefault))
    }

    @Test
    fun `missing current and system default voices stay unavailable`() {
        assertNull(chooseInitialSpeechVoice(current = null, systemDefault = null))
    }

    @Test
    fun `the current offline voice wins over other advertised offline voices`() {
        val requested = mutableListOf<String>()
        val choice = chooseOfflineSpeechVoice(
            listOf(SpeechVoice("other", false), SpeechVoice("current", false)), preferred = null, current = "current",
            setVoice = { requested.add(it) },
        )
        assertEquals(SpeechVoiceChoice("current"), choice)
        assertEquals(listOf("current"), requested)
    }

    @Test
    fun `a saved or default network voice is never automatically restored`() {
        val voices = listOf(SpeechVoice("online", true))
        val systemDefault = chooseInitialSpeechVoice(current = null, systemDefault = voices.single())
        assertEquals(voices.single(), systemDefault)
        assertNull(chooseOfflineSpeechVoice(voices, preferred = systemDefault?.name, current = systemDefault?.name) {
            error("Network voice requires a new choice")
        })
    }

    @Test
    fun `a voice choice from the previous connection is rejected even if the name matches`() {
        val choice = SpeechVoiceChoice("online")
        val state = SpeechState(voices = listOf(SpeechVoice("online", true)), engineConnection = 8)
        assertFalse(state.offersVoice(choice, 7))
        assertTrue(state.offersVoice(choice, 8))
    }

    @Test
    fun `switching a listed voice does not show the voice catalog loading footer`() {
        val loading = SpeechState(status = SpeechStatus.LOADING)
        val voices = listOf(SpeechVoice("offline", false))
        val switching = loading.copy(
            voices = voices, hasDefaultVoice = true, voice = SpeechVoiceChoice("offline"), pendingVoice = SpeechVoiceChoice(),
        )
        assertTrue(loading.checkingVoiceOptions)
        assertFalse(switching.checkingVoiceOptions)
        assertFalse(switching.copy(voice = SpeechVoiceChoice(), pendingVoice = null).checkingVoiceOptions)
        assertFalse(loading.copy(hasDefaultVoice = true).checkingVoiceOptions)
    }

    @Test
    fun `a chapter loading after a voice switch keeps other voices selectable`() {
        val offline = SpeechVoiceChoice("offline")
        val default = SpeechVoiceChoice()
        val switching = SpeechState(
            status = SpeechStatus.LOADING,
            voices = listOf(SpeechVoice("offline", false), SpeechVoice("online", true)),
            hasDefaultVoice = true,
            voice = offline,
            pendingVoice = default,
        )
        assertFalse(switching.canRequestVoiceChange(default))
        assertFalse(switching.canRequestVoiceChange(SpeechVoiceChoice("online")))

        val loadingChapter = switching.copy(voice = default, pendingVoice = null)
        assertTrue(loadingChapter.canRequestVoiceChange(offline))
        assertFalse(loadingChapter.canRequestVoiceChange(default))
    }

    @Test
    fun `offline preferences use the returned voice catalog even when engines reuse a name`() {
        val voice = SpeechVoice("default", false, "zh-CN")
        val other = SpeechVoice("backup", false, "zh-TW")
        val first = offlineSpeechPreferenceKey(listOf(voice, other), voice.name)
        assertEquals(first, offlineSpeechPreferenceKey(listOf(other, voice), voice.name))
        assertNotEquals(first, offlineSpeechPreferenceKey(listOf(voice.copy(languageTag = "zh-HK"), other), voice.name))
    }

    @Test
    fun `a failed engine switch leaves the checkpoint and newer reader seeks intact`() {
        val chapter = SpeechChapter(2, "第三章", listOf(SpeechParagraph(120, 1, "前页后页")))
        val reader = ReaderSpeech("book")
        val playing = SpeechState(status = SpeechStatus.PLAYING, chapter = chapter)
        reader.setTarget(chapter.index, 120)
        reader.update(playing)
        assertEquals(122, reader.checkpoint(2).chapterOffset)
        reader.update(playing.copy(status = SpeechStatus.NO_VOICE))
        reader.checkpoint(null)
        assertEquals(122, reader.targetOffset)
        reader.seek(3, 31)
        reader.checkpoint(null)
        assertEquals(3, reader.targetChapter)
        assertEquals(31, reader.targetOffset)
    }

    @Test
    fun `speech splits long paragraphs by sentence punctuation and absorbs closing quotes`() {
        val text = "临近傍晚，潮水退去。他喊道：“快走！”然后转身离开。版本号 v0.6.7 已发布。"
        val chunks = buildList {
            var pos = 0
            while (pos < text.length) {
                val end = speechSentenceEnd(text, pos, maxChars = 60)
                add(text.substring(pos, end))
                pos = end
            }
        }
        assertEquals(
            listOf(
                "临近傍晚，潮水退去。",
                "他喊道：“快走！”",
                "然后转身离开。",
                "版本号 v0.6.7 已发布。",
            ),
            chunks,
        )
    }

    @Test
    fun `speech falls back to clause punctuation or surrogate-safe cap when no period exists`() {
        val noPeriod = "第一句没有句号，第二句也没有句号，第三句还是没有句号，第四句继续往后写"
        val firstEnd = speechSentenceEnd(noPeriod, 0, maxChars = 20)
        assertEquals("第一句没有句号，第二句也没有句号，", noPeriod.substring(0, firstEnd))

        val emojiRun = "测".repeat(9) + "😀" + "试".repeat(5)
        val cappedEnd = speechSentenceEnd(emojiRun, 0, maxChars = 10)
        assertEquals(9, cappedEnd)
        assertFalse(hasSpeakableContent("……——***  "))
        assertTrue(hasSpeakableContent("嗯。"))
    }
}
