# 书架投票邀请 · 开发方案

**评审稿 · 2026-12-03**　首期面向 Android 读者，由 Web 后台发起单题投票。图中的「发现」仅作提问示例，实际议题由运营在发布时填写。[查看三态设计图](2026-12-bookshelf-poll.png)

## 读者会看到什么

有适合这台设备参与的投票时，书架右上角的玻璃按钮组向左增加一枚柱形图标。它排在搜索左侧，搜索、发现、订阅、导入和设置各自保持原位。书架内容和滚动位置保持稳定，读者可以直接点开手里的书。阅读器、首次欢迎页和书架多选期间都安静。

| 情形 | 读者体验 |
| --- | --- |
| 没有活动、尚未取得有效配置，或本机已关闭邀请 | 顶栏维持日常布局，也可以离线读书。 |
| 首次展示本期邀请 | 投票图标用主题强调色，保持静止。读屏名称为「读者投票」，状态为「有一项新投票」。齿轮上的红点继续专用于版本更新。 |
| 点击图标 | 从底部打开「读者投票」。先读题，再选一项，可展开「补充原因（选填）」写一句话。选项初始留空，选中后「提交投票」才可用。 |
| 下滑、点蒙层、系统返回 | 收起面板，本期图标恢复普通前景色，仍可点回。在当前会话保留草稿。 |
| 点击「跳过本次」 | 立即回书架，清除草稿，本机记住已跳过。本期结束前都不会再邀请；跳过只存在本机。 |
| 提交成功 | 收起面板和本期入口，通过现有 Snackbar 提示「已收到，谢谢你」。 |
| 提交失败或活动刚结束 | 网络失败时保留答案，显示「暂时无法确认提交，可重试」。活动已结束时提示「本期投票已结束」，收起入口。 |

**控制频率。** 建议同一安装在任意 30 天内最多展示一期新的书架邀请，从图标首次实际可见时起算。重进书架和重启沿用本期状态。「设置 → 关于」增加「接收读者投票邀请」开关，关闭即隐藏并停止查询。这个 30 天间隔是首期建议值。

**窄屏处理。** 按书架栏的实际可用宽度测量，先保留标题、更新进度副标题和现有按钮的空间。额外的 48 dp 放不下时，沿用最右侧齿轮的原有行为，在「设置 → 关于」内提供条件入口「参与本期读者投票」。两处共用同一资格与完成状态。图中采用已开启发现、未启用订阅的普通书架。

## 图标与面板

- 图稿使用当前依赖 **Miuix 0.9.5-rc03** 中 `MiuixIcons.Symbol.DigitalStatistics` 的默认字重轮廓。实现时按 `AppIcons` 现有写法懒加载为 `AppIcons.Poll`。复用 `AppIconButton`、`Dimens.iconMd`（24 dp）和 `Dimens.touchTarget`（48 dp），由顶栏绘制 40 dp 高的玻璃胶囊。颜色取当前主题的 `primary` / `onSurface`。[Miuix 图标系统](https://compose-miuix-ui.github.io/miuix/zh_CN/guide/icons) · [项目图标封装](../../app/src/main/kotlin/com/radium/inkwell/ui/components/AppIcons.kt)
- 面板复用 `AppBottomSheet` 的拖动条、居中标题、分组卡配色和底部安全区。单选列表整行可点，每行一个读屏焦点，选中圈和语义同步；跳过和提交并排。放大字体、横屏或键盘弹起时，内容可滚动到全部选项和操作按钮。[书架顶栏](../../app/src/main/kotlin/com/radium/inkwell/ui/bookshelf/BookshelfScreen.kt) · [面板封装](../../app/src/main/kotlin/com/radium/inkwell/ui/components/AppSheet.kt)

## 问什么，怎样读结果

图中示例为「如果移除『发现』，会怎样影响你找书？」可选「找书会更麻烦」「没有影响」「找书会更方便」「没用过，说不准」。前三项反映影响的方向，最后一项让缺少使用经验的读者也能如实作答。「补充原因」用来了解具体场景，例如某个来源只能从发现页进入。首期一题单选，参与前看不到他人的票数。

Web 结果页同时展示**有效票数、每项票数与占比、选填的原话**，把「没用过，说不准」单独列出，占比的分母是全部有效票。示例中，如果只有 40 人作答，即使 30 人选「没有影响」，后台也应写「30 / 40 位答题者」。参与来自主动点击，未参与者的态度未知。决定功能去留时，还应看「会更麻烦」的读者具体依赖什么。

## 三端分工

读者打开书架时，App 通过既有的 `InkwellServer.BASE` 查询当期活动。独立的 `inkwell-server` 中转读者请求，`inkwell-web/server` 的 Go 服务在现有 PostgreSQL 中管理活动和选票。Web 管理员操作直接走 Web Go API，全流程只有一个计票位置。

| 位置 | 首期改动 |
| --- | --- |
| Android · `ui/bookshelf`、`data` | 在普通 `AppToolbar.actions` 的开头有条件地渲染图标；用独立投票仓库异步加载和提交，ViewModel 暴露可见性、面板和发送状态。用本机存储持久化开关、当前活动的已读/跳过/完成状态、首次展示时间及提交凭据。投票凭据排除在备份和 WebDAV 同步之外。 |
| inkwell-server · `internal/relay/server.go` | 在现有 `http.ServeMux` 增加查询和投票两条公开路由，转发到固定的 Web Go 服务地址，设置短超时、请求体上限和提交限流。内网调用使用单独的服务凭据。上游故障仅影响投票；票数和原话由 Web 数据库保存。 |
| inkwell-web · `web/app/app/admin/site` | 在「站点」增加「读者投票」。列表显示题目、状态、时间和有效票数；编辑页可以起草、预览手机面板、选择构建渠道/版本、定时发布、提前结束，详情页展示结果。发布时间在页面中注明时区。 |
| inkwell-web · `server/internal/httpserver`、`store`、`migrate/sql` | 扩展现有 `/api/v1/admin` 管理组并沿用 `requirePerm("*")`。新增仅供中转服务调用的读写接口，负责资格判断和最终计票。管理员可以查看汇总及原因，App 只能取得当期题面和自己的提交回执。 |

### 活动和选票

- **活动生命周期**为草稿 → 已排期 → 进行中 → 已结束。允许立即发布、取消排期或提前结束。Web 校验一题、2 至 5 个互异选项、合法起止时间与版本范围。发布后固定题干、选项及其 ID；换问题另建一期。首期在发布事务中串行检查时段冲突，全站任一时刻最多开放一期。
- **数据表**建议为 `polls`（题干、适用渠道、版本范围、起止及手动结束时间）、`poll_options`（活动、选项、顺序）、`poll_ballots`（活动、选项、当期凭据摘要、选填原因）。用组合外键保证选项属于该活动，唯一约束 `(poll_id, token_hash)` 避免同一凭据重复计票。活动、选项和选票的管理写操作留在 Web 服务。
- **身份与原话**按活动隔离。App 为每期在本机随机生成至少 128 位的凭据，首次发送前持久化，恢复后可继续使用。投票无需登录；接口只收选项、选填原因、当期凭据及资格字段，不采集书名、阅读历史、账号或设备标识。原因限 120 个字符，后台以纯文本显示，日志排除原话和凭据。这样可以处理连点和重试，重装或更换设备仍可能再次作答。

### App ↔ Server 接口草案

| 请求 | 约定 |
| --- | --- |
| `GET /api/v1/polls/current?channel=beta&version_code=…` | 符合资格返回 `200`，包含 `id, question, options[{id,label}], allow_note, ends_at, server_now`；没有活动或版本不匹配返回 `204`。渠道按已安装构建认定，版本范围按整数 versionCode 比较。所有时间使用 UTC。 |
| `PUT /api/v1/polls/{id}/ballot` | JSON 含 `token, option_id, note?, channel, version_code`。首次落库返回 `201`，同凭据同答案重放返回 `200`；同凭据换答案返回 `409`，已结束的新票返回 `410`，无效选项或超长原话返回 `422`，限流返回 `429`。 |

**计票边界。** Web Go 在同一事务内锁定活动，先查这份凭据是否有回执。此前已成功的相同提交即使在截止后重试，也应得到成功回执。新票再按服务端时钟、活动状态、构建资格和选项归属校验后写入。提前结束走同一活动锁。App 在提交结果不明时重试同一份载荷，收到确定回执再清除本机待确认状态。

**查询时机。** 在可展示邀请的书架前台异步查询，首帧照常绘制。建议无活动结果缓存 6 小时，有活动结果最多缓存 15 分钟且不超过截止时间，用 `server_now` 校准剩余时长。点击任一入口时重新核实活动，过期或已撤回即收起。后台查询失败时静默退避，读者主动点开时遇到断网，则就地提示可以重试。对旧 Server 的未知路由按功能未开放处理。面板内可重试提交，离开后只在读者再次确认时发送。

## 交付顺序与验收

1. **Web Go 与后台。** 先加数据库迁移、活动状态与接口，再接管理页和结果页。从空库验证起草、预览、发布、定时生效、结束及结果汇总；双人同时发布重叠时段只能成功一个。
2. **Server 联调。** 接两条路由，在测试环境验证 204、正常投票、超时重放、并发重复提交、提前结束与到期边界。一张有效票只为一个选项加一；关闭投票服务后，原有更新和反馈接口可独立使用。
3. **Android 体验。** 用测试版走通设计图三态，验证跳过/提交后重启、切后台、离线、阅读中返回书架和全局关闭。覆盖 320 dp 窄屏、同时开启发现与订阅、更新红点同屏、深色、大字体和 TalkBack。确认书架首帧与开书无需等待投票请求。
4. **试投。** 三端就绪后先向 beta 构建开放一期，核对后台票数和原话、截止后入口消失，再决定是否开放稳定版。需要撤回时，在 Web 后台提前结束本期，服务端即时停止接收新票。

<details>
<summary>图稿素材来源</summary>

图标轮廓取自项目锁定的 Miuix 构件。示例书封插画使用内置 ImageGen 生成，界面排版、按钮和题面按仓库规范单独绘制。书封的生成提示词如下。

> Six flat book cover illustrations for the miniature shelves of a Chinese ebook reader design mockup. Output ONE precisely aligned 3-column x 2-row contact sheet on a near-square canvas, six edge-to-edge rectangular panels of equal size, straight cut seams at 1/3 and 2/3 across and 1/2 height. All are original small editorial linocut/screenprints on subtly grainy uncoated paper, two or three print colors per image. Each panel is a completely separate artwork. Top left misty pine mountains in sage, teal and warm cream with pale sky, top middle a tiny sailboat on a rippling estuary at midday in cornflower and navy, top right an adobe reading window with sunlight and fig branches in brick-red and pale ochre. Bottom left a single bird flying over a great warm mustard field, bottom middle a botanic wildflower etching on cool dusty lavender, bottom right a lake on a dark forest green night with small cream stars and moon. No type, no letters, no numbers, no borders, no gutters, no graphic interface, no watermark, no perspective or physical book mockups. Each illustration should read beautifully at tiny sizes.

</details>
