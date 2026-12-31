package com.radium.inkwell.ui.settings

import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.SectionHeader
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.topBarScroll
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import com.radium.inkwell.ui.components.AppScaffold

@Composable
fun ReadingSettingsScreen(
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenReplaceRules: () -> Unit,
) {
    val appPrefs = koinInject<AppPrefs>()
    val scope = rememberCoroutineScope()
    // 读预热好的那份，第一帧就是真值：从前关过的开关每次进页都要从「开」滑到「关」（见 AppPrefs 的「设置页读的预热版」）
    val checkAuthor = appPrefs.changeSourceCheckAuthorState.collectAsStateWithLifecycle().value ?: true
    val autoChangeSource = appPrefs.autoChangeSourceState.collectAsStateWithLifecycle().value ?: true
    val fullSearchEnabled = appPrefs.fullSearchEnabledState.collectAsStateWithLifecycle().value ?: false
    val searchHistoryEnabled = appPrefs.searchHistoryEnabledState.collectAsStateWithLifecycle().value ?: true

    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    AppScaffold(
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        topBar = { AppTopBar("来源与净化", topBarScroll, onBack = onBack, containerColor = pageColor) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                // 顶栏、导航栏的高度都垫在滚动内容首尾：内容能滚到玻璃顶栏和手势条下面（见 AppScaffold）
                .padding(padding.horizontalOnly())
                .pageScroll()
                .verticalScroll(rememberScrollState(), overscrollEffect = null)
                .padding(top = padding.calculateTopPadding() + Dimens.gapS, bottom = padding.calculateBottomPadding()),
        ) {
            // 从前第一组叫「规则」（书源管理 + 净化替换规则），页面叫「阅读与规则」：「规则」是书源格式里的词，
            // 用户不认它；排版这些「阅读」设置又都在阅读页的面板里，标题里有「阅读」反倒让人进来找字号。
            // 换源本来就是书源的事，和书源管理合成一组；净化单独一组
            SectionHeader("来源")
            SettingGroup {
                SettingRow(
                    title = "来源管理",
                    onClick = onOpenSources,
                    position = SettingGroupPosition.First,
                )
                SwitchRow(
                    title = "自动换源",
                    checked = autoChangeSource,
                    onCheckedChange = { on -> scope.launch { appPrefs.setAutoChangeSource(on) } },
                    position = SettingGroupPosition.Middle,
                )
                SwitchRow(
                    title = "换源时匹配作者",
                    subtitle = "手动和自动换源时，都按作者筛选同名书",
                    checked = checkAuthor,
                    onCheckedChange = { on -> scope.launch { appPrefs.setChangeSourceCheckAuthor(on) } },
                    position = SettingGroupPosition.Last,
                )
            }
            SectionHeader("正文")
            SettingGroup {
                SettingRow(
                    title = "净化替换",
                    onClick = onOpenReplaceRules,
                    position = SettingGroupPosition.Alone,
                )
            }
            SectionHeader("搜索")
            SettingGroup {
                SwitchRow(
                    title = "全量搜索",
                    subtitle = if (fullSearchEnabled) "搜完所有可用来源，可能需要更长时间"
                    else "多个来源找到同一本书时，可能提前暂停",
                    checked = fullSearchEnabled,
                    onCheckedChange = { on -> scope.launch { appPrefs.setFullSearchEnabled(on) } },
                    position = SettingGroupPosition.First,
                )
                // 关掉会顺带清空已有历史（见 AppPrefs.setSearchHistoryEnabled），副标题得把这个后果说在前面
                SwitchRow(
                    title = "记录搜索历史",
                    subtitle = if (searchHistoryEnabled) "关闭会清空已有记录。点按搜索历史可重新搜索"
                    else "已关闭，搜过的词不会留在这台设备上",
                    checked = searchHistoryEnabled,
                    onCheckedChange = { on -> scope.launch { appPrefs.setSearchHistoryEnabled(on) } },
                    position = SettingGroupPosition.Last,
                )
            }
            Spacer(Modifier.height(Dimens.gapXL))
        }
    }
}
