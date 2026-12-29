package test;

import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;
import com.leekwars.generator.state.State;

import leekscript.common.Error;

/**
 * L'ordre de jeu (getTurnOrder, getNextPlayers), la fin de tour (endTurn), l'abandon (surrender), la
 * portée d'une case à une autre (verifyWeaponRange, verifyChipRange) et les trophées (hasTrophy).
 */
public class TestTurnFunctions extends FightTestBase {

	private static final int PISTOL = com.leekwars.generator.FightConstants.WEAPON_PISTOL.getIntValue();
	private static final int SPARK = com.leekwars.generator.FightConstants.CHIP_SPARK.getIntValue();

	private Leek a, b, c;

	@Override
	protected void createLeeks() {
		a = defaultLeek(1, "A");
		b = defaultLeek(2, "B");
		c = defaultLeek(3, "C");
		fight.getState().addEntity(0, a);
		fight.getState().addEntity(1, b);
		fight.getState().addEntity(0, c);
	}

	private void run(int version, String code) throws Exception {
		attachAI(a, version, code);
		attachAI(b, version, "");
		attachAI(c, version, "");
		runFight();
	}

	// ---------- Ordre de jeu ----------

	/** Le voisin suivant, un par un : la référence des deux fonctions. */
	private static final String CHECK_ORDER = "var expected = [] var e = getNextPlayer()"
		+ " while (e != getEntity()) { push(expected, e) e = getNextPlayer(e) }"
		+ " if (getTurn() == 1) { setRegister('next', '' + getNextPlayers()) setRegister('expected', '' + expected)"
		+ " setRegister('order', '' + getTurnOrder()) setRegister('mine', '' + getEntityTurnOrder()) setRegister('me', '' + getEntity()) }";

	@Test
	public void turnOrderInEveryVersion() throws Exception {
		for (int version = 1; version <= 4; version++) {
			setUp();
			run(version, CHECK_ORDER);
			Assert.assertEquals("v" + version, a.getRegister("expected"), a.getRegister("next"));
			var order = a.getRegister("order").replaceAll("[\\[\\] ]", "").split(",");
			Assert.assertEquals("v" + version, 3, order.length);
			// getEntityTurnOrder compte à partir de 1
			Assert.assertEquals("v" + version, a.getRegister("me"), order[Integer.parseInt(a.getRegister("mine")) - 1]);
		}
	}

	@Test
	public void theDeadLeaveTheOrder() throws Exception {
		initFightOnly();
		c.removeLife(c.getLife(), 0, b, com.leekwars.generator.attack.DamageType.DIRECT, null, null);
		attachAI(a, "return [count(getTurnOrder()), count(getNextPlayers()), inArray(getTurnOrder(), " + c.getFId() + ")];");
		Assert.assertEquals("[2, 1, false]", evaluate());
	}

	private String evaluate() throws Exception {
		var ai = com.leekwars.generator.fight.entity.EntityAI.build(generator, (leekscript.compiler.AIFile) a.getAIFile(), a);
		ai.setFight(fight);
		return ai.export(ai.runIA());
	}

	// ---------- Fin de tour ----------

	@Test
	public void endTurnStopsWithoutAnError() throws Exception {
		for (int version = 1; version <= 4; version++) {
			setUp();
			run(version, "function f() { endTurn(); setRegister('after', 'f'); }"
				+ " setRegister('turns', '' + getTurn()); if (getTurn() < 5) f(); else setRegister('fifth', 'yes'); setRegister('end', '' + getTurn());");
			Assert.assertNull("v" + version, a.getRegister("after"));
			Assert.assertEquals("v" + version + farmerLog.toJSON(), "yes", a.getRegister("fifth"));
			Assert.assertEquals("v" + version, a.getRegister("turns"), a.getRegister("end"));
			Assert.assertTrue("v" + version + " " + systemLogs(), systemLogs().isEmpty());
			Assert.assertEquals("v" + version, 0, countActions(com.leekwars.generator.action.Action.AI_ERROR, a));
		}
	}

	/** Dans une fonction passée à une fonction du langage : l'arrêt la traverse. */
	@Test
	public void endTurnFromACallback() throws Exception {
		run(4, "arrayMap([1, 2, 3], x -> { setRegister('seen', '' + x); if (x == 2) endTurn(); return x }); setRegister('after', 'yes');");
		Assert.assertEquals("2", a.getRegister("seen"));
		Assert.assertNull(a.getRegister("after"));
		Assert.assertTrue("" + systemLogs(), systemLogs().isEmpty());
	}

	// ---------- Abandon ----------

	@Test
	public void surrenderEndsATestFight() throws Exception {
		fight.getState().setContext(Fight.CONTEXT_TEST);
		run(4, "if (getTurn() == 3) { surrender(); setRegister('after', 'yes'); } setRegister('last', '' + getTurn());");
		Assert.assertNull(a.getRegister("after"));
		Assert.assertEquals("2", a.getRegister("last"));
		Assert.assertEquals(1, fight.getWinner());
		Assert.assertEquals(3, fight.getState().getOrder().getTurn());
		Assert.assertTrue("" + systemLogs(), systemLogs().isEmpty());
	}

	@Test
	public void surrenderDoesNothingElsewhere() throws Exception {
		fight.getState().setContext(Fight.CONTEXT_GARDEN);
		run(4, "if (getTurn() == 3) { surrender(); setRegister('after', 'yes'); } setRegister('last', '' + getTurn());");
		Assert.assertEquals("yes", a.getRegister("after"));
		Assert.assertEquals("" + State.MAX_TURNS, a.getRegister("last"));
		Assert.assertTrue(systemLogs().contains(FarmerLog.SURRENDER_OUTSIDE_TEST));
	}

	// ---------- Portée ----------

	/** De ma case, la réponse est celle de canUseWeaponOnCell quand rien ne gêne la vue. */
	@Test
	public void rangeFromAnyCell() throws Exception {
		initFightOnly();
		attachAI(a, "var bad = 0 var seen = 0 var me = getCell()"
			+ " for (var cell = 0; cell < 613; cell++) { for (var from in [me, 306, 0]) {"
			+ "   var d = getCellDistance(from, cell)"
			+ "   var line = getCellX(from) == getCellX(cell) || getCellY(from) == getCellY(cell)"
			+ "   var pistol = d >= getWeaponMinRange(WEAPON_PISTOL) && d <= getWeaponMaxRange(WEAPON_PISTOL)"
			+ "   var laser = d >= getWeaponMinRange(WEAPON_LASER) && d <= getWeaponMaxRange(WEAPON_LASER) && line"
			+ "   var spark = d >= getChipMinRange(CHIP_SPARK) && d <= getChipMaxRange(CHIP_SPARK)"
			+ "   if (pistol || laser || spark) seen++"
			+ "   if (verifyWeaponRange(WEAPON_PISTOL, from, cell) != pistol) bad++"
			+ "   if (verifyWeaponRange(WEAPON_LASER, from, cell) != laser) bad++"
			+ "   if (verifyChipRange(CHIP_SPARK, from, cell) != spark) bad++"
			+ " } }"
			+ " return [bad, seen > 0, verifyWeaponRange(WEAPON_PISTOL, -1, 5), verifyWeaponRange(-1, 5, 5), verifyChipRange(CHIP_SPARK, 5, 9999), verifyChipRange(-1, 5, 5)];");
		Assert.assertEquals("[0, true, false, false, false, false]", evaluate());
	}

	// ---------- Trophées ----------

	private void giveTrophy(String code) {
		fight.getState().setTrophies(a.getFarmer(), Set.of(code));
	}

	@Test
	public void trophiesOfTheFarmer() throws Exception {
		initFightOnly();
		giveTrophy("fighter");
		attachAI(a, "return [hasTrophy('fighter'), hasTrophy('champion'), hasTrophy('')];");
		Assert.assertEquals("[true, false, false]", evaluate());
	}

	// ---------- Noms ----------

	/** Une IA écrite avant ces fonctions garde ses propres fonctions, variables et globales de même nom. */
	@Test
	public void playerNamesComeFirst() throws Exception {
		for (int version = 1; version <= 4; version++) {
			for (var name : new String[] { "endTurn", "surrender", "getTurnOrder", "getNextPlayers", "hasTrophy", "verifyWeaponRange", "verifyChipRange" }) {
				setUp();
				run(version, "function " + name + "() { return 'mine' } setRegister('f', " + name + "());");
				Assert.assertEquals("v" + version + " " + name, "mine", a.getRegister("f"));
				setUp();
				run(version, "global " + name + " = 'g'; function f() { return " + name + " } setRegister('g', f()); if (true) { var x = " + name + "; setRegister('l', x) }");
				Assert.assertEquals("v" + version + " " + name, "g", a.getRegister("g"));
				setUp();
				run(version, "var " + name + " = 'v'; setRegister('v', " + name + ");");
				Assert.assertEquals("v" + version + " " + name, "v", a.getRegister("v"));
			}
		}
	}

	// ---------- JavaScript et Python ----------

	private PolyglotEntityAI polyglot(PolyglotSandbox sb, String language, String source) {
		var ai = new PolyglotEntityAI(language, source, sb);
		ai.setEntity(a);
		ai.setLogs(new LeekLog(farmerLog, a));
		ai.setFight(fight);
		return ai;
	}

	@Test
	public void objectApi() throws Exception {
		initFightOnly();
		giveTrophy("fighter");
		try (var sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, polyglot(sb, "js",
				"var o = Fight.getTurnOrder(), n = Fight.getNextPlayers();"
				+ " o.length === 3 && n.length === 2 && n[0].id === Fight.getNextPlayer().id"
				+ " && Weapon.get(" + PISTOL + ").verifyRange(306, 306 + 18) === true && Chip.get(" + SPARK + ").verifyRange(0, 612) === false"
				+ " && Fight.hasTrophy('fighter') && !Fight.hasTrophy('champion');").runIA());
			Assert.assertEquals(Boolean.TRUE, polyglot(sb, "python",
				"o = Fight.getTurnOrder()\nn = Fight.getNextPlayers()\n"
				+ "len(o) == 3 and len(n) == 2 and n[0].id == Fight.getNextPlayer().id"
				+ " and Weapon.get(" + PISTOL + ").verifyRange(306, 306 + 18) and not Chip.get(" + SPARK + ").verifyRange(0, 612)"
				+ " and Fight.hasTrophy('fighter') and not Fight.hasTrophy('champion')").runIA());
		}
	}

	@Test
	public void endTurnInJavaScriptAndPython() throws Exception {
		initFightOnly();
		try (var sb = new PolyglotSandbox("js", "python")) {
			for (var language : new String[] { "js", "python" }) {
				var ai = polyglot(sb, language, language.equals("js")
					? "Registers.set('js', 'before'); Fight.endTurn(); Registers.set('js', 'after');"
					: "Registers.set('python', 'before')\nFight.endTurn()\nRegisters.set('python', 'after')");
				try {
					ai.runIA();
					Assert.fail("le tour doit s'arrêter");
				} catch (leekscript.runner.LeekRunException e) {
					Assert.assertEquals(language + java.util.Arrays.toString(e.getParameters()), Error.ENTITY_DIED, e.getError());
				}
				Assert.assertEquals("before", a.getRegister(language));
			}
		}
	}

	/** L'exception d'endTurn() s'attrape, mais plus aucune fonction du jeu ne répond ensuite. */
	@Test
	public void endTurnCannotBeCaught() throws Exception {
		initFightOnly();
		try (var sb = new PolyglotSandbox("js", "python")) {
			for (var language : new String[] { "js", "python" }) {
				polyglot(sb, language, language.equals("js")
					? "Registers.set('js', 'before'); try { Fight.endTurn(); } catch (e) {} try { Registers.set('js', 'after'); } catch (e) {}"
					: "Registers.set('python', 'before')\ntry:\n\tFight.endTurn()\nexcept:\n\tpass\ntry:\n\tRegisters.set('python', 'after')\nexcept:\n\tpass").runIA();
				Assert.assertEquals("before", a.getRegister(language));
			}
		}
	}

	/** Dans un hook, endTurn() est refusée avec un avertissement : le reste du hook s'exécute. */
	@Test
	public void endTurnIsRefusedInAHook() throws Exception {
		run(4, "function beforeFight() { endTurn(); setRegister('hook', 'yes'); }");
		Assert.assertEquals("yes", a.getRegister("hook"));
		Assert.assertTrue(systemLogs().contains(FarmerLog.ACTION_DENIED_IN_HOOK));
	}

	/** Les trophées sont dans le scénario : un combat rejoué rend les mêmes réponses. */
	@Test
	public void trophiesTravelWithTheScenario() {
		var farmer = new com.leekwars.generator.scenario.FarmerInfo();
		farmer.trophies = Set.of("fighter", "champion");
		Assert.assertEquals("[\"champion\",\"fighter\"]", farmer.toJson().get("trophies").toString());
	}
}
