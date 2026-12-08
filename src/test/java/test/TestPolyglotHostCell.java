package test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.foreign.MemorySegment;

import org.junit.Test;

import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;

import leekscript.common.Error;
import leekscript.runner.LeekRunException;

/**
 * Operations de l'hote transmises au compteur de l'isolate par une cellule native (image avec la
 * commande "attach", IA JS) plutot que par une traversee de la frontiere a chaque appel de l'API de
 * combat. Python garde la traversee.
 *
 * <p>Le total lu par le guest et le point ou il atteint sa limite sont ceux de la traversee : chaque IA
 * tourne avec la cellule puis sans (setHostCellEnabled). Pas de pendant Python : son compte varie
 * deja d'un passage a l'autre de quelques centaines d'operations.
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
	private String runToLimit(String source, boolean secondTurn, boolean cell) throws Exception {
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
			return "d=" + leek1.getRegister("d") + " n=" + leek1.getRegister("n");
		}
	}

	private void check(String source, boolean secondTurn) throws Exception {
		initFightOnly();
		String withCell = runToLimit(source, secondTurn, true);
		assertNotEquals("n=-", withCell.substring(withCell.indexOf("n=")));
		assertEquals(runToLimit(source, secondTurn, false), withCell);
	}

	@Test
	public void apiCallsStopAtTheSamePoint() throws Exception {
		check(API, false);
	}

	@Test
	public void consoleStopsAtTheSamePoint() throws Exception {
		check(CONSOLE, true);
	}

	/** Avec l'image epinglee, la cellule est branchee en JS, pas en Python. */
	@Test
	public void cellIsAttached() throws Exception {
		initFightOnly();
		for (String lang : new String[] { "js", "python" }) {
			try (PolyglotSandbox sb = new PolyglotSandbox(lang)) {
				PolyglotEntityAI ai = build(sb, lang, "js".equals(lang) ? "function turn() { return 1; }" : "def turn():\n    return 1\n");
				ai.runIA();
				assertEquals(lang, "js".equals(lang), ai.hostCellAddress() != 0);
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
