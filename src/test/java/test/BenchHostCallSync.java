package test;

import static org.junit.Assume.assumeTrue;

import org.junit.Test;

import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;

/**
 * BANC : cout d'un appel de l'API de combat depuis une IA polyglot (100k {@code Fight.me.life}),
 * {@code HOST_CALL_BENCH=1 BENCH_LANG=js|python}, une langue par JVM (cf TestBenchLanguages) ; BENCH_NOCELL=1 sans la cellule.
 * Diagnostique, n'echoue jamais sur un chiffre.
 *
 * <p>Un appel comprend la remontee guest -&gt; hote puis la transmission des ops hote au compteur de
 * l'isolate ({@code PolyglotEntityAI.syncHostOperations}). En Python c'est une 2e traversee de la
 * frontiere (~2,4 us) ; en JS, une ecriture dans la cellule native (cf HostOperationsCell). Machine
 * calme, 03/12/2026 : JS 2,3 us -&gt; 1,0 us avec la cellule, Python ~8 us.
 */
public class BenchHostCallSync extends FightTestBase {

	private Leek leek1;

	@Override
	protected void createLeeks() {
		leek1 = new Leek(1, "Bench", 0, 300, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 1000, 50,
			0, false, 0, 0, "", 0, "", "", "", 0);
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, defaultLeek(2, "Bench2"));
	}

	@Test
	public void bench() throws Exception {
		assumeTrue("banc : HOST_CALL_BENCH=1", "1".equals(System.getenv("HOST_CALL_BENCH")));
		initFightOnly();
		String lang = System.getenv().getOrDefault("BENCH_LANG", "js");
		// BENCH_MIX=1 : dix fonctions differentes par tour de boucle (sites d'appel varies), 10 appels
		boolean mix = "1".equals(System.getenv("BENCH_MIX"));
		int n = mix ? 10_000 : 100_000;
		String fields = "m.life + m.maxLife + m.tp + m.mp + m.strength + m.agility + m.level + m.teamID + ";
		String src = "js".equals(lang)
			? "function turn() { var s = 0, m; for (var i = 0; i < " + n + "; i++) { "
				+ (mix ? "m = Fight.me; s += " + fields + "m.name.length;" : "s += Fight.me.life;") + " } return System.operations; }"
			: "def turn():\n    s = 0\n    for i in range(" + n + "):\n"
				+ (mix ? "        m = Fight.me\n        s += " + fields + "len(m.name)\n" : "        s += Fight.me.life\n")
				+ "    return System.operations\n";
		try (PolyglotSandbox sb = new PolyglotSandbox(lang)) {
			PolyglotEntityAI ai = new PolyglotEntityAI(lang, src, sb);
			ai.setEntity(leek1);
			ai.setLogs(new LeekLog(farmerLog, leek1));
			ai.setFight(fight);
			ai.setTurnWallClockLimitMs(120_000);
			ai.setHostCellEnabled(!"1".equals(System.getenv("BENCH_NOCELL"))); // BENCH_NOCELL=1 : une traversee par appel
			long best = Long.MAX_VALUE, ops = 0;
			for (int i = 0; i < 30; i++) {
				ai.resetCounter();
				long t0 = System.nanoTime();
				ops = ((Number) ai.runIA()).longValue();
				long t = System.nanoTime() - t0;
				if (i >= 10) best = Math.min(best, t);
			}
			int calls = mix ? 10 : 1; // Fight.me compris
			System.out.printf("BENCH %s ops=%d  best=%.1f ms  %.0f ns/appel%n", lang, ops, best / 1e6, (double) best / n / calls);
		}
	}
}
