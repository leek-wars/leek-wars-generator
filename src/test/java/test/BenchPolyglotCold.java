package test;

import static org.junit.Assume.assumeTrue;

import org.junit.Test;

import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;

/** Débit des IA polyglot en conditions de prod : code neuf à chaque combat, N tours par combat. */
public class BenchPolyglotCold extends FightTestBase {

	private Leek leek1;
	private final String lang = System.getenv().getOrDefault("BENCH_LANG", "python");

	@Override
	protected void createLeeks() {
		leek1 = new Leek(1, "Bench", 0, 300, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 1000, 50, 0, false, 0, 0, "", 0, "", "", "", 0);
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, defaultLeek(2, "Bench2"));
	}

	static final String PY_EMPTY = "def turn():\n    return 0\n";
	static final String JS_EMPTY = "function turn() { return 0; }";

	// Calcul « d'IA » : plusieurs fonctions, dicts, listes, BFS, tri, petites boucles — taille N
	static String py(int n) {
		return """
			def neighbours(c, w):
			    x, y = c %% w, c // w
			    out = []
			    if x > 0: out.append(c - 1)
			    if x < w - 1: out.append(c + 1)
			    if y > 0: out.append(c - w)
			    if y < w - 1: out.append(c + w)
			    return out
			def bfs(start, w, walls):
			    dist = {start: 0}
			    queue = [start]
			    i = 0
			    while i < len(queue):
			        c = queue[i]; i += 1
			        for nb in neighbours(c, w):
			            if nb not in dist and nb not in walls:
			                dist[nb] = dist[c] + 1
			                queue.append(nb)
			    return dist
			class Target:
			    def __init__(self, cell, life):
			        self.cell = cell
			        self.life = life
			    def score(self, dist):
			        return self.life / (1 + dist.get(self.cell, 99))
			def turn():
			    w = %d
			    walls = set(range(7, w * w, 13))
			    dist = bfs(0, w, walls)
			    targets = [Target((i * 37) %% (w * w), 100 + i) for i in range(50)]
			    targets.sort(key=lambda t: t.score(dist))
			    total = 0
			    for t in targets:
			        for k in range(20):
			            total += (t.life * k) %% 7
			    return total + len(dist)
			""".formatted(n);
	}

	static String js(int n) {
		return """
			function neighbours(c, w) {
			    const x = c %% w, y = Math.floor(c / w);
			    const out = [];
			    if (x > 0) out.push(c - 1);
			    if (x < w - 1) out.push(c + 1);
			    if (y > 0) out.push(c - w);
			    if (y < w - 1) out.push(c + w);
			    return out;
			}
			function bfs(start, w, walls) {
			    const dist = new Map(); dist.set(start, 0);
			    const queue = [start];
			    let i = 0;
			    while (i < queue.length) {
			        const c = queue[i++];
			        for (const nb of neighbours(c, w)) {
			            if (!dist.has(nb) && !walls.has(nb)) { dist.set(nb, dist.get(c) + 1); queue.push(nb); }
			        }
			    }
			    return dist;
			}
			class Target {
			    constructor(cell, life) { this.cell = cell; this.life = life; }
			    score(dist) { return this.life / (1 + (dist.has(this.cell) ? dist.get(this.cell) : 99)); }
			}
			function turn() {
			    const w = %d;
			    const walls = new Set(); for (let c = 7; c < w * w; c += 13) walls.add(c);
			    const dist = bfs(0, w, walls);
			    const targets = []; for (let i = 0; i < 50; i++) targets.push(new Target((i * 37) %% (w * w), 100 + i));
			    targets.sort((a, b) => a.score(dist) - b.score(dist));
			    let total = 0;
			    for (const t of targets) for (let k = 0; k < 20; k++) total += (t.life * k) %% 7;
			    return total + dist.size;
			}
			""".formatted(n);
	}

	@Test
	public void cold() throws Exception {
		assumeTrue("banc : COLD_BENCH=1", "1".equals(System.getenv("COLD_BENCH")));
		initFightOnly();
		int fights = Integer.parseInt(System.getenv().getOrDefault("BENCH_FIGHTS", "6"));
		int turns = Integer.parseInt(System.getenv().getOrDefault("BENCH_TURNS", "20"));
		boolean js = "js".equals(lang);
		String[] labels = { "vide", "calcul w=30", "calcul w=80" };
		String[] sources = js ? new String[] { JS_EMPTY, js(30), js(80) } : new String[] { PY_EMPTY, py(30), py(80) };
		try (PolyglotSandbox sb = new PolyglotSandbox(lang)) {
			for (int f = 0; f < fights; f++) {
				for (int s = 0; s < sources.length; s++) {
					// Code neuf (sel) : pas de partage d'AST/de code compilé avec les combats précédents
					String src = sources[s] + (js ? "\n// " : "\n# ") + System.nanoTime() + "\n";
					PolyglotEntityAI ai = new PolyglotEntityAI(lang, src, sb);
					ai.setEntity(leek1);
					ai.setLogs(new LeekLog(farmerLog, leek1));
					ai.setFight(fight);
					ai.setTurnWallClockLimitMs(120_000);
					long totalNs = 0, totalOps = 0;
					StringBuilder curve = new StringBuilder();
					for (int t = 0; t < turns; t++) {
						ai.resetCounter();
						long t0 = System.nanoTime();
						ai.runIA();
						long ns = System.nanoTime() - t0;
						long ops = ai.operations();
						totalNs += ns; totalOps += ops;
						if (t < 3 || (t + 1) % 10 == 0) curve.append(String.format(" t%d=%.1fms/%dk", t + 1, ns / 1e6, ops / 1000));
					}
					System.out.printf("[cold] %s combat %d %-12s : %.1f ms/tour, %.0f k ops/tour, %.1f Mops/s |%s%n",
						lang, f + 1, labels[s], totalNs / 1e6 / turns, totalOps / 1e3 / turns, totalOps * 1e3 / Math.max(1, totalNs), curve);
					ai.dispose();
				}
			}
		}
	}
}
