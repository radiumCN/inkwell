package com.radium.inkwell.ui.components

import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddBookmark
import top.yukonga.miuix.kmp.icon.symbol.Bookmark
import top.yukonga.miuix.kmp.icon.symbol.BookmarkFill
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Background
import top.yukonga.miuix.kmp.icon.symbol.Blocklist
import top.yukonga.miuix.kmp.icon.symbol.CallOutMenu
import top.yukonga.miuix.kmp.icon.symbol.Clear
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.CloudFill
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.DisplayBrightness
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.PlaybackSpeed
import top.yukonga.miuix.kmp.icon.symbol.ExpandLess
import top.yukonga.miuix.kmp.icon.symbol.ExpandMore1
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Forward
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Import
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Merge
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Recent
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Replace
import top.yukonga.miuix.kmp.icon.symbol.Report
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SearchDevice
import top.yukonga.miuix.kmp.icon.symbol.SelectAll
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.icon.symbol.Tasks
import top.yukonga.miuix.kmp.icon.symbol.Timer
import top.yukonga.miuix.kmp.icon.symbol.Translate
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.Undo
import top.yukonga.miuix.kmp.icon.symbol.Unlock
import top.yukonga.miuix.kmp.icon.symbol.Update
import top.yukonga.miuix.kmp.icon.symbol.UploadCloud
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.toImageVector

/** 固定字重的 Miuix 图标向量，按首次使用生成，供 Icon 与接收 ImageVector 的组件共用。 */
internal object AppIcons {
    val Add by lazy { MiuixIcons.Symbol.Add.toImageVector() }
    val AddBookmark by lazy { MiuixIcons.Symbol.AddBookmark.toImageVector() }
    val Bookmark by lazy { MiuixIcons.Symbol.Bookmark.toImageVector() }
    val BookmarkSelected by lazy { MiuixIcons.Symbol.BookmarkFill.toImageVector() }
    val ArrowRight by lazy { MiuixIcons.Symbol.Next.toImageVector(weight = SymbolWeights.Light, defaultSize = 16.dp) }
    val ArrowUpDown by lazy { MiuixIcons.Symbol.CallOutMenu.toImageVector() }
    val Back by lazy { MiuixIcons.Symbol.Back.toImageVector() }
    val Background by lazy { MiuixIcons.Symbol.Background.toImageVector() }
    val Blocklist by lazy { MiuixIcons.Symbol.Blocklist.toImageVector() }
    val Brightness by lazy { MiuixIcons.Symbol.DisplayBrightness.toImageVector() }
    val Clear by lazy { MiuixIcons.Symbol.Clear.toImageVector() }
    val Close by lazy { MiuixIcons.Symbol.Close1.toImageVector() }
    val CloudFill by lazy { MiuixIcons.Symbol.CloudFill.toImageVector() }
    val Copy by lazy { MiuixIcons.Symbol.Copy.toImageVector() }
    val Delete by lazy { MiuixIcons.Symbol.Delete.toImageVector() }
    val Edit by lazy { MiuixIcons.Symbol.Edit.toImageVector() }
    val PlaybackSpeed by lazy { MiuixIcons.Symbol.PlaybackSpeed.toImageVector() }
    val ExpandLess by lazy { MiuixIcons.Symbol.ExpandLess.toImageVector() }
    val ExpandMore by lazy { MiuixIcons.Symbol.ExpandMore1.toImageVector() }
    val Folder by lazy { MiuixIcons.Symbol.Folder.toImageVector() }
    val Forward by lazy { MiuixIcons.Symbol.Forward.toImageVector() }
    val Hide by lazy { MiuixIcons.Symbol.Hide.toImageVector() }
    val Import by lazy { MiuixIcons.Symbol.Import.toImageVector() }
    val Info by lazy { MiuixIcons.Symbol.Info.toImageVector() }
    val Link by lazy { MiuixIcons.Symbol.Link.toImageVector() }
    val ListView by lazy { MiuixIcons.Symbol.ListView.toImageVector() }
    val Merge by lazy { MiuixIcons.Symbol.Merge.toImageVector() }
    val More by lazy { MiuixIcons.Symbol.More.toImageVector() }
    val Notes by lazy { MiuixIcons.Symbol.Notes.toImageVector() }
    val Ok by lazy { MiuixIcons.Symbol.Ok.toImageVector() }
    val Pause by lazy { MiuixIcons.Symbol.Pause.toImageVector() }
    val Play by lazy { MiuixIcons.Symbol.Play.toImageVector() }
    val Poll by lazy { MiuixIcons.Symbol.DigitalStatistics.toImageVector() }
    val Recent by lazy { MiuixIcons.Symbol.Recent.toImageVector() }
    val Refresh by lazy { MiuixIcons.Symbol.Refresh.toImageVector() }
    val Replace by lazy { MiuixIcons.Symbol.Replace.toImageVector() }
    val Report by lazy { MiuixIcons.Symbol.Report.toImageVector() }
    val Search by lazy { MiuixIcons.Symbol.Search.toImageVector() }
    val SearchDevice by lazy { MiuixIcons.Symbol.SearchDevice.toImageVector() }
    val SelectAll by lazy { MiuixIcons.Symbol.SelectAll.toImageVector() }
    val Settings by lazy { MiuixIcons.Symbol.Settings.toImageVector() }
    val Share by lazy { MiuixIcons.Symbol.Share.toImageVector() }
    val Show by lazy { MiuixIcons.Symbol.Show.toImageVector() }
    val Sort by lazy { MiuixIcons.Symbol.Sort1.toImageVector() }
    val Tasks by lazy { MiuixIcons.Symbol.Tasks.toImageVector() }
    val Timer by lazy { MiuixIcons.Symbol.Timer.toImageVector() }
    val Translate by lazy { MiuixIcons.Symbol.Translate.toImageVector() }
    val Tune by lazy { MiuixIcons.Symbol.Tune.toImageVector() }
    val Undo by lazy { MiuixIcons.Symbol.Undo.toImageVector() }
    val Unlock by lazy { MiuixIcons.Symbol.Unlock.toImageVector() }
    val Update by lazy { MiuixIcons.Symbol.Update.toImageVector() }
    val UploadCloud by lazy { MiuixIcons.Symbol.UploadCloud.toImageVector() }
    val VolumeUp by lazy { MiuixIcons.Symbol.VolumeUp.toImageVector() }
}
