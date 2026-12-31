package com.radium.inkwell.core.source.js

import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeJSON
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject

internal const val LOGIN_SCOPE_BINDING = "_inkwellLoginScope"

/**
 * 读到才算的绑定：脚本第一次读这个变量时才调 [compute]，之后读同一个值；脚本给它赋值就换成赋的值。
 * 给算起来要花工夫、多数脚本又不读的变量用（`src`：列表里每一项都要序列化一遍，见 RuleEvaluator.runJs）
 */
class LazyBinding(val compute: () -> Any?)

/** JS 规则执行器抽象；不注入时含 js: 规则的求值会明确报不支持 */
interface ScriptRuntime {
    /**
     * 执行脚本并返回最后一个表达式的字符串值。
     * @param bindings 注入的变量（result/baseUrl/key/page 等）
     * @param jsLib 源里的公共脚本库（阅读的 jsLib）：里面定义的函数、变量对这段脚本可见
     * @throws Exception 脚本错误由调用方决定如何降级
     */
    fun eval(script: String, bindings: Map<String, Any?>, jsLib: String? = null): String?

    /** 搜索地址脚本可能重写 key，例如从「书名@子源」里提取书名。 */
    fun evalSearchUrl(
        script: String,
        bindings: Map<String, Any?>,
        jsLib: String?,
        onKey: (String) -> Unit,
    ): String? = eval(script, bindings, jsLib)

    /**
     * 同 [eval]，给列表规则（bookList / chapterList）用：脚本交回的是 Jsoup 替身的元素（`doc.select('tr#nr')`、
     * `java.getElements(…)`）时交回元素本身，同 Legado 的 getElements 直接拿脚本返回的 Elements 当列表。
     *
     * 从前一律转成字符串：一组 `<tr>` 序列化成 HTML 再放进 body 里解析，表格的行、格被 HTML 解析器整个拆掉，
     * 列表变成一堆散落的链接和字，`td:nth-of-type(1) a@text` 这种列规则一个也取不到（桔纸书屋的搜索就这么空的）
     */
    fun evalForList(script: String, bindings: Map<String, Any?>, jsLib: String? = null): ScriptValue =
        ScriptValue.Text(eval(script, bindings, jsLib))

    /** 登录检查可以原样返回响应，也可以返回重新请求后的响应。 */
    fun evalForResponse(script: String, bindings: Map<String, Any?>, jsLib: String?): StrResponse? {
        eval(script, bindings, jsLib)
        return null
    }

    /** 脚本里 `java.t2s` / `java.s2t` 用的繁简转换；平台没给就原样返回 */
    val chineseConverter: ChineseConverter get() = ChineseConverter.NONE

    /**
     * 脚本里 `java.androidId()` 给的设备号。app 给的是本机随机生成、只给来源脚本用的一串（不是系统的 ANDROID_ID，
     * 换机、清数据就换一个）；第一次有脚本要时才去取。平台没给是空串
     */
    val androidId: String get() = ""
}

/**
 * 交给脚本的一段 JSON（绑定的值）：脚本里拿到的既是字符串、又带着 JSON 的字段 —— 阅读交给脚本的是解析好的对象
 * （Java 的 Map / List），来源照它写 `result.book_id`、`result.toArray()`；也有来源照字符串写 `JSON.parse(result)`、
 * `result.match(…)`。两种都得认，见 RhinoScriptRuntime.jsonValue
 */
class ScriptJson(val text: String, val asLoginForm: Boolean = false)

/** [ScriptRuntime.evalForList] 的结果：元素，或同 [ScriptRuntime.eval] 的文本 */
sealed interface ScriptValue {
    data class Text(val text: String?) : ScriptValue

    class Nodes(val elements: List<org.jsoup.nodes.Element>) : ScriptValue
}

/**
 * 繁简转换（阅读的 `java.t2s` / `java.s2t`）。core 是纯 JVM、不带字表：app 拿 Android 自带的 ICU 实现注进来，
 * 单测、没注入时原样返回 —— 原样返回总比方法不存在强：从前一调就 ReferenceError，ESJ Zone 的书名、作者、简介规则
 * 都接一道 `@js:java.t2s(result)`，全部落空，搜到的书一本不剩。
 */
interface ChineseConverter {
    /** 繁体 → 简体 */
    fun toSimplified(text: String): String

    /** 简体 → 繁体 */
    fun toTraditional(text: String): String

    companion object {
        val NONE: ChineseConverter = object : ChineseConverter {
            override fun toSimplified(text: String): String = text
            override fun toTraditional(text: String): String = text
        }
    }
}

/**
 * Rhino 实现（与 Legado 同引擎，JS 语义一致）。
 * 解释模式运行（Android 无法使用 Rhino 字节码编译），指令数限制防死循环。
 */
class RhinoScriptRuntime(
    private val maxInstructions: Long = 20_000_000L,
    override val chineseConverter: ChineseConverter = ChineseConverter.NONE,
    private val deviceId: () -> String = { "" },
) : ScriptRuntime {

    override val androidId: String get() = deviceId()

    private val factory = object : ContextFactory() {
        override fun makeContext(): Context {
            val cx = super.makeContext()
            cx.optimizationLevel = -1 // Android 兼容：纯解释执行
            cx.languageVersion = Context.VERSION_ES6
            cx.instructionObserverThreshold = 100_000
            cx.setClassShutter(BRIDGE_ONLY)
            // 桥上的列表（Jsoup 替身的 Elements）当数组用：下标、length、map / forEach
            cx.wrapFactory = BridgeWrapFactory()
            return cx
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            // 调用方已经取消（离开页面、单源搜索超时）就别跑完。脚本是纯 CPU 循环、没有挂起点，
            // withTimeout 管不住它：从前一段死循环要烧满指令预算才停，期间一直占着一个搜索名额。
            // 抛的是取消而不是普通异常：Rhino 对非 JS 异常只走 finally、不进脚本的 catch，书源吞不掉它；
            // RuleEvaluator.runJs 也会把它放出去（见那里）
            if (EngineJsHttp.currentJob()?.isActive == false) {
                throw kotlinx.coroutines.CancellationException("脚本所在的引擎调用已取消")
            }
            val counted = (cx.getThreadLocal(KEY_COUNT) as? Long ?: 0L) + instructionCount
            if (counted > maxInstructions) {
                throw IllegalStateException("脚本执行超出指令数限制")
            }
            cx.putThreadLocal(KEY_COUNT, counted)
        }
    }

    /**
     * 同一段 JS 规则会被每个列表项、每章正文反复 eval。opt=-1 不能出字节码，
     * 但 compileString 仍能把源码变成 AST，免掉每次的解析。
     *
     * 按条数**和总字数**封顶（[CompiledScripts]）。从前只留 64 条：一个书源够用，可一次搜索要轮几百个书源，
     * 每个源的地址脚本、列表脚本、字段脚本加起来远不止 64 条，一轮下来全被挤掉，下一轮搜索每段都重编一遍；
     * 而光按条数放宽，几段内嵌 CryptoJS 的长脚本又会把内存撑大。
     */
    private val compiledScripts = CompiledScripts(maxEntries = 512, maxChars = 1_000_000)

    /**
     * 源的公共脚本库（jsLib）编译好的样子，**全局一份**、各线程共用（编译结果只读，同 [compiledScripts]）。
     *
     * 库的作用域是每线程的（[libScopesByThread]），从前作用域没命中就把整份库 evaluateString 一遍 ——
     * 解析 + 编译占了大头。搜索时协程在 IO 线程之间换着跑（拼地址在一根上，网络回来解析列表常换到另一根），
     * 每根线程只留 [LIB_SCOPES_PER_THREAD] 份作用域，几十个带库的源轮一遍几乎回回落空：
     * 一个带 146KB 聚合库的源，一次搜索要把库从头解析两遍。现在落空也只是在新作用域上跑一遍库的顶层代码。
     */
    private val compiledLibs = CompiledScripts(maxEntries = 64, maxChars = 1_500_000)

    /**
     * 每线程一份 initSafeStandardObjects 原型。eval 只 newObject 挂绑定，
     * 避免每次重建 Object/Array/JSON。绑定打在子作用域上，两次 eval 不会串变量。
     *
     * 原型**必须 sealed**：子作用域只隔得住顶层变量，`String.prototype.replace = …` 这种写法
     * 顺着原型链改的是共享的那份，同一线程上后面跑的**别的书源**脚本全跟着中招 ——
     * 而且哪个源改的、什么时候改的，事后无从查起。封死后这类赋值抛 TypeError，
     * 只影响写它的那一个源。代价：极少数在脚本里给内建原型打补丁的书源会失效，
     * Rhino 自带的 ES2015+ 内建方法已经覆盖了它们打补丁的常见目的。
     */
    private val prototypeByThread = ThreadLocal<org.mozilla.javascript.ScriptableObject>()

    /**
     * 源的公共脚本库（阅读的 jsLib）：每线程、每份库一个作用域，库代码只在里面跑一次，规则脚本的作用域以它为原型
     * —— 同 Legado 的 SharedJsScope。库里的函数照 Legado 的写法用 `this.java` / `this.source` 拿当次的绑定
     * （不带限定地调用库函数时，Rhino 把 `this` 设成脚本自己的作用域，绑定就在那上面）。
     *
     * 每线程一份而不是全局一份：作用域对象不是线程安全的，库里的顶层变量会被脚本改写。
     * 库本身跑不起来（语法错、阅读的远程库写法 `{"名字":"地址"}`）记成 null：当没有库，别让这个源的每条规则都陪着失败，
     * 也别每次重跑一遍。
     */
    private data class LibScopeKey(val script: String, val sessionId: String?)

    private val libScopesByThread = ThreadLocal<LinkedHashMap<LibScopeKey, Scriptable?>>()

    private fun libScope(
        cx: Context, proto: org.mozilla.javascript.ScriptableObject, lib: String, sessionId: String?,
    ): Scriptable? {
        val key = LibScopeKey(lib, sessionId)
        val cache = libScopesByThread.get()
            ?: object : LinkedHashMap<LibScopeKey, Scriptable?>(8, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LibScopeKey, Scriptable?>?): Boolean =
                    size > LIB_SCOPES_PER_THREAD
            }.also { libScopesByThread.set(it) }
        if (cache.containsKey(key)) return cache[key]
        val scope: Scriptable? = try {
            cx.newObject(proto).also {
                it.prototype = proto
                it.parentScope = null
                // 库自己的顶层代码就用 JavaImporter / Packages 的，加载前先装上（替身无状态，按库缓存不串源）
                if (JdkCompat.wanted(lib, null)) installJdkCompat(cx, it)
                val compiled = compiledLibs.get(lib)
                    ?: compiledLibs.put(lib, cx.compileString(lib, "jsLib.js", 1, null))
                compiled.exec(cx, it)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 取消不是「库坏了」：不记，下次照常加载
            throw e
        } catch (_: Exception) {
            null
        }
        cache[key] = scope
        return scope
    }

    override fun eval(script: String, bindings: Map<String, Any?>, jsLib: String?): String? =
        (run(script, bindings, jsLib, keepNodes = false) as ScriptValue.Text).text

    override fun evalSearchUrl(
        script: String,
        bindings: Map<String, Any?>,
        jsLib: String?,
        onKey: (String) -> Unit,
    ): String? = (run(script, bindings, jsLib, keepNodes = false, onKey = onKey) as ScriptValue.Text).text

    override fun evalForList(script: String, bindings: Map<String, Any?>, jsLib: String?): ScriptValue =
        run(script, bindings, jsLib, keepNodes = true) as ScriptValue

    override fun evalForResponse(script: String, bindings: Map<String, Any?>, jsLib: String?): StrResponse? =
        run(script, bindings, jsLib, keepNodes = false, keepResponse = true) as? StrResponse

    private fun run(
        script: String,
        bindings: Map<String, Any?>,
        jsLib: String?,
        keepNodes: Boolean,
        keepResponse: Boolean = false,
        onKey: ((String) -> Unit)? = null,
    ): Any {
        // 嵌套求值（脚本里 java.getString("@js:…") 又回到这里）进的是同一个 Context：只在最外层清零
        // 指令计数。每进一层都清零的话，`while(true){ java.getString("@js:1") }` 永远撞不到上限
        val outermost = Context.getCurrentContext() == null
        val cx = factory.enterContext()
        // 嵌套调用沿用同一个 Context。菜单中调用的普通抓取规则仍按原来的 Java 类型执行。
        val wrap = cx.wrapFactory as? BridgeWrapFactory
        val previousForm = wrap?.loginForm
        try {
            wrap?.loginForm = (bindings["result"] as? ScriptJson)?.asLoginForm == true
            if (outermost) cx.putThreadLocal(KEY_COUNT, 0L)
            val proto = prototypeByThread.get() ?: cx.initSafeStandardObjects(null, true).also {
                prototypeByThread.set(it)
            }
            // 绑定挂在 holder 上。有 jsLib 时作用域链是：脚本作用域 → 库作用域 → holder → 标准对象。
            // holder 垫在库**后面**：库函数里不管怎么调（`this.java`、裸写 `java`、库函数之间不带 this 互相调用），
            // 往上找都找得到这一次的绑定。只靠「脚本作用域在库前面」的话，库函数之间互相调用时 this 是库作用域，
            // `this.java` 是 undefined（Legado 就是这样，源作者只好处处写 `this.M(…)`）
            val holder: Scriptable = cx.newObject(proto).also {
                it.prototype = proto
                it.parentScope = null
            }
            bindings.forEach { (name, value) ->
                when {
                    name == LOGIN_SCOPE_BINDING -> Unit
                    value is LazyBinding -> {
                        var cached: Any? = null
                        var ready = false
                        (holder as ScriptableObject).defineProperty(
                            name,
                            {
                                if (!ready) {
                                    cached = Context.javaToJS(value.compute(), holder)
                                    ready = true
                                }
                                cached
                            },
                            { assigned -> cached = assigned; ready = true },
                            ScriptableObject.EMPTY,
                        )
                    }
                    else -> holder.put(name, holder, if (value is ScriptJson) jsonValue(cx, holder, value) else Context.javaToJS(value, holder))
                }
            }
            val loginScope = bindings[LOGIN_SCOPE_BINDING] as? String
            val lib = jsLib?.takeIf { it.isNotBlank() }?.let { libScope(cx, proto, it, loginScope) }
            // 阅读来源直接拿 JDK 做加解密（JavaImporter / Packages.javax.crypto…）：装上替身，见 JdkCompat。
            // 装在这一次的 holder 上，不进每线程共用的原型 —— 顶层 importPackage 导进来的名字不能串到别的来源。
            // 只看脚本自己：库用到替身的，库作用域加载时已经装过（[libScope]），脚本往上找先找到它。
            // 从前连库一起看，库里有一个 Packages 就每次都重装一遍、每次都把整份库（光遇聚合 146KB）扫一遍 ——
            // 一次调用从 7 微秒涨到近 90 微秒，一千八百章的目录每章两条脚本，光这一项就是几百毫秒（手机上翻几倍）
            if (JdkCompat.wanted(script, null) && lib?.has(JDK_KEY, lib) != true) installJdkCompat(cx, holder)
            val scope: Scriptable = if (lib == null) holder else cx.newObject(proto).also {
                it.prototype = lib
                it.parentScope = null
            }
            // 库作用域是每线程共用的：这一次的 holder 接上去，用完接回原来的那个 ——
            // 脚本里 java.getString("@js:…") 会在同一线程上重入这里，内层换掉的得还给外层
            val outerHolder = lib?.prototype
            lib?.prototype = holder
            try {
                // 锁里只查表，编译放在锁外：一段几十 KB 的脚本（内嵌 CryptoJS 的源不少）编译期间，
                // 从前别的书源的 JS 求值 —— 连缓存命中的 —— 全排在这把锁上。重了也只是多编一次
                val compiled = compiledScripts.get(script)
                    ?: compiledScripts.put(script, cx.compileString(script, "rule.js", 1, null))
                val result = compiled.exec(cx, scope)
                if (onKey != null) {
                    // 有公共库时，脚本可以把更新后的值留在本次作用域上。
                    val owner = if (scope.has("key", scope)) scope else holder
                    val getter = (owner as ScriptableObject).getGetterOrSetter("key", 0, owner, false)
                    val key = if (getter is org.mozilla.javascript.Callable) null
                    else owner.get("key", owner) as? CharSequence
                    if (key != null) onKey(key.toString())
                }
                if (keepNodes) elementsOf(result)?.let { return ScriptValue.Nodes(it) }
                if (keepResponse) {
                    val response = (result as? org.mozilla.javascript.Wrapper)?.unwrap() as? StrResponse
                    if (response != null) return response
                }
                return ScriptValue.Text(
                    when {
                        result == null || result === Context.getUndefinedValue() -> null
                        // JS 返回原生数组/对象时，Context.toString 会压成 "[object Object]" 或逗号串，
                        // 后续 JSONPath 全落空（JSON API 书源 `<js>JSON.parse(result).list</js>` 就死在这）。
                        // 用 NativeJSON.stringify 序列化成合法 JSON，求值器再据 `[`/`{` 前缀接上 JSONPath。
                        result is NativeArray || result is NativeObject ->
                            stringifyJson(cx, scope, result) ?: Context.toString(result)
                        else -> Context.toString(result)
                    },
                )
            } finally {
                if (lib != null) lib.prototype = outerHolder
            }
        } finally {
            if (previousForm != null) wrap.loginForm = previousForm
            Context.exit()
        }
    }

    /**
     * [ScriptJson] → 一个 String 对象，JSON 对象的字段挂在它上面：`result.book_id` 是字段，`JSON.parse(result)`、
     * `result.match(…)`、`result == '[]'` 照旧是字符串的样子。JSON 数组另挂 `toArray()` / `size()` / `get(i)`（阅读那边是 Java 的 List）。
     * 和字符串自己的成员同名的字段不挂（`length`、`replace`…），免得把字符串方法盖掉。解不开的原样给字符串
     */
    private fun jsonValue(cx: Context, scope: Scriptable, value: ScriptJson): Any {
        val text = value.text
        val parsed = runCatching {
            val json = ScriptableObject.getProperty(scope, "JSON") as Scriptable
            ScriptableObject.callMethod(cx, json, "parse", arrayOf<Any>(text))
        }.getOrNull()
        if (parsed !is NativeObject && parsed !is NativeArray) return text
        if (value.asLoginForm) {
            if (parsed is NativeObject && !parsed.has("get", parsed)) {
                parsed.defineProperty("get", ScriptFunction { args ->
                    args.firstOrNull()?.let { key ->
                        parsed.get(Context.toString(key), parsed).takeUnless { it == Scriptable.NOT_FOUND }
                    }
                }, ScriptableObject.DONTENUM)
            }
            return parsed
        }
        val str = cx.newObject(scope, "String", arrayOf<Any>(text))
        if (parsed is NativeArray) {
            str.put("toArray", str, ScriptFunction { parsed })
            str.put("size", str, ScriptFunction { parsed.length.toInt() })
            str.put("get", str, ScriptFunction { args -> parsed.get((args.firstOrNull() as? Number)?.toInt() ?: 0, parsed) })
        } else if (parsed is Scriptable) {
            for (id in parsed.ids) {
                val name = id as? String ?: continue
                if (ScriptableObject.hasProperty(str, name)) continue
                str.put(name, str, parsed.get(name, parsed))
            }
        }
        return str
    }

    /** 挂在 [jsonValue] 上的小函数 */
    private class ScriptFunction(private val body: (Array<out Any?>) -> Any?) : org.mozilla.javascript.BaseFunction() {
        override fun call(cx: Context?, scope: Scriptable?, thisObj: Scriptable?, args: Array<out Any?>): Any? = body(args)
    }

    /**
     * 脚本交回的 Jsoup 替身里的元素：一组元素（`doc.select(…)`）、单个元素、全是元素的 JS 数组（`els.toArray().filter(…)`）。
     * 混着文字节点的、别的值返回 null，照旧按文本走
     */
    private fun elementsOf(result: Any?): List<org.jsoup.nodes.Element>? {
        // NativeArray 当 java.util.List 读时自己已经解开了包装，别的地方拿到的还是包装
        fun unwrap(v: Any?): Any? = if (v is org.mozilla.javascript.Wrapper) v.unwrap() else v
        return when (val v = unwrap(result)) {
            is JsElements -> v.elementList()
            is JsElement -> v.element?.let(::listOf)
            else -> (result as? NativeArray)?.takeIf { it.isNotEmpty() }?.map { item ->
                (unwrap(item) as? JsElement)?.element ?: return null
            }
        }
    }

    @Volatile
    private var compiledPrelude: org.mozilla.javascript.Script? = null

    /** 在 [target] 上装 JDK 替身（[JdkCompat.PRELUDE]）；替身脚本只编译一次 */
    private fun installJdkCompat(cx: Context, target: Scriptable) {
        target.put(JDK_KEY, target, Context.javaToJS(JdkCompat(), target))
        val prelude = compiledPrelude
            ?: cx.compileString(JdkCompat.PRELUDE, "jdk-compat.js", 1, null).also { compiledPrelude = it }
        prelude.exec(cx, target)
    }

    /**
     * 编译好的脚本，按原文认，最久没用的先淘汰；条数和原文总字数各有上限（编译结果的体积大致跟着原文走）。
     * 只在查表、入表时持锁，编译在锁外（见 [run]）。比任何一个上限都大的单段脚本照样交回、只是不留。
     */
    internal class CompiledScripts(private val maxEntries: Int, private val maxChars: Long) {
        private val map = LinkedHashMap<String, org.mozilla.javascript.Script>(64, 0.75f, true)
        private var chars = 0L

        @Synchronized
        fun get(source: String): org.mozilla.javascript.Script? = map[source]

        /** 记下 [fresh]；别的线程抢先编好了同一段就交回那一份 */
        @Synchronized
        fun put(source: String, fresh: org.mozilla.javascript.Script): org.mozilla.javascript.Script {
            map[source]?.let { return it }
            if (source.length > maxChars) return fresh
            map[source] = fresh
            chars += source.length
            val eldest = map.entries.iterator()
            while ((map.size > maxEntries || chars > maxChars) && eldest.hasNext()) {
                val e = eldest.next()
                if (e.key === source) break // 走到刚放进去的这条了（它在最末），前面的已经清完
                chars -= e.key.length
                eldest.remove()
            }
            return fresh
        }
    }

    /** 用 Rhino 内置的 JSON.stringify 序列化原生数组/对象；失败返回 null 交调用方兜底。 */
    private fun stringifyJson(cx: Context, scope: Scriptable, value: Any): String? =
        runCatching { NativeJSON.stringify(cx, scope, value, null, "") }
            .getOrNull()
            ?.let { if (it is String) it else Context.toString(it) }

    private companion object {
        val KEY_COUNT = Any()

        /** 替身装在哪个作用域上，那里就有这个名字（PRELUDE 从它取 JdkCompat） */
        const val JDK_KEY = "__inkwellJdk"

        /** 每线程留几份库的作用域：同时在用的通常就是正在抓的那一两个源 */
        const val LIB_SCOPES_PER_THREAD = 8

        /**
         * 只有桥对象所在的包对脚本可见，其余 Java 类一律拒绝。
         *
         * `initSafeStandardObjects()` 只是不注册顶层的 `Packages`/`java`/`getClass`，它**不拦**
         * 「从已在作用域里的对象反射出去」—— 而我们恰恰往作用域里塞了六个 Kotlin 桥对象，
         * Rhino 把它们包成 NativeJavaObject，公开方法全都可见，其中包括继承自 Object 的
         * `getClass()`。于是恶意书源只要一行就能越狱：
         *
         *     java.getClass().forName("java.lang.Runtime")...
         *
         * 拿到 Class 之后整个反射面就打开了：应用私有目录（Room 库、WebDAV 明文口令）能读，
         * 又有 INTERNET 权限能外发。书源是用户从网上导入的第三方内容，这就是不可信输入。
         *
         * 装上 ClassShutter 后，Rhino 在 JavaMembers.lookupClass 反射任何类之前都会问一次；
         * `java.lang.Class` 不在白名单里，`getClass()` 的返回值就包不出来，链条断在第一步。
         *
         * 白名单 = 桥所在的包 + 跨桥传递的值类型。值类型这一项不能省：Rhino 默认
         * `javaPrimitiveWrap = true`，桥方法返回的 String 也会先包成 NativeJavaObject
         * （随后挂上 JS String 原型，脚本才能 `.match()`），这一步同样要过 shutter ——
         * 不放行的话 `java.base64Encode(...)` 这类最普通的调用都会被自己挡死。
         *
         * 关键在于 `java.lang.Class` **不在**白名单里：`getClass()` 的返回值包不出来，
         * 反射链条断在第一步，放行 String/数字并不会把它接回去。
         */
        val BRIDGE_ONLY = ClassShutter { name ->
            name.startsWith(BRIDGE_PACKAGE) ||
                name.startsWith("[L$BRIDGE_PACKAGE") ||
                name in VALUE_TYPES
        }

        const val BRIDGE_PACKAGE = "com.radium.inkwell.core.source.js."

        /** 桥的入参/返回值里会出现的 JDK 值类型；都是终态数据，反射不出更多东西 */
        val VALUE_TYPES = setOf(
            "java.lang.String",
            "java.lang.Boolean",
            "java.lang.Character",
            "java.lang.Number",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            // getStringList / headers(name) 返回 String[]；strToBytes 返回 byte[]
            "[Ljava.lang.String;",
            "[B",
        )
    }
}
