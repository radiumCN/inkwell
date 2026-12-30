# 反馈日志

反馈附件中的 `usage-events.jsonl` 是应用主动记录的最近操作，每行一个 JSON 事件。
它独立于开发者选项中的系统日志录制；用户不必提前开启录制即可在反馈时附带最近操作。
运行日志使用 multipart 的 `logs`，和用户选择的 `attachments` 分开上传。附件支持截图、录屏和其他文件，最多 4 个、合计 25 MiB，两者均在服务端私有保存 30 天。开发者可按公开 issue 的提交编号从服务器查找日志 ZIP 和用户附件 ZIP。

已提交的反馈可以在「处理进展」中追加应用日志，已关闭的反馈也支持。该操作需要本机保存的回复凭证，确认上传后会生成一份新的日志快照。开发者可在反馈存储目录按 `issue-<反馈编号>-*.logs.zip` 查找追加的日志，各份快照分别保留 30 天。

## 已记录范围

| 事件 | 用途 |
| --- | --- |
| `app.start / foreground / background / crash` | 区分应用会话、前后台和崩溃。崩溃记录异常类型及最多 8 个栈帧，不记录异常消息 |
| `navigation.go / back / pop_to / visible` | 页面跳转请求与当前页面，记录稳定页面名及栈深，不记录路由参数 |
| `book.open / open.ignored` | 打开书籍及被重复打开保护拦截的操作 |
| `ui.click` | 阅读菜单的目录、换源、设置，以及搜索、刷新、同步、提交反馈等关键操作 |
| `reader.input` | 点按、滑动松手、动画开始、提交、回滚、中断、边界拦截、读屏翻页、滚动跨页 |
| `reader.input.volume / menu_swipe` | 音量键和菜单滑动的程序化请求 |
| `reader.flip.commit_requested / blocked / page.shown` | 翻页提交请求、无法翻页的原因及最终显示的章节、页码和字符偏移 |
| `reader.chapter.request / seek / chapter.load.start / chapter.load.end / chapter.load.failed` | 跳章、拖动进度及章节加载（含预取）的结果与耗时 |
| `reader.chapter.load.network` | 前台网络章节的缓存读取、书源获取和落盘诊断 |
| `reader.chapter.purify.empty` | 在线章节被用户规则删空时的执行阶段、作用范围、规则位置和剩余字符数 |
| `reader.chapter.purify.timeout / reader.chapter.recovery / reader.retry` | 净化超时降级、原失败和恢复动作与后续加载的关联 |
| `purify.rules.import / purify.rules.toggle` | 导入成功后新增和更新数量、实际写入中启用的条数、启停请求涉及的条数。单条启停附带会话内规则引用 |
| `reader.progress.restore / reader.progress.write` | 打开时库中位置和恢复位置、主动保存和退出刷盘的结果、跳过原因 |
| `reader.source.search.end / change.request / change.end / auto.*` | 手动搜索结果、切换与撤销结果、自动探测各阶段淘汰数量和有限的失败样本 |
| `feedback.collect.failed / feedback.append.result` | 初次收集失败、追加日志收集和上传结果。上传结果发生在快照之后，可在后续日志中查看 |
| `reader.chapter.cache_upgrade` | 正文已显示后，旧纯文字缓存的后台补全结果 |
| `reader.session.load.* / menu.toggle / sheet / settings.apply / source.*` | 进书、阅读面板、设置与换源状态 |
| `reader.settings.paper_selected / paper_applied` | 接收到的纸张选择与实际生效的主题切换，只记录主题 ID |
| `bookshelf.* / search.* / feedback.*` | 导入和移除数量、搜索耗时及失败数量、日志选项、附件数量和反馈结果，不记录输入值或附件名称 |
| `bookshelf.ready` | 书架进入组合至首批数据和视图配置就绪的耗时及布局，可与继续阅读封面加载时间对照 |
| `source.check.*` | 书源校验开始、前台服务启动或失败、进度、完成与停止原因。进度在完成数变化时最多每 10 秒记录一次，只含计数，不含书源和关键词 |
| `bookshelf.continue.cover` | 继续阅读卡片前景与背景共用的缩略图加载结果、来源（内存、磁盘或网络）和耗时。不含地址或书名，不代表屏幕实际呈现时刻 |
| `update.check.result` | 手动、启动或单次中转检查的实际来源、渠道、结果和失败状态码。限流时记录判断依据及重试时间；403/429 仅记录是否有 GitHub 请求标记或边缘验证标记，不保存原始响应 |
| `webdav.sync.result / webdav.book_files.result` | 同步和文件传输结果、耗时、失败类别，以及文件成功、隐藏跳过和失败数量 |

搜索首个结果行布局时记录 `search.first_visible`，耗时从提交搜索开始，并单列书源准备耗时。
其中 `publish_ms` 从首个含匹配项的书源结果返回计到首行布局，涵盖筛选、合并、排序和界面发布。
`search.source.timing` 记录来源请求准备、抓取及解析的耗时、解析出的条数和结果状态。准备包含生成搜索地址，
抓取包含请求头、HTTP 重试、响应解码和登录检查。尚未进入的阶段为 `null`。来源仅用会话内摘要关联。
每次搜索最多记录 12 个来源请求，小于等于 8 个来源时记录每个已结束的请求，来源较多时仅记录耗时至少 1 秒的请求。
`search.round.end` 记录本次首页搜索的结束原因、已完成源数，以及空列表、超时、限流、网络、HTTP 与规则错误计数，耗时扣除暂停等待。
空列表表示解析返回零条结果，可能确实无匹配，也可能是网页结构与规则不符。取消不计为书源失败。

横向翻页的 `flip_id` 在当前翻页容器内递增，用于关联同一次翻页的渲染、收尾和提交。
仿真模式的 `RENDER_SELECTED` 在选择或更换渲染方式时记录，`render` 区分双位图卷页、
直接绘制底页、后翻时直接绘制尚无位图的卷曲页、邻页尚不可用时保持静止，以及降级平移。
`curl_corner` 和 `curl_pin_y` 记录卷角所在页边与触点 Y 是否固定。
`SWIPE_RELEASE` 记录阅读区域尺寸、手势起止区域、持续时间和松手横向速度。起止区域按阅读区九宫格从左上至右下编号 1 至 9，每次松手记录一次。升级后清理旧事件时移除起止像素坐标。
`reason` 记录渲染切换或中断原因。
`ANIMATION_START` 的 `settle_ms` 是计划时长，`INTERRUPTED`、`COMMIT` 和 `ROLLBACK` 中同一字段是
从请求收尾到该事件的实际耗时。直接切页或取消手势时，提交原因也会记录。
这些事件描述应用选择的渲染路径和状态变化，无法确认设备实际呈现了多少帧。

章节、页码和字符偏移从 **0** 开始。`page.shown` 是最终位置记录；一次 `TAP` 或 `SWIPE_RELEASE`
并不等于翻页成功，需要结合 `COMMIT`、`page.shown` 或 `blocked` 判断。
滚动阅读只在跨越分页边界时记录，不逐帧记录位移。未接入的按钮、系统手势不会自动成为业务操作事件。

章节加载可在同一进程内按 `load_id` 关联。加载结束记录以毫秒为单位的取正文（`acquire_ms`）、
阅读器净化（`purify_ms`）、图片尺寸测量（`image_measure_ms`）、等待分页锁（`paginate_wait_ms`）
和分页（`paginate_ms`）。取消或失败时也记录已经进入的阶段。内存分页已命中时可以直接复用，
无需发起章节加载。分页可先交付目标页，因此 `page.shown` 可能早于章节加载结束，也不能用于测量真实显示帧。

遇到 `reader.chapter.load.failed` 的 `error=user_purified`，按同一 `session` 和 `load_id`
查找 `reader.chapter.purify.empty`。正常加载和邻章预载的 `operation=load`。单独的预取
（`prefetch`）、手动重新获取（`refresh`）和旧缓存补全（`cache_upgrade`）在抓取失败时
按 `book`、`chapter` 和时间核对，`load_id` 为空。

- `stage=fetch` 是抓取时的通用规则。`rule_scope` 记录首个匹配原因，`global` 为不限范围，`source` 为命中来源，`title` 为命中书名。`stage=render`、`rule_scope=book` 是渲染时按书籍 ID 匹配的书内规则。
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
`progress.write` 的 `written` 表示数据库更新匹配到行，原位置未变时允许保留原阅读时间。
`superseded` 表示写入顺序已过期，`guard_rejected` 表示数据库条件未匹配，不推断具体哪个条件失败。
常规防抖及逐句朗读写入成功不逐次记录，取消防抖等待也不算写入失败。

前台网络章节另记缓存读取耗时和状态（命中、命中旧文字缓存、未找到、格式不兼容或读取未完成）。
`fetch_wait_ms` 包含等待共享抓取和写缓存的时间，包含在 `acquire_ms` 内。
共享抓取成功返回时另记书源获取耗时（含抓取、解析和书源净化）、落盘耗时与是否写入。
未执行或未取得结果的字段为 `null`，不同于不足 1 毫秒的 `0`。新增字段只记录耗时、状态和进程内编号。

打开插图也会直接使用旧文字缓存（`text_only_hit`）。当前章已显示后才检查是否需后台补全，
按获取和写入分别计时，记录退避、取消和失效，失败只记异常类型。在线插图从可见页附近按需加载，分页不再包含网络图的下载和测量。

WebDAV 同步区分手动、自动和备份前同步。文件传输区分备份与恢复，取消时保留已经处理的数量。
失败分类仅记录类别或 HTTP 状态码。

## 时间与完整性

- `time`：UTC 时间；`elapsed_ms`：本次进程启动后的单调时间；`session`：本次进程的随机会话编号。
- `seq`：会话内的事件编号；`screen`：当前页面；`fields`：有限长度的诊断字段。
- 写入走有界后台队列，不在点击/翻页线程上写文件，不在绘制或动画逐帧回调中打日志。
- 本地 4 个文件轮转，每个最多 256KiB，总计最多约 1MiB。首次写入、到期后再次写入以及导出时按事件时间清理满 7 天的记录。应用未运行时不执行后台删除。
- 操作快照自身超时会提示收集失败。系统日志不可用时保留操作记录并在反馈包加入 `logcat-status.txt`，区分启动失败、拒绝、超时、异常退出和空快照。
- 反馈导出最近最多 512KiB 的完整事件行，导出前先排空此前已入队的事件。较旧系统日志仅取最近 3 天的文件尾部。
- 最后一条 `log.snapshot` 标记这是有界历史，并给出本次进程累计的 `dropped`（队列满）和 `write_failures`。
- 它用于还原最近的关键路径，无法保证所有操作的完整历史。容量轮转、队列溢出、系统强杀或断电可能丢失记录。
- 上次写入被中断的半条记录会在再次写入前修复；ZIP 只导出完整事件行。

## 隐私与保存

操作事件不记录正文、搜索词、表单输入、书名、网页地址、文件路径或触点坐标。
书籍和来源仅使用会话内摘要关联，无法跨会话追踪；敏感字段和常见凭据在写入前屏蔽。
系统 logcat 与历史运行日志仍可能包含书名等信息，导出前会做基础脱敏。

本地文件位于 `filesDir/logs/usage/`，排除在云备份和设备迁移之外，开发者选项的“清除日志”同时清除操作记录。
日志在用户勾选附带日志并提交反馈，或确认追加日志时才上传。上传后私有保存 30 天，开发者在服务器上读取 ZIP。
