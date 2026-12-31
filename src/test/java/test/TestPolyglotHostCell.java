package test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;

import org.junit.Test;

import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;
import com.leekwars.generator.polyglot.StatementCounter;

import leekscript.common.Error;
import leekscript.runner.LeekRunException;

/**
 * Operations de l'hote transmises au compteur de l'isolate par une cellule native (image avec la
 * commande "cell") plutot que par une traversee de la frontiere a chaque appel de l'API de combat.
 *
 * <p>Chaque IA tourne avec la cellule puis sans (setHostCellEnabled). Le total lu par le guest est celui
 * de la traversee ; la limite tombe au plus CHECK_INTERVAL (1024) operations comptees plus tard, de facon
 * deterministe. Pas de pendant Python pour le point d'arret : son compte varie deja d'un passage a
 * l'autre de quelques centaines d'operations.
 */
public class TestPolyglotHostCell extends FightTestBase {

	private Leek leek1;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "Cell1");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, defaultLeek(2, "Cell2"));
	}

	/** Ce que coute un appel hote vu par le guest ('d'), puis appels faits avant la limite ('n'). */
	private static final String API = """
		function turn() {
			var a = System.operations; Fight.me.life; var b = System.operations;
			Registers.set('d', '' + (b - a));
			var n = 0;
			for (;;) { Fight.me.life; n++; Registers.set('n', '' + n); }
		}
		""";

	/**
	 * La console facture chez l'hote, puis du calcul pur jusqu'a la limite, sans autre appel : 'n' n'est
	 * relu qu'au tour suivant.
	 */
	private static final String CONSOLE = """
		var n = -1;
		function turn() {
			if (n >= 0) { Registers.set('n', '' + n); return 0; }
			n = 0;
			for (;;) { console.log('x'); for (var i = 0; i < 20; i++) {} n++; }
		}
		""";

	private PolyglotEntityAI build(PolyglotSandbox sb, String lang, String source) {
		PolyglotEntityAI ai = new PolyglotEntityAI(lang, source, sb);
		ai.setEntity(leek1);
		ai.setLogs(new LeekLog(farmerLog, leek1));
		ai.setFight(fight);
		leek1.setAI(ai); // le journal de combat (console.log) passe par l'IA du poireau
		return ai;
	}

	/** Un tour jusqu'a la limite (puis un autre si secondTurn) ; rend les registres 'd' et 'n'. */
	private String[] runToLimit(String source, boolean secondTurn, boolean cell) throws Exception {
		leek1.setRegister("d", "-");
		leek1.setRegister("n", "-");
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			PolyglotEntityAI ai = build(sb, "js", source);
			ai.setHostCellEnabled(cell);
			try {
				ai.runIA();
				fail("le tour aurait du s'arreter sur la limite d'operations");
			} catch (LeekRunException e) {
				assertEquals(Error.TOO_MUCH_OPERATIONS, e.getError());
			}
			assertEquals(cell, ai.hostCellAddress() != 0);
			if (secondTurn) {
				ai.resetCounter();
				ai.runIA();
			}
			return new String[] { leek1.getRegister("d"), leek1.getRegister("n") };
		}
	}

	/** Meme total vu par le guest ; arret au plus CHECK_INTERVAL operations comptees apres, jamais avant ; deterministe. */
	private void check(String source, boolean secondTurn) throws Exception {
		initFightOnly();
		String[] crossing = runToLimit(source, secondTurn, false);
		String[] cell = runToLimit(source, secondTurn, true);
		assertEquals("total lu par le guest", crossing[0], cell[0]);
		long n = Long.parseLong(crossing[1]), withCell = Long.parseLong(cell[1]);
		assertTrue("arret " + withCell + " contre " + n, withCell >= n && withCell <= n + StatementCounter.CHECK_INTERVAL);
		assertEquals("deterministe", cell[1], runToLimit(source, secondTurn, true)[1]);
	}

	@Test
	public void apiCallsStopWithinACheckInterval() throws Exception {
		check(API, false);
	}

	@Test
	public void consoleStopsWithinACheckInterval() throws Exception {
		check(CONSOLE, true);
	}

	/** Avec l'image epinglee, la cellule est branchee en JS comme en Python. */
	@Test
	public void cellIsAttached() throws Exception {
		initFightOnly();
		for (String lang : new String[] { "js", "python" }) {
			try (PolyglotSandbox sb = new PolyglotSandbox(lang)) {
				PolyglotEntityAI ai = build(sb, lang, "js".equals(lang) ? "function turn() { return 1; }" : "def turn():\n    return 1\n");
				ai.runIA();
				assertTrue(lang, ai.hostCellAddress() != 0);
			}
		}
	}

	/** System.operations se lit dans l'isolate (lecteur passe a l'override), pas par un appel de l'hote. */
	@Test
	public void operationsAreReadWithoutHostCalls() throws Exception {
		initFightOnly();
		for (String lang : new String[] { "js", "python" }) {
			try (PolyglotSandbox sb = new PolyglotSandbox(lang)) {
				PolyglotEntityAI ai = build(sb, lang, "js".equals(lang)
					? "function turn() { var s = 0; for (var i = 0; i < 1000; i++) { s += System.operations; } return s; }"
					: "def turn():\n    s = 0\n    for i in range(1000):\n        s += System.operations\n    return s\n");
				ai.runIA();
				var hostCalls = PolyglotEntityAI.class.getDeclaredField("hostCalls");
				hostCalls.setAccessible(true);
				assertTrue(lang + " : " + hostCalls.get(ai) + " appels hote", (long) hostCalls.get(ai) < 100);
			}
		}
	}

	/**
	 * Des rappels de weakref en Python : le premier appelle l'API du jeu, les autres comptent leurs passages.
	 * Les objets meurent pendant le tour, leurs rappels attendent la fin du tour. gc.collect() ne fait rien en
	 * combat : 100 Mo alloues par tour font passer le GC de l'isolate, dont la jeune
	 * generation tient environ 330 Mo.
	 */
	private static final String WEAKREFS = """
		import weakref, gc
		ran = [0]
		refused = ['-']
		class A: pass
		refs = []
		def cb(r):
		    ran[0] += 1
		def game(r):
		    try:
		        Fight.me.life
		        refused[0] = 'no'
		    except BaseException:
		        refused[0] = 'yes'
		def turn():
		    Registers.set('ran', str(ran[0]))
		    Registers.set('refused', refused[0])
		    for i in range(50):
		        a = A()
		        refs.append(weakref.ref(a, cb if i else game))
		        del a
		    junk = [bytearray(100000) for _ in range(1000)]
		""";

	/** Operations des tours d'un combat de 8 tours de WEAKREFS ; registres 'ran' et 'refused' a la fin. */
	private long[] weakrefTurns() throws Exception {
		leek1.setRegister("ran", "0");
		leek1.setRegister("refused", "-");
		long[] ops = new long[8];
		try (PolyglotSandbox sb = new PolyglotSandbox("python")) {
			PolyglotEntityAI ai = build(sb, "python", WEAKREFS);
			for (int t = 0; t < ops.length; t++) {
				ai.resetCounter();
				ai.runIA();
				ops[t] = ai.operations();
				Thread.sleep(50); // laisse au fil des rappels le temps de vider la file du GC
			}
		}
		return ops;
	}

	/** Rappels lances en fin de tour, hors du compte du joueur (tours reproductibles), sans l'API du jeu. */
	@Test
	public void weakrefCallbacksRunAfterTheTurn() throws Exception {
		initFightOnly();
		long[] first = weakrefTurns();
		assertTrue("rappels lances : " + leek1.getRegister("ran"), Long.parseLong(leek1.getRegister("ran")) > 0);
		assertEquals("API du jeu refusee", "yes", leek1.getRegister("refused"));
		// Le tour 1 importe weakref et gc : le chemin d'importlib depend encore de la vie de ses weakref (ecart accepte)
		long[] second = weakrefTurns();
		assertArrayEquals("operations des tours reproductibles", Arrays.copyOfRange(first, 1, first.length), Arrays.copyOfRange(second, 1, second.length));
	}

	/** La fin du combat (fermeture du sandbox) rend la cellule au pool. */
	@Test
	public void cellIsReleasedAtTheEndOfTheFight() throws Exception {
		initFightOnly();
		long address;
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			PolyglotEntityAI ai = build(sb, "js", "function turn() { return 1; }");
			ai.runIA();
			address = ai.hostCellAddress();
			assertFalse(pooled(address));
		}
		assertTrue(pooled(address));
	}

	/** Vrai si une cellule de cette adresse attend dans le pool de HostOperationsCell. */
	private static boolean pooled(long address) throws Exception {
		var free = Class.forName("com.leekwars.generator.polyglot.HostOperationsCell").getDeclaredField("FREE");
		free.setAccessible(true);
		for (Object segment : (Iterable<?>) free.get(null)) {
			if (((MemorySegment) segment).address() == address) {
				return true;
			}
		}
		return false;
	}
}
