# 反馈日志

反馈附件中的 `usage-events.jsonl` 是应用主动记录的最近操作，每行一个 JSON 事件。
它独立于开发者选项中的系统日志录制；用户不必提前开启录制即可在反馈时附带最近操作。
运行日志使用 multipart 的 `logs`，和用户选择的 `attachments` 分开上传。附件支持截图、录屏和其他文件，最多 4 个、合计 25 MiB，两者均在服务端私有保存 30 天。开发者可按公开 issue 的提交编号从服务器查找日志 ZIP 和用户附件 ZIP。

已提交的反馈可以在「处理进展」中追加应用日志，已关闭的反馈也支持。该操作需要本机保存的回复凭证，确认上传后会生成一份新的日志快照。开发者可在反馈存储目录按 `issue-<反馈编号>-*.logs.zip` 查找追加的日志，各份快照分别保留 30 天。

## 已记录范围

| 事件 | 用途 |
| --- | --- |
| `app.start / foreground / background / crash` | 区分应用会话、前后台和崩溃。崩溃记录异常类型及最多 8 个栈帧，不记录异常消息 |
| `app.previous_exit / app.memory.trim` | 系统报告的进程退出原因、内存样本和运行时内存回收级别 |
| `navigation.go / back / visible` | 页面跳转请求与当前页面，记录稳定页面名、前台宿主及栈深，不记录路由参数 |
| `book.open / open.ignored` | 打开书籍及被重复打开保护拦截的操作 |
| `ui.click` | 阅读菜单的目录、换源、设置，以及搜索、刷新、同步、提交反馈等关键操作 |
| `reader.input` | 点按、滑动松手、动画开始、提交、回滚、中断、边界拦截、读屏翻页、滚动跨页 |
| `reader.input.volume / menu_swipe` | 音量键和菜单滑动的程序化请求 |
| `reader.flip.commit_requested / blocked / page.shown` | 翻页提交请求、无法翻页的原因及最终显示的章节、页码和字符偏移 |
| `reader.chapter.request / seek / chapter.load.start / chapter.load.end / chapter.load.failed` | 跳章、拖动进度及章节加载（含预取）的结果与耗时 |
| `reader.chapter.refresh / reader.chapter.refresh.end` | 重新获取本章的入口、忽略、取消、过期、缓存更新和页面发布结果 |
| `reader.navigation.frames` | 打开、跳章和拖动的状态就绪、帧提交与窗口慢帧摘要 |
| `reader.image.failed / reader.image.retry` | 插图读取、尺寸测量、解码和查看大图失败的分类及手动重试 |
| `offline.start / sample / failures / end` | 离线下载范围、首个错误、失败分布、进度及停止原因 |
| `reader.chapter.load.network` | 前台网络章节的缓存读取、书源获取和落盘诊断 |
| `reader.chapter.purify.empty` | 在线或本地章节被用户规则删空时的执行阶段、作用范围、规则位置和剩余字符数 |
| `reader.chapter.purify.timeout / reader.chapter.recovery / reader.retry` | 净化超时降级、原失败和恢复动作与后续加载的关联 |
| `purify.rules.import / purify.rules.toggle` | 导入成功后新增和更新数量、实际写入中启用的条数、启停请求涉及的条数。单条启停附带会话内规则引用 |
| `reader.progress.restore / reader.progress.write` | 打开时库中位置和恢复位置、主动保存和退出刷盘的结果、跳过原因 |
| `reader.time.write / reader.bookmark.write` | 阅读时长落库失败的触发点和类别，书签添加、删除与撤销的实际结果 |
| `reader.progress.replace` | 本地书文件替换的进度映射方式、书签计数与事务结果 |
| `reader.source.search.end / change.request / change.end / auto.*` | 手动搜索结果、切换与撤销结果、自动探测各阶段淘汰数量和有限的失败样本 |
| `feedback.collect.failed / feedback.append.result` | 初次收集失败、追加日志收集和上传结果。上传结果发生在快照之后，可在后续日志中查看 |
| `feedback.attachment.result / feedback.start / feedback.archive / feedback.result / feedback.reply.result` | 附件读取、每次提交入口、打包与收集、首次反馈及本地凭证保存、讨论回复结果 |
| `reader.chapter.cache_upgrade` | 正文已显示后，旧纯文字缓存的后台补全结果 |
| `reader.session.load.* / menu.toggle / sheet / settings.apply / source.*` | 进书、阅读面板、设置与换源状态 |
| `reader.settings.paper_selected / paper_applied` | 接收到的纸张选择与实际生效的主题切换，只记录主题 ID |
| `reader.speech.start / engine / chapter / first_start / advance / stalled / error / stop` | 朗读启动、引擎连接、章节准备、首句回调、跨章、停滞恢复、错误和停止 |
| `reader.translation.prepare / reader.translation.batch` | 翻译引擎和模型准备、当前段落和预取批次的缓存命中、成功、失败及取消 |
| `bookshelf.* / search.* / feedback.*` | 导入和移除数量、搜索耗时及失败数量、日志选项、附件数量和反馈结果，不记录输入值或附件名称 |
| `search.page.end / preview.candidate / preview.open / detail.refresh` | 加载更多的来源结果分布、预览候选尝试、入架或阅读、书籍详情刷新 |
| `source.import.result / source.edit.result` | 书源预览、写入和放弃，向导验证、保存及原生修订保存 |
| `source.login.result / source.login.renew` | 登录表单、提交和浏览器返回结果，登录检查脚本实际发起的自动登录 |
| `bookshelf.ready` | 书架进入组合至首批数据和视图配置就绪的耗时及布局，可与继续阅读封面加载时间对照 |
| `bookshelf.refresh.end` | 下拉追更的批量结果，按 `trace_id` 对应 `ui.click` 中的 `bookshelf.refresh` |
| `bookshelf.remove / bookshelf.remove.end` | 移出书架或彻底删除的请求、匹配数量、数据库提交与文件清理结果 |
| `cache.cleanup` | 手动清理、冷启动、进书维护的目录和文件删除、跳过与缓存标记修复 |
| `bookshelf.import.request / batch / end` | 文件或目录导入入口、逐批处理数和最终结果 |
| `bookshelf.folder_preview / folder_scan / folder_scan.result / folder_scan.end` | 目录预览、扫描入口、逐目录结果和本轮汇总 |
| `bookshelf.migration.preview / start / end` | 迁移预览、选择数、新增、合并、缺源和失败计数 |
| `source.check.*` | 书源校验轮次、前台服务状态、进度、失败与重试阶段和停止原因。进度在完成数变化时最多每 10 秒记录一次 |
| `source.trial` | 来源详情与修复草稿试读的入口、最后阶段、结果和耗时 |
| `feedback.discussion` | 处理进展首屏与翻页的请求状态、响应解码、耗时和是否有后页 |
| `tags.merge / tags.export / tags.import.preview / tags.import.result` | 标签合并、生成本机导出文件、导入预览和实际写入结果 |
| `reader.poll.submit` | 投票的待提交记录、请求及回执处理结果，不记录投票选项、备注或凭证 |
| `bookshelf.continue.cover` | 继续阅读卡片前景与背景共用的缩略图加载结果、来源（内存、磁盘或网络）和耗时。不含地址或书名，不代表屏幕实际呈现时刻 |
| `update.check.result` | 手动、启动或单次中转检查的实际来源、渠道、结果和失败状态码。限流时记录判断依据及重试时间；403/429 仅记录是否有 GitHub 请求标记或边缘验证标记，不保存原始响应 |
| `webdav.sync.result / webdav.book_files.result` | 同步和文件传输结果、耗时、失败类别，以及文件成功、隐藏跳过和失败数量 |
| `webdav.job.start / job.end / auto.start / auto.failed` | 系统任务、停止原因、重试决策、自动同步入口及进入仓库前的错误 |
| `webdav.book_files.list` | 本地备份或远端恢复清单的读取和筛选结果 |
| `webdav.sync.part / webdav.sync.progress` | 各同步部分的阶段耗时、写入冲突和阅读进度合并决策分布 |
| `webdav.sync.choice` | 位置或来源有差异时的有限书籍样本和合并选择 |
| `reader.text_search.end` | 本章或全书搜索耗时、扫描数、缺失数、失败数、命中数、截断与取消原因，不记录搜索词 |
| `reader.image.retry / reader.image.retry.end` | 按 `trace_id` 关联点击和结果，区分读取、尺寸测量、重排与解码 |
| `purify.import.preview / purify.import.result / purify.rule.save` | 规则读取、解析、比对、放弃或写入，以及保存时的校验和写入结果 |
| `explore.page / explore.add` | 发现页首屏、翻页的返回和新增数量，以及加入书架的阶段和结果 |
| `reader.speech.pause / resume / resume.end / focus`、`translation.engine.install / translation.model.action / state / read` | 朗读暂停和恢复原因、首次有效恢复回调、音频焦点变化、翻译引擎安装交接、模型操作、状态变化和读取失败 |
| `webdav.auth / connection / permission / auto.skip / backup.export / backup.read / backup.import / sync.replicas` | 授权、连接与权限、自动同步跳过原因、手动备份导入导出及远端副本合并耗时 |
| `update.download.* / update.install / update.installed_copy` | 下载、缓存与校验、申请安装权限、交给系统安装器、确认本地安装包与已安装应用一致 |

书内搜索的 `stage=chapter/book` 分别表示本章和全书。取消时保留已扫描的数量。
插图重试按同一会话的 `image` 区分资源，重复点击各有自己的 `trace_id`。
`duplicate` 表示已有请求在处理，`not_visible` 表示重排后未进入可见区域的解码流程。
`decode_read` 失败时尚未取得图片数据，`decode` 成功表示已生成位图。

规则导入按 `trace_id` 关联预览和确认。预览失败先看 `read/parse/compare`，
预览成功后再看 `select` 阶段是否放弃或 `write` 阶段实际写入了多少条。
规则保存区分 `validate` 与 `write`，不记录规则内容或导入地址。

更新按 `trace_id` 关联下载和校验，`artifact=app/engine` 区分应用和翻译引擎。
`integrity` 检查文件完整性，`signature` 校验安装包，`publish` 将通过校验的文件保存到本地缓存。
`permission_required` 表示需要安装权限，`handed_off` 仅表示已交给系统安装器。
实际运行版本以随后 `app.start` 中的版本和 `build` 为准。仅在清理缓存时发现匹配副本才有
`update.installed_copy`，缺少该事件无法判定安装失败。

书架追更只汇总本轮向用户展示的书籍，后台静默追更不单独留样。`total` 是计划处理数，
`done` 为有更新、无更新、缺源、超时和其他失败的合计。后三种分别为 `missing`、`timeouts`、`failed`。
应结合 `outcome` 区分无网络书、全部成功、部分失败、全部失败和取消。取消时可能只完成一部分。

反馈按 `trace_id` 关联一次操作。`feedback.start` 在收集前写入，`feedback.archive` 分别记录附件打包
和日志收集结果及压缩后大小分档。读取附件是选择文件时的独立操作。当前页面中相同请求重试沿用
`group_id` 并递增 `attempt`，没有请求编号的纯文字回复按次独立计数。`feedback.result` 的 `success`
指服务端已接受，`receipt` 另行区分保存成功、服务端未提供凭证、凭证加密失败、记录保存失败和未确认。
日志收集结束和上传结果均晚于本次快照。事件不含反馈内容、联系方式、文件名、请求编号和回复凭证。

搜索首个结果行布局时记录 `search.first_visible`，耗时从提交搜索开始，并单列书源准备耗时。
其中 `publish_ms` 从首个含匹配项的书源结果返回计到首行布局，涵盖筛选、合并、排序和界面发布。
`search.source.timing` 记录来源请求准备、抓取及解析的耗时、解析出的条数和结果状态。准备包含生成搜索地址，
抓取包含请求头、HTTP 重试、响应解码和登录检查。尚未进入的阶段为 `null`。来源仅用会话内摘要关联。
每次搜索最多记录 12 个来源请求，小于等于 8 个来源时记录每个已结束的请求，来源较多时仅记录耗时至少 1 秒的请求。
`navigation.visible` 的 `host=main/standalone` 表示主栈或独立阅读页。宿主恢复前台时重新上报栈顶，阅读页内打开翻译模型显示为 `translation_models`。
SharedView 启动独立阅读页成功后，`book.open` 与 `sharedview.open` 携带相同的会话内匿名书籍引用。页面退出后异步写入的事件可能已经显示返回后的页面名。

同一会话内按 `trace_id` 关联书架操作。移出书架先写库，彻底删除先清文件。
`db_committed` 只表示书行事务已返回成功。`cleanup_books` 统计走完文件清理的书，`cleanup_skipped` 统计复查时已不符合条件的书。
`deleted / skipped / failed` 按文件或目录计数，路径不属于应用或无法确认文件存在时计为跳过。中断时结合 `stage` 判断已完成的步骤。

`cache.cleanup` 的 `stage` 区分 `manual / startup / open`。整目录删除计入 `directories`，逐个移除的正文和图片计入 `files`。
`protected` 包括离线计划与保留书籍，`changed` 表示快照失效。`repaired / pending` 记录已修复和仍待修复的缓存标记。
后台没有删除、标记变化、遗留标记或异常时不发汇总。

目录导入的 `preview_id` 对应预览的 `trace_id`。手动导入与监控扫描将同一 `trace_id` 传给各批次，再按 `batch_id` 查逐文件结果。
扫描的手动或自动来源见入口和结束记录。批次中断时 `processed` 只计已处理项，入口 `empty / busy` 不代表发生了文件读取。
迁移按同一编号追踪预览和确认。网络书在事务返回后计数，本地书逐本累计。`missing` 是缺少可用来源的书数，`local_failed` 已包含在 `failed` 中。

`search.submit` 点击、暂停、恢复和 `search.round.end` 共享 `search_id`。一次首页启动只记一次结束，恢复后沿用编号并累计计数和有效耗时。
`how` 可区分没有可用来源、来源读取失败、替换、页面退出、暂停、提前停止及完成。
`search.round.end` 记录已完成源数，以及空列表、超时、限流、网络、HTTP 与规则错误计数，耗时扣除暂停等待。
空列表表示解析返回零条结果，可能确实无匹配，也可能是网页结构与规则不符。取消不计为书源失败。
`search_id` 在进程内递增。加载更多按轮次记录 `search.page.end`，暂停后恢复同一页可能产生多条记录。
`how` 表示这轮任务的结束原因，成功结束的轮次也可能包含个别来源失败。

手动换源每次打开面板有一对 `reader.source.search / reader.source.search.end`。
`no_book / busy` 表示未启动，`dismissed / replaced / closed` 表示监听提前结束。
用 `task_id` 对照 `reader.source.search.task.start / task.end` 的 `trace_id` 确认后台任务状态。多个面板可复用同一任务和已完成的结果。

预览按 `trace_id` 关联同一次加载中的候选尝试和后续操作。先查 `index`、`source` 和 `stage`，
再看详情耗时和目录条数。进入阅读或加入书架时可区分查重、换源、入架、定位及校验阶段。
书源导入时，预览和确认写入或放弃共用一个 `trace_id`，各自计时，预览数量仅为预计值。
批量校验按 `run_id` 对照 `source.check.start / stop / end`。停止请求与实际结束分开，`total` 是目标数，`done` 是处理完的数量，`saveFailed` 是写库失败数。
`completed` 表示任务跑完，来源仍可能全部失效。`source.check.stages` 在存在失败或重试时按搜索、详情、目录、正文分别汇总。
重试按发起前的失败阶段统计，最终失败按最后一次结果统计。没有进入阶段的失败计入 `other`。每轮重试、最终失败和保存失败合计最多保留 4 条 `source.check.sample`，仅含匿名来源引用和固定分类。
单独试读按 `source.trial` 的 `repair` 区分草稿，`input_mode=direct/search` 区分直接试读与从搜索开始。日志不含关键词、网址、试读内容或报告原文。
网页登录的 `session_saved` 仅表示会话已保存，续登的 `completed` 仅表示脚本执行完毕。是否认证成功还需结合后续请求判断。

朗读按 `trace_id` 关联，`connection` 区分引擎重连。换章或重连后记录首次有效 `onStart` 回调，
`part=title/body` 区分该次起播的是章节标题还是正文，
`since_start_ms` 从本次朗读开始累计，无法直接测量扬声器出声时间。按 `load_id` 可关联章节准备与
`operation=speech/local_speech` 的净化删空记录，`stage=fetch/render` 区分采集和阅读处理。
同章恢复不会重复触发章节的 `first_start`。按朗读 `trace_id` 和 `resume_id` 对照 `resume` 与 `resume.end`。
`started` 表示收到了当前引擎中仍在队列里的首个有效起播回调，耗时从恢复请求算起。25 秒没有回调记为 `timeout`，只结束诊断等待。
再次暂停、失败或停止也会结束本次等待。定时暂停见 `pause` 的 `timer / chapter_timer`，停止见 `stop` 的 `reason`，可区分用户、媒体控制、通知、暂停超时、任务移除和服务销毁。正常朗读不逐句记录。
模型下载的 `action` 表示操作结果，`state` 记录首次观察和后续状态变化，排队成功不代表模型可用。
翻译按面板会话的 `trace_id` 关联准备及各批次。批次区分当前请求和预取，记录缓存命中、新完成和失败的数量，
`failed_stage` 标记首个失败环节。引擎连接失败时，`error` 可区分 `activation_failed / bind_rejected / connect_timeout / disconnected` 和组件状态。朗读、翻译和书源登录均不记录正文、译文、表单值或凭据。

横向翻页的 `flip_id` 在当前翻页容器内递增，用于关联同一次翻页的渲染、收尾和提交。
仿真模式的 `RENDER_SELECTED` 在选择或更换渲染方式时记录，`render` 区分双位图卷页、
直接绘制底页、后翻时直接绘制尚无位图的卷曲页、邻页尚不可用时保持静止，以及降级平移。
`curl_corner` 和 `curl_pin_y` 记录卷角所在页边与触点 Y 是否固定。
`SWIPE_RELEASE` 记录阅读区域尺寸、手势起止区域、持续时间和松手横向速度。起止区域按阅读区九宫格从左上至右下编号 1 至 9，每次松手记录一次。升级后清理旧事件时移除起止像素坐标。
`reason` 记录渲染切换或中断原因。
`ANIMATION_START` 的 `settle_ms` 是计划时长，`INTERRUPTED`、`COMMIT` 和 `ROLLBACK` 中同一字段是
从请求收尾到该事件的实际耗时。直接切页或取消手势时，提交原因也会记录。
这些事件描述应用选择的渲染路径和状态变化，无法确认设备实际呈现了多少帧。

章节、页码和字符偏移从 **0** 开始。`page.shown` 记录阅读器状态中的落点。一次 `TAP` 或 `SWIPE_RELEASE`
并不等于翻页成功，需要结合 `COMMIT`、`page.shown` 或 `blocked` 判断。
滚动阅读只在跨越分页边界时记录，不逐帧记录位移。未接入的按钮、系统手势不会自动成为业务操作事件。

同一进程内，按 `op_id` 关联打开、跳章或拖动、页面落点和帧摘要。目录跳转即使直接命中窗口也记录请求。
`chapter` 是物理章号，`logical` 是 EPUB 目录序号，没有分节时沿用物理章号。`page/pages` 属于当前分页结果，
`section_page/section_pages` 属于当前逻辑章。`layout` 区分窗口 `window`、部分排版 `partial` 和全量排版
`complete`。全量分页接替临时结果时，同一章、同一目录项、同一原文偏移沿用操作编号，页码可能变化。

进度条在松手或中断时汇总为一次 `reader.seek`，包含最后请求百分比、更新次数、生效次数、忽略次数和最后忽略原因。
只记录拖动的最终落点。全部被忽略的请求没有新页面和帧摘要。检查 `not_paginated`、`stale_page`、`partial`
和 `section_pending` 可区分尚未分页、旧页已失效、只有局部分页和逻辑章尚未排完。

`reader.navigation.frames` 从阅读会话开始加载、收到跳章请求或首次拖动更新开始计时。`state_ms` 是首个页面状态
就绪耗时，`first_commit_ms` 和 `last_commit_ms` 是正文组合后收到首个和最后一个硬件帧提交回调的耗时，
不包括开始操作之前的触控分发，也无法确认屏幕实际呈现时刻。`unchanged` 表示页面未变，`unobserved` 表示
状态就绪或松手后 2 秒内没有观察到目标帧提交。`superseded`、`stopped` 和失败均单列。
`frames` 统计与操作时间重叠的窗口帧，包含同窗口菜单。超出系统帧预算就计入 `slow`，系统未提供预算时
按显示刷新率估算。`max_ms` 是最长帧耗时，`dropped` 是系统未交付的帧指标数量。采集按操作启停，
帧提交后留 120 毫秒接收迟到的指标，计时不包含这段等待。零样本不能证明操作流畅。

章节加载可在同一进程内按 `load_id` 关联。加载结束记录以毫秒为单位的取正文（`acquire_ms`）、
阅读器净化（`purify_ms`）、图片尺寸测量（`image_measure_ms`）、等待分页锁（`paginate_wait_ms`）
和分页（`paginate_ms`）。取消或失败时也记录已经进入的阶段。内存分页已命中时可以直接复用，
无需发起章节加载。分页可先交付目标页，因此 `page.shown` 可能早于章节加载结束，也不能用于测量真实显示帧。

遇到 `reader.chapter.load.failed` 的 `error=user_purified`，按同一 `session` 和 `load_id`
查找 `reader.chapter.purify.empty`。正常加载和邻章预载的 `operation=load`。单独的预取
（`prefetch`）和旧缓存补全（`cache_upgrade`）在抓取失败时
按 `book`、`chapter` 和时间核对，`load_id` 为空。

重新获取本章按 `trace_id` 核对请求和结束。通过入口检查后分配 `load_id`，抓取、排版和
`operation=refresh` 的净化记录共用这个编号。抓取失败可能尚未进入排版，排版 `ready` 后也可能
写缓存失败。最终看 `reader.chapter.refresh.end` 的 `stage`、`outcome` 和 `cache_updated`。
`on_target` 表示发布时是否还在目标章，不能证明画面已显示。

- `stage=fetch` 是抓取时的通用规则。`rule_scope` 记录首个匹配原因，`global` 为不限范围，`source` 为命中来源，`title` 为命中书名。`stage=render`、`rule_scope=book` 是渲染时按书籍 ID 匹配的书内规则。
- 本地书阅读和朗读分别使用 `operation=local_load/local_speech`。在 `stage=render` 依次检查适用的通用规则（不限范围或命中书名）和书内规则。仅在原文有内容且净化后为空时记录，保留原有的空章处理方式。书内搜索扫描不逐章上报。
- `rule_row` 是当时「净化替换」清空搜索、选择全部筛选后的行号，包含关闭和本次未命中的规则。`rule_step` 是在本次适用且编译成功的 `rule_count` 条规则中的执行序号。两者均从 1 开始。导入文件的顺序可能不同。
- `chars_before`、`chars_after` 为该步前后整章非空白 UTF-16 单元数，跨段、逐段和表格均按规则汇总。同一轮先删空、再生成文字又删空时，按顺序保留首次和最终一次。删空位置可以定位直接触发的规则，前序替换也可能参与。
- `rule_ref` 用于对照用户提供的规则导出文件。将事件的 `session`、固定分隔串 `:rule:` 和导出 JSON 中十进制数字 `id` 直接拼接，按 UTF-8 计算 SHA-256，取小写十六进制前 16 位。仅对照该会话，规则编辑后同一 ID 也可能对应不同内容。日志不写入原始 ID、规则名、匹配式、替换串、作用范围原文或正文。

`reader.retry` 区分 `retry`、`show_original` 和 `show_images`。按 `failed_load_id` 找到原失败，
再用 `reader.chapter.recovery` 的 `load_id` 查对应的 `chapter.load.end`。其中 `original=true` 表示
本次加载使用了该章保留的原文。会话尚未就绪时重试走 `session.load.*`，没有原章节加载编号。
`reader.chapter.purify.timeout` 表示降级后继续使用正文。`fetch` 区分来源规则和通用规则，
`render` 表示阅读器净化。共享抓取的超时只跟发起实际抓取的请求记录一次。

换源在同一会话内用 `switch_id` 关联。`mode` 区分手动、自动、撤销。切换成功后继续核对
`session.load.*` 和 `progress.restore`，确认新来源能否重新打开。自动探测的 `probes` 按
搜索、详情、原生详情与目录联合调用、目录、正文和版本复核汇总淘汰数。异常、超时和删空计数
与阶段计数有重叠，取消不算失败。`sample` 最多记录首个异常和首个净化删空。探测中删空的
`operation=auto_probe` 按 `switch_id` 关联，章节序号是原目标章。

恢复进度时，`origin` 区分本机记录、刷新目录、同步锚点、越界校正和朗读位置。`held` 表示暂缓写回。
`toc_refresh` 说明是否尝试补目录及其结果，`anchor_check` 区分无锚点、基线读取失败、目录缺章、
缺少摘要、章首无需校验、正文读取失败、比对一致和不一致。打开失败时也可在 `session.load.failed` 核对。
本地文件替换的 `mapping` 区分自动映射与无法自动定位后的手选。`commit` 依据清理阶段的数据库文件引用
区分已应用和回滚。协程取消时仍可能已提交。不记录新旧路径、正文摘要或书签摘录。
`progress.write` 的 `written` 表示数据库更新匹配到行，原位置未变时允许保留原阅读时间。
`superseded` 表示写入顺序已过期，`guard_rejected` 表示数据库条件未匹配，不推断具体哪个条件失败。
常规防抖及逐句朗读写入成功不逐次记录，取消防抖等待也不算写入失败。
进度异常附带 `error` 分类，`trigger` 区分详情定位、试读入架、防抖、朗读、停止刷盘、页面释放和最终关闭。
阅读时长只在写入失败时记录 `reader.time.write`，区分定期保存、停止、页面释放和最终关闭。
书签按 `stage=add/delete/undo_add/undo_delete` 区分操作，重复插入记为 `duplicate`，找不到待删除记录记为 `missing`，不记录摘录。

标签预览和确认写入共用 `trace_id`，按实际写入时的匹配结果判断，存在未匹配书籍时记为 `partial`。合并比较请求数和实际合并数，导出成功只表示本机文件已生成。
反馈讨论按 `page=first/next` 区分首屏和翻页，保留配置、请求或解码失败及 HTTP 状态，不记录讨论内容、游标或凭证。
投票响应与本机回执分开判断。若 `reader.poll.submit` 在 `receipt` 阶段失败，先查 `http_status`，即使服务器已接收，本机也可能尚未更新。

前台网络章节另记缓存读取耗时和状态（命中、命中旧文字缓存、未找到、格式不兼容或读取未完成）。
`fetch_wait_ms` 包含等待共享抓取和写缓存的时间，包含在 `acquire_ms` 内。
共享抓取返回成功或异常时记录书源获取耗时（含抓取、解析和书源净化）。进入写缓存后记录耗时和 `write_status`，
区分写入、换源暂缓、缓存失效、文件错误、数据库错误及其他异常。等待方取消或整体超时时可能只有等待耗时。
未执行或未取得结果的字段为 `null`，不同于不足 1 毫秒的 `0`。新增字段只记录耗时、状态和进程内编号。

打开插图也会直接使用旧文字缓存（`text_only_hit`）。当前章已显示后才检查是否需后台补全，
按获取和写入分别计时，记录退避、取消和失效，失败只记异常类型。在线插图从可见页附近按需加载，分页不再包含网络图的下载和测量。

WebDAV 同步区分手动、自动和备份前同步。文件传输区分备份与恢复，取消时保留已经处理的数量。
失败分类仅记录类别或 HTTP 状态码。按 `sync_id` 关联总结果和 `books`、`native`、`tags` 各部分。
每部分累计远端读取、本地准备、合并、应用和写回耗时，包含重试。未进入的阶段为 `null`，不足 1 毫秒为 `0`。
多个远端副本的内部合并次数和耗时单列在 `webdav.sync.replicas`，已从 `read_ms` 扣除。
`webdav.auto.start / skip / failed` 的 `trigger` 区分冷启动、退后台和系统任务。前两种入口对连续相同跳过原因每分钟最多记录一次。
系统任务按 `webdav.job.start` 的 `sync_id` 查同步或跳过原因，按 `trace_id` 查任务结束和 `retry`。系统停止时在 Android 12 及以上附带 `stop_reason`。
`finished` 只表示任务已返回，也可能跳过同步。清单读取用 `webdav.book_files.list` 区分同步书架、本机查询、远端读取与筛选。
仅在成功时解释 `items` 和其中的 `blocked`。清单加载失败不能推断云端备份为空。
手动导入可按 `trace_id` 从
`webdav.backup.read` 追到 `webdav.backup.import`，区分文件读取、解码、合并、应用和保存基线。
`last_stage` 是最后计时的阶段，不能单凭它判定故障位置。`conflicts` 统计 HTTP 412。
仅在进度、来源或删除状态存在差异时记录合并决策。按更新时间、同时间决胜、本地文件、设备副本和删除分类。
`source_changed` 表示两侧来源不同，可与决策计数重叠。重试可能再次统计同一书籍，这些计数不能当作去重书籍数。
`webdav.sync.choice` 每个同步部分最多保留三本书的最后一次选择，跳过隐藏、删除和多副本内部归并。
按 `sync_id` 核对整批结果，再按会话内 `book` 查看后续恢复。单次合并选择不能证明已写入数据库。

插图故障按本地或在线、环节、错误类别在第 1、2、4、8… 次留样。`image` 为会话内匿名引用。
单张读取失败和超时、整批测量超时、资源缺失、图片无效和内存不足分别记录。整批超时的 `missing` 为未完成数。
MOBI/AZW 插图读取失败时，`record_out_of_range` 表示记录号越界，`empty_record` 表示记录为空，
`unrecognized_record` 表示记录无法识别为支持的图片。三类均不记录文件名、路径或原始数据。
单图重试以 `reader.image.retry.end` 为准。在线图片手动重试跳过磁盘副本，成功解码后才更新图片缓存。
内存不足时日志本身也可能无法写出。

离线下载按 `batch_id` 关联。`offline.failures` 只列发生过的错误，区分正文缓存读取、网络、超时、空正文、
净化删空、其他抓取错误、落盘、数据库标记以及图片获取和写入。图片按失败资源计数，`offline.end` 中的
`image_chapters` 沿用下载器按章统计的结果。`purify_fallbacks` 表示净化超时后仍取得正文的次数。
首个删空章节另记 `operation=offline` 的规则诊断。停止原因区分成功、部分失败、连续失败、来源变化、
缓存失效、手动取消和准备阶段错误。不记录章节地址、正文、规则内容或原始报错。

进程启动后在后台查询系统近期退出记录，仅取最近 8 条中与当前进程名匹配的最新一条，并限制在 7 天内。
ANR、低内存、Java 崩溃、原生崩溃等依据系统原因分类。历史可能重复出现或缺失，`age_ms` 便于对照时间。
不读取进程跟踪文件和退出描述。内存回调只记录级别，跳过单纯的界面隐藏，同一级别一分钟内限报一次。

## 时间与完整性

- `time`：UTC 时间；`elapsed_ms`：本次进程启动后的单调时间；`session`：本次进程的随机会话编号。
- `seq` 是会话内的事件编号，`screen` 是当前页面，`fields` 是诊断字段。
- 单条事件最多接收前 12 个字段，键名最多 32 个字符，脱敏后的值最多 96 个字符。超出数量上限、键名重复或截短后重名时，事件顶层的 `fields_dropped` 记录未保留的字段数，零时省略。键名重复时保留前 12 项中最后一次写入的值。单值长度裁剪不计入字段丢弃。
- 已满 12 项时，新增信息应拆到关联事件，通过已有编号串联。`fields_dropped` 和 `session_info` 都不占业务字段名额。
- `trace_id`、`search_id`、`sync_id` 和 `load_id` 只在同一 `session` 内按相同字段关联，进程重启后可重复。
- 写入走有界后台队列，不在点击/翻页线程上写文件，不在绘制或动画逐帧回调中打日志。
- 本地 4 个文件轮转，每个最多 256KiB，总计最多约 1MiB。首次写入、到期后再次写入以及导出时按事件时间清理满 7 天的记录。应用未运行时不执行后台删除。
- 操作快照自身超时会提示收集失败。系统日志不可用时保留操作记录并在反馈包加入 `logcat-status.txt`，区分启动失败、拒绝、超时、异常退出和空快照。
- 反馈和开发者手动导出的 `usage-events.jsonl` 最多 512 KiB，包含会话摘要和快照末行，导出前先排空此前已入队的事件。反馈包仅取最近 3 天的系统日志文件尾部，开发者手动导出会复制现存录制文件。
- 最后一条 `log.snapshot` 的 `fields` 给出本次进程累计的 `dropped`（队列满而丢弃的事件数）、`write_failures`（写入失败次数）和 `fields_dropped`（编码时舍弃的字段数，含随后未能入队的事件）。它们覆盖当前进程，不能用于判断历史会话是否完整。
- 它用于还原最近的关键路径，无法保证所有操作的完整历史。容量轮转、队列溢出、系统强杀或断电可能丢失记录。
- 上次写入被中断的半条记录会在再次写入前修复；ZIP 只导出完整事件行。

### 跨版本排查

导出时，按 `session` 找到该会话第一条保留事件的顶层 `session_info`。优先用其中的
`version` 和 `build` 判断故障发生版本。`device.txt` 反映导出设备当时的状态。旧记录缺少版本时
显示 `unknown`，缺少构建号时为 `null`，不会用其他会话的版本补齐。

- `first_seq` 和 `last_seq` 对应这份快照中该会话最早和最晚的已保存事件，不含导出时生成的 `log.snapshot`。序号不连续可能来自先前导出，不能据此计算丢失量。
- `start` 描述本地还保留的会话开头。`app_start` 表示启动事件仍在，`rotation` 表示文件轮转，`retention` 表示前段到期，`cleared` 表示清除日志后重新开始，`unknown` 表示依据不足。
- `export_trimmed=true` 表示本次导出受容量限制，又舍弃了这一会话较早的记录。它可与 `start=rotation` 同时出现。完全未进入快照的会话没有摘要。

同一会话写入新文件时，只在文件首条补版本。清理到期记录时，只将版本与构建号转给同一会话的下一条保留事件。

## 隐私与保存

操作事件不记录正文、搜索词、表单输入、书名、网页地址、文件路径或触点坐标。
书籍和来源仅使用会话内摘要关联，无法跨会话追踪；敏感字段和常见凭据在写入前屏蔽。
系统 logcat 与历史运行日志仍可能包含书名等信息，导出前会做基础脱敏。
当前版本的书源 HTTP 日志在写入前移除网址和异常原文，发现页不输出来源名和分类。
既有原始录制文件不会重写。开发者手动导出的原始系统日志与反馈专用的脱敏包分开。

本地操作记录位于 `filesDir/logs/usage/`，排除在云备份和设备迁移之外。开发者选项分别统计系统录制次数及大小、操作记录大小和手动导出缓存大小。
“清除日志”删除历史录制、操作记录和本机缓存中的 `inkwell-logs-时间戳.zip`，保留正在录制的整组文件及其他类型的导出文件。已经分享或提交的副本不受影响。
`log.cleared` 只证明操作记录已清除，它和之后的新事件仍占空间。部分失败时可核对剩余分类后重试。等待超时后队列仍可能完成清理。
日志在用户勾选附带日志并提交反馈，或确认追加日志时才上传。上传后私有保存 30 天，开发者在服务器上读取 ZIP。
