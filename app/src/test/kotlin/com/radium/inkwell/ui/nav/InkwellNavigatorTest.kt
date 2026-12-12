package com.radium.inkwell.ui.nav

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/**
 * 返回栈规则。
 *
 * 起因是个真 bug：从三级页（意见反馈）按返回直接回到设置一级页 —— `go` 把「下钻」当成了
 * 宽屏 detail pane 的「兄弟替换」，一律把栈顶的设置详情弹到底，中间那层「关于」被抹掉。
 * 这种错只能靠手点发现，所以钉在这里。
 */
class InkwellNavigatorTest {

    private fun stack(vararg keys: NavKey) = mutableListOf(*keys)

    @Test
    fun `侧滑预览和松手出栈后重新构建的分栏条目相等`() {
        // NavDisplay 靠条目判等接续预览。固定内容，单独检查各组分栏元数据在重建时是否稳定。
        fun entries(group: NavPaneGroup) = listOf(group.list, group.detail, group.extra).map { metadata ->
            NavEntry(BookshelfRoute, metadata = metadata) {}
        }
        for (group in NavPaneGroup.entries) {
            val preview = entries(group)
            assertEquals(preview, entries(group), group.name)
            assertEquals(3, preview.distinct().size, group.name)
        }
    }

    @Test fun `incoming source waits for the editor to finish without popping its entry`() {
        for (editor in listOf(SourceDetailRoute("draft"), SourceWizardRoute, BookPreviewRoute("saved"))) {
            for (dualPane in listOf(false, true)) {
                val pages = NavBackStack<NavKey>(BookshelfRoute, SettingsRoute, SourceManageRoute, editor)
                val nav = InkwellNavigator(pages).apply { this.dualPane = dualPane }
                val original = pages.toList()
                repeat(2) {
                    assertFalse(nav.openSharedSourceWhenReady())
                    assertEquals(original, pages.toList())
                }
                nav.back() // 编辑页自己完成保存或放弃确认。
                assertTrue(nav.openSharedSourceWhenReady())
                assertEquals(original.dropLast(1), pages.toList())
            }
        }
    }

    @Test fun `incoming source opens once on a fresh shelf in either layout`() {
        for (dualPane in listOf(false, true)) {
            val pages = NavBackStack<NavKey>(BookshelfRoute)
            val nav = InkwellNavigator(pages).apply { this.dualPane = dualPane }
            repeat(2) { assertTrue(nav.openSharedSourceWhenReady()) }
            val expected = if (dualPane) listOf(BookshelfRoute, SettingsRoute, SourceManageRoute)
                else listOf(BookshelfRoute, SourceManageRoute)
            assertEquals(expected, pages.toList())
        }
    }

    // ---------- 下钻：中间层必须留在栈里 ----------

    @Test
    fun `关于下钻到意见反馈时保留关于`() {
        val s = stack(BookshelfRoute, SettingsRoute, AboutSettingsRoute)
        s.navigateTo(FeedbackRoute)
        assertEquals(
            listOf(BookshelfRoute, SettingsRoute, AboutSettingsRoute, FeedbackRoute),
            s,
            "返回时应回到「关于」，而不是跨回设置一级页",
        )
    }

    @Test
    fun `外观下钻到主题时保留外观`() {
        val s = stack(BookshelfRoute, SettingsRoute, AppearanceSettingsRoute)
        s.navigateTo(ThemeSettingsRoute)
        assertEquals(
            listOf(BookshelfRoute, SettingsRoute, AppearanceSettingsRoute, ThemeSettingsRoute),
            s,
        )
    }

    /** 四级：阅读 → 书源管理 → 书源详情，一层都不能少 */
    @Test
    fun `书源详情之上保留书源管理与阅读设置`() {
        val s = stack(BookshelfRoute, SettingsRoute, ReadingSettingsRoute)
        s.navigateTo(SourceManageRoute)
        s.navigateTo(SourceDetailRoute("src-1"))
        assertEquals(
            listOf(
                BookshelfRoute,
                SettingsRoute,
                ReadingSettingsRoute,
                SourceManageRoute,
                SourceDetailRoute("src-1"),
            ),
            s,
        )
    }

    /** 订阅页 → 文章 → 应用内的原网页：一路叠上去，返回一层层回到订阅页 */
    @Test
    fun `订阅页打开文章再打开原网页一路叠上去`() {
        val s = stack(BookshelfRoute, RssTimelineRoute())
        val article = RssArticleRoute("arg")
        val web = RssArticleWebRoute("feed", "https://sspai.com/post/1", "扫雷")
        s.navigateTo(article)
        s.navigateTo(web)
        assertEquals(listOf(BookshelfRoute, RssTimelineRoute(), article, web), s)
    }

    /** 宽屏左边列表里点另一篇：右栏那篇换掉，不叠栈（同书籍详情） */
    @Test
    fun `换一篇文章时替换而不叠栈`() {
        val s = stack(BookshelfRoute, RssTimelineRoute(), RssArticleRoute("a"))
        s.navigateTo(RssArticleRoute("b"))
        assertEquals(listOf(BookshelfRoute, RssTimelineRoute(), RssArticleRoute("b")), s)
    }

    /** 订阅源页点一个源进订阅页，订阅页再点「订阅源」：回去，不是再叠一层 */
    @Test
    fun `下面紧挨着的就是目标页时退回去`() {
        val s = stack(BookshelfRoute, SettingsRoute, RssSourceRoute, RssTimelineRoute("feed"))
        assertTrue(s.popIfBelow(RssSourceRoute))
        assertEquals(listOf(BookshelfRoute, SettingsRoute, RssSourceRoute), s)
    }

    @Test
    fun `下面不是目标页时不动`() {
        val s = stack(BookshelfRoute, RssTimelineRoute())
        assertFalse(s.popIfBelow(RssSourceRoute))
        assertEquals(listOf(BookshelfRoute, RssTimelineRoute()), s)
    }

    /**
     * 新建书源：从书源管理下钻进向导；存好后向导换成预览页（导航入口里先 back 再 go）。
     * 从预览返回要落在书源管理 —— 落回向导的话再点一次保存，就是第二份重复书源。
     */
    @Test
    fun `新建书源存好后向导换成预览页`() {
        val s = stack(BookshelfRoute, SettingsRoute, ReadingSettingsRoute, SourceManageRoute)
        s.navigateTo(SourceWizardRoute)
        assertEquals(SourceWizardRoute, s.last(), "向导应叠在来源管理之上")
        assertEquals(SourceManageRoute, s[s.lastIndex - 1])

        val preview = BookPreviewRoute("arg")
        s.removeLastOrNull()
        s.navigateTo(preview)
        assertEquals(
            listOf(BookshelfRoute, SettingsRoute, ReadingSettingsRoute, SourceManageRoute, preview),
            s,
        )
    }

    // ---------- 兄弟替换：宽屏 detail pane 只有一格 ----------

    @Test
    fun `同级的两个二级页互相替换`() {
        val s = stack(BookshelfRoute, SettingsRoute, AppearanceSettingsRoute)
        s.navigateTo(ReadingSettingsRoute)
        assertEquals(listOf(BookshelfRoute, SettingsRoute, ReadingSettingsRoute), s)
    }

    /** 从三级页跳去另一个二级页（宽屏下左栏一直可点）：更深的那几层要一起收掉 */
    @Test
    fun `从三级页跳到二级页会收掉整条下钻路径`() {
        val s = stack(BookshelfRoute, SettingsRoute, AboutSettingsRoute, FeedbackRoute)
        s.navigateTo(ReadingSettingsRoute)
        assertEquals(listOf(BookshelfRoute, SettingsRoute, ReadingSettingsRoute), s)
    }

    @Test
    fun `同级的两个三级页互相替换`() {
        val s = stack(BookshelfRoute, SettingsRoute, AboutSettingsRoute, FeedbackRoute)
        s.navigateTo(DisclaimerRoute)
        assertEquals(
            listOf(BookshelfRoute, SettingsRoute, AboutSettingsRoute, DisclaimerRoute),
            s,
        )
    }

    @Test
    fun `重复点同一页不叠栈`() {
        val s = stack(BookshelfRoute, SettingsRoute, AboutSettingsRoute)
        s.navigateTo(FeedbackRoute)
        s.navigateTo(FeedbackRoute)
        assertEquals(
            listOf(BookshelfRoute, SettingsRoute, AboutSettingsRoute, FeedbackRoute),
            s,
        )
    }

    /** 换一条书源详情是换内容，不是下钻 */
    @Test
    fun `换另一个书源详情时替换而不叠栈`() {
        val s = stack(BookshelfRoute, SettingsRoute, SourceManageRoute, SourceDetailRoute("a"))
        s.navigateTo(SourceDetailRoute("b"))
        assertEquals(
            listOf(BookshelfRoute, SettingsRoute, SourceManageRoute, SourceDetailRoute("b")),
            s,
        )
    }

    // ---------- 设置详情需要同组的 list pane（只在宽屏） ----------

    @Test
    fun `宽屏从探索进书源管理会补上设置列表`() {
        val s = stack(BookshelfRoute, ExploreRoute)
        s.navigateTo(SourceManageRoute)
        s.ensureSettingsList()
        assertEquals(listOf(BookshelfRoute, ExploreRoute, SettingsRoute, SourceManageRoute), s)
    }

    @Test
    fun `栈里已有设置列表时不会再补一条`() {
        val s = stack(BookshelfRoute, SettingsRoute, AboutSettingsRoute)
        s.navigateTo(FeedbackRoute)
        s.ensureSettingsList()
        assertEquals(1, s.count { it is SettingsRoute })
    }

    @Test
    fun `窄屏从订阅页进订阅源不垫设置列表，返回回到订阅页`() {
        // 手机上设置列表是一整页：垫上的话从订阅源按返回先落到设置页，人明明是从订阅页来的
        val s = stack(BookshelfRoute, RssTimelineRoute())
        s.navigateTo(RssSourceRoute)
        s.navigateTo(RssWebRoute("web"))
        assertEquals(listOf(BookshelfRoute, RssTimelineRoute(), RssSourceRoute, RssWebRoute("web")), s)
    }

    @Test
    fun `窄屏的栈展开成宽屏时补在第一张设置页前面`() {
        val s = stack(BookshelfRoute, RssTimelineRoute(), RssSourceRoute, RssWebRoute("web"))
        s.ensureSettingsList()
        assertEquals(
            listOf(BookshelfRoute, RssTimelineRoute(), SettingsRoute, RssSourceRoute, RssWebRoute("web")),
            s,
        )
    }

    @Test
    fun `栈里没有设置页时不补`() {
        val s = stack(BookshelfRoute, BookDetailRoute("a"))
        s.ensureSettingsList()
        assertEquals(listOf(BookshelfRoute, BookDetailRoute("a")), s)
    }

    @Test
    fun `宽屏阅读器的翻译模型返回到原书`() {
        val reader = ReaderRoute("book")
        val s = stack(BookshelfRoute, reader)
        s.navigateTo(ReaderTranslationModelsRoute)
        s.ensureSettingsList()
        assertEquals(listOf(BookshelfRoute, reader, ReaderTranslationModelsRoute), s)
        s.removeLast()
        assertEquals(reader, s.last())
    }

    // ---------- 书架 detail ----------

    @Test
    fun `换另一本书的详情时替换而不叠栈`() {
        val s = stack(BookshelfRoute, BookDetailRoute("a"))
        s.navigateTo(BookDetailRoute("b"))
        assertEquals(listOf(BookshelfRoute, BookDetailRoute("b")), s)
    }

    // ---------- 隐藏区收起时关掉隐藏书的详情 ----------

    @Test
    fun `栈顶是隐藏书的详情时关掉`() {
        val s = stack(BookshelfRoute, BookDetailRoute("hidden"))
        s.closeBookDetail(setOf("hidden"))
        assertEquals(listOf<NavKey>(BookshelfRoute), s)
    }

    @Test
    fun `栈顶是普通书的详情时不动`() {
        val s = stack(BookshelfRoute, BookDetailRoute("visible"))
        s.closeBookDetail(setOf("hidden"))
        assertEquals(listOf(BookshelfRoute, BookDetailRoute("visible")), s)
    }

    /** 详情上又压了阅读页：只看栈顶，不从中间抽走一层（否则返回时直接跨回书架之外） */
    @Test
    fun `详情不在栈顶时不动`() {
        val s = stack(BookshelfRoute, BookDetailRoute("hidden"), ReaderRoute("hidden"))
        s.closeBookDetail(setOf("hidden"))
        assertEquals(listOf(BookshelfRoute, BookDetailRoute("hidden"), ReaderRoute("hidden")), s)
    }

    // ---------- 其余页面：栈顶同类替换，防双击叠栈 ----------

    @Test
    fun `同类页在栈顶时替换`() {
        val s = stack(BookshelfRoute, SearchRoute("旧词"))
        s.navigateTo(SearchRoute("新词"))
        assertEquals(listOf(BookshelfRoute, SearchRoute("新词")), s)
    }

    @Test
    fun `完全相同的目的地直接忽略`() {
        val s = stack(BookshelfRoute, SearchRoute())
        s.navigateTo(SearchRoute())
        assertEquals(listOf(BookshelfRoute, SearchRoute()), s)
    }

    @Test
    fun `恢复旧发现页时保留上方的书籍预览`() {
        val preview = BookPreviewRoute("preview")
        val s = stack(BookshelfRoute, ExploreRoute, preview)
        s.migrateExploreRoute()
        assertEquals(listOf(BookshelfRoute, SearchRoute(initiallyExplore = true), preview), s)
    }
}
