# Inkwell 来源格式 V1 草案

供来源作者和客户端实现参考。V1 覆盖公开 HTML 和 JSON 接口上的文本小说，采用 UTF‑8 JSON。读者可以输入一本书的地址直达目录，也可以用来源提供的搜索找书。规则作者用 CSS 或 JSONPath 描述取值位置，由客户端执行请求、提取章节、保留正文段落和图片。

Android 为可等价转换的 Legado 来源生成原生运行规则。现有来源导入、导出、WebDAV 和新建向导继续使用 Legado JSON。本文的公开 V1 文件格式待 Android 与 Web 一起接入。 [Android 转换器](../core/src/main/kotlin/com/radium/inkwell/core/source/NativeSourceRules.kt) · [当前规则模型](../core/src/main/kotlin/com/radium/inkwell/core/source/BookSourceSchema.kt) · [Legado 项目](https://github.com/gedoor/legado)

Web AI 制作和 Android 新建向导拟共用这份契约。路径参数、公开 JSON 书目、本地筛选和一致的请求环境纳入 V1。两端应先通过共用样例，再对用户开放原生格式。 [Web AI 制作与双端接入方案](book-source-web-integration.md)

## 来源文件

单个来源用 JSON 对象表达，合集用对象数组表达。解析器先读 `format`，再读 `schemaVersion`。仅在省略 `format` 且含有有效 `bookSourceUrl` 时，条目进入 Legado 导入。显式声明的格式或版本不受支持时，报告显示对应条目和原因，合集中的其他来源可以继续导入。

| 字段 | 约定 |
| --- | --- |
| `format`、`schemaVersion` | 必填，分别为 `inkwell.book-source` 和整数 `1`。 |
| `id` | 必填，来源的长期标识。作者可用反向域名加来源名，向导可生成 `local.<uuid>`。更新规则或更换站点域名时沿用原 ID。同站多份独立规则使用各自的 ID。 |
| `name`、`baseUrl` | 必填，分别为展示名称和 HTTP(S) 基准地址。`baseUrl` 应使用以 `/` 结尾的目录地址。 |
| `revision` | 必填，从 `1` 起的规则修订号。更新规则时递增。同一 ID、同一修订号、内容相同的导入视为已存在，内容不同则提示冲突。较旧修订保留已安装的新规则。 |
| `userAgent` | 可选，指定用于探测、校验和阅读的固定 User-Agent。省略时两端使用同一个移动端默认值。 |
| `search`、`detail` | 可选，分别声明搜索和详情取值。缺少 `search` 时，读者输入书籍地址作为 `book.url`。同站存在多份规则时由读者选定，详情没有书名时由读者补填。 |
| `discover` | 可选，声明发现分类及分类的书目规则。分类按声明顺序显示。 |
| `toc`、`content` | 必填，分别声明目录和章节正文。 |

启用状态、用户分组、排序和校验结果由客户端维护。导入较新修订时沿用启用状态、分组和排序，并清除旧规则的校验结论。

## 请求与提取

| 阶段 | 解析结果 | 默认请求 |
| --- | --- | --- |
| `search` | `list` 选出书籍行，`fields` 逐行提取。`title`、`url` 为必填，可提取 `author`、`kind`、`coverUrl`、`intro`。结果 `url` 成为 `book.url`。 | `search` 存在时须写 `request`。 |
| `discover` | `categories` 是 `{ "title": …, "request": … }` 对象的有序数组。分类共用 `list` 和 `fields`。可省略两者以复用搜索提取规则。 | 每个分类声明独立请求，可用 `{{page}}` 分页。 |
| `detail` | `fields` 从详情响应提取 `title`、`author`、`coverUrl`、`intro` 或 `tocUrl`。详情仅补齐空值。 | 存在 `detail` 时默认请求 `book.url`。省略整个阶段时直接进入目录。 |
| `toc` | `list` 选出章节行，`fields` 逐行提取 `title` 和 `url`，两者均必填。结果 `url` 成为 `chapter.url`。 | 请求详情返回的 `book.tocUrl`，缺失时请求 `book.url`。 |
| `content` | `body` 提取正文。`remove` 可列出要从 HTML 正文移除的 CSS 选择器。 | 请求 `chapter.url`。 |

- `request.url` 是固定 HTTP(S) 地址、相对于 `baseUrl` 的路径，或者整个地址变量。`detail` 可用 `{{book.url}}`，`toc` 还可用 `{{book.tocUrl}}`，`content` 可用 `{{chapter.url}}`。`book.tocUrl` 缺失时取 `book.url`。从响应提取的 URL 以该次请求重定向后的地址为基准解析。 [URI 相对地址解析](https://www.rfc-editor.org/rfc/rfc3986.html#section-5)
- 常规搜索允许 `{{keyword}}`、`{{page}}` 各占据一个完整路径段，例如 `search/{{keyword}}`。每个路径段按 `request.charset` 单独做百分号编码，默认 UTF‑8。`/`、`?`、`#` 保持在值内。主机及其余路径结构来自固定规则。
- `request.method` 默认为 `GET`，也可为 `POST`。`query` 是字符串值的键值对象，同名键覆盖 `url` 里的查询参数。POST 至多指定一种请求体，`form` 接受同样的键值对象并发送 `application/x-www-form-urlencoded`，`json` 发送 UTF‑8 `application/json`。`query` 和 `form` 默认使用 UTF‑8，可用 `request.charset` 指定字符集。`search` 的 `query`、`form` 和 `json` 字符串值可引用 `{{keyword}}` 和 `{{page}}`。`{{page}}` 占据整个 JSON 字符串时展开为整数。客户端负责一次编码，作者填写原始值。
- `response` 为 `html` 或 `json`，默认 `html`。HTML 字符集按阶段 `responseCharset`、HTTP 响应头、HTML 声明、UTF‑8 的顺序取值。JSON 响应按 UTF‑8 解码。
- 选择器是对象，`html` 响应使用 `css`，`json` 响应使用 `jsonPath`。`list` 返回行序列，`fields` 从当前行求值，详情字段、`body` 和 `next` 从整个响应求值。CSS 字段默认取文本，可用 `attr` 取属性，或用 `read: "html"` 取元素内部 HTML，二者互斥。JSONPath 在当前节点上求值，V1 采用字段访问、非负数组下标和数组通配。标量字段取第一个非空字符串或数字，`null`、缺失值和去除首尾空白后的空串都算空值。JSON 正文值可用 `read: "html"` 声明其中包含 HTML。 [jsoup 选择器](https://jsoup.org/cookbook/extracting-data/selector-syntax) · [JSONPath RFC 9535](https://www.rfc-editor.org/rfc/rfc9535.html)
- URL 字段支持直接选择地址，也可用 `urlTemplate` 插入路径段。单个选择器的值用 `{{value}}` 引用。多个值用 `parts` 声明命名选择器，模板以 `{{name}}` 引用对应值。每个插值占据完整路径段，单独做 UTF‑8 百分号编码。任一所需值为空、`.` 或 `..` 时，URL 字段为空。站点返回完整 URL 时用直接选择地址的形式。目录层级本身由规则的固定路径分隔。
- 搜索和目录中缺少必填字段的行跳过并计入校验报告。搜索命中零行是正常空结果。命中了行但全部无效、目录汇总为空、正文去除清理项后为空，分别报该阶段的错误。
- `search.mode` 默认 `request`，把关键词发给站点。此模式的 `search.pagination` 可写 `{ "mode": "page", "start": 1 }`，分页请求须引用 `{{page}}`，从 `start` 起每页加 `1`。结果按书籍 URL 去重，保留首次出现的位置。空页或整页没有新书时停止。省略分页配置时只请求一页，`{{page}}` 如有使用取 `1`。
- `search.mode` 为 `catalog` 时，请求固定公开 JSON 书目，用 `GET` 读取列表后在本端筛选。`filterFields` 从已声明的 `title`、`author`、`kind` 中选取，默认仅 `title`。字段和查询去除首尾空白，以不依赖系统语言的 Unicode 简单小写映射做包含匹配。按输入行顺序去重，空关键词返回空结果。书目模式返回一页，初版沿用 2 MiB 响应上限和 100 条结果上限。
- 目录和正文可通过 `next` 选择一个下一页 URL，客户端以 GET 跟随。空值、重复 URL 或客户端页数上限终止翻页。去重时比较解析后的绝对地址，保留查询参数，忽略片段。目录按响应顺序追加，同一章节 URL 保留首次出现的位置。`toc.order` 默认为 `document`，也可声明 `reverse`，在目录分页合并、去重后整体倒序。
- HTML 正文先逐页应用 `remove`，再按正文顺序保留段落、换行和图片。`<p>` 与块元素边界分段，`<br>` 换行，图片保留相对于段落的插入位置。每页的相对图片地址以该页最终响应地址解析。纯文本正文保留原有换行。多页正文按顺序追加，页与页之间保留段落边界。
- V1 的执行能力限于上述请求和选择器。依赖脚本、网站登录、WebView 或其他高级规则的来源继续由 Legado 兼容引擎处理。网络请求复用 Inkwell 现有的地址与重定向检查，会话凭证由客户端管理。

## 完整的 HTML 来源示例

示例使用保留域名 `example.com`。假设搜索响应中每条 `article.book` 含有一个书名链接，书籍地址本身就是目录页，章节正文位于 `article.chapter`。

```json
{
  "format": "inkwell.book-source",
  "schemaVersion": 1,
  "id": "com.example.novels",
  "revision": 1,
  "name": "示例小说站",
  "baseUrl": "https://example.com/",
  "search": {
    "request": {
      "url": "search",
      "query": { "q": "{{keyword}}", "page": "{{page}}" }
    },
    "pagination": { "mode": "page", "start": 1 },
    "list": { "css": "article.book" },
    "fields": {
      "title": { "css": "a.title" },
      "url": { "css": "a.title", "attr": "href" },
      "author": { "css": ".author" }
    }
  },
  "toc": {
    "list": { "css": ".catalog li" },
    "fields": {
      "title": { "css": "a" },
      "url": { "css": "a", "attr": "href" }
    }
  },
  "content": {
    "body": { "css": "article.chapter", "read": "html" },
    "remove": [".ad"],
    "next": { "css": "a.page-next", "attr": "href" }
  }
}
```

如果同一站点的搜索是 JSON 接口，上例的 `search` 可以换成下列对象。接口返回的 `items` 行带 `name`、`id`，客户端从作品 ID 生成目录页地址。

```json
{
  "request": { "url": "api/search", "query": { "q": "{{keyword}}" } },
  "response": "json",
  "list": { "jsonPath": "$.items[*]" },
  "fields": {
    "title": { "jsonPath": "$.name" },
    "url": { "jsonPath": "$.id", "urlTemplate": "/books/{{value}}" }
  }
}
```

如果站点提供的是一份固定 JSON 书目，`search` 可以声明本地筛选和两个目录路径槽位。

```json
{
  "mode": "catalog",
  "request": { "url": "catalog.json" },
  "response": "json",
  "list": { "jsonPath": "$[*]" },
  "filterFields": ["title", "author"],
  "fields": {
    "title": { "jsonPath": "$.name" },
    "author": { "jsonPath": "$.author" },
    "url": {
      "urlTemplate": "/books/{{folder}}/{{file}}",
      "parts": {
        "folder": { "jsonPath": "$.folder" },
        "file": { "jsonPath": "$.indexFile" }
      }
    }
  }
}
```

## 正则净化

- 字段和正文选择器可声明 `replace` 有序数组，每项包含 `pattern` 和 `replacement`。按声明顺序对该选择器的每个结果执行全局替换。省略 `replacement` 或设置空串可移除匹配内容。
- `content.purify` 使用相同的替换项，在正文转换为阅读段落后、读者的通用净化前执行。净化可删除整段文本，正文图片及行内图片位置随阅读模型保留或调整。
- 公开格式的共同子集使用普通字符、字符类、分组、量词、分支和行锚点。替换文本可用 `$1` 至 `$9` 引用捕获组。高级表达式、只抽取首个匹配和跨段规则需要共同样例验证。Android 的本地迁移沿用现有正则求值、超时和图片偏移语义。

## 导入、校验与兼容

1. **两种格式共存。** 带原生 `format` 的条目交给 V1 解析器，现有 Legado 条目仍按已有规则执行。存储和导出保留条目自己的格式。旧来源继续使用原来的 ID，V1 来源使用独立的 ID 命名空间。两个来源指向同一站点时可以并存。
2. **新建向导产出原生格式。** 复用已有的网页识别、选取元素和抓取预览，在保存时生成 V1 规则。导入先做静态校验。联网检查沿用现有来源校验入口，从样书地址检查目录和正文，配置了搜索时也验证搜索。报告附来源名和失败字段路径，例如 `toc.fields.url`。搜索零结果、缺失必填字段、选择器无法解析、HTTP 请求失败分别反馈。
3. **区分规则转换和书架换源。** 升级后可以在后台为能等价表达的 Legado 来源准备原生规则，与原来源记录关联。运行规则的更新沿用现有来源 ID 和书架绑定。显式导出为独立来源或迁移书籍地址时，先校对对应书籍和当前章节。两边用同一阅读器正文模型比对，字符序列与图片锚点相同才沿用章内偏移。需要变更绑定时，一次写入来源、章节索引和偏移。无法确认时保留原绑定与进度。 [应用升级自动转换](book-source-web-integration.md#应用升级时的自动转换)
4. **验证混合备份后开放跨端同步。** 新客户端为无法执行的来源保留原始 JSON 和书架引用。测试 Legado 与 V1 共存、支持 V1 与较早的客户端轮流同步，以及未知条目导入再导出。若旧客户端会在写回时丢失原生规则或书架引用，V1 先通过来源文件分享，等备份能够无损往返再加入同步。未来网页端使用同一份格式说明和测试样例，统一字段求值、翻页顺序和地址解析结果。
