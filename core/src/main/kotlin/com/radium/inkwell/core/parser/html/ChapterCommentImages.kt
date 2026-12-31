package com.radium.inkwell.core.parser.html

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Element

// 只认明确标注的章评、段评入口。普通 comment 类名、章节 ID、图片在章末都不足以判定。
private val commentLabel = Regex(
    """(?:本章[说說]|本章[评評][论論]?|章[评評]|段[评評]|段落[评評][论論])(?:\s*[（(]?\d+\+?(?:[条條][评評][论論])?[)）]?)?""",
)
private val commentToken = Regex(
    """(?:get[-_]?)?(?:(?:chapter|paragraph)[-_]?(?:comments?|reviews?)|chapter[-_]?say|benzhangshuo)(?:[-_]?(?:card|button|entry|list))?""",
    RegexOption.IGNORE_CASE,
)

private fun Element.marksChapterComment(): Boolean =
    commentLabel.matches(attr("alt").trim()) || commentLabel.matches(attr("title").trim()) ||
        commentLabel.matches(attr("aria-label").trim()) ||
        commentToken.matches(id()) || commentToken.matches(attr("data-type")) || classNames().any(commentToken::matches)

internal fun Element.isChapterCommentImage(): Boolean =
    marksChapterComment() || parent()?.takeIf { it.normalName() == "a" }?.marksChapterComment() == true

/** 旧的正文缓存可能只剩地址，没有原来的 HTML 属性。按完整接口名匹配，保留普通图片文件。 */
fun isChapterCommentResource(url: String, alt: String? = null): Boolean {
    if (alt != null && commentLabel.matches(alt.trim())) return true
    val target = url.substringBefore(",{").toHttpUrlOrNull() ?: return false
    val segments = target.pathSegments
    // 有的书源把「本章说」放在图片的点击脚本里，脚本内的引号会截断 src。
    // 接口和书、章参数仍完整，旧缓存也能据此识别。不要泛化到普通 SVG 插图。
    if (segments.last().equals("chapter_review_svg", ignoreCase = true) &&
        target.queryParameter("book_id") != null && target.queryParameter("item_id") != null
    ) return true
    val last = segments.indexOfLast { it.isNotEmpty() && !it.all(Char::isDigit) }
    if (last >= 0) {
        val endpoint = segments[last].removeSuffix(".json")
        if ('.' in endpoint) return false
        if (commentToken.matches(endpoint) || commentLabel.matches(endpoint)) return true
        if (last > 0 && segments[last - 1].equals("chapter", true) &&
            (endpoint.equals("comments", true) || endpoint.equals("comment", true))
        ) return true
    }
    return target.queryParameter("action")?.let(commentToken::matches) == true
}
