package test;

import static org.junit.Assume.assumeTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.test.LocalTrophyManager;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;

/**
 * Coût réel d'un appel à l'API du jeu en LeekScript, JavaScript et Python : un vrai combat par
 * fonction et par langage, N appels par tour, mesurés comme en prod (StatisticsManager.addTimes),
 * hors 1er tour (compilation, contexte). Le coût d'une boucle vide est retiré.
 */
public class BenchJsNatives extends FightTestBase {

	private Leek leek1, leek2;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "Bench");
		leek2 = defaultLeek(2, "Cible");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
	}

	/** Une fonction : expression LeekScript, puis JS, puis Python (variables e, c1, c2 posées). */
	record Case(String name, String ls, String js, String py) {}

	static final List<Case> CASES = List.of(
		new Case("boucle vide", null, "i", null),
		new Case("new Map(M) 600", null, "new Map(M)", null),
		new Case("new Set(S) 600", null, "new Set(S)", null),
		new Case("[...A] 600", null, "[...A]", null),
		new Case("[...S] 600", null, "[...S]", null),
		new Case("[...M.keys()] 600", null, "[...M.keys()]", null),
		new Case("Array.from(A) 600", null, "Array.from(A)", null),
		new Case("Array.from(S) 600", null, "Array.from(S)", null),
		new Case("A.slice() 600", null, "A.slice()", null),
		new Case("A.concat(A) 1200", null, "A.concat(A)", null),
		new Case("Object.entries(O) 150", null, "Object.entries(O)", null),
		new Case("{...O} 150", null, "({...O})", null),
		new Case("Object.assign 150", null, "Object.assign({}, O)", null),
		new Case("f(...A) 600", null, "Math.max(...A)", null),
		new Case("new Map(P) 300", null, "new Map(P)", null)
	);

	static String ls(String expr, int n) {
		return "var e = getNearestEnemy(); var c1 = getCell(); var c2 = getCell(e); var t = 0;\n"
			+ "for (var i = 0; i < " + n + "; i++) { var x = " + expr + "; t++; }\n";
	}

	static String js(String expr, int n) {
		return "const M = new Map(); const S = new Set(); const A = []; const O = {}; const P = []; for (let k = 0; k < 600; k++) { M.set(k, k); S.add(k); A.push(k); } for (let k = 0; k < 150; k++) O['k' + k] = k; for (let k = 0; k < 300; k++) P.push([k, -k]); const M2 = new Map();\nfunction turn() { const e = Fight.getNearestEnemy(); const c1 = Fight.me.cell; const c2 = e.cell; let t = 0;\n"
			+ "for (let i = 0; i < " + n + "; i++) { const x = " + expr + "; t++; } return t; }\n";
	}

	static String py(String expr, int n) {
		return "def turn():\n    e = Fight.getNearestEnemy()\n    c1 = Fight.me.cell\n    c2 = e.cell\n    t = 0\n"
			+ "    for i in range(" + n + "):\n        x = " + expr + "\n        t += 1\n    return t\n";
	}

	/** [ns, ops] cumulés des tours 2+ de leek1 */
	private long[] measure(String lang, String code) throws Exception {
		setUp();
		var turns = new ArrayList<long[]>();
		fight.setStatisticsManager(new LocalTrophyManager() {
			@Override
			public void addTimes(Entity entity, long time, long operations, long startup) {
				if (entity.getFId() == leek1.getFId()) turns.add(new long[] { time, operations });
				super.addTimes(entity, time, operations, startup);
			}
		});
		String ext = switch (lang) { case "js" -> ".js"; case "py" -> ".py"; default -> null; };
		AIFile file = ext == null ? newAIFile(code, leek1.getId())
			: new AIFile("bench_" + System.nanoTime() + ext, code, System.currentTimeMillis(), LeekScript.LATEST_VERSION, leek1.getId(), false);
		attachAI(leek1, file);
		attachAI(leek2, "var x = 0;");
		runFight();
		long ns = 0, ops = 0;
		for (int i = 1; i < turns.size(); i++) {
			ns += turns.get(i)[0];
			ops += turns.get(i)[1];
		}
		int measured = Math.max(1, turns.size() - 1);
		return new long[] { ns / measured, ops / measured };
	}

	@Test
	public void natives() throws Exception {
		assumeTrue("banc : API_BENCH=1", "1".equals(System.getenv("API_BENCH")));
		int n = Integer.parseInt(System.getenv().getOrDefault("BENCH_CALLS", "200"));
		long[] empty = null;
		System.out.printf("[nat] %d par tour ; par appel, boucle vide retirée%n", n);
		for (var c : CASES) {
			long[] r = measure("js", js(c.js(), n));
			if (empty == null) empty = r;
			double us = (r[0] - (c == CASES.get(0) ? 0 : empty[0])) / 1000.0 / n;
			double ops = (r[1] - (c == CASES.get(0) ? 0 : empty[1])) / (double) n;
			System.out.printf("[nat] %-24s %9.2f µs %9.1f ops  %7.2f µs pour 1000 ops facturées%n", c.name(), us, ops, ops <= 0 ? 0 : us * 1000 / ops);
		}
	}
}
