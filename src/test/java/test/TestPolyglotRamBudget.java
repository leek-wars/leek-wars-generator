package test;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import com.leekwars.generator.Generator;
import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotSandbox;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;
import leekscript.common.Error;
import leekscript.runner.LeekRunException;

/**
 * RAM des IA JS/TS et Python : la meme que celle de LeekScript, telle que l'annonce System.maxRAM
 * (cf PolyglotEntityAI.BYTES_PER_RAM_UNIT), avec un plancher pour les entites sans RAM et un plafond
 * a la part d'isolate d'un contexte.
 */
public class TestPolyglotRamBudget extends FightTestBase {

	/** System.maxRAM par extension de fichier ("" = LeekScript). */
	private static final Map<String, String> MAX_RAM = Map.of(
		"", "return getMaxRAM()",
		".ts", "function turn(): number { return System.maxRAM; }",
		".js", "function turn() { return System.maxRAM; }",
		".py", "def turn():\n    return System.maxRAM\n");

	private Leek leek;

	@Override
	protected void createLeeks() {
		leek = defaultLeek(1, "Ram");
		fight.getState().addEntity(0, leek);
		fight.getState().addEntity(1, defaultLeek(2, "Dummy"));
	}

	@After
	public void closeContexts() {
		fight.closePolyglotSandbox();
	}

	private EntityAI ai(int ram, String extension, String code) {
		leek.setRAM(ram);
		AIFile file = new AIFile("ram_" + System.nanoTime() + extension, code, System.currentTimeMillis(), LeekScript.LATEST_VERSION, leek.getId(), false);
		attachAI(leek, file);
		return EntityAI.build(generator, file, leek);
	}

	private long maxRAM(int ram, String extension) throws Exception {
		return ((Number) ai(ram, extension, MAX_RAM.get(extension)).runIA()).longValue();
	}

	@Test
	public void maxRamIsTheSameInEveryLanguage() throws Exception {
		initFightOnly();
		long ls = maxRAM(6, "");
		Assert.assertEquals(6L * EntityAI.RAM_UNITS_PER_POINT * EntityAI.BYTES_PER_RAM_UNIT, ls);
		Assume.assumeTrue("isolate reduit par l'environnement : la part d'isolate borne avant la RAM 6",
			PolyglotSandbox.maxContextHeap("js") >= ls && PolyglotSandbox.maxContextHeap("python") >= ls);
		Assert.assertEquals(ls, maxRAM(6, ".ts"));
		Assert.assertEquals(ls, maxRAM(6, ".js"));
		Assert.assertEquals(ls, maxRAM(6, ".py"));
	}

	@Test
	public void maxRamShowsTheFloorAndTheIsolateShare() throws Exception {
		initFightOnly();
		long share = PolyglotSandbox.maxContextHeap("js");
		// Entite sans RAM (scenario local) : le plancher qui laisse monter le runtime.
		Assert.assertEquals(Math.min(64_000_000L, share), maxRAM(0, ".js"));
		// RAM 50 : 800 Mo en LeekScript, borne a la part d'isolate d'un contexte.
		Assert.assertEquals(Math.min(EntityAI.MAX_RAM_POINTS * EntityAI.RAM_UNITS_PER_POINT * EntityAI.BYTES_PER_RAM_UNIT, share), maxRAM(50, ".js"));
	}

	/**
	 * System.usedRAM suit le tas que retient le guest : l'IA remplit un tableau au premier tour, le lache
	 * des qu'elle voit usedRAM monter, et usedRAM redescend. Elle calcule un peu a chaque tour : le repos
	 * entre deux mesures se compte en temps de calcul de l'IA.
	 */
	@Test
	public void usedRamFollowsTheGuestHeap() throws Exception {
		assumeImageMeasuresHeap();
		initFightOnly();
		leek.setCores(100);
		assertUsedRamFollows(".ts", 2_000_000, """
			let a: number[] = [];
			let empty = -1, released = false, s = 0;
			function turn(): number {
			  for (let i = 0; i < 3_000_000; i++) s += i;
			  const used = System.usedRAM;
			  if (empty < 0) { empty = used; for (let i = 0; i < 2_000_000; i++) a.push(i); }
			  else if (!released && used - empty > 8_000_000) { released = true; a = []; }
			  return used;
			}
			""");
		assertUsedRamFollows(".py", 1_000_000, """
			a = []
			empty, released, s = -1, False, 0
			def turn():
			    global a, empty, released, s
			    for i in range(300_000):
			        s += i
			    used = System.usedRAM
			    if empty < 0:
			        empty = used
			        for i in range(1_000_000):
			            a.append(i)
			    elif not released and used - empty > 4_000_000:
			        released = True
			        a = []
			    return used
			""");
	}

	private static void assumeImageMeasuresHeap() {
		Assume.assumeTrue("image isolate sans mesure du tas guest (avant v25.1.3-combined-6)", imageMeasuresHeap());
	}

	/** Les deux langages viennent de la meme image : sonder le JS suffit. */
	private static boolean imageMeasuresHeap() {
		try (PolyglotSandbox sandbox = new PolyglotSandbox("js")) {
			return PolyglotSandbox.heapSizeBinding(sandbox.createContext("js")) != null;
		}
	}

	private void assertUsedRamFollows(String extension, int numbers, String code) throws Exception {
		EntityAI ai = ai(6, extension, code);
		long empty = turn(ai), peak = empty, last = empty;
		for (int t = 0; t < 300 && !(peak - empty > numbers * 4L && last < peak - numbers * 2L); t++) {
			last = turn(ai);
			peak = Math.max(peak, last);
		}
		String ram = extension + " : usedRAM " + empty + " -> " + peak + " -> " + last;
		Assert.assertTrue(ram + ", " + numbers + " entiers retenus", peak - empty > numbers * 4L);
		Assert.assertTrue(ram + ", tableau lache", last < peak - numbers * 2L);
		Assert.assertTrue(ram + ", sous maxRAM", peak < ai.getMaxRAM() * 8);
	}

	private static long turn(EntityAI ai) throws Exception {
		ai.resetCounter();
		return ((Number) ai.runIA()).longValue();
	}

	/** RAM 6 : LeekScript y tient 48 M entiers, une IA TypeScript doit en tenir au moins 10 M. */
	@Test
	public void lowRamTypeScriptHoldsTenMillionNumbers() throws Exception {
		initFightOnly();
		leek.setCores(100); // seule la RAM doit limiter
		EntityAI ai = ai(6, ".ts", "const a: number[] = [];\nfunction turn(): number {\n  for (let i = 0; i < 2_000_000; i++) a.push(i);\n  return a.length;\n}\n");
		long length = 0;
		for (int turn = 0; turn < 5; turn++) {
			ai.resetCounter();
			length = ((Number) ai.runIA()).longValue();
		}
		Assert.assertEquals(10_000_000L, length);
	}

	/**
	 * Tours laisses a la coupure ci-dessous : la mesure du retenu dure de 1 a 6 s, une IA rapide joue plus de 60 tours
	 * pendant ce temps. Au-dela, la limite de RAM ne coupe plus.
	 */
	private static final int CUT_TURNS = 200;

	/**
	 * Une Map ou un dict de petits objets qui grossit tour apres tour est coupe a son cap RAM, avec l'erreur d'un
	 * depassement : la mesure du retenu de sandbox.MaxHeapMemory, faite sur un autre thread pendant que l'IA alloue,
	 * n'aboutissait pas sous le GC de l'isolate, et l'IA remplissait l'isolate partage par les combats du worker.
	 */
	@Test
	public void smallObjectsMapIsCutAtTheCap() throws Exception {
		assumeImageMeasuresHeap();
		initFightOnly();
		leek.setCores(100);
		assertCutAtTheCap(6, ".js", "const m = new Map(); let n = 0;\nfunction turn() {\n  for (let i = 0; i < 100_000; i++, n++) m.set(n, {a: n, b: n + 1});\n  return m.size;\n}\n", CUT_TURNS);
		assertCutAtTheCap(6, ".py", PY_POINT + "d = {}\nn = 0\ndef turn():\n    global n\n    for i in range(100_000):\n        d[n] = P(n)\n        n += 1\n    return len(d)\n", CUT_TURNS);
	}

	/** Classe Python des entrees des tests de Map ci-dessus et ci-dessous. */
	private static final String PY_POINT = "class P:\n    def __init__(self, a):\n        self.a = a\n        self.b = a + 1\n";
	/** Une Map ou un dict remplis en un seul tour, au-dela de tout cap. */
	private static final String JS_MAP_IN_ONE_TURN = "const m = new Map();\nfunction turn() {\n  for (let n = 0; n < 20_000_000; n++) m.set(n, {a: n, b: n + 1});\n  return m.size;\n}\n";
	private static final String PY_DICT_IN_ONE_TURN = PY_POINT + "d = {}\ndef turn():\n    for n in range(20_000_000):\n        d[n] = P(n)\n    return len(d)\n";

	/**
	 * La meme, en un seul tour : la coupure vient en cours de tour, pas au debut du suivant. La mesure du retenu,
	 * affamee par le GC, suspend l'IA par tranches jusqu'a conclure.
	 */
	@Test
	public void smallObjectsMapIsCutDuringTheTurn() throws Exception {
		assumeImageMeasuresHeap();
		initFightOnly();
		leek.setCores(100);
		assertCutAtTheCap(6, ".js", JS_MAP_IN_ONE_TURN, 1);
		assertCutAtTheCap(6, ".py", PY_DICT_IN_ONE_TURN, 1);
	}

	/**
	 * De meme au cap de 320 Mo (RAM 20), en un tour de 5 s au plus : ~4 s en JS, ~3 s en Python. Sur une machine
	 * chargee, la mesure du retenu peut finir apres l'echeance du tour : l'IA est alors coupee par la limite de
	 * temps (TOO_MUCH_OPERATIONS), comme sans la mesure. Les deux coupures sont acceptees.
	 */
	@Test
	public void smallObjectsMapIsCutDuringTheTurnAtALargerCap() throws Exception {
		assumeImageMeasuresHeap();
		Assume.assumeTrue("isolate reduit par l'environnement", PolyglotSandbox.maxContextHeap("js") >= 320_000_000L && PolyglotSandbox.maxContextHeap("python") >= 320_000_000L);
		initFightOnly();
		leek.setCores(1000); // le budget d'operations ne coupe pas avant la RAM
		assertCutAtTheCap(20, ".js", JS_MAP_IN_ONE_TURN, 1, Error.TOO_MUCH_OPERATIONS);
		assertCutAtTheCap(20, ".py", PY_DICT_IN_ONE_TURN, 1, Error.TOO_MUCH_OPERATIONS);
	}

	/**
	 * Une IA qui garde 60 % de son cap de 96 Mo dans une Map ou un dict, et alloue a chaque tour des temporaires et de
	 * nouvelles valeurs pour ses entrees ({@code temporaries} fois).
	 */
	private static String jsMapUnderTheCap(String temporaries) {
		return "const m = new Map(); for (let n = 0; n < 220_000; n++) m.set(n, {a: n, b: n + 1});\n"
			+ "function turn() {\n  let s = 0;\n  for (let i = 0; i < " + temporaries + "; i++) { const o = {a: i, b: [i, i]}; s += o.b.length; m.set(i % 220_000, {a: i, b: s}); }\n  return m.size;\n}\n";
	}

	private static String pyDictUnderTheCap(String temporaries) {
		return PY_POINT + "d = {}\nfor n in range(290_000):\n    d[n] = P(n)\n"
			+ "def turn():\n    s = 0\n    for i in range(" + temporaries + "):\n        o = [i, i]\n        s += len(o)\n        d[i % 290_000] = P(i)\n    return len(d)\n";
	}

	/**
	 * Tours courts, a cote d'une IA qui a rempli l'isolate : le GC qu'elle lui impose ralentit tous ses contextes,
	 * d'autant plus qu'ils allouent, et le watchdog ne reporte l'echeance que d'une part de la limite du tour.
	 */
	private static final String LIGHT_JS_TEMPORARIES = "500_000";
	private static final String LIGHT_PY_TEMPORARIES = "300_000";

	/** Elle n'est ni coupee ni neutralisee : la mesure du retenu ne la suspend que si son propre tas grandit. */
	@Test
	public void mapUnderTheCapIsNotCut() throws Exception {
		assumeImageMeasuresHeap();
		initFightOnly();
		leek.setCores(1000);
		assertNotCut(".js", jsMapUnderTheCap("3_000_000"), 220_000);
		assertNotCut(".py", pyDictUnderTheCap("1_000_000"), 290_000);
	}

	/**
	 * La meme IA, juste apres une IA coupee a son cap de 320 Mo dans le meme isolate : l'isolate garde les dechets
	 * de la premiere, et la mesure du retenu de la seconde ne regarde que ce qu'elle alloue et retient.
	 */
	@Test
	public void mapUnderTheCapIsNotCutAfterAFilledIsolate() throws Exception {
		assumeImageMeasuresHeap();
		Assume.assumeTrue("isolate reduit par l'environnement", PolyglotSandbox.maxContextHeap("js") >= 320_000_000L && PolyglotSandbox.maxContextHeap("python") >= 320_000_000L);
		initFightOnly();
		leek.setCores(1000);
		fillTheIsolate(".js", JS_MAP_IN_ONE_TURN);
		assertNotCut(".js", jsMapUnderTheCap(LIGHT_JS_TEMPORARIES), 220_000);
		fillTheIsolate(".py", PY_DICT_IN_ONE_TURN);
		assertNotCut(".py", pyDictUnderTheCap(LIGHT_PY_TEMPORARIES), 290_000);
	}

	/** Un tour d'une IA qui remplit son cap de 320 Mo, coupee (cf smallObjectsMapIsCutDuringTheTurnAtALargerCap). */
	private void fillTheIsolate(String extension, String code) throws Exception {
		EntityAI ai = ai(20, extension, code);
		ai.resetCounter();
		try {
			ai.runIA();
			Assert.fail(extension + " : Map remplie sans coupure");
		} catch (LeekRunException e) {
			// coupee : l'isolate garde ses dechets
		}
	}

	/**
	 * Comme deux combats d'un worker : une IA qui remplit une Map ou un dict jusqu'a son cap, coupee puis remplacee,
	 * tourne sur un autre thread du meme isolate pendant que l'IA sous son cap joue ses tours. Celle-ci n'est jamais
	 * suspendue pour la premiere au point d'atteindre le watchdog.
	 */
	@Test
	public void mapUnderTheCapIsNotCutBesideAFillingAI() throws Exception {
		assumeImageMeasuresHeap();
		initFightOnly();
		leek.setCores(1000);
		assertNotCutBesideFiller(".js", jsMapUnderTheCap(LIGHT_JS_TEMPORARIES), 220_000, JS_MAP_IN_ONE_TURN);
		assertNotCutBesideFiller(".py", pyDictUnderTheCap(LIGHT_PY_TEMPORARIES), 290_000, PY_DICT_IN_ONE_TURN);
	}

	private void assertNotCutBesideFiller(String extension, String code, long size, String fillerCode) throws Exception {
		FillerFight filler = new FillerFight(extension, fillerCode);
		filler.start();
		try {
			filler.awaitFilling();
			assertNotCut(extension, code, size);
		} finally {
			filler.stop();
		}
		Assert.assertTrue(extension + " : l'IA qui remplit n'a jamais ete coupee", filler.cuts > 0);
		Assert.assertNull(extension + " : IA qui remplit", filler.failure);
	}

	/** Un second combat, sur son thread, dont l'IA remplit une Map ou un dict jusqu'a son cap de 96 Mo, encore et encore. */
	private static final class FillerFight {
		private final Generator generator = new Generator();
		private final Fight fight = new Fight(generator);
		private final Leek leek = defaultLeek(1, "Filler");
		private final String extension;
		private final String code;
		private final Thread thread;
		private final CountDownLatch filling = new CountDownLatch(1);
		private volatile boolean stopped;
		private volatile int cuts;
		private volatile Throwable failure;

		FillerFight(String extension, String code) throws Exception {
			this.extension = extension;
			this.code = code;
			fight.getState().addEntity(0, leek);
			fight.getState().addEntity(1, defaultLeek(2, "Dummy"));
			fight.initFight();
			leek.setRAM(6);
			leek.setCores(1000);
			thread = new Thread(this::run, "filler" + extension);
		}

		void start() {
			thread.start();
		}

		private void run() {
			try {
				while (!stopped) {
					AIFile file = new AIFile("filler_" + System.nanoTime() + extension, code, System.currentTimeMillis(), LeekScript.LATEST_VERSION, leek.getId(), false);
					leek.setAIFile(file);
					leek.setLogs(new LeekLog(new FarmerLog(fight, 0), leek));
					leek.setFight(fight);
					leek.setBirthTurn(1);
					EntityAI ai = EntityAI.build(generator, file, leek);
					ai.resetCounter();
					filling.countDown();
					try {
						ai.runIA();
					} catch (LeekRunException e) {
						cuts++; // coupee a son cap (ou par le watchdog, a sa place) : une nouvelle IA la remplace
					}
				}
			} catch (Throwable e) {
				failure = e;
			} finally {
				filling.countDown();
				fight.closePolyglotSandbox();
			}
		}

		void awaitFilling() throws InterruptedException {
			filling.await();
			Thread.sleep(500); // la Map grossit deja quand l'autre IA commence
		}

		void stop() throws InterruptedException {
			stopped = true;
			thread.join(30_000);
			Assert.assertFalse("l'IA qui remplit tourne encore", thread.isAlive());
		}
	}

	/**
	 * GC de l'isolate pendant un tour au-dela duquel une coupure au temps ne dit rien de la mesure de la RAM : le
	 * watchdog ne reporte l'echeance que de la moitie de la limite du tour (5 s) pour le GC, et les operations
	 * comptent aussi le temps ecoule. Sur un runner de CI partage, le GC d'une IA qui remplit l'isolate y suffit.
	 */
	private static final long INCONCLUSIVE_TURN_GC_MS = 2_500;

	private void assertNotCut(String extension, String code, long size) throws Exception {
		EntityAI ai = ai(6, extension, code); // cap de 96 Mo
		String language = extension.equals(".py") ? "python" : "js";
		for (int turn = 0; turn < 6; turn++) {
			ai.resetCounter();
			long gc = PolyglotSandbox.isolateGcNanos(language);
			long start = System.nanoTime();
			Object result;
			LeekRunException cut = null;
			try {
				result = ai.runIA();
			} catch (LeekRunException e) {
				result = null;
				cut = e;
			}
			long gcMs = (PolyglotSandbox.isolateGcNanos(language) - gc) / 1_000_000;
			String time = extension + " tour " + turn + " : " + (System.nanoTime() - start) / 1_000_000 + " ms, GC de l'isolate " + gcMs + " ms";
			if (cut != null) {
				// Dans la sortie du test : le rapport de Gradle en CI ne montre pas le message de l'assertion
				System.out.println("[ram-under] " + time + ", coupe : " + cut.getError());
				Assume.assumeFalse(time + " : coupe au temps sous le GC de l'isolate, machine trop chargee pour conclure",
					cut.getError() == Error.TOO_MUCH_OPERATIONS && gcMs >= INCONCLUSIVE_TURN_GC_MS);
				throw new AssertionError(time + ", coupe : " + cut.getError(), cut);
			}
			System.out.println("[ram-under] " + time);
			Assert.assertEquals(extension + " tour " + turn, size, ((Number) result).longValue());
		}
	}

	/** `alsoAccepted` : une autre coupure acceptee que OUT_OF_MEMORY (la limite de temps du tour, sous charge). */
	private void assertCutAtTheCap(int ram, String extension, String code, int turns, Error... alsoAccepted) throws Exception {
		EntityAI ai = ai(ram, extension, code); // RAM 6 : cap de 96 Mo, ~400 000 entrees
		long size = 0;
		for (int turn = 0; turn < turns; turn++) {
			ai.resetCounter();
			long start = System.nanoTime();
			try {
				size = ((Number) ai.runIA()).longValue();
			} catch (LeekRunException e) {
				System.out.println("[ram-cut] " + extension + " RAM " + ram + " tour " + turn + " apres " + (System.nanoTime() - start) / 1_000_000 + " ms : " + e.getError());
				if (!Arrays.asList(alsoAccepted).contains(e.getError())) {
					Assert.assertEquals(extension + " apres " + size + " entrees", Error.OUT_OF_MEMORY, e.getError());
				}
				return;
			}
		}
		Assert.fail(extension + " : " + size + " entrees retenues sans depasser le cap de " + ai.getMaxRAM() * 8 / 1_000_000 + " Mo");
	}
}
