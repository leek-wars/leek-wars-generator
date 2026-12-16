package test;

import static org.junit.Assume.assumeTrue;

import java.lang.reflect.Method;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.Test;

import com.leekwars.generator.polyglot.PolyglotSandbox;

/** Coût d'un tableau hôte rendu à JS selon sa taille : vue (ProxyArray) contre tableau JS construit en un appel. */
public class BenchJsArrays {

	static final String JS = "function mk() { return Array.from(arguments); }\n"
		+ "function iterProxy(n) { let t = 0; for (let i = 0; i < n; i++) { for (const x of proxy()) t += x; } return t; }\n"
		+ "function idxProxy(n) { let t = 0; for (let i = 0; i < n; i++) { const a = proxy(); for (let j = 0; j < a.length; j++) t += a[j]; } return t; }\n"
		+ "function mapProxy(n) { let t = 0; for (let i = 0; i < n; i++) { t += proxy().map(x => x).length; } return t; }\n"
		+ "function iterNative(n) { let t = 0; for (let i = 0; i < n; i++) { for (const x of native()) t += x; } return t; }\n";

	@Test
	public void arrays() throws Exception {
		assumeTrue("banc : FOREIGN_BENCH=1", "1".equals(System.getenv("FOREIGN_BENCH")));
		Method build = PolyglotSandbox.class.getDeclaredMethod("buildEngine", String.class, boolean.class, boolean.class);
		build.setAccessible(true);
		Method builderOf = PolyglotSandbox.class.getDeclaredMethod("contextBuilder", String.class, long.class, String.class);
		builderOf.setAccessible(true);
		Engine engine = (Engine) build.invoke(null, "js", false, false);
		for (int size : new int[] { 1, 10, 50 }) {
			Object[] elements = new Object[size];
			for (int i = 0; i < size; i++) elements[i] = i;
			Context.Builder b = (Context.Builder) builderOf.invoke(null, "js", 512_000_000L, String.valueOf(Long.MAX_VALUE / 2));
			try (Context ctx = b.engine(engine).build()) {
				Value bindings = ctx.getBindings("js");
				bindings.putMember("proxy", (ProxyExecutable) args -> ProxyArray.fromArray(elements));
				ctx.eval("js", JS);
				Value mk = bindings.getMember("mk");
				bindings.putMember("native", (ProxyExecutable) args -> mk.execute(elements));
				StringBuilder line = new StringBuilder(String.format("[js-arr] %2d éléments", size));
				for (String fn : new String[] { "iterProxy", "idxProxy", "mapProxy", "iterNative" }) {
					Value f = bindings.getMember(fn);
					int n = 20_000;
					for (int w = 0; w < 5; w++) f.execute(n / 5);
					long t0 = System.nanoTime();
					f.execute(n);
					line.append(String.format("  %s %.1f µs", fn, (System.nanoTime() - t0) / 1000.0 / n));
				}
				System.out.println(line);
			}
		}
		engine.close();
	}
}
