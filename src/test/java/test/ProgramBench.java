package test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;

/**
 * Lanceur du banc de performance du dépôt leekscript (benchmark/, bench.py) pour les programmes JavaScript
 * et Python : chacun tourne comme l'IA d'un joueur, dans PolyglotEntityAI (bac à sable et isolate du jeu,
 * compteurs d'opérations actifs), sans plafond d'opérations ni de temps.
 *
 *   java -cp <classpath des tests> test.ProgramBench <programme.js|.py> [--runs N] [--json]
 *
 * Lancé depuis la racine du générateur (données du jeu). Même contrat que les lanceurs LSBench et JavaBench :
 * résultat de contrôle sur la sortie standard, une ligne de mesures sur la sortie d'erreur.
 *
 * Le lanceur propre au programme (à partir de « Lanceur du banc ») est retiré, et turn() appelle run() :
 * un tour de combat = un appel. Le premier tour d'un combat ne fait que charger le programme, pour que
 * les mesures ne comptent que run(). Le démarrage du contexte est mesuré à part (startup_ns).
 *
 * Le premier passage (sans --runs) et la mesure à chaud (--runs N, N > 1) sont pris dans deux processus.
 * - Premier passage (first_ns) : code neuf, comme une IA qu'on vient de modifier. Le programme reçoit un
 *   commentaire unique en fin de fichier, le moteur ne l'a donc jamais compilé ; c'est le premier appel de
 *   run() du combat. Un combat de chauffe, sur un autre code neuf, le précède : le moteur est déjà chargé,
 *   comme sur un serveur qui joue des combats.
 * - À chaud : même code, de combat en combat. Le moteur garde le code compilé d'une source identique :
 *   3 combats d'un appel, puis un combat de N appels, dont on garde la médiane des N - 1 derniers.
 */
public class ProgramBench extends FightTestBase {

	/** Combats d'un appel qui précèdent la mesure à chaud : le code d'une source partagée par plusieurs contextes n'est réutilisé qu'à partir du 3e. */
	private static final int WARMUP_FIGHTS = 3;
	/** Plafond d'opérations, de statements et de temps d'un tour : aucun, en pratique. */
	private static final long UNLIMITED = Long.MAX_VALUE / 4;

	private Leek leek;

	@Override
	protected void createLeeks() {
		// 2 000 cœurs (le plafond d'opérations est levé ensuite) et la RAM maximale d'une entité
		leek = new Leek(1, "Bench", 0, 300, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 2000, 1000, 0, false, 0, 0, "", 0, "", "", "", 0);
		fight.getState().addEntity(0, leek);
		fight.getState().addEntity(1, defaultLeek(2, "Bench2"));
	}

	/** Le programme sans son lanceur, avec turn() : à vide au premier tour (chargement), run() ensuite. */
	static String adapt(String language, String source) {
		boolean python = language.equals("python");
		int cut = source.indexOf(python ? "# Lanceur du banc" : "// Lanceur du banc");
		if (cut < 0) throw new IllegalArgumentException("marqueur « Lanceur du banc » introuvable");
		String body = source.substring(0, cut);
		if (python) {
			return body + "_bench_loaded = False\n\n\ndef turn():\n    global _bench_loaded\n    if not _bench_loaded:\n        _bench_loaded = True\n        return None\n    return run()\n";
		}
		return body + "let benchLoaded = false;\nfunction turn() {\n\tif (!benchLoaded) {\n\t\tbenchLoaded = true;\n\t\treturn null;\n\t}\n\treturn run();\n}\n";
	}

	/** Un combat : un contexte neuf (un sandbox par combat, moteur partagé), un tour de chargement puis `calls` appels de run(). */
	private Calls play(String language, String code, int calls) throws Exception {
		try (PolyglotSandbox sandbox = new PolyglotSandbox(UNLIMITED, language)) {
			PolyglotEntityAI ai = new PolyglotEntityAI(language, code, sandbox);
			ai.setEntity(leek);
			ai.setLogs(new LeekLog(farmerLog, leek));
			ai.setFight(fight);
			ai.setTurnWallClockLimitMs(3_600_000);
			ai.setUnexplainedFightBudgetNanos(UNLIMITED);
			Calls result = new Calls(calls);
			try {
				ai.resetCounter();
				ai.runIA();
				result.startup = ai.takeStartupNanos();
				// Posé à la création du contexte, au premier tour : levé ensuite
				ai.maxOperations = UNLIMITED;
				for (int c = 0; c < calls; c++) {
					ai.resetCounter();
					long t = System.nanoTime();
					Object value = ai.runIA();
					result.times[c] = System.nanoTime() - t - ai.takeStartupNanos();
					String s = String.valueOf(value);
					if (result.value == null) {
						result.value = s;
						result.operations = ai.operations();
					} else if (!result.value.equals(s)) {
						throw new IllegalStateException("résultat différent à l'appel " + c + " : " + s);
					}
				}
				return result;
			} finally {
				ai.dispose();
			}
		}
	}

	private static final class Calls {
		final long[] times;
		long startup;
		long operations;
		String value;

		Calls(int calls) {
			times = new long[calls];
		}
	}

	/** Code neuf : le programme avec un commentaire que le moteur n'a jamais vu. */
	private static String fresh(String language, String code) {
		return code + (language.equals("python") ? "# " : "// ") + "code neuf " + System.nanoTime() + "\n";
	}

	public static void main(String[] args) throws Exception {
		String file = null;
		int runs = 1;
		boolean json = false;
		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
				case "--runs" -> runs = Integer.parseInt(args[++i]);
				case "--json" -> json = true;
				default -> {
					if (args[i].startsWith("-") || file != null) usage("argument inconnu : " + args[i]);
					file = args[i];
				}
			}
		}
		if (runs < 1) usage("--runs : au moins 1");
		if (file == null) usage("programme manquant");
		String language = file.endsWith(".py") ? "python" : file.endsWith(".js") ? "js" : null;
		if (language == null) usage("programme .js ou .py attendu : " + file);
		String code = adapt(language, Files.readString(Path.of(file)));

		ProgramBench bench = new ProgramBench();
		bench.setUp();
		bench.initFightOnly();

		// Le premier passage et la mesure à chaud viennent de processus différents (bench.py) : chacun ne joue que ses combats
		Calls first = null;
		long[] warm;
		String result;
		if (runs == 1) {
			bench.play(language, fresh(language, code), 1);
			first = bench.play(language, fresh(language, code), 1);
			result = first.value;
			warm = first.times.clone();
		} else {
			result = bench.play(language, code, 1).value;
			for (int f = 1; f < WARMUP_FIGHTS; f++) {
				check(result, bench.play(language, code, 1));
			}
			Calls last = bench.play(language, code, runs);
			check(result, last);
			warm = Arrays.copyOfRange(last.times, 1, runs);
		}
		Arrays.sort(warm);
		System.out.println(result);
		long median = warm[warm.length / 2];
		long min = warm[0];
		// Mesures du premier passage (startup_ns, first_ns, operations) ou à chaud (--runs N)
		String measures = first != null
			? String.format("\"startup_ns\":%d,\"first_ns\":%d,\"operations\":%d", first.startup, first.times[0], first.operations)
			: String.format("\"warm_median_ns\":%d,\"warm_min_ns\":%d,\"runs\":%d", median, min, runs);
		if (json) {
			System.err.println("{" + measures + "}");
		} else if (first != null) {
			System.err.printf("démarrage du contexte %.1f ms | 1er appel (code neuf) %.1f ms, %,d opérations%n", first.startup / 1e6, first.times[0] / 1e6, first.operations);
		} else {
			System.err.printf("à chaud médiane %.1f ms (min %.1f, %d appels)%n", median / 1e6, min / 1e6, runs);
		}
		System.exit(0);
	}

	private static void check(String expected, Calls calls) {
		if (!expected.equals(calls.value)) throw new IllegalStateException("résultat différent d'un combat à l'autre : " + calls.value);
	}

	private static void usage(String message) {
		System.err.println(message);
		System.err.println("usage: ProgramBench programme.js|programme.py [--runs N] [--json]");
		System.exit(2);
	}
}
