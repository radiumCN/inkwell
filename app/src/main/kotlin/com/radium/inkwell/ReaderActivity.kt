package com.radium.inkwell

import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.ReaderPrefs
import com.radium.inkwell.data.repo.ReaderFontStore
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.ProvidePopupStyle
import com.radium.inkwell.ui.components.ScreenOverlayHost
import com.radium.inkwell.ui.components.applyWindowEdgeToEdge
import com.radium.inkwell.ui.components.enableInkwellEdgeToEdge
import com.radium.inkwell.ui.nav.PageSlideMode
import com.radium.inkwell.ui.nav.PageSlideState
import com.radium.inkwell.ui.nav.PageSlideTransform
import com.radium.inkwell.ui.nav.ReaderRoute
import com.radium.inkwell.ui.nav.TrackVisibleScreen
import com.radium.inkwell.ui.nav.readerViewModel
import com.radium.inkwell.ui.nav.ReaderTranslationModelsRoute
import com.radium.inkwell.ui.nav.SharedViewReaderBridge
import com.radium.inkwell.ui.nav.backProgress
import com.radium.inkwell.ui.nav.rememberPageSlideDecorator
import com.radium.inkwell.ui.reader.EpubTocTarget
import com.radium.inkwell.ui.reader.ReaderBrightnessHost
import com.radium.inkwell.ui.reader.ReaderScreen
import com.radium.inkwell.ui.reader.ReaderViewModel
import com.radium.inkwell.ui.reader.ReaderWindowBrightness
import com.radium.inkwell.ui.reader.rememberReaderOrientation
import com.radium.inkwell.ui.settings.TranslationModelsScreen
import com.radium.inkwell.ui.theme.InkwellTheme
import com.radium.inkwell.ui.theme.ThemeConfig
import com.radium.inkwell.ui.theme.rememberResolvedScheme
import com.radium.inkwell.util.KeyEventBus
import org.koin.android.ext.android.inject

/**
 * 独立阅读窗口：仅在设备声明支持金标联盟 SharedView Kit 且具备封面锚点时由
 * [SharedViewReaderBridge] 拉起，让厂商 ROM 接管跨 Activity 一镜到底进退场动画。
 *
 * 与 [MainActivity] 里的 [ReaderRoute] 共用同一套 [ReaderScreen]、[ReaderViewModel]、
 * 亮度/方向/音量键逻辑与翻译模型子页；不支持的设备继续留在单 Activity 路径，不付额外窗口开销。
 */
class ReaderActivity : androidx.fragment.app.FragmentActivity(), ReaderBrightnessHost {

    override val readerBrightness by lazy { ReaderWindowBrightness(this) }
    private val appPrefs: AppPrefs by inject()
    private val readerPrefs: ReaderPrefs by inject()
    private val fontStore: ReaderFontStore by inject()
    private val keyEventBus: KeyEventBus by inject()

    private var sessionId: Long = NO_SESSION
    private var preparedReturn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableInkwellEdgeToEdge()
        super.onCreate(savedInstanceState)
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        if (bookId.isNullOrBlank()) {
            finish()
            return
        }
        sessionId = intent.getLongExtra(EXTRA_SESSION_ID, NO_SESSION)

        setContent {
            val loadedTheme by appPrefs.themeState.collectAsStateWithLifecycle()
            val popupStyle by appPrefs.popupStyleState.collectAsStateWithLifecycle()
            val uiFontId by readerPrefs.uiFontId.collectAsStateWithLifecycle()
            val availableFonts by fontStore.fonts.collectAsStateWithLifecycle()
            val uiFontFamily = remember(uiFontId, availableFonts) { fontStore.registry.resolve(uiFontId) }
            val themeConfig = loadedTheme ?: ThemeConfig()
            val systemDark = isSystemInDarkTheme()
            val (scheme, dark) = rememberResolvedScheme(themeConfig, systemDark)
            val view = LocalView.current
            SideEffect {
                window.setBackgroundDrawable(ColorDrawable(scheme.surface.toArgb()))
                applyWindowEdgeToEdge(
                    window = window,
                    view = view,
                    lightStatusBars = !dark,
                    lightNavigationBars = !dark,
                )
            }
            InkwellTheme(config = themeConfig, uiFontFamily = uiFontFamily) {
                ProvidePopupStyle(popupStyle ?: PopupStyle.SOLID) {
                    val tocIndex = intent.getIntExtra(EXTRA_TOC_INDEX, -1).takeIf { it >= 0 }
                    val backStack = rememberNavBackStack(ReaderRoute(bookId, tocIndex, intent.getStringExtra(EXTRA_TOC_FILE)))
                    TrackVisibleScreen(backStack, "standalone")
                    val readerOrientation = rememberReaderOrientation(reading = backStack.lastOrNull() is ReaderRoute)
                    val pageSlide = remember { PageSlideState() }
                    val gestures = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher?.transitionState

                    NavDisplay(
                        backStack = backStack,
                        onBack = {
                            if (backStack.size > 1) backStack.removeLastOrNull() else finish()
                        },
                        entryDecorators = listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator(),
                            rememberPageSlideDecorator(pageSlide, gestures?.collectAsState()),
                            remember { NavEntryDecorator<NavKey> { entry -> ScreenOverlayHost { entry.Content() } } },
                        ),
                        transitionSpec = {
                            pageSlide.mode =
                                if (gestures?.value.backProgress() != null) PageSlideMode.Predictive else PageSlideMode.Push
                            PageSlideTransform
                        },
                        popTransitionSpec = {
                            pageSlide.mode = PageSlideMode.Pop
                            PageSlideTransform
                        },
                        predictivePopTransitionSpec = { _ ->
                            pageSlide.mode = PageSlideMode.Predictive
                            PageSlideTransform
                        },
                        entryProvider = entryProvider {
                            entry<ReaderRoute> { route ->
                                val vm = route.readerViewModel()
                                // 进退场缩放与圆角过渡已由 ROM 侧 SharedView Kit 托管，不再叠加本地 ReaderOpenCorners 裁切。
                                ReaderScreen(
                                    bookId = route.bookId,
                                    orientation = readerOrientation,
                                    onExit = { finish() },
                                    onOpenTranslationModels = {
                                        if (backStack.lastOrNull() != ReaderTranslationModelsRoute) {
                                            backStack.add(ReaderTranslationModelsRoute)
                                        }
                                    },
                                    viewModel = vm,
                                )
                            }
                            entry<ReaderTranslationModelsRoute> {
                                TranslationModelsScreen(onBack = {
                                    if (backStack.size > 1) backStack.removeLastOrNull() else finish()
                                })
                            }
                        },
                    )
                }
            }
        }
    }

    override fun finish() {
        // 必须在 super.finish() 之前刷新返回落点，且异常绝不能阻断关闭页面。
        if (!preparedReturn && sessionId != NO_SESSION) {
            preparedReturn = true
            SharedViewReaderBridge.prepareReturn(this, sessionId)
        }
        super.finish()
    }

    override fun onDestroy() {
        if (!isChangingConfigurations && sessionId != NO_SESSION) {
            SharedViewReaderBridge.onReaderDestroyed(sessionId)
        }
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event?.repeatCount == 0 &&
                keyEventBus.onVolumeKey(keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            ) return true
            if (keyEventBus.volumeFlipEnabled) return true
        }
        val keyDir = com.radium.inkwell.util.keyboardFlipDirection(keyCode)
        if (keyDir != null && keyEventBus.keyboardFlipEnabled) {
            if (event?.repeatCount == 0) keyEventBus.onKeyboardFlipKey(keyDir)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            keyEventBus.volumeFlipEnabled
        ) return true
        if (com.radium.inkwell.util.keyboardFlipDirection(keyCode) != null && keyEventBus.keyboardFlipEnabled) return true
        return super.onKeyUp(keyCode, event)
    }

    companion object {
        private const val EXTRA_BOOK_ID = "reader.book_id"
        private const val EXTRA_TOC_INDEX = "reader.toc_index"
        private const val EXTRA_TOC_FILE = "reader.toc_file"
        private const val EXTRA_SESSION_ID = "reader.sharedview_session_id"
        private const val NO_SESSION = -1L

        fun createIntent(context: Context, bookId: String, sessionId: Long, startToc: EpubTocTarget? = null): Intent =
            Intent(context, ReaderActivity::class.java)
                .putExtra(EXTRA_BOOK_ID, bookId)
                .putExtra(EXTRA_SESSION_ID, sessionId)
                .apply {
                    if (startToc != null) {
                        putExtra(EXTRA_TOC_INDEX, startToc.index)
                        putExtra(EXTRA_TOC_FILE, startToc.fileName)
                    }
                }
    }
}
