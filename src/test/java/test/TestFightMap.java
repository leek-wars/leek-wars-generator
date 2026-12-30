package test;

import static org.junit.Assert.fail;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import tools.jackson.databind.node.JsonNodeFactory;
import com.leekwars.generator.area.Area;
import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Map;
import com.leekwars.generator.maps.Pathfinding;
import com.leekwars.generator.state.Team;
import com.leekwars.generator.turret.Turret;
import com.leekwars.generator.Generator;
import com.leekwars.generator.fight.Fight;

public class TestFightMap {

	private Generator generator;
	private Fight fight;

	@Before
	public void setUp() throws Exception {

		generator = new Generator();
		fight = new Fight(generator);
	}

	@Test
	public void cellFromCoordinatesIsNullOutsideTheMap() throws Exception {
		Map map = new Map(18, 18);
		int found = 0;
		for (int x = -40; x <= 40; x++) {
			for (int y = -40; y <= 40; y++) {
				Cell cell = map.getCell(x, y);
				if (cell == null) continue;
				found++;
				Assert.assertEquals(x, cell.getX());
				Assert.assertEquals(y, cell.getY());
			}
		}
		// Chaque case se retrouve par ses coordonnées, et rien d'autre
		Assert.assertEquals(map.getCells().size(), found);
		for (Cell cell : map.getCells()) {
			Assert.assertSame(cell, map.getCell(cell.getX(), cell.getY()));
		}
		for (int far : new int[] { Integer.MIN_VALUE, Integer.MIN_VALUE + 1, -1000, 1000, Integer.MAX_VALUE - 1, Integer.MAX_VALUE }) {
			Assert.assertNull(map.getCell(far, 0));
			Assert.assertNull(map.getCell(0, far));
			Assert.assertNull(map.getCell(far, far));
		}
	}

	/**
	 * getRandomCell ne rend jamais une case prise : null quand ses tirages échouent tous.
	 * firstAvailableCell, le repli du placement, prend une case libre de la bande demandée, sinon
	 * de toute la carte.
	 */
	@Test
	public void randomCellIsAlwaysFree() throws Exception {
		var state = new com.leekwars.generator.state.State();
		state.seed(7);
		Map map = new Map(18, 18);
		for (Cell c : map.getCells()) c.setWalkable(false);
		// Ids 0 et 15 : la première ligne des bandes 1 et 4 (x de 0 à width / 4 à partir de (part - 1) * width / 4)
		Cell left = map.getCell(0), right = map.getCell(15);
		left.setWalkable(true);
		right.setWalkable(true);
		Assert.assertSame(left, map.firstAvailableCell(1));
		Assert.assertSame(right, map.firstAvailableCell(4));
		Assert.assertSame(left, map.firstAvailableCell(0));
		var drawn = map.getRandomCell(state);
		Assert.assertTrue(drawn == null || drawn == left || drawn == right);
		drawn = map.getRandomCell(state, 4);
		Assert.assertTrue(drawn == null || drawn == right);
		map.setEntity(new Leek(1, "A"), left);
		Assert.assertSame("bande pleine : une case libre ailleurs", right, map.firstAvailableCell(1));
		Assert.assertNull(map.getRandomCell(state, 1));
		map.setEntity(new Leek(2, "B"), right);
		Assert.assertNull(map.getRandomCell(state));
		Assert.assertNull(map.firstAvailableCell(0));
	}

	/** La hauteur du rapport de combat est celle de la carte, pas sa largeur. */
	@Test
	public void reportCarriesTheMapHeight() throws Exception {
		var actions = new com.leekwars.generator.action.Actions();
		actions.addMap(new Map(20, 12));
		var json = actions.toJSON().get("map");
		Assert.assertEquals(20, json.get("width").asInt());
		Assert.assertEquals(12, json.get("height").asInt());
	}

	/** L'entité d'une case : celle de cette carte (ou d'une copie, qui partage ses cases), jamais une autre. */
	@Test
	public void entityOnlyOnTheMapsOwnCells() throws Exception {
		Map map = new Map(18, 18);
		Map other = new Map(18, 18);
		Leek leek = new Leek(1, "Bob");
		Cell cell = map.getCell(5, 0);
		Cell next = map.getCell(cell.getId() + 1);
		map.setEntity(leek, cell);
		Assert.assertSame(leek, map.getEntity(cell));
		Assert.assertSame(leek, cell.getPlayer(map));
		// La case de même id d'une autre carte, une copie de la case, une case créée à part : vides
		Assert.assertNull(map.getEntity(other.getCell(cell.getId())));
		Assert.assertNull(map.getEntity(new Cell(cell)));
		Assert.assertNull(map.getEntity(new Cell(map, cell.getId())));
		Assert.assertNull(map.getEntity(null));
		// Écrire sur une case étrangère ne touche pas la vraie case
		map.moveEntity(leek, other.getCell(next.getId()));
		Assert.assertNull(map.getEntity(cell));
		Assert.assertNull(map.getEntity(next));
		map.moveEntity(leek, next);
		Assert.assertSame(leek, map.getEntity(next));
		map.removeEntity(leek);
		Assert.assertNull(map.getEntity(next));
	}

	/**
	 * Chemins de l'A* figés : à coût égal, le chemin dépend de l'ordre du tas (celui de
	 * java.util.PriorityQueue). En changer modifierait les déplacements et la relecture des combats.
	 */
	@Test
	public void aStarTieBreakingIsFrozen() throws Exception {
		Map map = new Map(18, 18);
		for (Cell c : map.getCells()) if (c.getId() % 11 == 5) c.setWalkable(false);
		int[][] expected = {
			{ 20, 600, 37, 54, 72, 89, 106, 123, 140, 158, 176, 194, 212, 230, 248, 265, 282, 300, 318, 336, 353, 371, 389, 407, 424, 441, 459, 477, 495, 512, 529, 546, 564, 582, 600 },
			{ 300, 312, 283, 266, 284, 267, 250, 268, 286, 304, 322, 340, 323, 306, 289, 272, 255, 273, 256, 274, 292, 310, 328, 311, 294, 312 },
			{ 35, 520, 53, 70, 88, 106, 124, 142, 160, 178, 196, 213, 231, 249, 267, 285, 303, 321, 339, 356, 374, 392, 410, 428, 446, 464, 482, 465, 483, 501, 519, 537, 520 },
			{ 600, 18, 582, 565, 548, 530, 512, 494, 476, 458, 441, 424, 406, 388, 371, 354, 337, 319, 301, 283, 265, 248, 230, 212, 194, 176, 158, 141, 124, 106, 88, 70, 53, 35, 18 },
			{ 150, 470, 168, 186, 204, 221, 239, 257, 275, 293, 311, 329, 347, 365, 382, 400, 417, 435, 452, 470 },
			{ 404, 40, 386, 369, 352, 334, 317, 300, 283, 265, 248, 230, 212, 194, 177, 160, 143, 125, 108, 91, 74, 57, 40 },
		};
		for (int[] e : expected) {
			List<Cell> path = map.getAStarPath(map.getCell(e[0]), List.of(map.getCell(e[1])), null);
			int[] ids = path.stream().mapToInt(Cell::getId).toArray();
			Assert.assertArrayEquals(e[0] + " -> " + e[1], Arrays.copyOfRange(e, 2, e.length), ids);
		}
	}

	/** Une carte au hasard : `obstacles` tirages d'obstacles, `entities` d'entités. */
	private static Map randomMap(Random random, int obstacles, int entities) {
		Map map = new Map(18, 18);
		for (int i = 0; i < obstacles; i++) map.getCell(random.nextInt(map.getNbCell())).setObstacle(1, 1);
		for (int i = 0; i < entities; i++) {
			Cell cell = map.getCell(random.nextInt(map.getNbCell()));
			if (cell.available(map)) map.setEntity(new Leek(i + 1, "L" + i), cell);
		}
		return map;
	}

	private static List<Cell> randomCells(Random random, Map map, int count) {
		var cells = new LinkedHashSet<Cell>();
		for (int i = 0; i < count; i++) cells.add(map.getCell(random.nextInt(map.getNbCell())));
		return new ArrayList<>(cells);
	}

	/**
	 * Vers plusieurs arrivées, l'A* rend case pour case le chemin de sa version directe : une PriorityQueue
	 * et la distance à chaque arrivée, sans l'arrêt anticipé de la recherche de la plus proche. Si un JDK
	 * change l'ordre des égalités de sa PriorityQueue, c'est cette version directe qu'il faut corriger :
	 * celui de l'A* est figé (cf aStarTieBreakingIsFrozen).
	 */
	@Test
	public void aStarToSeveralEndsMatchesTheDirectVersion() {
		var random = new Random(4744);
		for (int i = 0; i < 3000; i++) {
			Map map = randomMap(random, random.nextInt(120), random.nextInt(12));
			Cell start = map.getCell(random.nextInt(map.getNbCell()));
			List<Cell> ends = randomCells(random, map, 1 + random.nextInt(i % 2 == 0 ? 4 : 80));
			List<Cell> ignored = randomCells(random, map, random.nextInt(60));
			long before = map.getSearchedCells();
			List<Cell> path = map.getAStarPath(start, ends, ignored);
			int[] searched = { 0 };
			Assert.assertEquals("carte " + i, directAStar(map, start, ends, ignored, searched), path);
			// Les cases parcourues sont facturées aux IA
			Assert.assertEquals("carte " + i, searched[0], map.getSearchedCells() - before);
		}
	}

	private static List<Cell> directAStar(Map map, Cell start, List<Cell> ends, List<Cell> ignored, int[] searched) {
		if (ends.contains(start)) return null;
		record Entry(Cell cell, int weight) {}
		var queue = new PriorityQueue<Entry>(Comparator.comparingInt(Entry::weight));
		var costs = new HashMap<Cell, Integer>();
		var parents = new HashMap<Cell, Cell>();
		var closed = new HashSet<Cell>();
		costs.put(start, 0);
		queue.add(new Entry(start, 0));
		while (!queue.isEmpty()) {
			Cell u = queue.poll().cell();
			if (!closed.add(u)) continue;
			searched[0]++;
			if (ends.contains(u)) {
				var path = new ArrayList<Cell>();
				for (Cell c = u; c != start; c = parents.get(c)) path.add(0, c);
				if (u.getPlayer(map) != null && !ignored.contains(u)) path.remove(path.size() - 1);
				return path;
			}
			for (Cell c : map.getCellsAround(u)) {
				if (c == null || closed.contains(c) || !c.isWalkable()) continue;
				if (c.getPlayer(map) != null && !ignored.contains(c) && !ends.contains(c)) continue;
				int cost = costs.get(u) + 1;
				if (costs.containsKey(c) && cost >= costs.get(c)) continue;
				costs.put(c, cost);
				parents.put(c, u);
				queue.add(new Entry(c, cost + Pathfinding.getCaseDistance(c, ends)));
			}
		}
		return null;
	}

	/** La ligne de vue, contre une version qui liste d'abord les cases traversées. */
	@Test
	public void lineOfSightMatchesTheListedCells() {
		var random = new Random(4744);
		int visible = 0;
		for (int i = 0; i < 400; i++) {
			Map map = randomMap(random, random.nextInt(60), random.nextInt(60));
			for (int j = 0; j < 200; j++) {
				Cell start = map.getCell(random.nextInt(map.getNbCell())), end = map.getCell(random.nextInt(map.getNbCell()));
				List<Cell> ignored = randomCells(random, map, random.nextInt(100));
				Cell one = ignored.isEmpty() ? null : ignored.get(0);
				boolean expected = listedLineOfSight(map, start, end, ignored);
				Assert.assertEquals(expected, map.verifyLoS(start, end, null, ignored));
				Assert.assertEquals(listedLineOfSight(map, start, end, one == null ? List.of() : List.of(one)), map.hasLineOfSight(start, end, one, null));
				if (expected) visible++;
			}
		}
		Assert.assertTrue(visible > 1000);
	}

	private static boolean listedLineOfSight(Map map, Cell start, Cell end, List<Cell> ignored) {
		int a = Math.abs(start.getY() - end.getY()), b = Math.abs(start.getX() - end.getX());
		int dx = start.getX() > end.getX() ? -1 : 1, dy = start.getY() < end.getY() ? 1 : -1;
		// Par colonne : la première ligne et le nombre de cases traversées
		var columns = new ArrayList<int[]>();
		int h = 0;
		for (int i = 0; i < b; i++) {
			double y = 0.5 + (i * 2 + 1) * ((double) a / b / 2);
			columns.add(new int[] { h, (int) Math.ceil(y - 0.00001) - h });
			h = (int) Math.floor(y + 0.00001);
		}
		columns.add(new int[] { h, a + 1 - h });
		for (int i = 0; i < columns.size(); i++) {
			for (int j = 0; j < columns.get(i)[1]; j++) {
				Cell cell = map.getCell(start.getX() + i * dx, start.getY() + (columns.get(i)[0] + j) * dy);
				if (cell == null || !cell.isWalkable()) return false;
				if (cell.available(map) || cell == start) continue;
				if (cell == end) return true;
				if (!ignored.contains(cell)) return false;
			}
		}
		return true;
	}

	@Test
	public void getDistanceTest() throws Exception {
		// On génère une map sans obstacles
		Map map = new Map(18, 18);

		Cell start = map.getCell(5, 0);
		Cell end = map.getCell(7, 1);

		Assert.assertEquals(Map.getDistance2(start, end), 5);
		Assert.assertEquals(Pathfinding.getCaseDistance(start, end), 3);
		Assert.assertEquals(map.getAStarPath(start, new Cell[] { end }).size(), 3);
	}

	@Test
	public void pathAwayFromLineTest() throws Exception {
		// On génère une map sans obstacles
		Map map = new Map(18, 18);

		Cell c = map.getCell(306);
		Cell start = map.getCell(5, 0);
		Cell end = map.getCell(7, 0);

		List<Cell> cells = map.getPathAwayFromLine(c, start, end, 3);
		Assert.assertNotNull(cells);
		Assert.assertEquals(3, cells.size());
		System.out.println("pathAwayFromLine cells: " + cells.get(0).getId() + ", " + cells.get(1).getId() + ", " + cells.get(2).getId());
		Assert.assertEquals(289, cells.get(0).getId());
		Assert.assertEquals(272, cells.get(1).getId());
		Assert.assertEquals(255, cells.get(2).getId());
	}

	@Test
	public void astarTest() throws Exception {
		// On génère une map sans obstacles
		Map map = new Map(18, 18);
		// On test un paquet de path au hasard
		for (int i = 1; i < map.getNbCell(); i += 10) {
			for (int j = 0; j < map.getNbCell(); j += 9) {
				List<Cell> path = map.getAStarPath(map.getCell(i), new Cell[] { map.getCell(j) });
				if (i == j)
					Assert.assertTrue(path == null);
				else
					Assert.assertTrue(path != null);
			}
		}
		// On teste différents chemins
		map = Map.generateMap(fight.getState(), 0, 18, 18, 50, new ArrayList<Team>(), null);

		for (int i = 1; i < map.getNbCell(); i += 10) {
			for (int j = 600; j >= 0; j -= 10) {
				Cell c1 = map.getCell(i);
				Cell c2 = map.getCell(j);
				List<Cell> path = map.getAStarPath(c1, new Cell[] { c2 });
				if (!c2.isWalkable() || !c1.isWalkable())
					continue;
				if (c1 == c2 || c1.getComposante() != c2.getComposante()) {
					if (path != null) {
						System.out.println(i + "," + j + " -- " + c1.getComposante() + "," + c2.getComposante());
						System.out.println(c1.getX() + "," + c1.getY() + " -- " + c2.getX() + "," + c2.getY());
						for (Cell c : path) {
							System.out.print(c.getX() + "," + c.getY() + " - ");
						}
						System.out.println(";");
					}
					// Assert.assertTrue(path == null);
				} else
					Assert.assertTrue(path != null);

			}
		}

	}

	@Test
	public void generationTest() throws Exception {
		Leek l1 = new Leek(1, "Bob", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 0, 0, 0, false, 0, 0, "", 0, "", "", "", 0);
		Leek l2 = new Leek(2, "Martin", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 0, 0, 0, false, 0, 0, "", 0, "", "", "", 0);
		var team1 = new Team();
		var team2 = new Team();
		team1.addEntity(l1);
		team2.addEntity(l2);
		var teams = new ArrayList<Team>();
		teams.add(team1);
		teams.add(team2);

		Map map = Map.generateMap(fight.getState(), 0, 18, 18, 50, teams, null);
		// On vérifie le nombre de cases
		Assert.assertEquals(613, map.getNbCell());
		// On vérifie que la carte a bien des obstacles
		int obst = 0;
		for (int i = 0; i < map.getNbCell(); i++) {
			if (map.getCell(i).getObstacle() > 0)
				obst++;
		}
		if (obst == 0)
			fail("Pas d'obstacles sur la map");
		// On vérifie que les deux joueurs sont sur la meme composante connexe
		Assert.assertNotNull(l1.getCell());
		Assert.assertNotNull(l2.getCell());
		List<Cell> patj = map.getAStarPath(l1.getCell(), new Cell[] { l2.getCell() });
		Assert.assertNotNull("Les deux joueurs doivent être sur la même composante connexe", patj);
	}

	@Test
	public void typeOnlyCustomMapKeepsRandomObstacles() throws Exception {
		// Une carte custom réduite à son type (l'échiquier des tournois d'IA) : obstacles aléatoires,
		// joueurs reliés, et le type imposé même en contexte de test (Nexus sinon)
		Leek l1 = new Leek(1, "Bob", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 0, 0, 0, false, 0, 0, "", 0, "", "", "", 0);
		Leek l2 = new Leek(2, "Martin", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 0, 0, 0, false, 0, 0, "", 0, "", "", "", 0);
		var team1 = new Team();
		var team2 = new Team();
		team1.addEntity(l1);
		team2.addEntity(l2);
		var teams = new ArrayList<Team>();
		teams.add(team1);
		teams.add(team2);
		var custom = JsonNodeFactory.instance.objectNode();
		custom.put("type", 9);

		Map map = Map.generateMap(fight.getState(), com.leekwars.generator.state.State.CONTEXT_TEST, 18, 18, 50, teams, custom);
		Assert.assertEquals(9, map.getType());
		int obst = 0;
		for (int i = 0; i < map.getNbCell(); i++) {
			if (map.getCell(i).getObstacle() > 0) obst++;
		}
		Assert.assertTrue("Des obstacles aléatoires", obst > 0);
		Assert.assertNotNull(map.getAStarPath(l1.getCell(), new Cell[] { l2.getCell() }));
	}

	@Test
	public void chessMapPlacesAFamousPosition() throws Exception {
		// L'échiquier : chaque pièce de la position est un 2x2 sur son carré, les blocs ont la couleur du leur
		Leek l1 = new Leek(1, "Bob", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 0, 0, 0, false, 0, 0, "", 0, "", "", "", 0);
		Leek l2 = new Leek(2, "Martin", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 0, 0, 0, false, 0, 0, "", 0, "", "", "", 0);
		var team1 = new Team();
		var team2 = new Team();
		team1.addEntity(l1);
		team2.addEntity(l2);
		var teams = new ArrayList<Team>();
		teams.add(team1);
		teams.add(team2);
		var custom = JsonNodeFactory.instance.objectNode();
		custom.put("type", 9);

		Map map = Map.generateMap(fight.getState(), com.leekwars.generator.state.State.CONTEXT_GARDEN, 18, 18, 60, teams, custom);
		Assert.assertEquals(9, map.getType());
		int position = map.getId() - 1000;
		Assert.assertTrue("Une position de la liste", position >= 0 && position < com.leekwars.generator.maps.ChessMap.POSITIONS.length);
		int pieces = 0, blocks = 0;
		for (int i = 0; i < map.getNbCell(); i++) {
			Cell c = map.getCell(i);
			if (c.getObstacleSize() == 2) {
				pieces++;
				Assert.assertTrue(c.getObstacle() >= 68 && c.getObstacle() <= 79);
				// Ancrée dans le coin de son carré : x et y du client pairs
				Assert.assertEquals(0, Math.floorMod(c.getX() - 17, 2));
				Assert.assertEquals(0, Math.floorMod(c.getY(), 2));
			} else if (c.getObstacleSize() == 1) {
				blocks++;
				int x = c.getX() - 17, y = c.getY();
				boolean dark = Math.floorMod(Math.floorDiv(x, 2) + Math.floorDiv(y, 2), 2) != 0;
				Assert.assertEquals(dark ? 84 : 83, c.getObstacle());
			}
		}
		String fen = com.leekwars.generator.maps.ChessMap.POSITIONS[position];
		Assert.assertEquals(fen.replaceAll("[0-9/]", "").length(), pieces);
		Assert.assertTrue("Des blocs", blocks > 0);
		Assert.assertNotNull(map.getAStarPath(l1.getCell(), new Cell[] { l2.getCell() }));
		// Chaque position tient entière sur le terrain : toutes ses pièces sont posées
		for (int p = 0; p < com.leekwars.generator.maps.ChessMap.POSITIONS.length; p++) {
			Map m = new Map(18, 18);
			com.leekwars.generator.maps.ChessMap.place(m, p, fight.getState(), 0);
			int count = 0;
			for (int i = 0; i < m.getNbCell(); i++) if (m.getCell(i).getObstacleSize() == 2) count++;
			Assert.assertEquals("position " + p, com.leekwars.generator.maps.ChessMap.POSITIONS[p].replaceAll("[0-9/]", "").length(), count);
		}
	}

	@Test
	public void composanteTest() throws Exception {

		// Le trophée Planqué compare les numéros de composante des cases de départ et
		// d'arrivée d'une téléportation : ils doivent décrire la carte DÉFINITIVE. Une
		// tourelle déblaie les obstacles autour d'elle, donc la numérotation qui la
		// précède est périmée et débloquerait le trophée sur une case accessible à pied.
		for (int run = 0; run < 20; ++run) {

			var team1 = new Team();
			var team2 = new Team();
			team1.addEntity(new Leek(1, "Bob", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 0, 0, 0, false, 0, 0, "", 0, "", "", "", 0));
			team1.addEntity(new Turret());
			team2.addEntity(new Leek(2, "Martin", 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 0, 0, 0, false, 0, 0, "", 0, "", "", "", 0));
			team2.addEntity(new Turret());
			var teams = new ArrayList<Team>();
			teams.add(team1);
			teams.add(team2);

			Map map = Map.generateMap(fight.getState(), 0, 18, 18, 50, teams, null);

			// Composantes recalculées à part, par simple parcours en largeur
			int[] reachable = new int[map.getNbCell()];
			int component = 0;
			for (int i = 0; i < map.getNbCell(); ++i) {
				if (reachable[i] != 0) continue;
				component++;
				var queue = new ArrayDeque<Cell>();
				reachable[i] = component;
				queue.add(map.getCell(i));
				while (!queue.isEmpty()) {
					Cell cell = queue.poll();
					for (int[] dir : new int[][] { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } }) {
						Cell next = map.getCell(cell.getX() + dir[0], cell.getY() + dir[1]);
						if (next == null || next.isWalkable() != map.getCell(i).isWalkable()) continue;
						if (reachable[next.getId()] != 0) continue;
						reachable[next.getId()] = component;
						queue.add(next);
					}
				}
			}

			for (int i = 0; i < map.getNbCell(); ++i) {
				for (int j = i + 1; j < map.getNbCell(); ++j) {
					Assert.assertEquals("cases " + i + " et " + j,
						reachable[i] == reachable[j],
						map.getCell(i).getComposante() == map.getCell(j).getComposante());
				}
			}
		}
	}

	@Test
	public void astar2Test() throws Exception {

		// On génère une map sans obstacles
		Map map = Map.generateMap(fight.getState(), 0, 18, 18, 100, new ArrayList<Team>(), null);

		long start = System.nanoTime();

		for (int i = 0; i < 1000; ++i) {

			ArrayList<Cell> ends = new ArrayList<Cell>();
			ends.add(map.getCell((int) Math.floor(Math.random() * 613)));
			Cell c = map.getCell((int) Math.floor(Math.random() * 613));

			List<Cell> path = map.getAStarPath(c, ends, null);
			System.out.println(path != null ? path.size() : 0);
		}

		System.out.println("astar time : " + ((System.nanoTime() - start) / 1000000) + " ms");

		/*
		 * start = System.nanoTime(); // List<Cell> path2 =
		 * Pathfinding.getAStarPath(c, ends, null); System.out.println(
		 * "Old A* : " + (System.nanoTime() - start));
		 *
		 * start = System.nanoTime(); // List<Cell> path3 =
		 * Pathfinding.getAStarPath(c, ends, null); System.out.println(
		 * "Old A* : " + (System.nanoTime() - start));
		 *
		 * /* if(path2 != null) System.out.println("Len : " + path2.size());
		 *
		 * if(path != null) map.drawMap(path); else map.drawMap(); if(path2 !=
		 * null){ try{ Thread.sleep(5000); map.drawMap(path2); } catch(Exception
		 * e){ // handle exception } }
		 */

	}

	/**
	 * BFS de référence : sur une grille à coût unitaire, il rend la longueur du
	 * plus court chemin garantie (oracle indépendant de l'A*). Renvoie -1 si
	 * aucun chemin. Longueur = nombre de pas (exclut la case de départ), comme
	 * getAStarPath().size().
	 */
	private int bfsShortestLength(Map map, Cell start, Cell end) {
		if (start == end)
			return 0;
		int n = map.getNbCell();
		int[] dist = new int[n];
		java.util.Arrays.fill(dist, -1);
		java.util.ArrayDeque<Cell> queue = new java.util.ArrayDeque<>();
		dist[start.getId()] = 0;
		queue.add(start);
		while (!queue.isEmpty()) {
			Cell u = queue.poll();
			if (u == end)
				return dist[u.getId()];
			for (Cell c : map.getCellsAround(u)) {
				if (c == null || !c.isWalkable() || dist[c.getId()] != -1)
					continue;
				dist[c.getId()] = dist[u.getId()] + 1;
				queue.add(c);
			}
		}
		return -1;
	}

	/**
	 * Régression : moveTowardCell(300) depuis la 409 empruntait un
	 * détour de 12 pas au lieu du chemin optimal de 10, si bien que le poireau
	 * n'atteignait jamais sa cible. Cause : java.util.PriorityQueue n'a pas de
	 * decrease-key, donc l'A* fermait une case avec un coût sous-optimal.
	 * On rejoue le layout réel d'un combat (obstacles de la carte +
	 * cases occupées par les entités) et on exige que l'A* rende bien la
	 * longueur minimale (celle du BFS).
	 */
	@Test
	public void astarShortestPathIssue4744() throws Exception {
		Map map = new Map(18, 18);
		// Cases bloquées au moment de l'action : obstacles de la carte + entités.
		int[] blocked = {
			3, 4, 12, 32, 39, 64, 65, 70, 72, 79, 83, 85, 94, 99, 128,
			136, 142, 147, 152, 154, 155, 180, 183, 186, 194, 195, 207, 222, 223, 234,
			237, 240, 248, 249, 251, 252, 274, 293, 295, 313, 319, 322, 327, 328, 337,
			339, 340, 342, 345, 353, 372, 380, 386, 391, 396, 405, 407, 431, 435, 442,
			443, 445, 447, 453, 455, 459, 472, 485, 509, 518, 521, 546, 582, 585, 610,
			612
		};
		for (int id : blocked)
			map.getCell(id).setWalkable(false);

		Cell start = map.getCell(409);
		Cell end = map.getCell(300);
		Assert.assertTrue("409 doit être franchissable", start.isWalkable());
		Assert.assertTrue("300 doit être franchissable", end.isWalkable());

		int optimal = bfsShortestLength(map, start, end);
		Assert.assertTrue("Un chemin 409->300 doit exister", optimal > 0);

		List<Cell> path = map.getAStarPath(start, new Cell[] { end });
		Assert.assertNotNull("L'A* doit trouver un chemin 409->300", path);
		Assert.assertEquals("409->300 arrive bien sur la 300", 300, path.get(path.size() - 1).getId());
		// Avant le correctif : 12 pas (détour), le BFS en donne 10.
		Assert.assertEquals("L'A* doit rendre le plus court chemin", optimal, path.size());
	}

	/**
	 * Propriété générale (fuzz déterministe) : sur des
	 * milliers de layouts d'obstacles aléatoires, getAStarPath() doit TOUJOURS
	 * rendre un chemin de longueur minimale, comparé au BFS de référence.
	 */
	@Test
	public void astarAlwaysReturnsShortestPathFuzz() throws Exception {
		java.util.Random rng = new java.util.Random(4744); // seed figée = déterministe
		int suboptimal = 0, tested = 0;
		for (int iter = 0; iter < 400; iter++) {
			Map map = new Map(18, 18);
			int n = map.getNbCell();
			// 15 % à 40 % d'obstacles, comme le fuzz du rapport.
			double density = 0.15 + rng.nextDouble() * 0.25;
			for (int i = 0; i < n; i++) {
				if (rng.nextDouble() < density)
					map.getCell(i).setWalkable(false);
			}
			for (int p = 0; p < 6; p++) {
				Cell a = map.getCell(rng.nextInt(n));
				Cell b = map.getCell(rng.nextInt(n));
				if (a == b || !a.isWalkable() || !b.isWalkable())
					continue;
				int bfs = bfsShortestLength(map, a, b);
				List<Cell> path = map.getAStarPath(a, new Cell[] { b });
				tested++;
				if (bfs < 0) {
					Assert.assertNull("Pas de chemin BFS => A* doit rendre null (" + a.getId() + "->" + b.getId() + ")", path);
				} else {
					Assert.assertNotNull("Chemin BFS existe => A* doit en trouver un (" + a.getId() + "->" + b.getId() + ")", path);
					if (path.size() != bfs) {
						suboptimal++;
						System.out.println("Sous-optimal " + a.getId() + "->" + b.getId() + " : A*=" + path.size() + " BFS=" + bfs);
					}
				}
			}
		}
		System.out.println("Fuzz A* : " + tested + " trajets testés, " + suboptimal + " sous-optimaux");
		Assert.assertEquals("Aucun chemin ne doit être sous-optimal", 0, suboptimal);
	}

	@Test
	public void repelDistanceTest() throws Exception {
		Map map = new Map(18, 18);

		Cell caster = map.getCell(5, 0);
		Cell entity = map.getCell(6, 0); // juste à côté, direction +x

		// Repoussée de 3 cases : l'entité s'éloigne du lanceur d'exactement 3 cases
		Cell destination = map.getRepelLastAvailableCell(entity, caster, 3);
		Assert.assertEquals(9, destination.getX());
		Assert.assertEquals(0, destination.getY());

		// Distance 0 : aucun déplacement
		Assert.assertEquals(entity, map.getRepelLastAvailableCell(entity, caster, 0));

		// Même case que le lanceur : pas de direction, aucun déplacement
		Assert.assertEquals(caster, map.getRepelLastAvailableCell(caster, caster, 3));
	}

	@Test
	public void repelStopsOnObstacleTest() throws Exception {
		Map map = new Map(18, 18);

		Cell caster = map.getCell(5, 0);
		Cell entity = map.getCell(6, 0);
		map.getCell(8, 0).setObstacle(1, 1); // barrage à 2 cases

		// La repoussée s'arrête devant l'obstacle au lieu de le traverser
		Cell destination = map.getRepelLastAvailableCell(entity, caster, 3);
		Assert.assertEquals(7, destination.getX());
	}

	private static Attack lineAttack(int minRange) {
		return new Attack(minRange, 6, (byte) Attack.LAUNCH_TYPE_LINE, (byte) Area.TYPE_SINGLE_CELL, true,
			JsonNodeFactory.instance.arrayNode(), Attack.TYPE_CHIP, 0, -1);
	}

	@Test
	public void lineCastCellsListTargetOnceTest() throws Exception {
		Map map = new Map(18, 18);
		Cell target = map.getCell(map.getNbCell() / 2); // centre de la carte
		List<Cell> none = List.of();

		// Lancer en ligne utilisable sur soi (portée 0 à 6, comme Sérum ou Affranchissement) :
		// la cible d'abord, une seule fois, puis 6 cases dans chacune des 4 directions
		List<Cell> cells = map.getPossibleCastCellsForTarget(lineAttack(0), target, none);
		Assert.assertEquals(target, cells.get(0));
		Assert.assertEquals(25, cells.size());

		// Un obstacle à 1 case coupe toute sa direction, et seulement elle
		map.getCell(target.getX() - 1, target.getY()).setObstacle(1, 1);
		Assert.assertEquals(19, map.getPossibleCastCellsForTarget(lineAttack(0), target, none).size());

		// Portée minimale 1 : la cible n'est plus une case de lancer
		Assert.assertFalse(map.getPossibleCastCellsForTarget(lineAttack(1), target, none).contains(target));
	}
}
