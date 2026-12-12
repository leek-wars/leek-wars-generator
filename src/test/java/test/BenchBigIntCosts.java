package test;

import static org.junit.Assume.assumeTrue;

import org.junit.Test;

import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;

/**
 * BANC : cout REEL des operations sur big_integer selon leur taille, en OPERATIONS, face au cout
 * facture par le compteur. Meme methode que {@link BenchStdlibCosts} : boucle AVEC l'operation moins
 * boucle de reference SANS, exprimee dans l'unite « temps moyen d'une operation » des boucles
 * arithmetiques de reference.
 *
 * <pre>BIGINT_BENCH=1 gradle --offline :test --tests "test.BenchBigIntCosts"</pre>
 */
public class BenchBigIntCosts extends FightTestBase {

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
		AIFile file = new AIFile("bench_big_" + System.nanoTime(), body + "\nreturn s;",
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

	private static String setup(int bits) {
		// Mots de bits non nuls partout (masque plein moins une constante), b distinct de a
		return "big_integer a = (1L << " + bits + ") - 1234567L\nbig_integer b = (1L << " + bits + ") - 7654321L\nbig_integer x = a\nvar s = 0\n";
	}

	private static String loop(int bits, int n, String stmt) {
		return setup(bits) + "for (var i = 0; i < " + n + "; i++) {\n\t" + stmt + "\n}";
	}

	/** [nom, instruction AVEC, instruction de REFERENCE] ; x est un big_integer, s un entier. */
	private static final String[][] CASES = {
		{"and", "x = a & b", "x = b"},
		{"or", "x = a | b", "x = b"},
		{"xor", "x = a ^ b", "x = b"},
		{"not", "x = ~a", "x = b"},
		{"shl", "x = a << 7", "x = b"},
		{"shr", "x = a >> 7", "x = b"},
		{"add", "x = a + b", "x = b"},
		{"sub", "x = a - b", "x = b"},
		{"mul", "x = a * b", "x = b"},
		{"lt", "s += (a < b ? 1 : 0)", "s += (i < 0 ? 1 : 0)"},
		{"eq", "s += (a == b ? 1 : 0)", "s += (i < 0 ? 1 : 0)"},
		{"bitCount", "s += bitCount(a)", "s += i"},
		{"trailingZeros", "s += trailingZeros(a)", "s += i"},
		{"testBit", "s += (testBit(a, 33) ? 1 : 0)", "s += (i < 0 ? 1 : 0)"},
		{"setBit", "x = setBit(a, 2, (i & 1) == 0)", "x = b"},
	};

	@Test
	public void benchBigIntCosts() throws Exception {
		assumeTrue("BIGINT_BENCH=1 pour lancer le banc", "1".equals(System.getenv("BIGINT_BENCH")));
		initFightOnly();

		String[] refs = { "s += i", "s += (i % 7 == 3 ? 1 : 0)" };
		double nsPerOp = 0;
		for (String r : refs) {
			Run run = compile("var s = 0\nfor (var i = 0; i < 1000000; i++) {\n\t" + r + "\n}");
			double perOp = run.nanos() / (double) run.ops;
			System.out.printf("reference %-28s ops=%d  %.2f ns/op%n", r, run.ops, perOp);
			nsPerOp += perOp / refs.length;
		}
		String sizesEnv = System.getenv("BIGINT_BENCH_SIZES");
		String only = System.getenv("BIGINT_BENCH_ONLY");
		int[] sizes = sizesEnv == null ? new int[] { 64, 640, 4096, 65536 }
			: java.util.Arrays.stream(sizesEnv.split(",")).mapToInt(Integer::parseInt).toArray();
		System.out.printf("%n===== BANC BIG_INTEGER : unite %.2f ns/op =====%n", nsPerOp);
		System.out.printf("%-14s %7s %12s %12s %12s %8s%n", "operation", "bits", "ns/op", "mesure ops", "factures", "ratio");
		for (int bits : sizes) {
			for (String[] c : CASES) {
				if (only != null && !("," + only + ",").contains("," + c[0] + ",")) continue;
				// ~ meme travail total quelle que soit la taille
				int n = (int) Math.max(2000, Math.min(500_000, 300_000_000L / bits));
				if (c[0].equals("mul")) n = (int) Math.max(200, n / Math.max(1, bits / 640));
				try {
					Run with = compile(loop(bits, n, c[1]));
					Run without = compile(loop(bits, n, c[2]));
					double billed = (with.ops - without.ops) / (double) n;
					double[] samples = new double[REPEATS];
					for (int r = 0; r < REPEATS; r++) {
						samples[r] = (with.nanos() - without.nanos()) / (double) n;
					}
					double ns = Math.max(0.0, median(samples));
					double measured = ns / nsPerOp;
					System.out.printf("%-14s %7d %12.1f %12.1f %12.1f %8.1f%n", c[0], bits, ns, measured, billed, measured / Math.max(billed, 0.01));
				} catch (Exception e) {
					System.out.printf("%-14s %7d ECHEC %s%n", c[0], bits, e);
				}
			}
		}
	}
}
