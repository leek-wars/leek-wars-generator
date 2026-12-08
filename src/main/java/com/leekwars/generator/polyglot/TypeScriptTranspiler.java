package com.leekwars.generator.polyglot;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;

import com.leekwars.generator.polyglot.PolyglotEntityAI.SyntaxProblem;

/**
 * Transpile le TypeScript en JavaScript via le compilateur officiel ({@code ts.transpileModule})
 * execute dans des contextes GraalVM js de CONFIANCE (c'est NOTRE code, pas celui du joueur).
 *
 * GraalVM n'a pas de moteur TypeScript : on efface les types au build, puis l'artefact JS repart
 * dans le pipeline polyglot sandboxe (memes gardes determinisme / DoS / bridge API). La transpilation
 * etant un transform pur source-&gt;source (pas d'acces FS ni hote), aucune nouvelle surface de securite.
 *
 * Le compilateur (~8.7 Mo, bundle gzip en resource) est charge dans chaque contexte du pool (~2 s a
 * froid) puis reutilise (~25 ms / transpilation). Plusieurs contextes ({@link #POOL_SIZE}) : un source
 * lent n'occupe que le sien. Le resultat est mis en cache par empreinte du source : une IA rejouee
 * combat apres combat n'est transpilee qu'une fois.
 */
public final class TypeScriptTranspiler {

	/** Resultat d'une transpilation : le JS emis, les diagnostics TS et les imports du source. */
	public static final class Result {
		public final String js;
		public final List<SyntaxProblem> diagnostics;
		/** Specificateurs des import/export from/import() litteraux du source, tels qu'ecrits. */
		public final List<String> imports;
		/** Echec qui tient aux conditions du moment (delai, contexte indisponible) : jamais mis en cache. */
		private final boolean failed;
		Result(String js, List<SyntaxProblem> diagnostics, List<String> imports, boolean failed) {
			this.js = js;
			this.diagnostics = diagnostics;
			this.imports = imports;
			this.failed = failed;
		}
		/** true si aucun diagnostic de syntaxe (l'IA peut etre executee). */
		public boolean ok() {
			return diagnostics.isEmpty();
		}
		/** Premier diagnostic, ou null. Pratique pour remonter UNE erreur a l'editeur (comme LeekScript). */
		public SyntaxProblem firstDiagnostic() {
			return diagnostics.isEmpty() ? null : diagnostics.get(0);
		}
		private long weight() {
			long w = js.length();
			for (String i : imports) w += i.length();
			return w;
		}
	}

	/** Contextes du compilateur : au plus un par transpilation en cours. */
	private static final int POOL_SIZE = Math.max(1, Integer.parseInt(System.getenv().getOrDefault("POLYGLOT_TS_CONTEXTS", "2")));
	private static final Semaphore SLOTS = new Semaphore(POOL_SIZE, true);
	private static final ConcurrentLinkedDeque<Context> IDLE = new ConcurrentLinkedDeque<>();
	/** Attente maximale d'un contexte libre : chaque transpilation est bornee a TRANSPILE_TIMEOUT_MS. */
	private static final long SLOT_WAIT_MS = 30_000;
	private static final SourceCache<Result> CACHE = new SourceCache<>(512, 16_000_000L, Result::weight);
	/**
	 * Engine (= isolate) du compilateur, cree une fois et jamais ferme, comme les ENGINES de
	 * {@link PolyglotSandbox} : jeter un contexte apres un echec ne recree pas l'isolate, dont la
	 * memoire native ne serait pas rendue. Plafonne, sinon l'isolate grossit sans borne.
	 */
	private static Engine tsEngine;
	private static final long MAX_ISOLATE_MEMORY = PolyglotSandbox.envMegabytes("POLYGLOT_TS_MAX_ISOLATE_MB", 1000);

	private TypeScriptTranspiler() {}

	/** Charge le compilateur TS dans un contexte du pool (idempotent). A appeler au boot (prechauffage). */
	public static void prewarm() {
		if (!IDLE.isEmpty() || !SLOTS.tryAcquire()) {
			return;
		}
		try {
			IDLE.push(newContext());
		} finally {
			SLOTS.release();
		}
	}

	private static synchronized Engine engine() {
		if (tsEngine == null) {
			tsEngine = Engine.newBuilder("js")
					.option("engine.MaxIsolateMemory", PolyglotSandbox.memoryOption(MAX_ISOLATE_MEMORY))
					.out(OutputStream.nullOutputStream())
					.err(OutputStream.nullOutputStream())
					.build();
		}
		return tsEngine;
	}

	private static Context newContext() {
		Context c = PolyglotSandbox.buildPastCollectedContextCleanup(Context.newBuilder("js")
				.engine(engine())
				.allowHostAccess(HostAccess.NONE)
				.allowIO(IOAccess.NONE)
				.out(OutputStream.nullOutputStream())
				.err(OutputStream.nullOutputStream())::build, "js");
		try {
			// Shim CommonJS minimal : le bundle UMD de TS s'expose via module.exports (fallback global ts).
			c.eval("js", "var module = { exports: {} }; var exports = module.exports;");
			c.eval("js", loadCompiler());
			c.eval("js", TRANSPILE_FN);
		} catch (RuntimeException e) {
			close(c);
			throw e;
		}
		return c;
	}

	/** Budget wall-clock d'une transpilation : borne le compilateur face a un source joueur pathologique. */
	private static final long TRANSPILE_TIMEOUT_MS = 5_000;

	/**
	 * Transpile un source TypeScript. {@code fileName} sert au nommage des diagnostics et de la sourcemap.
	 * Toujours renvoie un Result : des diagnostics non vides -&gt; {@link Result#ok()} false (IA invalide).
	 *
	 * Le source vient d'un JOUEUR (non fiable) : on borne la transpilation par un watchdog wall-clock
	 * (le contexte du compilateur n'a pas de statement limit, sinon le compilateur legitime serait coupe)
	 * et on JETTE le contexte en cas d'echec/timeout/crash ; le pool en reconstruit un au besoin. Un
	 * echec de ce genre n'est pas mis en cache : il peut tenir a la charge du moment.
	 */
	public static Result transpile(String source, String fileName) {
		String file = fileName != null ? fileName : "ai.ts";
		String key = SourceCache.key(file, source);
		Result cached = CACHE.get(key);
		if (cached != null) {
			return cached;
		}
		// Pool sature ou attente interrompue : une condition du serveur, pas un diagnostic du source
		try {
			if (!SLOTS.tryAcquire(SLOT_WAIT_MS, TimeUnit.MILLISECONDS)) {
				throw new IllegalStateException("TypeScript transpiler busy for " + SLOT_WAIT_MS + " ms");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("TypeScript transpilation interrupted", e);
		}
		try {
			Context ctx = IDLE.poll();
			if (ctx == null) {
				ctx = newContext();
			}
			boolean keep = false;
			try {
				Result r = transpileIn(ctx, source, file);
				keep = !r.failed;
				if (keep) {
					CACHE.put(key, r);
				}
				return r;
			} finally {
				if (keep) {
					IDLE.push(ctx);
				} else {
					close(ctx); // peut-etre annule : le pool en recreera un
				}
			}
		} finally {
			SLOTS.release();
		}
	}

	/** Vrai si ce source a deja ete transpile (et mis en cache) sous ce nom de fichier. Pour les tests. */
	public static boolean isCached(String source, String fileName) {
		return CACHE.get(SourceCache.key(fileName, source)) != null;
	}

	private static Result transpileIn(Context ctx, String source, String fileName) {
		ScheduledFuture<?> deadline = PolyglotSandbox.scheduleDeadline(
				() -> PolyglotSandbox.interruptAsync(ctx), TRANSPILE_TIMEOUT_MS);
		try {
			Value bindings = ctx.getBindings("js");
			bindings.putMember("__lwSrc", source);
			bindings.putMember("__lwFile", fileName);
			Value r = ctx.eval("js", "__lwTranspile(__lwSrc, __lwFile)");
			bindings.putMember("__lwSrc", null);

			String js = r.getMember("js").asString();

			List<SyntaxProblem> diagnostics = new ArrayList<>();
			Value diags = r.getMember("diagnostics");
			long n = diags.getArraySize();
			for (long i = 0; i < n; i++) {
				Value d = diags.getArrayElement(i);
				String message = d.getMember("message").asString();
				int start = d.getMember("start").asInt();
				int length = d.getMember("length").asInt();
				diagnostics.add(SyntaxProblem.atOffset(source, message, start, length));
			}
			List<String> imports = new ArrayList<>();
			Value importsV = r.getMember("imports");
			long m = importsV.getArraySize();
			for (long i = 0; i < m; i++) {
				imports.add(importsV.getArrayElement(i).asString());
			}
			return new Result(js, Collections.unmodifiableList(diagnostics), Collections.unmodifiableList(imports), false);
		} catch (PolyglotException | IllegalStateException e) {
			// Timeout (interruption du watchdog), OOM guest ou crash du compilateur sur un source pathologique
			boolean timeout = e instanceof PolyglotException p && (p.isInterrupted() || p.isCancelled() || p.isResourceExhausted());
			return failure(source, timeout ? "TypeScript transpilation timed out" : "TypeScript transpilation failed");
		} finally {
			deadline.cancel(false);
		}
	}

	private static Result failure(String source, String reason) {
		return new Result("", Collections.singletonList(SyntaxProblem.atOffset(source, reason, -1, 0)), List.of(), true);
	}

	private static void close(Context ctx) {
		try {
			ctx.close(true); // cancelIfExecuting : un contexte annule ne doit pas relancer a la fermeture
		} catch (Exception ignore) {
			// best effort
		}
	}

	/** Fonction de transpilation posee une fois sur le contexte (evite de reconstruire l'objet options a chaque appel). */
	private static final String TRANSPILE_FN =
		"globalThis.__ts = (typeof ts !== 'undefined') ? ts : module.exports;\n" +
		"globalThis.__lwTranspile = function(src, fileName) {\n" +
		"  var r = __ts.transpileModule(src, {\n" +
		"    fileName: fileName,\n" +
		"    reportDiagnostics: true,\n" +
		"    compilerOptions: {\n" +
		"      target: __ts.ScriptTarget.ES2021,\n" +
		"      module: __ts.ModuleKind.ESNext,\n" +          // import/export preserves -> multi-fichiers via FS
		"      sourceMap: true,\n" +          // sans usage, garde le JS emis identique (commentaire sourceMappingURL)
		"      inlineSourceMap: false,\n" +
		"      experimentalDecorators: true,\n" +
		"      removeComments: false\n" +
		"    }\n" +
		"  });\n" +
		"  var diags = (r.diagnostics || []).map(function(d) {\n" +
		"    return {\n" +
		"      message: __ts.flattenDiagnosticMessageText(d.messageText, '\\n'),\n" +
		"      start: (d.start == null ? -1 : d.start),\n" +
		"      length: (d.length == null ? 0 : d.length)\n" +
		"    };\n" +
		"  });\n" +
		"  var imports = __ts.preProcessFile(src, true, true).importedFiles.map(function(f) { return f.fileName; });\n" +
		"  return { js: r.outputText, diagnostics: diags, imports: imports };\n" +
		"};";

	private static String loadCompiler() {
		try (InputStream raw = TypeScriptTranspiler.class.getResourceAsStream("/typescript.js.gz")) {
			if (raw == null) {
				throw new IllegalStateException("resource /typescript.js.gz manquante (compilateur TS non bundle)");
			}
			try (GZIPInputStream gz = new GZIPInputStream(raw)) {
				return new String(gz.readAllBytes(), StandardCharsets.UTF_8);
			}
		} catch (Exception e) {
			throw new RuntimeException("chargement du compilateur TypeScript impossible", e);
		}
	}
}
