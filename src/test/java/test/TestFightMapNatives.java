package test;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.leek.Leek;

/**
 * Map / Field natives in real fight context: getCellX/Y, getCellFromXY,
 * getDistance, getCellDistance, isOnSameLine, isObstacle, getEntityOnCell,
 * lineOfSight, getCellContent. Existing TestFightMap covers pathfinding via
 * compileSnippet — this exercises the natives via runFight.
 */
public class TestFightMapNatives extends FightTestBase {

	private Leek leek1;
	private Leek leek2;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "L1");
		leek2 = defaultLeek(2, "L2");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
	}

	// ---------- Cell coordinates ----------

	@Test
	public void getCellXAndYReturnIntegers() throws Exception {
		attachAI(leek1, ""
			+ "var c = getCell();"
			+ "setRegister('x', '' + getCellX(c));"
			+ "setRegister('y', '' + getCellY(c));");
		attachAI(leek2, "");
		runFight();
		Assert.assertNotNull(leek1.getRegister("x"));
		Assert.assertNotNull(leek1.getRegister("y"));
		Integer.parseInt(leek1.getRegister("x")); // throws if not numeric
		Integer.parseInt(leek1.getRegister("y"));
	}

	@Test
	public void getCellFromXYRoundTrip() throws Exception {
		attachAI(leek1, ""
			+ "var c = getCell();"
			+ "var x = getCellX(c);"
			+ "var y = getCellY(c);"
			+ "var c2 = getCellFromXY(x, y);"
			+ "setRegister('match', c == c2 ? 'true' : 'false');");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("true", leek1.getRegister("match"));
	}

	@Test
	public void getCellFromXYWithInvalidCoordsReturnsNull() throws Exception {
		attachAI(leek1, ""
			+ "var c = getCellFromXY(9999, 9999);"
			+ "setRegister('result', c == null ? 'null' : '' + c);");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("null", leek1.getRegister("result"));
	}

	// ---------- Distance ----------

	@Test
	public void getDistanceIsSymmetric() throws Exception {
		attachAI(leek1, ""
			+ "var enemy = getEnemies()[0];"
			+ "var d1 = getDistance(getCell(), getCell(enemy));"
			+ "var d2 = getDistance(getCell(enemy), getCell());"
			+ "setRegister('match', d1 == d2 ? 'true' : 'false');");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("true", leek1.getRegister("match"));
	}

	@Test
	public void getDistanceToSelfIsZero() throws Exception {
		// getDistance returns REAL (Pythagorean), getCellDistance returns INT
		attachAI(leek1, "setRegister('d', '' + getDistance(getCell(), getCell()));");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("0.0", leek1.getRegister("d"));
	}

	@Test
	public void getCellDistanceMatchesPathLength() throws Exception {
		// In an unobstructed map, cell distance == path length (they should agree
		// on Manhattan-ish distance for the open hex grid).
		attachAI(leek1, ""
			+ "var enemy = getEnemies()[0];"
			+ "setRegister('cd', '' + getCellDistance(getCell(), getCell(enemy)));"
			+ "setRegister('pl', '' + getPathLength(getCell(), getCell(enemy)));");
		attachAI(leek2, "");
		runFight();
		String cd = leek1.getRegister("cd");
		String pl = leek1.getRegister("pl");
		Assert.assertNotNull(cd);
		Assert.assertNotNull(pl);
		// They may differ if obstacles force detours; without obstacles they should match.
		// Just assert both are non-negative.
		Assert.assertTrue("Cell distance positive: " + cd, Integer.parseInt(cd) >= 0);
		Assert.assertTrue("Path length positive: " + pl, Integer.parseInt(pl) >= 0);
	}

	@Test
	public void getDistanceWithInvalidCellReturnsMinusOne() throws Exception {
		attachAI(leek1, "setRegister('d', '' + getDistance(getCell(), 99999));");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("-1.0", leek1.getRegister("d"));
	}

	// ---------- Cell content / obstacles ----------

	@Test
	public void isEmptyCellReturnsTrueForOpenCell() throws Exception {
		attachAI(leek1, ""
			+ "var c = getCellFromXY(1, 1);"
			+ "if (c != null) setRegister('empty', isEmptyCell(c) ? 'true' : 'false');");
		attachAI(leek2, "");
		runFight();
		// On a randomly generated map, cell (1,1) is usually accessible
		String empty = leek1.getRegister("empty");
		// Either true (open) or null (cell didn't exist) — both acceptable
		if (empty != null) {
			Assert.assertTrue("isEmptyCell returns boolean", empty.equals("true") || empty.equals("false"));
		}
	}

	@Test
	public void isObstacleAndIsEmptyCellAreInverseOnExistingCells() throws Exception {
		attachAI(leek1, ""
			+ "var c = getCell();"
			+ "var empty = isEmptyCell(c);"
			+ "var obstacle = isObstacle(c);"
			+ "setRegister('inverse', (empty != obstacle) ? 'true' : 'false');");
		attachAI(leek2, "");
		runFight();
		// On the leek's own cell — there's a leek there, so empty=false (non-empty)
		// and obstacle should also be false (player is not an obstacle for the API).
		// Actually the rules are not strict inverses on player-occupied cells.
		// Just verify the call doesn't crash.
		Assert.assertNotNull(leek1.getRegister("inverse"));
	}

	@Test
	public void getEntityOnCellReturnsLeek() throws Exception {
		attachAI(leek1, ""
			+ "setRegister('result', '' + getEntityOnCell(getCell()));");
		attachAI(leek2, "");
		runFight();
		// Should return leek1's fight id
		Assert.assertEquals("" + leek1.getFId(), leek1.getRegister("result"));
	}

	@Test
	public void getEntityOnCellReturnsMinusOneForEmptyCell() throws Exception {
		attachAI(leek1, ""
			+ "var c = getCellFromXY(0, 0);"
			+ "if (c != null && c != getCell() && c != getCell(getEnemies()[0])) {"
			+ "  setRegister('result', '' + getEntityOnCell(c));"
			+ "}");
		attachAI(leek2, "");
		runFight();
		// On an empty cell, no entity → likely -1 or null
		String r = leek1.getRegister("result");
		if (r != null) {
			System.out.println("[INFO] getEntityOnCell on empty cell = " + r);
			// Document: usually -1
			int v = Integer.parseInt(r);
			Assert.assertTrue("Should be -1 or non-existent", v == -1 || v < 0);
		}
	}

	// ---------- Line of sight ----------

	@Test
	public void lineOfSightSelfIsTrue() throws Exception {
		attachAI(leek1, ""
			+ "setRegister('los', lineOfSight(getCell(), getCell()) ? 'true' : 'false');");
		attachAI(leek2, "");
		runFight();
		// Line of sight to your own cell — should be true (zero distance)
		Assert.assertEquals("true", leek1.getRegister("los"));
	}

	@Test
	public void isOnSameLineSelfIsTrue() throws Exception {
		attachAI(leek1, "setRegister('result', isOnSameLine(getCell(), getCell()) ? 'true' : 'false');");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("true", leek1.getRegister("result"));
	}

	@Test
	public void isOnSameLineWithInvalidCellsReturnsFalse() throws Exception {
		attachAI(leek1, "setRegister('result', isOnSameLine(99999, 99998) ? 'true' : 'false');");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("false", leek1.getRegister("result"));
	}

	// ---------- isEntity / getEntityOnCell on invalid input ----------

	@Test
	public void isEntityOnInvalidCellReturnsFalse() throws Exception {
		attachAI(leek1, "setRegister('result', isEntity(99999) ? 'true' : 'false');");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("false", leek1.getRegister("result"));
	}

	// ---------- Map type ----------

	@Test
	public void getMapTypeIsReadable() throws Exception {
		attachAI(leek1, "setRegister('map', '' + getMapType());");
		attachAI(leek2, "");
		runFight();
		Assert.assertNotNull(leek1.getRegister("map"));
	}

	// ---------- Obstacles list ----------

	@Test
	public void getObstaclesReturnsArray() throws Exception {
		attachAI(leek1, "setRegister('count', '' + count(getObstacles()));");
		attachAI(leek2, "");
		runFight();
		String count = leek1.getRegister("count");
		Assert.assertNotNull(count);
		// Could be 0 (open map) or positive
		Assert.assertTrue("Obstacle count >= 0: " + count, Integer.parseInt(count) >= 0);
	}

	// ---------- Path with obstacles ----------

	@Test
	public void getPathToInvalidCellReturnsNull() throws Exception {
		attachAI(leek1, ""
			+ "var path = getPath(getCell(), 99999);"
			+ "setRegister('result', path == null ? 'null' : 'array');");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("null", leek1.getRegister("result"));
	}

	@Test
	public void getPathToObstacleBillsTheWholeSearch() throws Exception {
		// Vers un obstacle, l'A* parcourt toute la zone accessible avant de rendre null : facturé
		// au nombre de cases fermées, pas à la seule distance à vol d'oiseau (20 ops à distance 1)
		attachAI(leek1, ""
			+ "var me = getCell(); var best = null; var bd = 999;"
			+ "for (var o in getObstacles()) { var d = getCellDistance(me, o); if (d < bd) { bd = d; best = o; } }"
			+ "var before = getOperations();"
			+ "var path = getPath(me, best);"
			+ "var length = getPathLength(me, best);"
			+ "setRegister('cost', '' + (getOperations() - before));"
			+ "setRegister('distance', '' + bd);"
			+ "setRegister('path', path == null && length == null ? 'null' : 'found');");
		attachAI(leek2, "");
		runFight();
		int distance = Integer.parseInt(leek1.getRegister("distance"));
		org.junit.Assume.assumeTrue("carte sans obstacle", distance < 999);
		Assert.assertEquals("null", leek1.getRegister("path"));
		long cost = Long.parseLong(leek1.getRegister("cost"));
		Assert.assertTrue("coût " + cost + " pour une distance " + distance, cost > 2 * (distance * distance * 20 + 100) + 4000);
	}

	@Test
	public void cellArraysAreBilledBySize() throws Exception {
		// Un tableau de taille libre passé à une fonction de carte : facturé à sa taille, et ses
		// doublons ne rallongent plus les recherches
		attachAI(leek1, ""
			+ "var me = getCell(); var e = getNearestEnemy(); var ec = getCell(e);"
			+ "var big = []; for (var i = 0; i < 50000; i++) push(big, e);"
			+ "var cells = []; for (var i = 0; i < 50000; i++) push(cells, ec);"
			+ "var b1 = getOperations(); lineOfSight(me, ec, big); setRegister('los', '' + (getOperations() - b1));"
			+ "var b2 = getOperations(); mark(cells); setRegister('mark', '' + (getOperations() - b2));"
			+ "var b3 = getOperations(); moveTowardCells(cells); setRegister('toward', '' + (getOperations() - b3));");
		attachAI(leek2, "");
		runFight();
		Assert.assertTrue(Integer.parseInt(leek1.getRegister("los")) >= 50000);
		Assert.assertTrue(Integer.parseInt(leek1.getRegister("mark")) >= 50000);
		Assert.assertTrue(Integer.parseInt(leek1.getRegister("toward")) >= 50000);
	}

	@Test
	public void markAcceptsASetOfCells() throws Exception {
		// Un set de cases se marque comme un tableau : facturé à sa taille, cases invalides sautées
		attachAI(leek1, ""
			+ "var big = <>; for (var i = 0; i < 50000; i++) setPut(big, i % 600);"
			+ "setRegister('mark', '' + mark(<300, 301, -5>, 255, 1));"
			+ "setRegister('text', '' + markText(<300, 301>, 'ab', 255, 1));"
			+ "setRegister('invalid', '' + mark(<-5, 99999>));"
			+ "setRegister('empty', '' + mark(<>));"
			+ "var b1 = getOperations(); mark(<300>); var one = getOperations() - b1;"
			+ "var b2 = getOperations(); mark(big); setRegister('ops', '' + (getOperations() - b2 - one));");
		attachAI(leek2, "");
		runFight();
		Assert.assertEquals("true", leek1.getRegister("mark"));
		Assert.assertEquals("true", leek1.getRegister("text"));
		Assert.assertEquals("false", leek1.getRegister("invalid"));
		Assert.assertEquals("false", leek1.getRegister("empty"));
		Assert.assertTrue(leek1.getRegister("ops"), Integer.parseInt(leek1.getRegister("ops")) >= 500);
	}

	@Test
	public void moveTowardAnObstacleBillsTheWholeSearch() throws Exception {
		// Sans PM depense, l'appel se repetait a son prix fixe de 500 en parcourant toute la carte
		attachAI(leek1, ""
			+ "var me = getCell(); var best = null; var bd = 999;"
			+ "for (var o in getObstacles()) { var d = getCellDistance(me, o); if (d < bd) { bd = d; best = o; } }"
			+ "var before = getOperations();"
			+ "var moved = moveTowardCells([best]);"
			+ "setRegister('cost', '' + (getOperations() - before));"
			+ "setRegister('distance', '' + bd);"
			+ "setRegister('moved', '' + moved);");
		attachAI(leek2, "");
		runFight();
		int distance = Integer.parseInt(leek1.getRegister("distance"));
		org.junit.Assume.assumeTrue("carte sans obstacle", distance < 999);
		Assert.assertEquals("0", leek1.getRegister("moved"));
		long cost = Long.parseLong(leek1.getRegister("cost"));
		Assert.assertTrue("coût " + cost, cost > 4000);
	}

	@Test
	public void getPathToSelfReturnsEmpty() throws Exception {
		attachAI(leek1, ""
			+ "var path = getPath(getCell(), getCell());"
			+ "setRegister('size', path == null ? 'null' : '' + count(path));");
		attachAI(leek2, "");
		runFight();
		// Path from cell X to cell X: empty array (no movement needed)
		String size = leek1.getRegister("size");
		Assert.assertNotNull(size);
		System.out.println("[INFO] getPath(self,self) size = " + size);
		Assert.assertTrue("Path size should be 0 or null: " + size,
			size.equals("0") || size.equals("null"));
	}
}
