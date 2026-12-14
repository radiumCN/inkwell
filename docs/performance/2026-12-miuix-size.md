# Inkwell Android 的 Miuix 组件审计与瘦身方案

2026-12-14 · 对照版本 `v0.6.7-beta.3`（`e033e128`） · 本次工作区未发布

## 建议先做什么

**后续实测**　[Android 17 模拟器对照](2026-12-dex-emulator.md)使用加入对白配色后的同版主包。DEX 压缩使 APK 小了 47.55%，安装代码目录多占 4.66 MiB，两种编译状态的冷启动中位数差异均小于 1%。建议维持普通 Release 默认配置，待 ARM64 真机复测。

1. **合入本次控件迁移和订阅下线。** 书架、阅读、导入、搜索、发现、换源、翻译、追更、投票与备份保留。升级前需要继续使用 RSS 的用户应先在旧版导出订阅规则。新版保留旧记录，没有订阅页面和导出入口。
2. **把主包 DEX 压缩放在下一次测试版验证。** 以本次代码对照，本地 APK 从 10.65 MB 降到 5.58 MB。它降低下载量，对安装耗时、磁盘占用和冷启动的影响要单独测。本次默认值未改。
3. **设备占用优先治理可再生缓存。** 翻译模型、显式离线书、书架数据、登录状态和备份都不能混入一键清理。先提供分类统计，再让用户决定。
4. **启动与内存以大书架为重点。** 测量来源规则预热、阅读图片与封面同时常驻、超长书全文搜索。字号调整、翻页、夜间和玻璃降级一起回归。

## 一、还有哪些 Material 依赖

检查六个模块的 `src/main`、XML、Gradle 解析后的 Debug 与 Release 依赖、R8 映射和 APK。Compose BOM 的约束条目、类名里的 Material 字样和历史注释须结合实际依赖判读。

| 范围 | beta.3 | 当前处理 |
| --- | --- | --- |
| Compose Material 3 和 Material 2 的可视控件 | 业务源码直接导入均为 0。Debug 的 `ui-tooling-android:1.13.1` 传递引入了 `material3:1.5.0` | 移除未使用的预览工具依赖。Gradle 对主控件和图标库的通用及 Android 坐标加 `rejectAll()`，避免以后被传递引入 |
| Material Icons | 5 个文件共 11 条导入，用于 RSS 和亮度 | RSS 已下线。亮度滑杆两端使用 18dp、24dp 的 `MiuixIcons.Symbol.DisplayBrightness`，原 48dp 布局槽不变。已移除 extended，源码导入为 0 |
| Material 3 Adaptive 1.3.0 | 3 个直接依赖、1 个导航文件、6 条导入 | 保留窗口分栏、折叠屏和 Navigation 3 的返回行为。没有引入 MD3 按钮、卡片、主题、抽屉或应用栏 |
| `material3-window-size-class` | Miuix 的间接依赖 | 窗口尺寸计算。保留并在依赖报告里单列 |
| `miuix-material`、`miuix-blur` | 玻璃、高光和背景取样 | 保留。它们属于 `top.yukonga.miuix.kmp` |
| 系统窗体和系统对话框 | `android:Theme.Material.Light.NoActionBar`、独立引擎的 `Theme.NoDisplay`、统计页系统日期选择器 | 前两者控制 Android 窗体。系统日期选择器保留日期边界、系统语言和无障碍行为。它们均非 Compose MD3 控件 |
| 性能配置 | 历史启动规则中仍有旧 Material 和 RSS 的路径 | 仅删除 76 条 Baseline 和 2,080 条 Startup 失效规则，保留 Adaptive。未重新采样。下一轮用现有 Baseline Profile 工作流覆盖新页面 |

若将来要恢复 Android Studio Preview，先核查工具的传递依赖，可将预览放到单独的开发模块。直接排除工具实际使用的类可能导致预览或运行时缺类。

### Miuix 使用情况

锁定 `0.9.5-rc06`，使用 UI、Preference、Icons Symbol、Blur 和 Material 五个模块。核对本地 AAR 的公开签名，并参考 [Miuix 模块说明](https://compose-miuix-ui.github.io/miuix/zh_CN/guide/getting-started)、[按钮](https://compose-miuix-ui.github.io/miuix/zh_CN/components/basic/button)、[文本输入](https://compose-miuix-ui.github.io/miuix/zh_CN/components/basic/textfield)、[页签](https://compose-miuix-ui.github.io/miuix/zh_CN/components/basic/tabrow)与 [Android 双栏布局](https://developer.android.com/develop/ui/compose/layouts/adaptive/list-detail)。当前 99 个 Kotlin 文件直接导入 Miuix。调用数量按业务代码中的静态调用点统计，去掉注释和声明。页面也通过统一封装使用它，不以导入数作为覆盖率。

| 使用场景 | 实现与选择 |
| --- | --- |
| 主题、卡片和设置 | `MiuixTheme`、`ThemeController`、`Card`、`BasicComponent`、`ArrowPreference`、`RadioButtonPreference` 和 `Switch`。来源校验行改为原生组件承接整行点击，行尾开关只展示状态 |
| 文字与图标操作 | 80 处调用通过透明的 `Button` 内容槽替换手写文字按钮，保留禁用色、危险操作色、图文混排与最小触控区。普通图标按钮仍走 `AppIconButton` |
| 单行输入 | 18 处紧凑输入调用改由 Miuix `TextField` 的 `insideMargin` 实现。保留中文标签、占位、只读和完成键。10 处整页表单原本已使用 Miuix |
| 搜索与多行 | 搜索清空键改为 `SearchClearButton`。搜索编辑区保留 Foundation 的 40dp 最小高度、搜索和完成两种键盘操作。多行编辑保留顶端对齐和错误描边。两者都读 Miuix 色槽 |
| 页签和分段选择 | WebDAV 的同步方式和云端书籍备份切换改用 `TabRowWithContour`，按粗体实测宽度，容纳大字和窄屏。表单选项保留单选语义、禁用和自定义值。搜索、目录、阅读设置的短下划线页签与旁边操作共用空间 |
| 进度和滑杆 | `LinearProgressIndicator`、`InfiniteProgressIndicator`、`CircularProgressIndicator`、`Slider` 和调色用的 `HsvHueSlider` 继续复用。阅读页保留拖动实时预览与连续色面 |
| 红点与滚动 | 更新红点改用 `Badge`，齿轮处保留描边和状态描述。书签列表加非交互 `verticalScrollBar`，避开底部提示与导航栏。目录保留大触控区、章节气泡、跳章和振动 |
| 菜单、面板、玻璃 | 17 处菜单、19 处下拉设置、38 处确认框和 15 处底部面板通过统一层复用 `WindowListPopup`、`WindowDialog`、`WindowBottomSheet`。阅读设置与目录用 `OverlayBottomSheet`。保留 `DialogWindowBlur`、边缘高光、遮罩、列表末行避让和点击拦截。Android 13 以下、系统禁用模糊、轻量模式或缺少取样层时按所在场景回落实色 |
| 阅读内核、系统集成 | 分页、选区、波浪线和纸张绘制需要自有坐标。登录和规则向导仍需要 WebView。替换成常规页面控件会失去现有行为 |

在新增控件时优先看现有封装和锁定版本的原生能力。只有需要原生组件未提供的语义、排版或手势时保留定制，在组件文件中写明差异。验收包括最大字体、横竖屏、TalkBack、键盘、低版本、深色、减少动画和关闭模糊。

## 二、订阅下线与旧数据

- 删除订阅列表、文章、网页、来源管理、书架入口、外观开关、设置项目、相关导航和注入，移除启动预热、缓存清理、RSS 仓库、DAO、专用引擎、图片重试及相应旧测试。
- 返回栈使用新的保存键，避免从旧版保存状态中反射已删除的路由。升级后恢复旧任务会回书架，书籍的阅读进度独立保存。同版进程重建仍由 Nav3 恢复。
- 沿用 Room 30。保留两张历史表的实体和完整迁移链。既有规则、文章及已读标记仍在，旧缓存没有立即释放磁盘。若后续提供清理操作，先展示可释放量，单独确认并允许导出，不能在升级或启动时自动清空。
- 本机不再从旧表生成备份，也不把远端订阅写回旧表。WebDAV 继续兼容旧 `rssSources`，共享文件与多设备合并时保留旧设备的远端规则、分组及删除记录。旧版未上传的本地订阅不会被新版同步。
- 通用 XML 根节点识别、网页正文解析、JS、普通来源规则和净化规则继续支持。删除通用 XML 识别会让部分现有来源解析错误。

## 三、下载包实测

单位统一为字节，展示用 MB 按 1,000,000 字节，内存预算用 MiB。以 2026-12-14 发布的[预发布 APK](https://github.com/radiumCN/inkwell/releases/tag/v0.6.7-beta.3)为真实基准。关闭实验时默认发布流程和应用内校验不变。

| 已发布主包 | APK 内占用 | 占整包 |
| --- | ---: | ---: |
| 两个未压缩 DEX | 10,063,528 | 93.36% |
| 资源表 | 312,004 | 2.89% |
| `res/` | 157,446 | 1.46% |
| `assets/` | 67,282 | 0.62% |
| 四个 ABI 的原生库 | 29,121 | 0.27% |
| 清单、元数据、签名及其余 ZIP 开销 | 149,861 | 1.39% |
| 合计 | 10,779,242 | 100% |

独立翻译引擎 5,685,430 字节，6 个 arm64 原生库占 5,543,504 字节。它与模型均未计入主包。主包资源已较小，删图标、裁架构或砍掉双栏都不应是第一步。

### 同环境对照

JDK 21、AGP 9.5.3、Android 37.2，开启 R8 和资源收缩。本地 Release 使用本地签名，没有 CI 写入的版本说明。对照包比公开包小 783 字节，解压后两份 DEX、两份 ART Profile 与公开主包一致。下面仅在本地同签名的包之间计算差值。

| 构建 | 普通包 | 压缩实验 | 单独压缩节省 |
| --- | ---: | ---: | ---: |
| beta.3 主包 | 10,778,459 | 5,644,427 | 5,134,032（47.63%） |
| 本次主包 | 10,647,206 | 5,581,862 | 5,065,344（47.57%） |
| 独立翻译引擎 | 5,685,446 | 2,145,422 | 3,540,024（62.26%） |

本次主包在相同默认打包规则下净减 131,253 字节（1.22%），包含订阅移除、Miuix 迁移和性能规则调整。若同时开启 DEX 压缩，较原始本地对照共减 48.21%。两项节省不能按各自百分比相加。两份 APK 的差额不等同于删除某个依赖的独立收益，R8 会重新做内联、合并和裁剪。

### DEX 的重点

对同一构建的 APK 与 R8 `mapping.txt` 运行 `apkanalyzer dex packages --defined-only --proguard-mappings`。最终 APK 的 `androidx.compose.material3` 和 `androidx.compose.material3.adaptive` 都为 58,405 字节，未发现独立 MD3 视觉组件或 RSS 专用包。下表采用工具的包级估算，包含子包，不能与 ZIP 字节直接相加，也不能作为移除某个库的收益承诺。

| 包 | beta.3 估算字节 | 判断 |
| --- | ---: | --- |
| `com.radium.inkwell` | 2,354,722 | 含 UI 1,228,089、数据层 534,280、core 441,207。原 UI 和 core 的 RSS 子包合计 78,659，未含数据库、DI 和关联依赖 |
| `androidx.compose` | 1,576,276 | UI 基础。其下的 `material3` 与 `material3.adaptive` 同为 57,926，未出现 MD3 控件包 |
| `org.mozilla` | 1,008,098 | Rhino 脚本兼容是首个值得测试的依赖，全面放开混淆有反射与脚本行为风险 |
| `top.yukonga.miuix` | 342,233 | 复用原生控件，保留图标、连续圆角、模糊和高光 |
| `org.jsoup` | 195,525 | 本地书和来源规则仍使用 |
| `androidx.appcompat` | 176,783 | 本项目解析到 Biometric 1.4.0 和 Koin Android 4.2.2 都引入 AppCompat。单独替换扫码库无法去掉它，保留解锁和依赖注入 |
| `com.google.zxing` 与 `com.journeyapps` | 145,342 | 评估扫码入口使用率。替换时要保留离线识别、拒绝相机权限和无 Google 服务设备行为 |
| `okhttp3` 与 `coil3` | 120,346 与 94,491 | 网络与封面共用。优先收紧运行时缓存和无效下载 |

### 打包实验怎么放量

- 主包实验只设置 `packaging.dex.useLegacyPackaging`。现有主包的 JNI 压缩已经开启。保留 DEX 直读的普通包作为对照，记录安装前后空间和应用首次、第二次、编译后启动。参见 [AGP DEX 打包选项](https://developer.android.com/reference/tools/gradle-api/9.3/com/android/build/api/variant/DexPackagingOptions)。
- 翻译引擎单独设置 `packaging.jniLibs.useLegacyPackaging`。压缩会涉及安装时提取库，可能增加安装后占用。要测 ARM64、4 KB 与 16 KB 页、首次绑定、模型加载、连续翻译、服务重启和覆盖安装。不能删一个 `.so` 仅看编译是否通过。参见 [Android 原生库打包与页大小](https://developer.android.com/guide/practices/page-sizes)。
- 首轮只让内部测试设备切换一种变量。主包先验证、引擎后验证。线上保持一个主 APK 和一个 `.apk.bin` 引擎附件，复用现有签名、版本规则和 SHA-256 校验。回滚时取消实验并发递增版本，避免降级数据库。
- 新版统一用 R8 完成代码裁剪。暂不切换发布 AAB、不拆分主包 ABI、不额外引入二次压缩或自解压安装器。主包原生库即使全部去掉也只涉及约 29 KB。仅保留 arm64 会损失 x86 与其他设备支持。

## 四、安装后占用与性能

下表保留代码审计时的计划。已实施的缓存、依赖和内存优化以及实测边界见[第一轮实施记录](2026-12-cache-memory.md)。当前默认保持 DEX 直读。

| 优先级 | 发现 | 准备实施的改动 | 验收与保护 |
| --- | --- | --- | --- |
| P0 | `ReaderTranslator` 按模型、语言和原文写入 `cache/reader-translations`，文件数随阅读增长。TXT 另存 `.u16` 和 `.idx` 加速重开 | 统一统计译文、TXT 索引和解码副本。第一轮分别试 64 MiB 和 128 MiB 软上限，再以文件数、空闲空间和最近访问共同裁剪。索引和正文副本成对清理 | 使用中和正在写入的书不删。大文件超过单桶预算时延至退出阅读再处理。离线仍可从原件打开，原件和进度不动 |
| P0 | `TranslationEngineService` 仅在文件描述符不能直接使用时复制模型。异常中止可能留下完整的 `translation-model-*.gguf` | 在引擎进程空闲时识别上次异常留下的副本，按创建记录和活跃任务确认归属。保留模型下载目录的用户文件 | 用强制终止和再次加载验证。只处理本引擎私有临时目录。用户下载的模型可以占数百 MB 到数 GB，单列入口并由用户主动卸载 |
| P0 | `UpdateInstaller` 校验完成才清旧包，安装成功后最终 APK 仍可能留在 `cache/updates` | 首帧后核对已安装包名、版本、签名与任务状态，清理已安装版本的重复安装文件和过期中断文件 | 下载、分享、安装、重试期间跳过。引擎包单独判断，不根据文件名删除未安装的更新 |
| P0 | `ChapterContentCache` 存放于 `files/cache`，默认 14 天按进度和时间清理，无统一总量上限。当前设置页直接 `clearAll()`，需核对 `chapter.isCached` 对应状态 | 区分显式离线、临时预读、正文图片和普通正文。先统计体积与受影响书籍，按类别清理。写入任务沿用现有 epoch，完成后在仓库层校准缓存标记并支持中断恢复 | 手动离线内容默认保护。断网打开、清理同时预取、清理后目录图标及下次重启状态一致。数据库事务内不做大文件 IO |
| P1 | `BookSourceRepository.prepareExistingNativeRules()` 每次进程启动遍历未删除来源，含停用项。规则用软引用缓存 | 将必要的升级检查与可推迟的预热分开。优先当前书和近期启用来源，余下分批，前台发起搜索时切换优先级，按版本和更新时间防重复 | 比较 0、200、2,000 条来源下首屏与首次搜索。保留主题和阅读偏好预读、同步时序，不能把启动成本全转嫁给首次搜索 |
| P1 | `ChapterContentCache.touched` 持有访问过的路径，`ReaderImages` 的尺寸与失败信息也会积累 | 对触达路径做分时轮换或有限 LRU，清书时失效。图片失败信息设短期重试与总量上限 | 长书全文搜索和无效图片滚动后回落到稳定范围，不能误删频繁访问的章节 |
| P1 | Coil 封面磁盘 50 MiB，内存上限按堆预算在 15–48 MiB 间。阅读位图另有不超过堆 1/8、最多 48 MiB 的缓存 | 两者按活跃页面协调内存水位，后台或系统内存紧张时释放闲置项。保留降采样与解码并发保护 | 对比书架快速滑动、封面放大、图文翻页与前后台切换。记录 PSS、缓存命中率和长帧，避免反复解码 |
| P1 | 阅读页、书架和面板均有玻璃取样。现有策略已做低分辨率取样和能力降级 | 在 Perfetto 对比普通、夜间和轻量显示。只在浮层可见或退场期间维护需要的图层，避免重复取样或对 WebView 强制模糊 | Android 11、13 和 17 都要看，滚到最后一项、软键盘打开、玻璃关闭时仍可读可点 |
| P2 | Rhino 在 `app/proguard-rules.pro` 整包保留，脚本桥依赖反射 | 在实验分支用 R8 的 `usage.txt`、`seeds.txt` 和 `-whyareyoukeeping` 分析。按桥接类、反射入口及序列化要求逐项收窄 | 要有来源导入、登录、JS 网络桥、搜索、目录、正文、换源和历史规则的 Release 回放。没有真实覆盖就保留旧规则 |
| P2 | Room 保留软删除记录与用户统计。旧 RSS 数据不会再自动清理 | 统计数据库、WAL、空闲页与各表字节，结合备份协议设计可选导出和清理 | 不在启动时 `VACUUM`，不直接删除 WebDAV 删除记录。清空或回滚版本不能让旧设备重新上传已删书 |

开发者日志默认不开，常规操作日志已有容量和时间限制。登录 WebView、DOM 库、脚本引擎、备份合并与文本排版的兼容成本高，应先优化调用时机和对象寿命。资源表总计约 305 KiB，裁语言会影响第三方文案与无障碍，排在缓存和代码压缩之后。

## 五、验证、复现与回滚

### 本次验证

- 已验证 Debug 与 Release 两条运行时依赖，旧版 Debug 的引入路径由 `dependencyInsight` 复核。最终 Release 已做 R8 映射复查，未发现 Material 2/3 控件包、Material Icons 或 RSS 业务包。
- `:core:test`、`:reader:test`、`:app:testDebugUnitTest` 分别通过 676、124、642 项，共 1,442 项。迁移用例使用仓库内 6 份不同的来源样本，全部转换成功，备份字节与还原值一致。尚未用外部真实规则库复测。并行高负载时两项正则限时用例曾分别超时，保持原阈值串行重跑通过。已把源码扫描和 Gradle 输入统一排除本地临时构建、缓存和模拟器目录，保留所有在库源码。
- 已编译 Debug、Android 测试包、两个基准模块变体和普通 Release，实验后重建普通 Release 并比对 SHA-256。未改版本或发布渠道。
- Android 17 独立模拟器用虚构的旧订阅和近期已读记录做覆盖升级，验证书架订阅消失、设置重排、Room 版本 30、两条旧记录与 SQLite 完整性。最终压缩实验包可安装启动，已实测 WebDAV 页签切换、深色 1.55 倍字体、搜索清空、网络导入弹窗输入与取消、设置双栏及切回窄屏。
- 紧凑输入框在空值时的无障碍节点为 `android.widget.EditText`，提示文字在外层描述节点可见。尚未用真机 TalkBack 校验实际播报顺序。
- Android 17 模拟器首轮在系统写入任务快照时中断。恢复后发现换源测试在收到页面错误时可能读到上一帧浮层，已改为在原 15 秒限时内分别等待页面、会话和浮层状态，未调整业务逻辑。书签、备份恢复、来源修复、WebView、对话高亮、换源与排版等 23 项设备用例连续两轮全部通过。
- 完整设备回归分两批执行，50 项通过，1 项因缺少 ARM64 引擎运行环境和 GGUF 样本跳过。网页渲染测试改用仅服务样本域名的测试代理，登录用例清除并验证独立测试会话的 Cookie，正式代码的内网保护与登录行为保持不变。Debug 主包拒绝了不同包名的 Release 引擎，匹配的 Debug 引擎通过模拟下载和签名校验。
- 尚未测量物理机安装占用与启动，也未在 ARM64 设备上运行压缩版独立翻译引擎。以下门槛是建议，不能从模拟器启动一次的耗时推断量产表现。

### 后续放量建议

| 阶段 | 样本 | 建议通过条件 |
| --- | --- | --- |
| 普通构建 | Android 11、13、17，手机、平板、折叠屏，深浅纸色，1.0 / 1.5 / 2.0 字体缩放 | 旧数据保留，设置、双栏返回、书签、对话框、登录和同步不回退，交互只触发一次 |
| 压缩测试 | 同机、同版、同签名，两包交替安装。每个组合至少 10 次，分别记录无编译与 Baseline Profile 场景 | 主包下载量目标下降超过 40%。冷启动中位数回退不超过 5%，高分位不超过 10%。另报净安装占用、安装耗时和首章可读时间，超预算时继续默认打包 |
| 缓存与内存 | 2,000 个来源、上千章长书、大 TXT、图文 EPUB、持续翻译、低存储与中途杀进程 | 分项清理前后可核账。手动离线、原书、书签、登录、模型零误删。长时间滚动后对象数趋稳 |
| 回归基准 | 仓库已有 `StartupBenchmark`、`ReaderBenchmark` 和 `BaselineProfileGenerator` | 在同一物理设备、相同刷新率与温度下记录首帧、完整显示、首章、帧耗时 P95、PSS 和 GC。硬件差异明显时分别报告，模拟器仅做功能冒烟 |

### 本地命令

从仓库根目录运行。对照前复制普通 APK，实验后再按正常命令打一次包。不要将实验包上传到更新渠道。实际发版仍由附注标签工作流签名。外部工具需使用 Android SDK 下的 apkanalyzer。

```powershell
.\gradlew.bat :core:test :reader:test :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:dependencies --configuration debugRuntimeClasspath
.\gradlew.bat :app:dependencies --configuration releaseRuntimeClasspath
.\gradlew.bat :app:dependencyInsight --configuration releaseRuntimeClasspath --dependency androidx.appcompat
.\gradlew.bat :app:assembleRelease :translation-engine:assembleRelease
$normal = 'app/build/outputs/apk/release/app-release.apk'
$engine = 'translation-engine/build/outputs/apk/release/translation-engine-release.apk'
$sample = New-Item -ItemType Directory -Path ("tmp/size-" + [guid]::NewGuid())
Copy-Item -LiteralPath $normal -Destination "$sample/main.apk"
Copy-Item -LiteralPath $engine -Destination "$sample/engine.apk"
.\gradlew.bat --no-configuration-cache --init-script tools/apk-size-experiment.gradle :app:assembleRelease :translation-engine:assembleRelease
python tools/apk_size.py "$sample/main.apk" $normal --same-code
python tools/apk_size.py "$sample/engine.apk" $engine --same-code
.\gradlew.bat :app:assembleRelease :translation-engine:assembleRelease
apkanalyzer dex packages --defined-only --proguard-mappings app/build/outputs/mapping/release/mapping.txt $normal
```

[APK 对比工具](../../tools/apk_size.py)按 ZIP 条目所占字节统计，单列签名及容器开销。`--same-code` 比对解压后的 DEX、原生库和基线配置散列，不代替签名验证、清单核对或安装测试。[压缩实验脚本](../../tools/apk-size-experiment.gradle)只在显式指定时对 Release 生效，不改构建默认值。

迁移样本来自 `docs/book-source-v1/fixtures/portable-*.json`。在仓库根目录用独立的 PowerShell 会话运行下列命令。

```powershell
$sample = New-Item -ItemType Directory -Path ("tmp/migration-" + [guid]::NewGuid())
$fixtures = Get-ChildItem -Path 'docs/book-source-v1/fixtures/portable-*.json' | Sort-Object Name
$rules = @($fixtures | ForEach-Object { (Get-Content -LiteralPath $_.FullName -Raw -Encoding utf8 | ConvertFrom-Json).source })
$env:INKWELL_LEGADO_MIGRATION_SAMPLE = Join-Path $sample.FullName 'sources.json'
[IO.File]::WriteAllText($env:INKWELL_LEGADO_MIGRATION_SAMPLE, (ConvertTo-Json -InputObject $rules -Depth 100))
.\gradlew.bat --no-parallel --max-workers=1 --no-build-cache :core:test --rerun
```

设备回归使用独立测试机。先构建并安装同一签名的 Debug 主包和 Android 测试包，把 Debug 引擎安装包作为样本放到主应用私有缓存 `translation-engine-test/engine.apk`。用 AndroidJUnitRunner 跑全套，若模拟器在保存任务快照时中断，可独立运行 `ReaderBilingualGestureTest`，其余用例用 `notClass` 排除这一项。真机翻译需另装同签名 ARM64 Debug 引擎并放入 `translation-engine-test/fixture.gguf`。压缩版 Release 要与同签名 Release 主包配对单独验证。
