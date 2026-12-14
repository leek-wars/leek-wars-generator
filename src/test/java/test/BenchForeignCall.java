package test;

import static org.junit.Assume.assumeTrue;

import java.lang.reflect.Method;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.Test;

import com.leekwars.generator.polyglot.PolyglotSandbox;

/** Coût brut d'un appel invité → hôte (fonction hôte vide) à travers l'isolate, par langage. */
public class BenchForeignCall {

	static final String PY = "def run(n):\n    f = noop\n    for i in range(n):\n        f(i)\n"
		+ "def loop(n):\n    t = 0\n    for i in range(n):\n        t += i\n    return t\n"
		+ "def ident(x): return x\n"
		+ "def run0(n):\n    f = noop\n    for i in range(n):\n        f()\n"
		+ "def member(n):\n    o = box\n    for i in range(n):\n        o.m(i)\n"
		+ "def gil(n):\n    import polyglot\n    polyglot.__set_gil_locked_during_foreign_calls__(True)\n    f = noop\n    for i in range(n):\n        f(i)\n    polyglot.__set_gil_locked_during_foreign_calls__(False)\n"
		+ "def calls(n):\n    t = 0\n    for i in range(n):\n        t += ident(i)\n    return t\n";
	static final String JS = "function run(n) { const f = noop; for (let i = 0; i < n; i++) f(i); }\n"
		+ "function loop(n) { let t = 0; for (let i = 0; i < n; i++) t += i; return t; }\n"
		+ "function ident(x) { return x; }\n"
		+ "function run0(n) { const f = noop; for (let i = 0; i < n; i++) f(); }\n"
		+ "function member(n) { const o = box; for (let i = 0; i < n; i++) o.m(i); }\n"
		+ "function gil(n) { run(n); }\n"
		+ "function calls(n) { let t = 0; for (let i = 0; i < n; i++) t += ident(i); return t; }\n";

	@Test
	public void foreign() throws Exception {
		assumeTrue("banc : FOREIGN_BENCH=1", "1".equals(System.getenv("FOREIGN_BENCH")));
		int n = 200_000;
		Method build = PolyglotSandbox.class.getDeclaredMethod("buildEngine", String.class, boolean.class, boolean.class);
		build.setAccessible(true);
		Method builderOf = PolyglotSandbox.class.getDeclaredMethod("contextBuilder", String.class, long.class, String.class);
		builderOf.setAccessible(true);
		for (String lang : new String[] { "js", "python" }) {
			for (boolean counter : new boolean[] { false }) {
				Engine engine = (Engine) build.invoke(null, lang, false, counter);
				Context.Builder b = (Context.Builder) builderOf.invoke(null, lang, 512_000_000L, String.valueOf(Long.MAX_VALUE / 2));
				try (Context ctx = b.engine(engine).build()) {
					ctx.getBindings(lang).putMember("noop", (ProxyExecutable) args -> null);
					ctx.getBindings(lang).putMember("box", org.graalvm.polyglot.proxy.ProxyObject.fromMap(new java.util.HashMap<>(java.util.Map.of("m", (ProxyExecutable) args -> null))));
					ctx.eval(lang, "python".equals(lang) ? PY : JS);
					Value bindings = ctx.getBindings(lang);
					StringBuilder line = new StringBuilder(String.format("[foreign] %-6s compteur=%-5s", lang, counter));
					for (String fn : new String[] { "loop", "calls", "run", "run0", "member", "gil" }) {
						Value f = bindings.getMember(fn);
						for (int w = 0; w < 5; w++) f.execute(n / 5);
						long t0 = System.nanoTime();
						f.execute(n);
						double ns = (System.nanoTime() - t0) / (double) n;
						line.append(String.format("  %s %.1f ns", fn, ns));
					}
					System.out.println(line);
				}
				engine.close();
			}
		}
	}
}
