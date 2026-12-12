package com.radium.inkwell.ui.nav

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.TransformOrigin
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.radium.inkwell.util.UsageLog

/**
 * Navigation 3 返回栈薄封装：栈顶同类替换（防双击叠栈）、设置树内同级替换/下钻叠栈，
 * 并把进书缩放原点与导航绑在一起（同生共死）。
 */
class InkwellNavigator(private val backStack: NavBackStack<NavKey>) {
    /** 进书放大动画原点；旋屏后由 InkwellNavDisplay 清回 Center。 */
    val openOrigin = mutableStateOf(TransformOrigin.Center)

    /**
     * 现在是不是宽屏双栏，InkwellNavDisplay 按窗口写进来。只决定进设置树时垫不垫设置列表（见 [ensureSettingsList]）；
     * 变成宽屏的那一刻顺手给已经在栈里的设置页补上左栏。
     */
    var dualPane: Boolean = false
        set(value) {
            field = value
            if (value) backStack.ensureSettingsList()
        }

    fun back() {
        UsageLog.event("navigation.back", "from" to backStack.lastOrNull().diagnosticName(), "to" to backStack.getOrNull(backStack.lastIndex - 1).diagnosticName())
        backStack.removeLastOrNull()
    }

    /** 前进。规则全在 [navigateTo] / [ensureSettingsList] 里 —— 那边能脱开 Compose 单测。 */
    fun go(key: NavKey) {
        UsageLog.event("navigation.go", "from" to backStack.lastOrNull().diagnosticName(), "to" to key.diagnosticName())
        backStack.navigateTo(key)
        if (dualPane) backStack.ensureSettingsList()
    }

    /** 下面紧挨着的就是 [key] 时退回去，否则前进（见 [popIfBelow]） */
    fun goOrPop(key: NavKey) {
        if (!backStack.popIfBelow(key)) go(key) else UsageLog.event("navigation.pop_to", "to" to key.diagnosticName())
    }

    /** 外部来源链接和文件等待当前设置编辑页自行返回，保留草稿及原有的返回确认。 */
    internal fun openSharedSourceWhenReady(): Boolean {
        val top = backStack.lastOrNull()
        if (top == SourceManageRoute) return true
        if (backStack.getOrNull(backStack.lastIndex - 1) == SourceManageRoute) return false
        // go 会替换同级或更深的设置页。外部 Intent 不能代用户离开当前页。
        if ((top?.settingsDetailDepth() ?: 0) >= checkNotNull(SourceManageRoute.settingsDetailDepth())) return false
        go(SourceManageRoute)
        return true
    }

    fun openBook(bookId: String, origin: TransformOrigin) {
        // 阅读页已在栈顶时整个忽略：入场动画那 200ms 里四周还露着书架，能点中第二本。
        // 放行的话会改写 origin 却不换书 —— 看着 A 进来、返回却缩向 B。
        if (backStack.lastOrNull() is ReaderRoute) {
            UsageLog.event("book.open.ignored", "reason" to "reader_already_open")
            return
        }
        UsageLog.event("book.open", "book" to UsageLog.reference(bookId))
        openOrigin.value = origin
        go(ReaderRoute(bookId))
    }

    /** 栈顶是 [bookIds] 里某本书的详情就关掉它（隐藏区收起时用，见 BookshelfScreen） */
    fun closeBookDetail(bookIds: Set<String>) {
        backStack.closeBookDetail(bookIds)
    }
}

/**
 * [InkwellNavigator.closeBookDetail] 的规则本体，同 [navigateTo] 写成扩展以便单测。
 * 只看栈顶：详情上面又压了别的页（比如进了阅读页）时不去动它，免得从中间抽走一层。
 */
internal fun MutableList<NavKey>.closeBookDetail(bookIds: Set<String>) {
    val top = lastOrNull()
    if (top is BookDetailRoute && top.bookId in bookIds) removeLastOrNull()
}

/** 旧任务栈里的发现页（可能还压着书籍预览）统一回到搜索页的发现页签。 */
internal fun MutableList<NavKey>.migrateExploreRoute() {
    for (index in indices) {
        if (this[index] == ExploreRoute) this[index] = SearchRoute(initiallyExplore = true)
    }
}

/**
 * 栈顶下面紧挨着的就是 [key]：弹掉栈顶、回到它，返回 true；不是就什么都不动，返回 false。
 *
 * 订阅页和订阅源页能互相进：订阅源页点一个源进订阅页，订阅页右上角再点「订阅源」。照常前进的话两页轮流叠，
 * 来回几次返回键要按一串；下面就是订阅源页时，这一下就是回去。
 */
internal fun MutableList<NavKey>.popIfBelow(key: NavKey): Boolean {
    if (size < 2 || this[size - 2] != key) return false
    removeLastOrNull()
    return true
}

/**
 * 宽屏专用：栈里有设置树的页、却没有设置列表时，在第一张设置页前面垫一层 [SettingsRoute]。
 *
 * 宽屏 list-detail 要求同组里有个 list pane，否则右栏没有左栏可依附 —— 从别处直接跳进设置树
 * （探索 → 书源管理、书架顶栏 → 订阅、欢迎页 → WebDAV / 用户协议）就是这种情况。
 *
 * **窄屏不垫**：那一层在手机上是一整页真页面，垫上的话从书架点「订阅」再按返回，先落到设置页、
 * 再按一次才回书架 —— 人是从书架来的。窄屏攒下的栈展开成宽屏（折叠屏打开、平板转屏）时再补，
 * 见 [InkwellNavigator.dualPane]。
 */
internal fun MutableList<NavKey>.ensureSettingsList() {
    if (any { it is SettingsRoute }) return
    val first = indexOfFirst { it.settingsDetailDepth() != null }
    if (first >= 0) add(first, SettingsRoute)
}

/**
 * 前进的全部规则。
 *
 * 写成 `MutableList<NavKey>` 扩展而不是 [InkwellNavigator] 的私有方法，是为了**能单测** ——
 * `NavBackStack` 本身就是个 `MutableList`，测试里传 `mutableListOf(...)` 即可，不必起 Compose。
 * 返回栈这套「弹几条、插哪条」的规则正是容易悄悄坏掉、坏了又只能靠手点才发现的那类逻辑。
 */
internal fun MutableList<NavKey>.navigateTo(key: NavKey) {
    val settingsDepth = key.settingsDetailDepth()
    when {
        key is BookDetailRoute -> {
            // 书架 detail pane 只有一格：换书就是换这一格的内容，不叠栈
            while (lastOrNull() is BookDetailRoute) removeLastOrNull()
            add(key)
        }

        settingsDepth != null -> {
            // 只弹**同级或更深**的：兄弟页互相替换（宽屏 detail 只一格），下钻则叠上去。
            //
            // 从前这里不分层级、一律把栈顶所有设置详情弹到底 —— 于是 关于 → 意见反馈
            // 会把「关于」一起弹掉，从意见反馈返回直接落回设置一级页；书源管理 → 书源详情、
            // RSS 文章列表 → 文章同样中间断一层。层级定义见 [settingsDetailDepth]。
            while (true) {
                val topDepth = lastOrNull()?.settingsDetailDepth() ?: break
                if (topDepth < settingsDepth) break
                removeLastOrNull()
            }
            // 宽屏还要垫一层设置列表当左栏，那一步不在这里 —— 见 [ensureSettingsList]
            add(key)
        }

        else -> {
            val last = lastOrNull()
            if (last != null && last::class == key::class) {
                if (last == key) return
                removeLastOrNull()
            }
            add(key)
        }
    }
}
