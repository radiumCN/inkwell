package inkwell.smoke;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.mozilla.javascript.ClassShutter;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.FunctionObject;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

/** Only this harness is dexed. All Rhino classes and all three Kotlin bridges must come from the tested APK. */
public final class RhinoSmoke extends ContextFactory {
    private static final String BRIDGE = "com.radium.inkwell.core.source.js.";
    private static final Set<String> VALUES = new HashSet<>(Arrays.asList(
        "java.lang.String","java.lang.Boolean","java.lang.Character","java.lang.Number",
        "java.lang.Byte","java.lang.Short","java.lang.Integer","java.lang.Long","java.lang.Float",
        "java.lang.Double","[Ljava.lang.String;","[B"));
    private static final class Limit extends Error {}
    private boolean counting;
    private int passed;

    @Override protected void observeInstructionCount(Context cx, int count) {
        if (counting) throw new Limit();
    }

    private void pass(String name) {
        passed++;
        System.out.println("PASS " + name);
    }

    private void expect(Context cx, Scriptable scope, String name, String source, String expected) {
        Object value = cx.compileString(source, name + ".js", 1, null).exec(cx, scope);
        String actual = Context.toString(value);
        if (!expected.equals(actual)) throw new AssertionError(name + " expected " + expected + ", got " + actual);
        pass(name);
    }

    private static void bridge(Scriptable scope, String name, String simple, Class<?>[] types, Object... args)
        throws Exception {
        Object obj = Class.forName(BRIDGE + simple).getConstructor(types).newInstance(args);
        scope.put(name, scope, Context.javaToJS(obj, scope));
    }

    public static String echo(String value) { return "fn:" + value; }

    @SuppressWarnings("deprecation")
    private void run() throws Exception {
        Context cx = enterContext();
        try {
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInstructionObserverThreshold(100000);
            cx.setClassShutter(new ClassShutter() {
                @Override public boolean visibleToScripts(String name) {
                    return name.startsWith(BRIDGE) || name.startsWith("[L" + BRIDGE) || VALUES.contains(name);
                }
            });
            Scriptable proto = cx.initSafeStandardObjects(null, true);
            Scriptable scope = cx.newObject(proto);
            scope.setPrototype(proto);
            scope.setParentScope(null);
            expect(cx, scope, "es6-json",
                "JSON.stringify(JSON.parse('[1,2,3]').map(x => x * x))", "[1,4,9]");
            expect(cx, scope, "regexp",
                "'第42章 书名'.replace(/^第([0-9]+)章\\s+(.+)$/, '$2:$1')", "书名:42");
            expect(cx, scope, "typed-array",
                "var bytes = new Uint8Array([255, 258, 3]); new DataView(bytes.buffer).getUint16(1, true)", "770");
            expect(cx, scope, "catch-js-error",
                "try { throw new TypeError('rule'); } catch (e) { e.name + ':' + e.message; }", "TypeError:rule");
            try {
                cx.evaluateString(scope, "throw new Error('outside')", "outside.js", 1, null);
                throw new AssertionError("uncaught JS error did not propagate");
            } catch (RhinoException expected) {
                if (!expected.details().contains("outside")) throw expected;
                pass("uncaught-js-error");
            }
            try {
                cx.compileString("var broken = ;", "invalid.js", 1, null);
                throw new AssertionError("invalid script accepted");
            } catch (RhinoException expected) {
                pass("syntax-error");
            }
            Script loop = cx.compileString("for (var n = 0; n < 1000000; n++) {}", "loop.js", 1, null);
            try {
                counting = true;
                loop.exec(cx, scope);
                throw new AssertionError("instruction observer did not run");
            } catch (Limit expected) {
                pass("instruction-budget");
            } finally {
                counting = false;
            }

            bridge(scope, "cache", "JsCache", new Class<?>[0]);
            bridge(scope, "book", "BookBridge", new Class<?>[0]);
            bridge(scope, "request", "JsRequest", new Class<?>[]{String.class}, "https://example.invalid/ch/17");
            expect(cx, scope, "bridge-overloads",
                "cache.put('x', 'a'); cache.put('y', 'b', 60); String(cache.get('x')) + String(cache.get('y'))", "ab");
            expect(cx, scope, "bridge-fields",
                "book.name = '墨水'; book.putVariable('x',book.name); String(book.getVariable('x')) + ':' + book.type", "墨水:8");
            expect(cx, scope, "bridge-return",
                "String(request.url()).match(/ch\\/([0-9]+)/)[1]", "17");
            FunctionObject function = new FunctionObject("echo",
                RhinoSmoke.class.getMethod("echo", String.class), scope);
            scope.put("echo", scope, function);
            expect(cx, scope, "function-object", "echo('bridge')", "fn:bridge");
            Script reuse = cx.compileString("book.name + ':' + cache.get('x')", "cache.js", 1, null);
            for (int i = 0; i < 3; ++i) {
                if (!"墨水:a".equals(Context.toString(reuse.exec(cx, scope)))) throw new AssertionError("replay");
            }
            pass("compiled-replay");
            System.out.println("RHINO_SMOKE_OK checks=" + passed);
        } finally {
            Context.exit();
        }
    }

    public static void main(String[] args) {
        try {
            new RhinoSmoke().run();
        } catch (Throwable error) {
            System.err.println("RHINO_SMOKE_FAILED");
            error.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
