package com.radium.inkwell.ui.nav

import androidx.navigation3.runtime.NavKey
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.ui.preview.BookPreviewCandidates
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data object BookshelfRoute : NavKey

@Serializable
data class BookDetailRoute(
    val bookId: String,
    /** 导入文件 / 继续播放时先展示可测量的封面，再自动用它作为 SharedView 源封面。 */
    val autoRead: Boolean = false,
) : NavKey

/**
 * 网络书籍预览（未入库）：看简介/目录，再决定加书架或直接读。
 *
 * 路由里只带**代表书源那一条**结果：不少 JSON API 书源的「详情页」其实是目录接口，解析不出
 * 书名/作者/封面（书名搜索时就给过了），得靠它回落。内容含 `/ ? &`，作为 path 参数会被切断，
 * 故 Base64 传递。
 *
 * 其余候选源（用来换源，可能有上百条、每条还带一整段简介）放进程内暂存，
 * 理由见 [BookPreviewCandidates] —— 全塞进路由会随返回栈进 Binder，撑爆就是崩溃。
 */
@Serializable
data class BookPreviewRoute(val resultsArg: String) : NavKey {
    /** 同一本书在各个书源下的搜索结果；预览页靠它换源。暂存丢了就只剩代表书源 */
    val results: List<SearchResult> get() {
        val representative: SearchResult = ROUTE_JSON.decodeFromString(decodeArg(resultsArg))
        return BookPreviewCandidates.get(BookPreviewCandidates.keyOf(representative))
            ?: listOf(representative)
    }

    companion object {
        fun of(results: List<SearchResult>): BookPreviewRoute {
            BookPreviewCandidates.put(results)
            return BookPreviewRoute(encodeArg(ROUTE_JSON.encodeToString(results.first())))
        }
    }
}

private val ROUTE_JSON = Json { ignoreUnknownKeys = true }

private fun encodeArg(s: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(Charsets.UTF_8))

private fun decodeArg(s: String): String =
    String(Base64.getUrlDecoder().decode(s), Charsets.UTF_8)

@Serializable
data class ReaderRoute(val bookId: String, val startTocIndex: Int? = null, val startTocFile: String? = null) : NavKey

/** 从书内打开模型管理时，返回栈保持在阅读器里。 */
@Serializable
data object ReaderTranslationModelsRoute : NavKey

@Serializable
data class SearchRoute(val initialQuery: String? = null, val initiallyExplore: Boolean = false) : NavKey

@Serializable
data object ReplaceRuleRoute : NavKey

@Serializable
data object SourceManageRoute : NavKey

/** 书源详情（只读）；书源不在应用内编辑，只能导入或用「新建书源」识别生成 */
@Serializable
data class SourceDetailRoute(val sourceId: String) : NavKey

/** 新建书源：给一本书的网址，认出目录与正文，存成书源（见 SourceWizardViewModel） */
@Serializable
data object SourceWizardRoute : NavKey

@Serializable
data object SettingsRoute : NavKey

@Serializable
data object TagManageRoute : NavKey

@Serializable
data object ReadingStatsRoute : NavKey

@Serializable
data object AppearanceSettingsRoute : NavKey

@Serializable
data object ReadingSettingsRoute : NavKey

@Serializable
data object TranslationModelsRoute : NavKey

@Serializable
data object AboutSettingsRoute : NavKey

@Serializable
data object ThemeSettingsRoute : NavKey

@Serializable
data object WebDavSettingsRoute : NavKey

@Serializable
data object FeedbackRoute : NavKey

/** 只传脱敏的诊断信息，不让本地文件名、目录或授权 URI 进入返回栈。 */
@Serializable
data class ImportFeedbackRoute(val diagnostic: com.radium.inkwell.data.repo.ImportDiagnostic) : NavKey

@Serializable
data object FeedbackHistoryRoute : NavKey

@Serializable
data class FeedbackDiscussionRoute(val issue: Int, val url: String, val title: String) : NavKey

@Serializable
data object DisclaimerRoute : NavKey

@Serializable
data object DeveloperSettingsRoute : NavKey

/** Stable names survive R8. Never log route.toString(): some routes carry queries, titles or URLs. */
internal fun NavKey?.diagnosticName(): String = when (this) {
    is BookshelfRoute -> "bookshelf"
    is BookDetailRoute -> "book_detail"
    is BookPreviewRoute -> "book_preview"
    is ReaderRoute -> "reader"
    is SearchRoute -> "search"
    is ReplaceRuleRoute -> "replace_rules"
    is SourceManageRoute -> "sources"
    is SourceDetailRoute -> "source_detail"
    is SourceWizardRoute -> "source_wizard"
    is SettingsRoute -> "settings"
    is TagManageRoute -> "tag_manage"
    is ReadingStatsRoute -> "reading_stats"
    is AppearanceSettingsRoute -> "appearance_settings"
    is ReadingSettingsRoute -> "reading_settings"
    is TranslationModelsRoute, is ReaderTranslationModelsRoute -> "translation_models"
    is AboutSettingsRoute -> "about"
    is ThemeSettingsRoute -> "theme_settings"
    is WebDavSettingsRoute -> "webdav"
    is FeedbackRoute, is ImportFeedbackRoute -> "feedback"
    is FeedbackHistoryRoute -> "feedback_history"
    is FeedbackDiscussionRoute -> "feedback_discussion"
    is DisclaimerRoute -> "disclaimer"
    is DeveloperSettingsRoute -> "developer_settings"
    null -> "none"
    else -> "unknown"
}

/**
 * 设置树里可作为 detail pane 的页面在树中的**层级**（`SettingsRoute` 自身算 1，非设置页为 null）。
 *
 * 为什么要层级而不是一个「是不是设置详情」的布尔：`InkwellNavigator.go` 得区分两件事 ——
 * **兄弟替换**（宽屏 list-detail 只有一格 detail，从设置列表点另一项时必须把当前那格换掉）
 * 和**下钻**（关于 → 意见反馈）。只有布尔的话两者写法一样，下钻也被当成替换，
 * 于是「关于」被从返回栈里抹掉：从意见反馈按返回，直接跳回设置一级页。
 *
 * 树形（层级即缩进深度）：
 * ```
 * 设置 (1)
 * ├─ 阅读记录 (2)
 * ├─ 外观 (2) ── 主题 (3)
 * ├─ 阅读 (2) ─┬ 书源管理 (3) ─┬ 书源详情 (4)
 * │            │               └ 新建书源 (4)
 * │            └ 替换规则 (3)
 * ├─ 翻译模型 (2)
 * ├─ WebDAV (2)
 * └─ 关于 (2) ─┬ 意见反馈 (3)
 *              ├ 免责声明 (3)
 *              └ 开发者选项 (3)
 * ```
 * 加新设置页时**记得在这里登记层级**：漏了会被当成非设置页，宽屏下拿不到 pane。
 *
 * 层级还决定 ListDetail 的 pane 角色（见 InkwellNavDisplay）：二级 → `detailPane`，
 * 三级及以上 → `extraPane`。两级都标成 detail 的话，被盖住的那层根本不会组合
 * （scaffold 只渲染 `findLast { Detail }`），返回时二级页冷启动，再叠上 scaffold 的
 * `animateTo`，看起来就像「先干等一秒才动」。
 */
internal fun NavKey.settingsDetailDepth(): Int? = when (this) {
    is ReadingStatsRoute,
    is TagManageRoute,
    is AppearanceSettingsRoute,
    is ReadingSettingsRoute,
    is TranslationModelsRoute,
    is AboutSettingsRoute,
    is WebDavSettingsRoute,
    -> 2

    is ThemeSettingsRoute,
    is FeedbackRoute,
    is DisclaimerRoute,
    is DeveloperSettingsRoute,
    is ReplaceRuleRoute,
    is SourceManageRoute,
    -> 3

    is SourceDetailRoute,
    is SourceWizardRoute,
    -> 4

    else -> null
}
