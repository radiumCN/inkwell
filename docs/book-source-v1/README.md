# 原生书源 V1 共用契约

Android 与 Web 使用同一份 [来源 Schema](source.schema.json) 和离线样例。它们依据 [来源格式 V1 草案](https://github.com/radiumCN/inkwell/blob/d69445f8/docs/book-source-v1.md) 编写，先用于实现导入和执行时的跨端验收。 [JSON Schema Draft 2020-12](https://json-schema.org/draft/2020-12)

## 导入和校验

导入器先拆开单对象或合集，再逐条检查 `format` 和 `schemaVersion`。只有省略 `format` 且带有效 `bookSourceUrl` 的条目进入 Legado 导入。显式未知格式和版本分别报告 `unsupported_format`、`unsupported_version`，合集继续处理后续条目。已知 V1 条目使用 Schema 校验。结构或语义错误报告 `invalid_source`，并附可定位的字段路径。

Schema 验证字段、必填项和互斥结构。V1 执行对象采用封闭字段集合，新增执行字段时应更新共同契约。执行器还需完成跨字段检查和编译，包括有效的 HTTP(S) 地址、选择器语法、变量作用域、模板槽位、字符集及正则共同子集。真实请求沿用各端的站点访问边界和重定向检查。

以下规则用于两端实现时对齐。

- `response` 省略时按 HTML。发现分类省略 `list` 和 `fields` 时复用搜索的提取规则，并继承其响应类型及字符集。显式设置的发现响应类型要与实际使用的选择器一致。
- 构造请求时，对路径段、查询参数和表单按场景分别编码一次。纯数字页码可参与路径段拼接，例如 `/new/{{page}}.html`。其他路径变量须占据整个路径段。在 HTML 和 JSON 响应中提取的相对地址以该次响应的最终 URL 为基准。网络请求中的 URL 不带片段。目录和正文翻页去重保留查询参数。
- 公开书目先提取行和必填字段并记录无效行，再按配置的字段匹配关键词，按 URL 保留首次有效命中。空关键词返回空结果。配置的筛选字段需已声明。无命中属于正常结果，非空输入行全部缺失必填字段时报告错误。
- 正文样例使用阅读段落投影。段落保留换行，图片用它在净化后段落文本里的 UTF-16 偏移表示，连续图片可以共用偏移。Kotlin 与 Go 各自从正式正文结果映射到这一投影。
- 目录最多读取 200 页，章内正文最多读取 16 页。达到上限且下一页尚未读取时报告对应阶段的错误。循环链接和指向目录中另一章的正文翻页链接按正常结束处理。

## Legado 自动导入

Android 与 Web 将合格的新导入条目保存为原生 V1，且为同一完整 `bookSourceUrl` 派生相同的 V1 ID。已入库的 Legado 记录、书架引用及旧备份恢复继续使用原 ID。重新导入同一条目遵循修订号校验。导入结果显示本次实际转换数量。

0.6.4 的自动转换覆盖公开 HTTP(S) 静态 HTML 来源，包括常见 CSS 和 Open Graph 元数据、Legado 的 `class`、`id`、`tag`、`children`、字面量 `text`、选择器链、单个下标和排除下标。支持 GET 搜索、静态 POST 表单、UTF-8 和常用 GBK 系字符集、静态发现分类、目录和正文分页、文本节点正文及有限的正则净化。允许纯静态候选规则以及分类、简介的简单合并。未声明 User-Agent 时，各端沿用各自的 Legado 默认值。可转换的请求头还包括静态 `Accept`、`Accept-Language` 和同源公开 `Referer`。脚本、登录、Cookie、动态模板、WebView、混合组合和其他未覆盖规则继续走 Legado。 [基础样例](fixtures/portable-import.json) · [常见选择器](fixtures/portable-common.json) · [旧表单和文本节点回放](fixtures/portable-popular.json)

发现分类允许在地址路径中使用 `{{page}}`。JSON 发现列表中的空标题或空地址项按旧规则跳过，逐行分类允许在行末使用 `&&`。如果显式声明了发现规则但未提供列表规则，两端旧执行器的回退行为有差异，来源继续按 Legado 导入。

`toc.legacyNext` 用于从 HTML `option@value` 提取目录分页地址。Android 按选项顺序取各页并跳过已访问的地址，Web 沿用 Legado 首个非空地址的行为。作者等文本字段可以使用 `textNodes`。用 `&&` 合并纯文本分类时，可以配置受限的正则替换，替换作用于每条文本。 [目录分页与分类回放](fixtures/portable-options.json)

Android 导入普通目录分页规则时，仅当规则最多返回一个地址才会自动转换。例如 `class.next.0@href` 显式选择第一个匹配元素。可能返回整组页码地址的 `@css:.pages a@href` 保留为 Legado 规则。对先前已转换、仍使用 `legado.<哈希>` 初始修订的 HTML 目录，Android 按 Legado 文档顺序跟进所有匹配链接，沿用原书源 ID。

正文的 `htmlAll` 对应 Legado 的 `@all`。替换作用于匹配元素的完整外层 HTML，再提取正文。当前页没有匹配时仍可按下一页规则继续。封面可读 `href`，简介可用 `attr: "title"` 与 `join: true` 沿用旧属性聚合。封面与详情目录允许用受限的正则捕获组改写地址。`legacyAttr` 保留各端旧引擎在属性替换前后处理空白的顺序。 [完整正文与链接捕获回放](fixtures/portable-html-all.json)

静态 POST 表单值可含逗号，各端沿用旧表单编码。`legacyFirstMatch` 仅用于封面属性的 Legado `###` 替换，Android 取首个匹配片段，Web 沿用全局替换。`legacyUnicodeEscapes` 仅用于正文净化中的受限全角标点字面转义。Android 仍执行该替换，Web 沿用旧引擎跳过该规则的结果。 [静态表单与旧替换回放](fixtures/portable-rewrites.json)

HTML 的 `list` 和字段选择器可用 `steps` 逐步选择。每一步使用 `css`、`children: true` 或受限的字面量 `text`，可用 `index` 取一项，或用 `exclude` 排除当前匹配集合中的下标。负数从末尾计数。正文支持用 `htmlElements` 合并外部 HTML，以及明确的旧文本读取方式。 `legacyHttp` 保存有序的静态请求参数，各端沿用原先发送表单和解码响应的约定。旧版两端对文本节点或字段合并的细节有差异，转换后的执行和同端原规则保持一致，原生续读依旧用正文摘要校验偏移。

## 样例回放

| 文件 | 范围 |
| --- | --- |
| [HTML](fixtures/html.json) | GBK 路径参数、POST 表单、参数覆盖、搜索停页、重定向后的相对地址、目录合并后倒序、正文净化、图片偏移、分页循环 |
| [公开 JSON 书目](fixtures/catalog.json) | 固定请求、本地匹配、URL 多段插值和单段插值、去重、无效行、按书籍地址访问目录、JSON 字段中的 HTML 正文 |
| [AI 生成的 HTML 书源](fixtures/ai-generated.json) | 搜索、两个发现分类、目录去重与翻页、正文跨页净化和续读摘要 |
| [导入拒绝](fixtures/rejected.json) | 未知版本和格式、缺失字段、带凭据的地址、选择器冲突、请求体冲突和未知执行字段 |
| [Legado 自动转换](fixtures/portable-import.json) | 两端生成相同的 V1 定义和 ID，超出共同范围的样例保留 Legado |
| [原生备份](fixtures/native-sync.json) | gzip 解压后的共用快照，包含原始规则、书架记录和章节位置。旧格式恢复拒绝此封装 |

- 正例的 `source` 是可直接导入的来源对象。每个 `case` 独立运行，`operation` 为 `search`、`discover`、`toc` 或 `content`，输入取自 `input`。`discover` 使用从零开始的分类下标 `index`。`toc` 从书籍 URL 进入，有详情阶段时一并执行。
- 用测试传输层按顺序返回 `exchanges`。对比 HTTP 方法、编码后的地址、声明的请求头及请求体。响应省略 `status` 时按 `200`，省略 `body` 时按空字节串。正文用 UTF-8 给出，测试中不解析 DNS 或访问样例站点。
- 对比 `expected` 中声明的输出字段，保留集合中的项顺序，并断言请求序列已用完。请求过多、过少或顺序变化都应失败。
- 目录回放核对从零开始的章节索引、顺序、标题和 URL。正文样例以 `input.chapterTitle` 提供原始章名，在 `expected.textHash` 固定正式续读算法生成的正文摘要，共同比对净化、段落和分隔线对续读位置的影响。
- 反例从 `base` 复制来源对象，先删除 `remove` 指定的顶层键，再用 `set` 替换顶层键。两端导入测试核对 `expected.code` 和 `expected.path`。Schema 校验器只检查结构拒绝。

## 本地检查

在 `tools/book-source-v1-check` 运行 `go test ./...`。它校验 Schema 引用和默认值、来源正反例、回放请求的基本结构及内嵌 JSON 响应。

Android 使用 Gradle 的 `:core:test --tests '*NativeBookSourceV1Test'`。Web 将 `INKWELL_NATIVE_FIXTURES` 指向本目录下 `fixtures` 的绝对路径，在 `inkwell-web/server` 运行 `go test ./internal/engine -run 'TestNativeSourceFixtureReplay/(html|catalog)|TestNativePaginationLimits'`。两端通过正式引擎回放 HTML 与 JSON 请求，核对阅读结果和分页边界。

## 原生备份 V1

同步和手动备份共用一个 gzip。解压结果是只含一个原生快照的 UTF‑8 JSON 数组。快照标记为 `inkwell.native-backup`，版本为 `1`。压缩上限为 16 MiB，解压上限为 64 MiB。

- `sources` 存来源记录，`json` 保留规则原文字符串。每条来源 ID 以 `inkwell-v1:` 开头，后缀与规则的 `id` 一致。
- `books` 存网络书。每条记录含 `book` 与可空的 `anchor`。`anchor` 使用绝对 `chapterUrl` 和可空的 `textHash`。摘要计算 UTF‑8 的原始章标题、一个空字节及按顺序连接的正文文本，分隔线计为一个换页符，图片占零字。偏移按 UTF‑16 计数。
- 同步地址为 `inkwell/native-backup-v1.json.gz`。参考 [跨端实施方案](../native-book-source-rollout.md#让两端得到相同的合并结果)了解共同快照、冲突确认和重建流程。

Android 运行 `:core:test --tests '*NativeBackupTest'`。Web 配置同一份 `INKWELL_NATIVE_FIXTURES` 后运行 `go test ./internal/httpserver -run TestNativeBackupSharedFixture`。设置临时 PostgreSQL 的 `INKWELL_TEST_DATABASE_URL` 可以同时运行 `TestE2ENativeWebDAV`。
