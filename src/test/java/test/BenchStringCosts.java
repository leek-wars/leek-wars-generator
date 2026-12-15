package test;

import static org.junit.Assume.assumeTrue;

import org.junit.Test;

import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;

/**
 * BANC : cout REEL des operations sur les chaines selon leur longueur, en OPERATIONS, face au cout
 * facture par le compteur. Meme methode que {@link BenchBigIntCosts} : boucle AVEC l'operation moins
 * boucle de reference SANS, exprimee dans l'unite « temps moyen d'une operation » des boucles
 * arithmetiques de reference.
 *
 * <pre>STRING_BENCH=1 gradle --offline :test --tests "test.BenchStringCosts"</pre>
 */
public class BenchStringCosts extends FightTestBase {

	private static final int ROUNDS = 5;
	private static final int REPEATS = 5;

	private Leek leek1;

	@Override
	protected void createLeeks() {
		leek1 = new Leek(1, "Bench1", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 20000, 30, 0, false, 0, 0, "", 0, "", "", "", 0);
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, defaultLeek(2, "Bench2"));
	}

	private static final class Run {
		final EntityAI ai;
		long ops;
		Run(EntityAI ai) { this.ai = ai; }
		long nanos() throws Exception {
			long best = Long.MAX_VALUE;
			for (int k = 0; k < ROUNDS; k++) {
				ai.resetCounter();
				long t = System.nanoTime();
				ai.runIA();
				best = Math.min(best, System.nanoTime() - t);
			}
			return best;
		}
	}

	private Run compile(String body) throws Exception {
		AIFile file = new AIFile("bench_str_" + System.nanoTime(), body + "\nreturn s;",
			System.currentTimeMillis(), LeekScript.LATEST_VERSION, leek1.getId(), false);
		leek1.setAIFile(file);
		leek1.setLogs(new LeekLog(farmerLog, leek1));
		leek1.setFight(fight);
		EntityAI ai = EntityAI.build(generator, file, leek1);
		Run run = new Run(ai);
		try {
			ai.runIA();
		} catch (leekscript.runner.LeekRunException e) {
			throw new RuntimeException("1er run : " + e.getError() + " ops=" + ai.getOperations(), e);
		}
		run.ops = ai.getOperations();
		for (int k = 0; k < 3; k++) { ai.resetCounter(); ai.runIA(); }
		return run;
	}

	private static double median(double[] v) {
		double[] c = v.clone();
		java.util.Arrays.sort(c);
		return c[c.length / 2];
	}

	/** Chaine de n caracteres hors Latin-1 (comme une table encodee), un 'b' tous les 10 pour split/replace. */
	static String text(int n) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < n; i++) sb.append(i % 10 == 9 ? 'b' : (char) (0x1000 + (i * 37) % 4000));
		return sb.toString();
	}

	private static String setup(int len) {
		String s = text(len);
		StringBuilder a = new StringBuilder(), d = new StringBuilder();
		for (int i = 0; i < len; i++) { a.append((char) ('a' + i % 26)); d.append(i % 100 == 99 ? 'b' : 'a'); }
		return "var S = \"" + s + "\"\nvar A = \"" + a + "\"\nvar D = \"" + d + "\"\nvar T = S + \"\"\nvar t = \"\"\nvar s = 0\n";
	}

	private static String loop(int len, int n, String stmt) {
		return setup(len) + "for (var i = 0; i < " + n + "; i++) {\n\t" + stmt + "\n}";
	}

	/** [nom, instruction AVEC, instruction de REFERENCE] ; S et T de longueur L (T == S, autre objet). */
	private static String[][] cases(int len) {
		String lit = text(len);
		return new String[][] {
			{"literal", "t = \"" + lit + "\"", "t = \"x\""},
			{"codePointAt", "s += codePointAt(S, i % " + len + ")", "s += abs(i % " + len + ")"},
			{"charAt", "t = charAt(S, i % " + len + ")", "t = \"x\""},
			{"index", "t = S[i % " + len + "]", "t = \"x\""},
			{"length", "s += length(S)", "s += abs(i)"},
			{"concat", "t = S + \"x\"", "t = \"x\""},
			{"concat_int", "t = S + i", "t = \"x\""},
			{"eq", "s += (S == T ? 1 : 0)", "s += (i < 0 ? 1 : 0)"},
			{"substring", "t = substring(S, 1, " + Math.max(1, len / 2) + ")", "t = \"x\""},
			{"indexOf", "s += indexOf(S, \"zz\")", "s += abs(i)"},
			{"contains", "s += (contains(S, \"zz\") ? 1 : 0)", "s += (i < 0 ? 1 : 0)"},
			{"startsWith", "s += (startsWith(S, \"zz\") ? 1 : 0)", "s += (i < 0 ? 1 : 0)"},
			{"replace", "t = replace(S, \"b\", \"c\")", "t = \"x\""},
			{"split", "t = split(S, \"b\")", "t = \"x\""},
			{"toUpper", "t = toUpper(S)", "t = \"x\""},
			{"toUpper_ascii", "t = toUpper(A)", "t = \"x\""},
			{"toLower_ascii", "t = toLower(A)", "t = \"x\""},
			{"split_100", "t = split(D, \"b\")", "t = \"x\""},
			{"substring_a", "t = substring(A, 1, " + Math.max(1, len / 2) + ")", "t = \"x\""},
			{"trim", "t = trim(S)", "t = \"x\""},
			{"fromCodePoint", "t = fromCodePoint(4096 + i % " + len + ")", "t = \"x\""},
		};
	}

	@Test
	public void benchStringCosts() throws Exception {
		assumeTrue("STRING_BENCH=1 pour lancer le banc", "1".equals(System.getenv("STRING_BENCH")));
		initFightOnly();

		String[] refs = { "s += i", "s += (i % 7 == 3 ? 1 : 0)" };
		double nsPerOp = 0;
		for (String r : refs) {
			Run run = compile("var s = 0\nfor (var i = 0; i < 1000000; i++) {\n\t" + r + "\n}");
			double perOp = run.nanos() / (double) run.ops;
			System.out.printf("reference %-28s ops=%d  %.2f ns/op%n", r, run.ops, perOp);
			nsPerOp += perOp / refs.length;
		}
		String sizesEnv = System.getenv("STRING_BENCH_SIZES");
		String only = System.getenv("STRING_BENCH_ONLY");
		int[] sizes = sizesEnv == null ? new int[] { 8, 100, 1000, 10000 }
			: java.util.Arrays.stream(sizesEnv.split(",")).mapToInt(Integer::parseInt).toArray();
		System.out.printf("%n===== BANC CHAINES : unite %.2f ns/op =====%n", nsPerOp);
		System.out.printf("%-14s %7s %12s %12s %12s %8s%n", "operation", "long.", "ns/op", "mesure ops", "factures", "ratio");
		for (int len : sizes) {
			for (String[] c : cases(len)) {
				if (only != null && !("," + only + ",").contains("," + c[0] + ",")) continue;
				int n = (int) Math.max(2000, Math.min(500_000, 200_000_000L / len));
				try {
					Run with = compile(loop(len, n, c[1]));
					Run without = compile(loop(len, n, c[2]));
					double billed = (with.ops - without.ops) / (double) n;
					double[] samples = new double[REPEATS];
					for (int r = 0; r < REPEATS; r++) {
						samples[r] = (with.nanos() - without.nanos()) / (double) n;
					}
					double ns = Math.max(0.0, median(samples));
					double measured = ns / nsPerOp;
					System.out.printf("%-14s %7d %12.1f %12.1f %12.1f %8.1f%n", c[0], len, ns, measured, billed, measured / Math.max(billed, 0.01));
				} catch (Exception e) {
					System.out.printf("%-14s %7d ECHEC %s%n", c[0], len, e);
				}
			}
		}
	}
}
