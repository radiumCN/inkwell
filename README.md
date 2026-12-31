# 墨水 Inkwell · 安卓小说阅读器

墨水 Inkwell 是一款免费无广告的 Android 小说阅读器。想找能接着读原有小说的 **Legado 替代品**？墨水可以从「开源阅读」（Legado）的 ZIP 备份迁移文本小说、分组和阅读进度，也支持导入部分 Legado 文本来源。

无需注册即可离线阅读 TXT、EPUB、MOBI 和 AZW3，支持仿真翻页、中文朗读和 WebDAV 同步。安卓版源码公开，当前采用 [MITNC-1.1](LICENSE) 许可。

[墨水官网](https://book.skylark.run/) · [下载安卓稳定版 APK](https://book.skylark.run/android) · [GitHub Releases](https://github.com/radiumCN/inkwell/releases) · [使用教程](https://book.skylark.run/guide)

![platform](https://img.shields.io/badge/Android-11%2B%20(minSdk%2030)-3DDC84?logo=android&logoColor=white)
[![web](https://img.shields.io/badge/Web-book.skylark.run-111111)](https://book.skylark.run)
![kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?logo=kotlin&logoColor=white)
![compose](https://img.shields.io/badge/Jetpack%20Compose-UI-4285F4)
[![License: MITNC-1.1](https://img.shields.io/badge/License-MITNC--1.1-blue)](LICENSE)
[![release](https://img.shields.io/github/v/release/radiumCN/inkwell?display_name=tag)](https://github.com/radiumCN/inkwell/releases)

## 从第一本书开始

在 Android 11 及以上设备上[安装墨水](https://book.skylark.run/android#install)。首次打开时书架为空，**应用不内置小说或第三方来源规则**。请使用你有权阅读的文件和可信规则，详见[用户协议与免责声明](DISCLAIMER.md)。

| 你想做什么 | 从这里开始 |
| --- | --- |
| 读手机里已有的小说 | 书架点「＋」→「选择文件」，也能[批量导入本地电子书](https://book.skylark.run/guide/local-books)。 |
| 从「阅读」换到墨水 | 用 [Legado 的 ZIP 备份迁移书架、分组和进度](https://book.skylark.run/guide/legado-migration)。本地书需要原文件。 |
| 只导入 Legado 文本来源 | 在「设置」→「来源与净化」→「来源管理」导入文件或链接。兼容部分文本规则，可先[在本机检查 JSON](https://book.skylark.run/guide/book-sources#check-json)。 |
| 锁屏听书 | 安装中文离线音色，在阅读页点「朗读」。[离线朗读和定时停止](https://book.skylark.run/guide/read-aloud) |
| 在平板或网页版接着读 | [用 WebDAV 同步书架和进度](https://book.skylark.run/guide/webdav)。本地书原件需单独备份，使用网页书架需要登录。 |

## 墨水适合替代「阅读」（Legado）吗？

如果你在追一部长篇小说，先用备份试迁一本，按章名和正文找回进度，再试着打开下一章。只有来源 JSON 时，可以导入规则，书架和阅读进度要从 ZIP 备份恢复。

墨水不迁移账号、登录状态和章节缓存。漫画、音频和文件来源不在兼容范围内，依赖特定脚本的文本来源也需要逐一验证。查看 [Legado 替代品与兼容性指南](https://book.skylark.run/guide/legado-alternatives)。

**在找开源阅读软件？** 墨水当前的 MITNC-1.1 许可对授权对象有限制。若你要求符合开源定义的许可，可先[比较 KOReader、Readest 和墨水的用途与许可](https://book.skylark.run/guide/open-source-readers)。

Inkwell is a free, ad-free, source-available Android ebook reader built with Kotlin and Jetpack Compose. As a Legado alternative for text novels, it can import bookshelves and reading progress from Legado backups. It supports offline reading, text-to-speech and WebDAV sync.

## ✨ 功能特性

**阅读**
- 四种翻页：仿真（贝塞尔卷页 + 背面镜像 + 折线阴影）/ 覆盖 / 平移 / 无动画，拖拽跟手、按位移与速度裁决提交或回滚，左右点击与音量键复用同一动画。
- 自绘排版引擎：Canvas + `TextMeasurer` 分页，测量产出的 `TextLayoutResult` 即渲染对象，机制上杜绝分页溢出。
- 进度真身为 `(章节索引, 章内字符偏移)`，页码只是当前排版下的投影 —— 换字号 / 字体 / 屏幕都不丢位置。
- 点阅读菜单右上角的书签图标可记下当前位置，也可长按选中文字后点「书签」保存摘录。在「目录 → 书签」里按章节名或摘录搜索，点一条即可回到原文。书签只保存在本机，暂不随 WebDAV 同步。
- 在阅读设置「更多 → 文字」中开启「对白高亮」，可用变色、波浪线或两者叠加来突出同一段内成对引号中的文字。点「对白颜色」可自动配色，也可用快捷色、调色盘或六位色号自定义。换纸时会按需调整明暗，保留所选色号。默认关闭。
- 字体：四款系统预设（默认 / 衬线 / 无衬线 / 等宽），也可导入 TTF / OTF 字体（字体文件只存在本机，不上云）。
- 排版：字号、行距、段距、字距、首行缩进、两端对齐、标题与边距均可调；常用组合可存成「排版方案」一键切换，随 WebDAV 同步。纸色按日 / 夜各记一套，不进方案。
- 阅读记录：只算翻页之间的时间，统计今日 / 本周 / 今年 / 累计时长、连续天数、每日热力图与今年读得最多的书；多台设备的时长随 WebDAV 合在一起。
- 阅读中可切换用户已配置的规则来源；同一次阅读会话内会复用已找到的候选，不必每次重搜。

**书架与规则**
- 本地导入 txt / EPUB / MOBI(AZW3)，与经用户规则加载的内容统一为 `ContentElement` 段落流，一套引擎渲染；同名同作者的本地书不会重复入库。
- 在聊天应用或文件管理器中选择「用其他应用打开 → Inkwell」。JSON 来源文件会先显示导入预览，TXT、EPUB、MOBI、AZW 和 AZW3 书籍可选择「导入并阅读」。
- 文件夹导入可按完整目录路径分组；可开启授权目录自动扫描，回到应用时导入新文件。在书架「＋ → 自动扫描目录」管理、暂停、移除或立即扫描，移除目录保留已导入书籍。扫描上限为 10000 本、32 层，达到上限会明确提示。
- 本地书默认显示正文图片，在线书默认关闭，两者分别记忆；在阅读设置「更多 → 正文显示图片」调整，长按图片查看大图。
- 「设置 → 外观 → 退出前确认」可开启书架首页返回桌面前的确认，默认关闭。
- 支持用户自行导入 JSON 规则（含与 Legado 文本规则兼容的子集，见下节「高级：规则说明」）；应用不预置、不推荐任何具体规则来源。
- 新建规则：没有现成规则的网站，输入一本书的目录页网址，应用自动认出目录与正文的位置、生成一份标准规则（分组「自建」）。可选在网页里搜一次，让规则也能搜索；认错了可以在网页上点一下纠正，或逐项查看、修改每条规则并看到试抓结果。
- 书架顶部「继续阅读」卡片（读到哪一章、读了多少、多久之前），封面底边显示阅读进度。
- 目录刷新：书架下拉可检查更新、显示最新章节与未读提示。
- 离线缓存：网络书可缓存往后 50 章、到最后一章或全本，离开详情页照常进行，已缓存的章自动跳过。
- 主题可「跟随壁纸」取色；书籍详情页按封面换强调色。
- 一本书可以加入多个分组。长按书封选择「设置分组」，或在多选后点「分组」，只改变勾选过的分组。支持书内和全局搜索。「发现」在搜索页内，外观设置开启入口且有已启用的来源支持发现时显示。
- 从「阅读」迁移时，先在原应用备份中勾选书架，按需勾选来源。在 Inkwell 书架点「＋ → 从『阅读』迁移」，选择 ZIP，检查分组和进度后确认。仅导入文本小说，不迁移账号、登录状态或章节缓存。没有书的空组和自定义组序不会迁移。
- 本地书需选择包含原文件的文件夹，重名文件可改选更小的目录。多本书匹配到同一文件时会跳过这些书。网络书第一次阅读时获取目录，缺少对应来源时可在阅读页点「换源」，手动选择同类型的可用来源。只有在信任备份的情况下才开启「导入所需来源」。
- 同一本书再次迁移会合并分组，保留已有阅读进度。仅试读过、已移出或已删除的网络书默认不勾选，勾选后会加入书架。
- 长按书籍弹出操作面板（详情 / 分组 / 删除等）；面板内可进入多选，批量删除、分组或隐藏。
- 私密书架：可选生物识别 / 密码保护的隐藏分区，入口本身不可见（长按书架标题进入）。

**同步与维护**
- WebDAV 按字段合并书架和阅读进度（进度按 `readAt`、元数据按 `updatedAt`）。官方服务使用 `inkwell/backup.json.gz` 作为主备份，并在有简体匹配规则时单独保存 `inkwell/backup-simplified-rules-v1.json.gz`，供旧版回写后恢复匹配词。凭据经系统密钥库加密存放。
- Android 可将选中的本地书原文件手动备份至 `inkwell/books/`。换机后先同步书架，再恢复原文件即可接着读。官方同步页显示账号已用空间和总配额。
- [网页版](https://book.skylark.run)（需登录注册）：书架、来源与阅读；与 App 共用同一套 WebDAV，读写同一份备份文件。
- 设置页直接显示上次同步时间；自动同步失败时写明原因。
- 同步上传使用远端版本校验，遇到其他设备同时修改会重新合并；远端备份损坏或版本不受支持时保留原文件。服务器需正确支持强 ETag 与条件写入；未提供强 ETag 时仍可拉取更新，暂停覆盖上传。
- 应用内更新检查，稳定 / 测试双通道。
- 一键清理正文缓存（不影响书架与阅读进度）。

## 🧩 模块结构

| 模块 | 说明 |
|---|---|
| `:core` | 纯 JVM：统一书籍模型、txt/EPUB/MOBI 解析器、可选规则引擎（含 Rhino JS）、WebDAV 客户端与备份合并（全部可 JVM 单测） |
| `:reader` | 阅读排版引擎：Canvas 自绘 + `TextMeasurer` 分页；测量层抽象为接口，分页算法纯 Kotlin 可测 |
| `:app` | Compose UI、Room、DataStore、导航、DI（Koin）、同步 |

技术栈：Kotlin 2.5.0 · Jetpack Compose · Room · Koin · OkHttp · Jsoup · Rhino · kotlinx.serialization。

## 🔨 构建

```bash
# 需要 JDK 21 和 Android SDK Platform 37.2（platforms;android-37.2）
./gradlew assembleDebug   # 产出 app/build/outputs/apk/debug/app-debug.apk
./gradlew test            # 全部 JVM 单元测试
```

在 `local.properties` 配置 `sdk.dir=<Android SDK 路径>`。正式签名从环境变量注入（CI 用），本地未配置时自动回落 debug 签名。

[Miuix 组件审计与瘦身方案](docs/performance/2026-12-miuix-size.md)记录了控件选型、旧版订阅数据兼容、APK 体积对照与复现命令。

## 🎨 核心设计

- **测量渲染同源**：分页时产出的 `TextLayoutResult` 就是渲染时绘制的对象，从机制上消灭「分页看着对、渲染却溢出」。
- **进度与排版解耦**：进度是 `(章节, 章内偏移)`，页码是投影；任何排版参数变化都能重新定位到同一句话。
- **统一段落流**：txt / EPUB / MOBI / 用户规则加载的内容统一解析为 `ContentElement`（段落 / 标题 / 图片 / 分隔线），一套排版引擎渲染全部格式。
- **可测优先**：核心逻辑（解析、分页、规则求值、备份合并）下沉到纯 JVM 模块，脱离 Android 也能单测。

## 📖 高级：规则说明

> 以下内容面向自行编写或导入规则的进阶用户。应用**默认不包含**任何规则；导入与使用规则的合法性由用户自行负责。

支持用户导入的 JSON 规则格式。自研 Schema 的选择器 mini-DSL 支持 `css:` / `json:` / `regex:` / `text:` 前缀、`||` 回退、`&&` 拼接与后处理管道。示例仅说明字段结构，不构成对任何站点的指向或推荐：

```json
{
  "schemaVersion": 1,
  "id": "com.example.mysource",
  "name": "示例规则",
  "baseUrl": "https://www.example.com",
  "version": 1,
  "search": {
    "request": { "url": "/search?q={{keyword}}" },
    "list": "css:div.result-item",
    "fields": {
      "title": "css:h3 a@text",
      "bookUrl": "css:h3 a@href",
      "author": "css:.author@text"
    }
  },
  "detail": { "fields": { "tocUrl": "css:a.toc@href" } },
  "toc": {
    "list": "css:dd a",
    "fields": { "title": "css:@text", "url": "css:@href" }
  },
  "content": {
    "content": "css:div#content@html",
    "purify": [ { "pattern": "本章未完.*", "replacement": "", "isRegex": true } ]
  }
}
```

在「设置 → 来源与净化 → 来源管理」可通过剪贴板或网址导入（单个对象或数组均可）；详情页支持校验与格式化。

也可以在同一处选「按书的网址新建」：给一本书的目录页（或详情页）网址，应用识别出章节列表、正文块与书名作者，生成 Legado 原生格式的规则（`@css:` 选择器，可导出、可同步）。识别只看用户给的这一本书的页面，不扫描站点。搜索是可选的：用户在内置网页里用站点自己的搜索框搜一次，应用从那次请求（GET 或 POST 表单，含 GBK 编码）生成 `searchUrl`、认出结果列表。自动识别不准时，可以在网页上点一下目录里的一章或一段正文，应用围绕点中的元素重新识别；也可以逐项改规则，每项显示按它试抓到的结果。保存前会按最终规则完整抓一遍目录与正文（带搜索的再搜一次），抓不出来不保存。

引擎亦兼容部分 Legado（阅读）**文本**规则语义（运行时求值，而非一次性静态转换）。

### Legado 文本规则兼容（子集）

面向文本类规则。支持的子集包括：

- 默认 Jsoup 层级（`class.foo.0@tag.a@href`）、`@css:`、JSONPath（`$.`）、`:正则`、XPath（`@XPath:` / `//`）；有 XML 声明的内容和标准 RSS / Atom feed 按 XML 解析，`link@text` 可读取 RSS 文章链接
- `||` 回退、`&&` 拼接、`##正则##替换` 净化、`replaceRegex`
- JS 规则（`<js>` / `@js:` / 部分 `{{表达式}}`），由 Rhino 执行；引擎带沙箱与超时，禁止访问本地私网等危险能力。列表规则可以写成「脚本 + 尾规则」（`<js>…</js>` 换行接 CSS / XPath / JSONPath），尾规则在脚本的产物上取节点
- 脚本里常用的加解密与签名：`java.createSymmetricCrypto`（AES / DES / DESede）、`aes*` / `des*`、`HMacHex` / `HMacBase64`；直接调 JDK 的写法（`JavaImporter` / `Packages`）只给 Base64（含 `android.util.Base64`）、Cipher 与密钥规格这几样替身，不开放其他 Java 类
- 脚本里直接用 Jsoup（`org.jsoup.Jsoup.parse` / `parseBodyFragment` / `connect`、`Parser.xmlParser()`、`new TextNode(…)`）：同样是替身，方法照 Jsoup 的 Element / Elements；一组元素能当数组用（下标、`length`、`toArray().map`、`forEach`）；`Jsoup.connect` 经来源脚本的网络出口发出
- 脚本里的网络与内容：`java.ajax` / `connect` / `ajaxAll`（一组并发抓取）；`java.get` / `post` / `head` 同阅读不跟随重定向，响应可读 `header` / `cookies` / `raw().request().url()`；`java.setContent` 换一份内容再 `getString`
- 其他常用接口：`java.toNumChapter`、`java.t2s` / `s2t`（繁简转换用系统 ICU）、`source` 的登录信息（`getLoginInfoMap` 等；不做登录界面，没登录过为空，脚本 `putLoginHeader` 存下的请求头只在进程内、之后这个来源的请求都带上）
- 源级 `header` 的 JSON 写法与脚本写法（`@js:` / `<js>`，每次请求现跑）；阅读自用的 `proxy` 头不发给站点
- POST 搜索（`searchUrl` 的 method/body/charset 选项，含字符集编码选项）
- `exploreUrl` 发现页（`名称::url` 格式）、`concurrentRate` 限速、倒序目录（`-` 前缀）
- 规则集读得宽：`ruleSearch` 等写成 JSON 字符串的解开再读，写成 `[]` 之类的当没写，不连累整个来源导入失败

**不支持**：音频 / 漫画 / 文件源（`bookSourceType` ≠ 0）；依赖未实现 Legado API 或绕过沙箱的极端 JS；部分动态发现地址无法静态列举。关键规则无法解析时会在导入或校验结果中说明；次要字段失败时丢弃该字段、规则仍可用。

## 📦 下载与发布

- **下载** [官网安卓下载页](https://book.skylark.run/android)提供稳定版签名 APK 和安装说明。[GitHub Releases](https://github.com/radiumCN/inkwell/releases)提供各版本安装包。已安装用户可打开「设置 → 检查更新」。
- **网页版**：打开 [book.skylark.run](https://book.skylark.run)。官网可直接浏览；使用书架与阅读需登录注册。与 App 填同一套 WebDAV 即可同步进度、来源与设置。
- **发版流程**：改 `gradle/libs.versions.toml` 的 `inkwell` 版本号 → 提交 → 打**带注解**的 tag（`git tag -a vX.Y.Z`）→ 推送 tag。CI 校验 tag 与版本号一致后自动构建签名 APK 并发布 Release。
- **Release 正文取自 tag 注解本身**，且应用内更新弹窗按**纯文本**渲染 —— tag 注解请写纯文本、不要用 Markdown。
- 稳定版 tag 注解结尾加一行 `安卓 APK 官方下载 https://book.skylark.run/android`，让 GitHub Release 和应用内更新说明都能指向官网。
- 带 `-` 后缀的 tag（如 `v0.1.9-beta.7`）会标为预发布，只推测试渠道。

## ☕ 赞赏支持

Inkwell 免费、无广告。如果这个项目对你有帮助，欢迎自愿赞赏支持后续开发与维护。

<p align="center">
  <img src="docs/assets/sponsor-qr.png" width="260" alt="微信赞赏码" />
</p>

## ⚠️ 用户协议与免责声明

> **【特别提示】** 在下载、安装或使用 Inkwell（墨水）前，请您务必仔细阅读并充分理解本协议及免责声明的全部内容。您一旦下载、安装或使用本软件，即视为已阅读、理解并同意接受本声明的全部内容。

### 一、软件性质说明

1. 本软件是一款面向**文本书籍**的本地阅读工具，主要提供本地书籍打开与排版、阅读界面自定义、书架与进度管理、以及用户可选的数据备份等功能。本软件不提供也不支持有声书、漫画、视频等其他内容形态。
2. 本软件默认状态下**不预置、不内置、不提供**任何第三方站点内容或第三方阅读内容，也不预置任何第三方访问规则。
3. 本软件开发者不提供任何内容运营、内容存储、内容发布或内容传播服务。
4. 用户可导入本人合法持有的本地文本书籍（如 TXT、EPUB、MOBI 等）。如用户自行添加或导入第三方规则，相关配置完全由用户决定；开发者不提供、不推荐、不运营任何具体规则或内容来源。

### 二、用户行为与规则说明

1. 用户可自行创建、编辑、导入或使用其获得的规则；是否使用、如何使用，均由用户自行决定。
2. 规则的来源、合法性、准确性与适用性均由用户自行判断并承担责任。开发者不对任何第三方规则作背书。
3. 若用户启用了相关规则，由此产生的网络访问由用户设备发起；本软件仅在用户设备本地完成展示与排版，不代替用户向公众传播内容，也不对第三方站点内容进行再分发。
4. 用户应遵守所在地法律法规、网络安全要求以及相关网站或内容的服务协议与版权规范，不得利用本软件从事侵犯知识产权、非法传播或其他违法违规行为。

### 三、第三方内容与社区说明

1. 任何由第三方建立或维护的规则分享平台、论坛、交流群组、网站或其他社区，均属于独立运营的第三方平台，与本软件开发者无隶属关系。
2. 开发者不参与第三方规则、内容或社区的制作、发布、运营、维护与传播行为，亦不对相关内容承担主动审查义务。
3. 用户因使用第三方规则或访问第三方站点而产生的风险，包括但不限于版权纠纷、数据安全风险、网络访问风险或其他法律风险，应由相关行为主体依法承担相应责任。

### 四、隐私与数据说明

1. 本软件主要功能运行于用户本地设备，不设立用于提供阅读内容服务的自有内容服务器。
2. 本软件不会主动收集、上传或存储用户的阅读正文、规则列表、浏览记录或其他个人隐私数据用于运营分析。
3. 用户主动启用的功能（例如 WebDAV 备份同步、应用内检查更新、意见反馈）会在用户操作或明确配置的前提下，与用户指定的服务器或公开仓库发生必要的网络通信；相关凭据与数据的安全由用户自行妥善保管。网页版需登录注册，账号与阅读数据由网页服务处理，与 Android 客户端无账号体系相互独立。
4. 应用会在本机限量记录最近的页面切换、关键操作、翻页和加载结果，最多约 1MB、保留最多 7 天；操作记录不包含正文、输入内容或点击坐标，不随备份迁移。意见反馈可由用户主动勾选附带运行日志，默认不上传。日志经裁剪与基础脱敏后仅保存在反馈服务器供开发者排查，保留 30 天；系统日志仍可能包含书名等信息。公开 issue 仅标记已附带日志及提交编号，不公开日志内容。记录范围和排查方式见 [反馈日志说明](docs/feedback-logs.md)。
5. 部分网络、存储或同步权限，仅用于实现本地阅读、备份同步或用户主动触发的更新与反馈等功能。

### 五、知识产权保护

1. 开发者尊重并保护知识产权权利人的合法权益，并反对任何侵犯著作权、商标权或其他合法权益的行为。
2. 用户应确保其使用本软件打开、阅读或管理相关内容的行为符合适用法律法规及权利要求。
3. 若权利人认为某些第三方规则存在涉嫌侵权情形，可依法向相关内容实际托管方主张权利。
4. 权利人亦可向开发者提交包含身份证明、权属证明、具体规则信息及相关说明的有效通知。开发者将在合理技术能力范围内采取必要处理措施（例如协助处理反馈渠道中的相关讨论）；开发者无法远程删除用户设备上已导入的规则或本地数据。

### 六、免责与责任限制

1. 本软件按「现状」提供。开发者不对第三方规则是否可用、第三方站点是否可访问、或用户自行配置后的阅读效果作任何明示或默示担保。
2. 因用户自行配置的规则、网络环境、第三方站点变更或不可抗力导致的任何直接或间接损失，开发者在法律允许的最大范围内不承担责任。
3. 本软件的源码公开，项目代码采用 MITNC-1.1（MIT + No Capture）许可，具体条款以仓库根目录的 [LICENSE](LICENSE) 为准。第三方组件保留各自的许可。本声明不修改上述许可。

### 七、协议变更

开发者可根据需要更新本声明。更新后的内容将随软件版本或项目文档公布；继续使用本软件即视为接受更新后的内容。

独立全文亦见 [DISCLAIMER.md](DISCLAIMER.md)；应用内「设置 → 关于 → 用户协议与免责声明」可查阅同文。

## 📄 许可

墨水 Android 当前源码采用 [MIT + No Capture（MITNC-1.1）](LICENSE)，标识为 `LicenseRef-MITNC-1.1`。这是源码公开许可，不符合 OSI 的开源定义。

未被排除的使用者可以按条款商用、修改和分发。第 2 条根据特定 AI 机构及其关联方的行为限定授权范围。分发时请保留版权声明、完整许可和标识，具体条件见 [LICENSE](LICENSE)。

此前按 MIT 许可发布的版本仍适用 MIT。请在相应版本的 Git 标签下查看许可。第三方组件沿用各自的许可。
