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
public class BenchPolyglotApi extends FightTestBase {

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
		new Case("boucle vide", "i", "i", "i"),
		new Case("life", "getLife(e)", "e.life", "e.life"),
		new Case("cell", "getCell(e)", "e.cell", "e.cell"),
		new Case("cellDistance", "getCellDistance(c1, c2)", "Field.cellDistance(c1, c2)", "Field.cellDistance(c1, c2)"),
		new Case("nearestEnemy", "getNearestEnemy()", "Fight.getNearestEnemy()", "Fight.getNearestEnemy()"),
		new Case("enemies", "getEnemies()", "Fight.getEnemies()", "Fight.getEnemies()"),
		new Case("weapons", "getWeapons(e)", "e.weapons", "e.weapons"),
		new Case("lineOfSight", "lineOfSight(c1, c2)", "Field.lineOfSight(c1, c2)", "Field.lineOfSight(c1, c2)"),
		new Case("pathLength", "getPathLength(c1, c2)", "Field.pathLength(c1, c2)", "Field.pathLength(c1, c2)")
	);

	static String ls(String expr, int n) {
		return "var e = getNearestEnemy(); var c1 = getCell(); var c2 = getCell(e); var t = 0;\n"
			+ "for (var i = 0; i < " + n + "; i++) { var x = " + expr + "; t++; }\n";
	}

	static String js(String expr, int n) {
		return "function turn() { const e = Fight.getNearestEnemy(); const c1 = Fight.me.cell; const c2 = e.cell; let t = 0;\n"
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
	public void api() throws Exception {
		assumeTrue("banc : API_BENCH=1", "1".equals(System.getenv("API_BENCH")));
		int n = Integer.parseInt(System.getenv().getOrDefault("BENCH_CALLS", "2000"));
		String[] langs = { "ls", "js", "py" };
		long[][] empty = new long[3][];
		System.out.printf("[api] %d appels par tour ; par appel, boucle vide retirée : µs | ops | Mops/s%n", n);
		System.out.printf("[api] %-14s %24s %24s %24s%n", "", "LeekScript", "JavaScript", "Python");
		for (var c : CASES) {
			StringBuilder line = new StringBuilder(String.format("[api] %-14s", c.name()));
			for (int l = 0; l < 3; l++) {
				String expr = l == 0 ? c.ls() : l == 1 ? c.js() : c.py();
				String code = l == 0 ? ls(expr, n) : l == 1 ? js(expr, n) : py(expr, n);
				long[] r = measure(langs[l], code);
				if (empty[l] == null) empty[l] = r;
				double us = (r[0] - (c == CASES.get(0) ? 0 : empty[l][0])) / 1000.0 / n;
				double ops = (r[1] - (c == CASES.get(0) ? 0 : empty[l][1])) / (double) n;
				line.append(String.format(" %8.3f µs %6.1f ops %6.1f", us, ops, us <= 0 ? 0 : ops / us));
			}
			System.out.println(line);
		}
	}
}
