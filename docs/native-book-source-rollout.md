# Inkwell 原生书源跨端实施方案

**0.6.4 以原生 V1 为默认制作格式。** Android 与 Web 会将新导入、符合共同规则子集的 Legado 来源保存为跨端可交换的 V1。既有来源及书架继续沿用原绑定。原生书源、关联书架及阅读进度可通过官方 WebDAV 双向同步。四份公开合集的转换率与性能实测见稳定版验收。 [自动转换的规则范围](book-source-v1/README.md#legado-自动导入) · [稳定版验收和发布结论](book-source-v1/stable-gate-0.6.4.md)

本方案沿用 Android `origin/feat/0.6.4` 中的来源格式和 Web AI 接入设计，补充旧客户端共存、同步冲突和发布条件。审阅基线为 Android `d69445f8`（`0.6.4-beta.8`，本地跟踪引用）、inkwell-web `1f6b00e`、WebDAV `6f860f3`。以下实施项以这些提交为起点。

## 三个仓库的实施基线

| 仓库 | 已有能力 | 实施前必须解决的问题 |
| --- | --- | --- |
| Inkwell Android | 从 Legado 记录派生可重建的本地规则，编译通过才用新执行路径。派生结果是瞬态的，来源导入、导出、向导和备份仍以原 JSON 为基础。 | 增加公开 V1 的解析、校验、执行和保存入口。管理界面区分「本机已转换」与「可分享的原生格式」。 |
| inkwell-web | Go 引擎从 `bookSourceUrl` 取来源 ID，搜索、发现、加书、正文和分享都依赖现有解析器。AI 生成器有公开 JSON 书目特例，仍输出 Legado 模型。 | 统一按格式分发，覆盖正常阅读和管理入口。Web 现在收到 `412` 会重读后无条件写入，原生同步须使用始终带前置条件的实现。 |
| WebDAV | 普通 PUT 已走暂存、配额复核、提交时校验条件和原子替换。Gzip 完整性和解压大小检查当前只识别 `inkwell/backup.json.gz`。 | 将新文件路径纳入同一上传检查，验证实际代理链的强 ETag、条件创建、冲突响应和失败后旧文件完整性。书源解析和合并由客户端负责。 |

证据见 [Android 规则模型和本地转换器](https://github.com/radiumCN/inkwell/tree/d69445f8/core/src/main/kotlin/com/radium/inkwell/core/source)、[V1 格式草案](https://github.com/radiumCN/inkwell/blob/d69445f8/docs/book-source-v1.md)、[Web AI 接入草案](https://github.com/radiumCN/inkwell/blob/d69445f8/docs/book-source-web-integration.md)、[Web 规则解析](https://github.com/radiumCN/inkwell-web/blob/96def7b4b6cfd23b515e22a5d1be4202d7b48d32/server/internal/engine/schema.go#L81)、[Web 同步](https://github.com/radiumCN/inkwell-web/blob/96def7b4b6cfd23b515e22a5d1be4202d7b48d32/server/internal/httpserver/webdav.go#L147)、[WebDAV 条件写和备份校验](https://github.com/radiumCN/WebDAV/blob/82f2b49dadef5074bfcb93ef92370acf67b12a20/server/internal/storage/atomic_upload.go#L35)。

## 公开格式与两端执行

- 以 `format: "inkwell.book-source"` 和 `schemaVersion: 1` 识别原生 JSON，支持单条与合集。仅在省略 `format` 且存在有效 `bookSourceUrl` 时按 Legado 解析。两端保存原始规则，更新时保持原生 `id`，校验基于上一修订，成功后递增 `revision`。同站允许多份规则。两端在存储与书架引用中采用独立的原生 ID 命名空间，旧来源沿用完整 ID。来源启用状态、分组、排序和校验结果由应用记录。
- Android 与 Web 分别用 Kotlin、Go 实现公开契约，共用一份 JSON Schema 和一套请求、输入页面、期望结果及错误样例。共用离线样例覆盖静态 HTML 与公开 JSON 书目，包含直达书籍、搜索、详情、目录和正文，以及 CSS、JSONPath、POST、GBK、路径编码、多字段 URL、相对重定向、分页和净化。发现分类接入同一规则执行流程。对齐请求默认值和响应解码。超出 V1 表达范围的旧规则沿用 Legado 执行。
- Web 导入、编辑、预览和校验调用正常阅读使用的同一解析器及执行器。Web 复用现有后台抓取、地址检查、重定向校验、限流和超时。V1 只访问公开 HTTP(S) 页面与接口，流程中涉及的图片请求也遵循同样的地址边界。Android 向导与 Web AI 复用现有取样与选规则能力，默认生成 V1，提供 Legado 生成选项。保存前重放样书目录和正文，已配置搜索时验证能找到书。制作无搜索来源时可直接使用书籍地址。
- 沿用 Web 的限时分享链接。链接返回可导入的规则 JSON，Android 与 Web 使用同一格式分发器接收。只分享规则定义。WebDAV 凭据、站点会话、样本正文和 AI 日志留在各自现有存储。既有 `#inkwell-ai` 来源的 ID 保留，制作原生版时显式另存。

## WebDAV 备份与合并

### 保持新旧客户端可以共用账号

两端使用独立的 `inkwell/native-backup-v1.json.gz`。V1 快照包含原生来源、由这些来源入架的网络书、阅读位置及删除或移除记录。原生来源 ID 以 `inkwell-v1:` 开头。Android 与 Web 导出及恢复旧备份时都按此边界检查。现有 `inkwell/backup.json.gz` 保留旧备份路径，旧端可继续同步。已入架的书保持所属格式，换源限制在同一归属内。单书目录覆写、单书净化、排版、阅读时长和书籍缓存留在各端。 [Android 快照组装](../app/src/main/kotlin/com/radium/inkwell/data/repo/WebDavRepository.kt) · [Web 快照组装](https://github.com/radiumCN/inkwell-web/blob/96def7b4b6cfd23b515e22a5d1be4202d7b48d32/server/internal/httpserver/native_sync.go)

两端均可独立导入和导出 gzip。快照对象放在只含一个元素的 JSON 数组，旧手动恢复入口要求根节点为对象。未知快照版本或损坏文件会停止原生写入。已知容器里的未知来源规则保留 JSON 及书架关联，运行时按支持的书源版本解析。 [快照契约及共用样例](book-source-v1/README.md)

旧备份中的 Android `readingStats` 由 Web 原样接收和持久化。按设备、日期和书籍识别一条累计记录，同一条取较大时长，不同键保留各自记录。手动恢复、WebDAV 写回和再次导出都使用这一规则。缺少该字段的旧包和重复导入不会减少累计时长。

### 让两端得到相同的合并结果

| 对象 | 裁决 |
| --- | --- |
| 规则 | 上次成功读取并合并的远端快照是共同基线。JSON 内容相同则去重，只有一边变化且修订号递增时自动采纳。不同内容同时变化或无法确认历史时停止写入，显示冲突来源。用户选择本机或远端规则后，新修订号为两边最大值加一。确认绑定到当时显示的规则内容，期间有进一步编辑就重新提示。 |
| 启停、分组、排序 | 按字段和共同基线合并。单端修改优先，同时修改按更新时间和固定的字段次序决胜，规则修订独立处理。 |
| 删除与恢复 | 来源与书籍都保留墓碑。有共同基线时按变化判定删除或恢复，缺少共同基线时保留墓碑。 |
| 进度 | 按 `readAt` 选择最新一次阅读行为，同一时间使用固定顺序裁决。读取时先按章节 URL 查找，标题与正文的摘要匹配后才恢复 UTF‑16 偏移。无法匹配时从章节开头显示并保留原同步位置，供用户继续定位。 |
| 未知版本 | 未知或损坏的远端快照保留原文件。手动导入同样验证封装、大小、版本和记录归属。 |


Android 与 Web 都以来源 ID 和书籍 URL 生成网络书 ID。新导入且符合共同子集的 Legado 以 V1 建立新身份。已存在的记录和书架引用继续使用原 ID，阅读进度随原记录保留。正常规则更新按规则摘要失效受影响的目录和正文缓存。重新定位进度时结合实际生效的净化结果。 [Android 书籍身份](../app/src/main/kotlin/com/radium/inkwell/data/repo/NetBookRepository.kt#L400) · [Web 书籍身份](https://github.com/radiumCN/inkwell-web/blob/96def7b4b6cfd23b515e22a5d1be4202d7b48d32/server/internal/httpserver/server.go#L247)

### 只在版本确认后提交同步

两端使用同一流程。按 WebDAV 地址、账号和同步文件分别记状态，读取并校验远端后抓取本地快照。用事务合并远端数据，保留快照后发生的本地编辑为待同步。更新用强 ETag 和 `If-Match`，首次创建用 `If-None-Match: *`。已登记过的远端文件突然返回 `404` 时暂停写入，提供恢复入口。收到 `412` 时重读远端和本地再合并，有限重试后保留待同步状态。写入响应丢失时读回确认。只有内容已经一致或远端明确确认写入，才更新原生同步的成功标记。 [Android 现有条件同步](../core/src/main/kotlin/com/radium/inkwell/core/webdav/BackupSync.kt#L10) · [HTTP 条件请求规范](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1)

官方 WebDAV 优先联调。Android 使用已有官方同步入口，Web 在同步设置填入同一 DAV 账户、目录及有效应用码，并显示原生与旧备份各自的状态。用两个独立客户端验证代理后的 `GET/HEAD/PUT`、强 ETag、并发首次创建、过期条件返回 `412`，并检查中断上传、超限和配额 `507` 后原文件仍完整。阶段 0 对齐代理、Web 和 Android 的压缩及解压上限，实测低内存设备。 [Android 官方 WebDAV 配置](../app/src/main/kotlin/com/radium/inkwell/data/repo/OfficialWebDavRepository.kt#L21) · [官方 WebDAV PUT 入口](https://github.com/radiumCN/WebDAV/blob/82f2b49dadef5074bfcb93ef92370acf67b12a20/server/internal/httpx/dav.go#L86) · [暂存和提交](https://github.com/radiumCN/WebDAV/blob/82f2b49dadef5074bfcb93ef92370acf67b12a20/server/internal/storage/atomic_upload.go)

### 自备 WebDAV 的设备备份

新版 Android 和 Web 用 `PROPFIND Depth: 1` 列出 `inkwell/devices-v1/`，读取原有的两个共享备份以及该目录里的完整设备快照。文件名为 `<backup 或 native>-<设备摘要>-<内容摘要>-<随机标识>.json.gz`。两个摘要是小写十六进制 SHA-256，随机标识为 32 位小写十六进制。Android 用 `android:<设备 ID>`，Web 用 `web:<用户 ID>` 作为设备摘要的输入。内容摘要覆盖 gzip 原始字节。客户端只合并摘要吻合的文件，写入新文件并读回验证后，才尝试清理本次已经合并的同设备旧文件。自备盘双向同步需要所有参与客户端升级。

设备快照沿用对应的 gzip 载荷。原生载荷可带 `ruleHistory`，按书源 ID 存储已合并的祖先规则摘要。规则摘要基于解析后的 JSON 树，对象键按 UTF-16 排序。对象和数组分别用花括号和方括号包围，其中键、字符串和其他字面值分别用 `k`、`s`、`p` 加 UTF-8 字节长度、冒号和原值表示。保留独立修订分叉并让用户裁决，已被新规则合并的祖先可从离线设备快照里识别。

## 实施顺序和验收

[V1 共用契约](book-source-v1/README.md) 是三仓库的验收入口。发版先部署 WebDAV 的新路径校验，再升级 Web 后端并应用迁移，随后部署 Web 前端并分发 Android 测试包。Web 与 Android 已提供手动备份及独立原生同步开关。

| 阶段 | 仓库分工与交付 | 通过条件 |
| --- | --- | --- |
| 0 · 冻结契约 | Android 主仓库维护 Schema、同步载荷、算法约定及版本化共用样例。Web 对照存储、业务入口与旧版解码。WebDAV 并行验证条件写能力和实际反代。 | 确定同步归属、手动恢复格式和旧版矩阵。两份最小样例与预期请求、目录、正文先固定，旧版收发路径的风险能复现。 |
| 1 · 双端阅读 | Android、Web 实现导入、存储、执行和校验，先用文件互导。接到现有搜索、发现、按 URL 加书、目录与正文入口，同期落实旧备份的归属检查。 | 同一份原生规则在 Web 和 Android 上能打开样书、读首章。HTML 和 JSON 样例输出一致，Legado 搜索和阅读回归通过。开启已有 WebDAV 同步时，旧文件中也没有原生记录或它们的引用。 |
| 2 · 制作与分享 | Web AI 和 Android 向导加入显式原生选项。Web 保存、分享和两端链接导入接入格式分发。 | Web 制作并分享给 Android 阅读，Android 建源导出后 Web 可导入并阅读。覆盖 V1 共用样例后开放原生分享，Legado 生成路径通过回归。 |
| 3 · 官方 WebDAV 试点 | WebDAV 上线新路径的文件完整性校验。Android 和 Web 开启手动原生同步及恢复，显示独立状态和待处理冲突。 | 新 Android、新 Web、旧 Android 与旧 Web 轮流写同一 DAV 账号。新设备可恢复原生三项数据，旧端只写旧快照且误选原生备份时安全拒绝。用例覆盖同修订分叉和不同修订分叉、双端并发进度和主动回读、编辑期间同步、分组改动、删除/恢复、首次创建争抢、`412`、`507`、响应丢失、坏包和未知版本。 |
| 4 · 默认生成与推广 | 官方 DAV 试点验证自动同步。第三方 DAV 按实测结果开放。在试点包验证默认原生制作及 Legado 选项，验收后公布实际支持范围。 | 用真实样书完成 Web 制作 → Android 阅读 → 回 Web 续读，以及反向新增书源和书架恢复。带插图、分页、净化和非 BMP 字符的续读样例通过。按目标 DAV 核对失败原因、待同步状态和恢复结果，并走一遍回退。 |

回退时可在两端设置关闭原生同步，制作界面改用 Legado 选项。回滚 Web 程序时选择仍支持格式识别与归属隔离的版本。Web 的发布按仓库 Keel 流程走。Android 从下一条新建版本分支起按 `feat/<基础版本号>` 命名，现有 `0.6.4` 版本线按仓库约定延续。

主推前用同一个测试账号依次跑 Web 制作和分享、Android 导入并入架、Android 阅读后同步、Web 续读，再反向验证 Android 制作和 Web 导入。最后用一台空设备分别测 WebDAV 恢复与 gzip 手动恢复。

## 2026-11-30 官方 WebDAV 真机验收

本机 Web 构建与 Android 独立测试包连接同一个官方 WebDAV 专用账号。Windows 代理把外部域名解析到测试网段，本机 Web 临时实例使用开发网络选项接入。维基文库样本恢复了书架与进度，真机直连抓取正文超时。章内续读改用 Inkwell 公开指南样本。

| 用例 | 实测结果 |
| --- | --- |
| Web 到 Android | Web 写入第 4 章、UTF-16 偏移 626。真机恢复书源和书架，重新抓取正文。两端正文摘要一致，真机打开该章第 3 页。 |
| Android 到 Web | 真机换到第 3 章并移到 UTF-16 偏移 271。Web 拉取后定位到同一章，显示章内 43%。真机另从 gzip 恢复一套原生书源和书籍并上传，Web 收到两项新增记录。 |
| 空书架恢复 | 将本机 QA 书架、书源及共同快照保存到可回退的本地检查点。Web 界面显示空书架，再从官方 WebDAV 恢复 3 个书源、3 本书和样书的阅读位置。 |
| 被动回写回归 | 首轮打开 Web 阅读器后，布局变化把偏移 271 改写成 231。修复后，从空书架恢复并打开、退出阅读器，偏移和阅读时间戳仍保持真机值。主动滚动另一测试书后，Web 正常写入新的偏移 129。TypeScript 检查和 Web 生产构建通过。 |
| 稳定版自动转换 | 在真机独立包从文件导入 Legado 测试源，导入报告显示转换 1 个。官方 WebDAV 同步成功。最新 Web 后端从空库恢复 4 个书源和 3 本书，核对同一 V1 ID、修订、搜索变量及停用状态。 |
