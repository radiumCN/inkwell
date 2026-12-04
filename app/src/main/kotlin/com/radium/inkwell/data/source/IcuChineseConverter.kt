package com.radium.inkwell.data.source

import android.icu.text.Transliterator
import com.radium.inkwell.core.source.js.ChineseConverter

/**
 * 书源脚本和阅读器共用的繁简转换，使用 Android API 29 起提供的系统 ICU。
 * 不往包里另塞一份字表：ICU 的 Hant-Hans 本来就在系统里。
 *
 * 转换器按方向延迟初始化。调用串行使用同一个 Transliterator，系统未提供对应规则时返回原文。
 */
class IcuChineseConverter : ChineseConverter {

    private val toSimplified by lazy { runCatching { Transliterator.getInstance("Hant-Hans") }.getOrNull() }
    private val toTraditional by lazy { runCatching { Transliterator.getInstance("Hans-Hant") }.getOrNull() }

    override fun toSimplified(text: String): String = convert(toSimplified, text)

    override fun toTraditional(text: String): String = convert(toTraditional, text)

    private fun convert(t: Transliterator?, text: String): String {
        if (t == null || text.isEmpty()) return text
        return synchronized(t) { runCatching { t.transliterate(text) }.getOrDefault(text) }
    }
}
