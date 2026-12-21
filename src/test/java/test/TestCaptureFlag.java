package test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import tools.jackson.databind.JsonNode;
import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.FightConstants;
import com.leekwars.generator.action.Action;
import com.leekwars.generator.attack.DamageType;
import com.leekwars.generator.attack.EntityState;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Map;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.State;

import leekscript.compiler.AIFile;
import leekscript.compiler.Options;

/**
 * Capture du drapeau : drapeaux et zones posés avec la carte, capture quand le drapeau adverse
 * s'arrête dans la zone (Gant de boxe, Grappin, Inversion), pas quand il ne fait que la traverser,
 * retour des morts dans leur zone, défaite d'une équipe entièrement morte, nul au bout des tours,
 * drapeaux vus par les IA parmi les alliés et les ennemis (getAllies(), getEnemies() et cie).
 */
public class TestCaptureFlag extends FightTestBase {

	private static final AtomicLong COUNTER = new AtomicLong(30_000_000);
	// Le propriétaire 1 a accès à la v5 tant qu'elle n'est pas publique (cf Generator)
	private static final int OWNER = 1;
	private static final int[][] DIRECTIONS = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };

	private Leek a1, a2, b1, b2;
	private State state;
	private Map map;

	@Override
	protected void createLeeks() {
		a1 = summonerLeek(1, "A1");
		a2 = summonerLeek(2, "A2");
		b1 = summonerLeek(3, "B1");
		b2 = summonerLeek(4, "B2");
		fight.getState().addEntity(0, a1);
		fight.getState().addEntity(0, a2);
		fight.getState().addEntity(1, b1);
		fight.getState().addEntity(1, b2);
	}

	private void start() throws Exception {
		state = fight.getState();
		state.setType(State.TYPE_CAPTURE_FLAG);
		initFightOnly();
		map = state.getMap();
	}

	private Entity flagOf(int team) {
		return state.getFlag(team);
	}

	private static Chip chip(FightConstants constant) {
		return Chips.getChip(constant.getIntValue());
	}

	private Cell cell(Cell from, int[] d, int k) {
		return map.getCell(from.getX() + d[0] * k, from.getY() + d[1] * k);
	}

	/**
	 * Une ligne de cases depuis `origin` dans la direction `d` (k de `from` à `to`), toutes sur la
	 * carte et sans autre entité que `allowed` ; null sinon. Les obstacles en sont retirés.
	 */
	private Cell[] line(Cell origin, int[] d, int from, int to, Entity... allowed) {
		Cell[] cells = new Cell[to - from + 1];
		for (int k = from; k <= to; k++) {
			Cell c = cell(origin, d, k);
			if (c == null) return null;
			Entity e = map.getEntity(c);
			if (e != null && !List.of(allowed).contains(e)) return null;
			cells[k - from] = c;
		}
		for (Cell c : cells) map.clearObstacle(c);
		map.computeComposantes();
		return cells;
	}

	private void put(Entity entity, Cell cell) {
		if (entity.getCell() != cell) map.moveEntity(entity, cell);
	}

	private void assertCaptured(int team, Entity capturer) {
		Assert.assertEquals(team, state.getFlagCapturedBy());
		Assert.assertTrue(state.isFinished());
		fight.computeWinner(true);
		Assert.assertEquals(team, fight.getWinner());
		List<JsonNode> captures = actionsOfType(Action.FLAG_CAPTURED);
		Assert.assertEquals(1, captures.size());
		// [19, drapeau, équipe + 1, poireau qui a fait la capture]
		Assert.assertEquals(capturer.getFId(), captures.get(0).get(3).asInt());
	}

	@Test
	public void flagsAndZonesArePlacedSymmetrically() throws Exception {
		start();
		Assert.assertEquals(2, state.getFlags().size());
		List<Cell> zone0 = state.getFlagZone(0), zone1 = state.getFlagZone(1);
		Assert.assertEquals(13, zone0.size());
		Assert.assertEquals(13, zone1.size());
		Assert.assertEquals(zone0.get(0), flagOf(0).getCell());
		Assert.assertEquals(zone1.get(0), flagOf(1).getCell());
		Assert.assertEquals(map.getNbCell() - 1, zone0.get(0).getId() + zone1.get(0).getId());
		for (Cell c : zone0) Assert.assertTrue(c.isWalkable());
		for (Cell c : zone1) Assert.assertTrue(c.isWalkable());
		// Hors des équipes du moteur (ni dans l'ordre de jeu, ni dans ses listes), mais dans celles
		// que voient les IA, comme une tourelle
		Assert.assertFalse(state.getOrder().getEntities().contains(flagOf(0)));
		Assert.assertFalse(state.getEnemiesEntities(0).contains(flagOf(1)));
		Assert.assertFalse(state.getAllEntities(true).contains(flagOf(1)));
		Assert.assertTrue(state.getEnemiesEntitiesForAI(0, false).contains(flagOf(1)));
		Assert.assertFalse(state.getEnemiesEntitiesForAI(0, false).contains(flagOf(0)));
		Assert.assertTrue(state.getTeamEntitiesForAI(0, true).contains(flagOf(0)));
		Assert.assertTrue(state.getAllEntitiesForAI(false).containsAll(state.getFlags()));
	}

	@Test
	public void flagIgnoresDamageAndStates() throws Exception {
		start();
		Entity flag = flagOf(1);
		Entity caster = state.getOrder().current();
		Assert.assertEquals(0, applyEffect(Effect.TYPE_DAMAGE, 0, 1000, flag, caster, false));
		Assert.assertEquals(0, applyEffect(Effect.TYPE_KILL, 0, 1, flag, caster, false));
		Assert.assertEquals(0, applyEffect(Effect.TYPE_POISON, 3, 100, flag, caster, false));
		flag.removeLife(1000, 0, caster, DamageType.DIRECT, null, null);
		Assert.assertFalse(flag.isDead());
		Assert.assertTrue(flag.getEffects().isEmpty());
	}

	/** Le Gant de boxe pousse le drapeau adverse jusque dans la zone du lanceur. */
	@Test
	public void boxingGloveCaptures() throws Exception {
		start();
		Entity caster = state.getOrder().current();
		int team = caster.getTeam();
		Entity flag = flagOf(1 - team);
		Chip glove = chip(FightConstants.CHIP_BOXING_GLOVE);
		readyToCast(caster, glove);
		for (Cell target : state.getFlagZone(team)) {
			if (target == flagOf(team).getCell()) continue;
			for (int[] d : DIRECTIONS) {
				// Lanceur, drapeau, case visée alignés : C = T + 4d, F = T + 2d
				Cell[] cells = line(target, d, 0, 4, caster, flag);
				if (cells == null || state.getFlagZone(team).contains(cells[2])) continue;
				put(flag, cells[2]);
				put(caster, cells[4]);
				Assert.assertTrue(state.useChip(caster, target, glove) > 0);
				Assert.assertEquals(target, flag.getCell());
				assertCaptured(team, caster);
				// Le combat s'arrête net : plus rien ne passe, même avec les PT et les PM restants
				readyToCast(caster, glove);
				Assert.assertTrue(state.useChip(caster, flag.getCell(), glove) <= 0);
				Assert.assertEquals(target, flag.getCell());
				caster.setMP(3);
				Cell next = null;
				for (Cell c : map.getCellsAround(caster.getCell())) {
					if (c != null && c.available(map)) { next = c; break; }
				}
				Assert.assertNotNull(next);
				Cell before = caster.getCell();
				Assert.assertEquals(0, state.moveEntity(caster, List.of(next)));
				Assert.assertEquals(before, caster.getCell());
				return;
			}
		}
		Assert.fail("Aucune ligne de poussée vers la zone");
	}

	/** Le Grappin tire le drapeau adverse vers le lanceur, jusque dans sa zone. */
	@Test
	public void grappleCaptures() throws Exception {
		start();
		Entity caster = state.getOrder().current();
		int team = caster.getTeam();
		Entity flag = flagOf(1 - team);
		Chip grapple = chip(FightConstants.CHIP_GRAPPLE);
		readyToCast(caster, grapple);
		for (Cell target : state.getFlagZone(team)) {
			if (target == flagOf(team).getCell()) continue;
			for (int[] d : DIRECTIONS) {
				// C = T - d, F = T + 3d
				Cell[] cells = line(target, d, -1, 3, caster, flag);
				if (cells == null || state.getFlagZone(team).contains(cells[4])) continue;
				put(flag, cells[4]);
				put(caster, cells[0]);
				Assert.assertTrue(state.useChip(caster, target, grapple) > 0);
				Assert.assertEquals(target, flag.getCell());
				assertCaptured(team, caster);
				return;
			}
		}
		Assert.fail("Aucune ligne d'attraction vers la zone");
	}

	/** L'Inversion depuis sa zone échange le lanceur et le drapeau adverse : capture. */
	@Test
	public void inversionCaptures() throws Exception {
		start();
		Entity caster = state.getOrder().current();
		int team = caster.getTeam();
		Entity flag = flagOf(1 - team);
		Chip inversion = chip(FightConstants.CHIP_INVERSION);
		readyToCast(caster, inversion);
		for (Cell zoneCell : state.getFlagZone(team)) {
			if (zoneCell == flagOf(team).getCell()) continue;
			for (int[] d : DIRECTIONS) {
				Cell[] cells = line(zoneCell, d, 0, 3, caster, flag);
				if (cells == null || state.getFlagZone(team).contains(cells[3])) continue;
				put(caster, cells[0]);
				put(flag, cells[3]);
				Assert.assertTrue(state.useChip(caster, cells[3], inversion) > 0);
				Assert.assertEquals(zoneCell, flag.getCell());
				Assert.assertEquals(cells[3], caster.getCell());
				assertCaptured(team, caster);
				return;
			}
		}
		Assert.fail("Aucune ligne d'inversion depuis la zone");
	}

	/**
	 * Le Neutronium rend le drapeau Dense : l'Inversion ne l'échange plus. Les autres états
	 * restent sans prise sur lui. Lanceur à 6 cases : la zone du Neutronium ne l'atteint pas, sa
	 * propre densité ne fausse donc pas le test.
	 */
	@Test
	public void neutroniumMakesFlagDense() throws Exception {
		start();
		Entity caster = state.getOrder().current();
		Entity flag = flagOf(1 - caster.getTeam());
		Chip neutronium = chip(FightConstants.CHIP_NEUTRONIUM);
		Chip inversion = chip(FightConstants.CHIP_INVERSION);
		Cell origin = flag.getCell();
		for (int[] d : DIRECTIONS) {
			Cell[] cells = line(origin, d, 0, 6, caster, flag);
			if (cells == null) continue;
			put(caster, cells[6]);
			readyToCast(caster, neutronium);
			Assert.assertTrue(state.useChip(caster, origin, neutronium) > 0);
			Assert.assertTrue(flag.hasState(EntityState.DENSE));
			Assert.assertFalse(caster.hasState(EntityState.DENSE));
			readyToCast(caster, inversion);
			Assert.assertTrue(state.useChip(caster, origin, inversion) <= 0);
			Assert.assertEquals(origin, flag.getCell());
			// Un autre état ne prend pas
			Effect.createEffect(state, Effect.TYPE_ADD_STATE, 1, 1, EntityState.ROOTED.ordinal(), 0, false, flag, caster, null, 0, false, 0, 1, 0, 0);
			Assert.assertFalse(flag.hasState(EntityState.ROOTED));
			return;
		}
		Assert.fail("Aucune ligne de 6 cases depuis le drapeau");
	}

	/** Poussé à travers la zone sans s'y arrêter : pas de capture. */
	@Test
	public void slideThroughZoneDoesNotCapture() throws Exception {
		start();
		Entity caster = state.getOrder().current();
		int team = caster.getTeam();
		Entity flag = flagOf(1 - team);
		Cell center = state.getFlagZone(team).get(0);
		Chip glove = chip(FightConstants.CHIP_BOXING_GLOVE);
		readyToCast(caster, glove);
		for (int[] d : DIRECTIONS) {
			for (int[] p : DIRECTIONS) {
				if (p[0] * d[0] + p[1] * d[1] != 0) continue;
				// À côté du centre (où est le drapeau allié) : F = Z - 2d + p, T = Z + 2d + p, C = Z - 4d + p
				Cell side = map.getCell(center.getX() + p[0], center.getY() + p[1]);
				if (side == null) continue;
				Cell[] cells = line(side, d, -4, 2, caster, flag);
				if (cells == null) continue;
				put(flag, cells[2]);
				put(caster, cells[0]);
				Cell target = cells[6];
				Assert.assertFalse(state.getFlagZone(team).contains(target));
				Assert.assertTrue(state.useChip(caster, target, glove) > 0);
				Assert.assertEquals(target, flag.getCell());
				Assert.assertEquals(-1, state.getFlagCapturedBy());
				Assert.assertFalse(state.isFinished());
				return;
			}
		}
		Assert.fail("Aucune ligne qui traverse la zone");
	}

	/** Mort au tour 1, de retour au début du tour 3 dans sa zone, avec toute sa vie max érodée. */
	@Test
	public void deadLeekRespawnsInItsZoneAfterTwoTurns() throws Exception {
		start();
		int totalLife = a1.getTotalLife();
		a1.removeLife(a1.getLife(), 50, b1, DamageType.DIRECT, null, null);
		Assert.assertTrue(a1.isDead());
		Assert.assertFalse("Son équipe a encore un poireau", state.isFinished());
		while (state.getTurn() < 1 + State.FLAG_RESPAWN_TURNS) {
			Assert.assertTrue(a1.isDead());
			state.endTurn();
		}
		Assert.assertEquals(3, state.getTurn());
		Assert.assertFalse(a1.isDead());
		Assert.assertTrue(state.getFlagZone(0).contains(a1.getCell()));
		Assert.assertEquals(totalLife - 50, a1.getTotalLife());
		Assert.assertEquals(totalLife - 50, a1.getLife());
		Assert.assertTrue(state.getOrder().getEntities().contains(a1));
		Assert.assertEquals(1, countActions(Action.RESURRECT, a1));
	}

	/**
	 * Le premier de l'ordre de jeu, revenu au début d'un tour, joue ce tour-là : il ne passe pas
	 * derrière l'entité qui le suivait.
	 */
	@Test
	public void firstInOrderRespawnsAndPlaysThatTurn() throws Exception {
		start();
		Entity first = state.getOrder().current();
		Entity killer = first.getTeam() == a1.getTeam() ? b1 : a1;
		first.removeLife(first.getLife(), 0, killer, DamageType.DIRECT, null, null);
		Assert.assertTrue(first.isDead());
		while (state.getTurn() < 1 + State.FLAG_RESPAWN_TURNS) state.endTurn();
		Assert.assertFalse(first.isDead());
		Assert.assertEquals(first, state.getOrder().current());
	}

	/** getAIID() sur un drapeau (entité sans IA) : null, pas de plantage. */
	@Test
	public void aiIdOfAFlagIsNull() throws Exception {
		Assert.assertEquals("null", eval(5, "getAIID(getEnemyFlag())"));
	}

	/** Toute une équipe morte : le combat continue (ses poireaux reviendront), et sans capture c'est nul. */
	@Test
	public void wholeTeamDeadKeepsPlaying() throws Exception {
		start();
		a1.removeLife(a1.getLife(), 0, b1, DamageType.DIRECT, null, null);
		a2.removeLife(a2.getLife(), 0, b1, DamageType.DIRECT, null, null);
		Assert.assertFalse(state.isFinished());
		fight.computeWinner(true);
		Assert.assertEquals(-1, fight.getWinner());
	}

	/** Au bout des tours sans capture : nul, même si une équipe a plus de vie. */
	@Test
	public void noCaptureIsADraw() throws Exception {
		start();
		a1.removeLife(100, 0, b1, DamageType.DIRECT, null, null);
		Assert.assertFalse(state.isFinished());
		fight.computeWinner(true);
		Assert.assertEquals(-1, fight.getWinner());
	}

	private String eval(int version, String expression) throws Exception {
		return run(version, "return " + expression + ";");
	}

	private String run(int version, String code) throws Exception {
		long id = COUNTER.incrementAndGet();
		var file = new AIFile("<flag_" + id + ">", code, System.currentTimeMillis(), version, OWNER, false);
		file.setJavaClass("AI_FLAG_" + id);
		file.setRootClass("com.leekwars.generator.fight.entity.EntityAI");
		file.setId((int) id);
		var ai = (EntityAI) file.compile(new Options(version, false, false, true, null, true));
		ai.setEntity(a1);
		ai.setLogs(new LeekLog(new FarmerLog(fight, 0), a1));
		ai.setFight(fight);
		return ai.export(ai.runIA());
	}

	@Test
	public void leekscriptApi() throws Exception {
		start();
		Entity ally = flagOf(0), enemy = flagOf(1);
		Assert.assertEquals(String.valueOf(ally.getFId()), eval(5, "getAlliedFlag()"));
		Assert.assertEquals(String.valueOf(enemy.getFId()), eval(5, "getEnemyFlag()"));
		// Chaque drapeau est vu dans son camp, comme une tourelle
		for (String list : new String[] { "getEnemies()", "getAliveEnemies()" }) {
			Assert.assertEquals(list, "1", run(5, "var n = 0; for (var e in " + list + ") { if (e == getEnemyFlag()) n++; if (e == getAlliedFlag()) n += 10; } return n;"));
		}
		for (String list : new String[] { "getAllies()", "getAliveAllies()" }) {
			Assert.assertEquals(list, "1", run(5, "var n = 0; for (var e in " + list + ") { if (e == getAlliedFlag()) n++; if (e == getEnemyFlag()) n += 10; } return n;"));
		}
		// Deux alliés (dont soi) et deux ennemis, plus un drapeau de chaque côté
		Assert.assertEquals("6", run(5, "var n = 0; for (var e in getEnemies()) n++; for (var e in getAllies()) n++; return n;"));
		Assert.assertEquals("3", eval(5, "getEnemiesCount()"));
		Assert.assertEquals("3", eval(5, "getAliveAlliesCount()"));
		Assert.assertEquals("0", eval(5, "getDeadEnemiesCount()"));
		Assert.assertEquals("true", eval(5, "getType(getEnemyFlag()) == ENTITY_FLAG"));
		Assert.assertEquals("true", eval(5, "isEnemy(getEnemyFlag()) && isAlly(getAlliedFlag())"));
		Assert.assertEquals("true", eval(5, "getFightType() == FIGHT_TYPE_CAPTURE_FLAG"));
		Assert.assertEquals("13", run(5, "var n = 0; for (var c in getAlliedFlagZone()) n++; return n;"));
		Assert.assertEquals(String.valueOf(state.getFlagZone(1).get(0).getId()), eval(5, "getEnemyFlagZone()[0]"));
		Assert.assertEquals("true", eval(5, "getCell(getEnemyFlag()) == getEnemyFlagZone()[0]"));
	}

	/** Les fonctions du mode existent dans toutes les versions (tableaux de la version pour les zones). */
	@Test
	public void leekscriptApiInAllVersions() throws Exception {
		start();
		Entity ally = flagOf(0), enemy = flagOf(1);
		String zone = String.valueOf(state.getFlagZone(1).get(0).getId());
		for (int version = 1; version <= 5; version++) {
			String v = "version " + version;
			Assert.assertEquals(v, String.valueOf(ally.getFId()), run(version, "return getAlliedFlag();"));
			Assert.assertEquals(v, String.valueOf(enemy.getFId()), run(version, "return getEnemyFlag();"));
			Assert.assertEquals(v, "13", run(version, "var n = 0; for (var c in getAlliedFlagZone()) n++; return n;"));
			Assert.assertEquals(v, zone, run(version, "return getEnemyFlagZone()[0];"));
			Assert.assertEquals(v, "true", run(version, "return getCell(getEnemyFlag()) == getEnemyFlagZone()[0];"));
		}
	}

	/**
	 * Une IA qui définit déjà une fonction ou une variable du nom d'une fonction du mode compile
	 * toujours, dans toutes les versions, et garde la sienne.
	 */
	@Test
	public void userDefinedFlagNames() throws Exception {
		start();
		String code = "var a = getEnemyFlag(); function getEnemyFlag() { return 42; }"
			+ " function getAlliedFlagZone(x) { return x + 1; }"
			+ " var getAlliedFlag = 7;"
			+ " return [a, getEnemyFlag(), getAlliedFlagZone(2), getAlliedFlag];";
		for (int version = 1; version <= 5; version++) {
			Assert.assertEquals("version " + version, "[42, 42, 3, 7]", run(version, code));
		}
	}

	/** Quelle que soit la graine : zones dégagées, drapeaux à leur centre, chaque poireau sur une case. */
	@Test
	public void mapIsValidForManySeeds() throws Exception {
		for (int seed = 1; seed <= 40; seed++) {
			setUp();
			fight.getState().seed(seed);
			start();
			for (int t = 0; t < 2; t++) {
				Assert.assertEquals(13, state.getFlagZone(t).size());
				Assert.assertEquals(state.getFlagZone(t).get(0), flagOf(t).getCell());
				for (Cell c : state.getFlagZone(t)) Assert.assertTrue("graine " + seed, c.isWalkable());
			}
			for (Entity leek : new Entity[] { a1, a2, b1, b2 }) Assert.assertNotNull("graine " + seed, leek.getCell());
		}
	}

	/** Un combat complet, IA comprises : il se termine, et le rapport compte les deux drapeaux. */
	@Test
	public void fullFightRuns() throws Exception {
		String code = "var e = getNearestEnemy(); if (e != null) { moveToward(e); }";
		for (Leek leek : new Leek[] { a1, a2, b1, b2 }) attachAI(leek, code);
		fight.getState().setType(State.TYPE_CAPTURE_FLAG);
		runFight();
		state = fight.getState();
		int flags = 0;
		for (var node : state.getActions().toJSON().get("leeks")) {
			if (node.get("type").asInt() == Entity.TYPE_FLAG) flags++;
		}
		Assert.assertEquals(2, flags);
		Assert.assertEquals("Personne n'a capturé : nul", -1, fight.getWinner());
		// Chaque drapeau porte l'état Invincible, et garde son unique point de vie
		for (Entity flag : state.getFlags()) {
			Assert.assertTrue(flag.hasState(EntityState.INVINCIBLE));
			Assert.assertEquals(1, flag.getLife());
		}
	}

	/** Hors Capture du drapeau : pas de drapeau, zones vides. */
	@Test
	public void leekscriptApiOutsideTheMode() throws Exception {
		initFightOnly();
		state = fight.getState();
		for (int version = 1; version <= 5; version++) {
			Assert.assertEquals("version " + version, "null", eval(version, "getEnemyFlag()"));
			Assert.assertEquals("version " + version, "null", eval(version, "getAlliedFlag()"));
			Assert.assertEquals("version " + version, "[]", eval(version, "getAlliedFlagZone()"));
			Assert.assertEquals("version " + version, "[]", eval(version, "getEnemyFlagZone()"));
		}
		Assert.assertTrue(state.getFlags().isEmpty());
	}
}
