package com.leekwars.generator.maps;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JFrame;
import javax.swing.JLabel;

import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.leekwars.generator.area.Area;
import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.State;
import com.leekwars.generator.state.Team;
import com.leekwars.generator.Generator;

public class Map {

	public final static byte NORTH = 0;// NE
	public final static byte EAST = 1;// SE
	public final static byte SOUTH = 2;// SO
	public final static byte WEST = 3;// NO

	private final static boolean DEBUG = false;

	private final int id;
	private final List<Cell> cells;
	private final int height;
	private final int width;
	private final int nb_cells;
	private int type;
	private final Cell[][] coord;
	private Cell[] mObstacles = null;
	private int min_x = -1;
	private int max_x = -1;
	private int min_y = -1;
	private int max_y = -1;
	private ObjectNode custom_map;
	private HashMap<Entity, Cell> cellByEntity = new HashMap<>();
	// Entité de chaque case, par id de case : lue à chaque case visitée par les chemins (A*, portée),
	// une HashMap y coûtait plusieurs % d'un combat
	private final Entity[] entityByCell;
	private ArrayNode pattern;
	private State state;
	private int astarRun = 0;
	// Cases parcourues par les recherches de chemin (A*, parcours en largeur) depuis la création de la
	// carte : leur travail réel, que les fonctions de combat facturent par différence
	private long searchedCells = 0;
	// Tas de l'A* : l'algorithme de java.util.PriorityQueue de JDK 25, recopié pour figer l'ordre des
	// égalités (donc les chemins et la relecture des combats) quoi que fasse le JDK ensuite, sur des
	// poids entiers et des tableaux réutilisés d'une recherche à l'autre. Une seule recherche à la
	// fois par carte, comme les marques astarRun des cases
	private Cell[] heapCells = new Cell[64];
	private int[] heapWeights = new int[64];
	private int heapSize = 0;

	public static Map generateMap(State state, int context, int width, int height, int obstacles_count, List<Team> teams, ObjectNode custom_map) {

		boolean valid = false;
		int nb = 0;
		Map map = null;

		// Une carte custom sans obstacles ne fait qu'imposer son type (`type`) : obstacles et positions
		// sont tirés comme une carte aléatoire (ex. l'échiquier des tournois d'IA).
		boolean typeOnly = custom_map != null && !custom_map.has("obstacles") && custom_map.has("type");

		if (custom_map != null && !typeOnly) {

			int mapId = custom_map.hasNonNull("id") ? custom_map.get("id").intValue() : 0;
			map = new Map(width, height, mapId);
			map.custom_map = custom_map;
			map.pattern = (ArrayNode) custom_map.get("pattern");
			map.state = state;

			ObjectNode obstacles = (ObjectNode) custom_map.get("obstacles");
			ArrayNode team1 = (ArrayNode) custom_map.get("team1");
			ArrayNode team2 = (ArrayNode) custom_map.get("team2");

			// Obstacles
			map.placeObstacles(obstacles);

			// Set entities positions
			for (int t = 0; t < teams.size(); ++t) {
				int pos = 0;
				for (Entity l : teams.get(t).getEntities()) {
					if (l.isDead()) continue;
					// Random cell
					Cell c;
					if (map.id != 0 && l.getInitialCell() != null) {
						c = map.getCell(l.getInitialCell());
					} else {
						if (teams.size() == 2) { // 2 teams : 2 sides
							c = map.getRandomCell(state, t == 0 ? 1 : 4);
						} else { // 2+ teams : random
							c = map.getRandomCell(state);
						}
						// User custom cell?
						if (t < 2) {
							ArrayNode team = t == 0 ? team1 : team2;
							if (team != null) {
								if (pos < team.size()) {
									int cell_id = team.get(pos++).intValue();
									if (cell_id >= 0 && cell_id < map.nb_cells) {
										c = map.getCell(cell_id);
									}
								}
							}
						}
					}
					// Case choisie occupée ou bloquée (deux poireaux sur la même case, obstacle) :
					// une case libre plutôt qu'une entité vivante sans case, qui ferait planter
					// tout calcul de distance pendant le combat.
					if ((c == null || !c.available(map)) && teams.size() == 2) {
						c = map.getRandomCell(state, t == 0 ? 1 : 4);
					}
					if (c == null || !c.available(map)) {
						c = map.getRandomCell(state);
					}
					if (c != null && c.available(map)) {
						map.setEntity(l, c);
					}
				}
			}

			map.computeComposantes();

		} else {

			// L'échiquier : la position d'une partie célèbre, la même à chaque nouvel essai
			int chess = typeOnly && custom_map.get("type").intValue() == ChessMap.TYPE ? ChessMap.pick(state) : -1;

			while (!valid && nb++ < 63) {

				map = new Map(width, height, chess >= 0 ? ChessMap.ID_BASE + chess : 0);
				map.state = state;

				if (chess >= 0) ChessMap.place(map, chess, state, obstacles_count / 3);
				else for (int i = 0; i < obstacles_count; i++) {
					Cell c = map.getCell(state.getRandom().getInt(0, map.getNbCell()));
					if (c != null && c.available(map)) {
						int size = state.getRandom().getInt(1, 2);
						int type = state.getRandom().getInt(0, 2);
						if (size == 2) {
							Cell c2 = map.getCellByDir(c, Pathfinding.EAST);
							Cell c3 = map.getCellByDir(c, Pathfinding.SOUTH);
							Cell c4 = map.getCellByDir(c3, Pathfinding.EAST);
							if (c2 == null || c3 == null || c4 == null || !c2.available(map) || !c3.available(map) || !c4.available(map))
								size = 1;
							else {
								c2.setObstacle(0, -1);
								c3.setObstacle(0, -2);
								c4.setObstacle(0, -3);
							}
						}
						c.setObstacle(type, size);
					}
				}
				ArrayList<Entity> leeks = new ArrayList<Entity>();

				// Set entities positions
				for (int t = 0; t < teams.size(); ++t) {

					for (Entity l : teams.get(t).getEntities()) {

						Cell c;
						if (state.getType() == State.TYPE_BATTLE_ROYALE) { // BR : random

							c = map.getRandomCell(state);

						} else { // 2 sides

							if (state.getType() == State.TYPE_CHEST_HUNT) {
								// Chest hunt: chests at center (distance <= 5), players around (distance >= 10)
								if (l.getType() == Entity.TYPE_CHEST) {
									c = map.getRandomCellNearCenter(state, 3);
								} else {
									c = map.getRandomCellAwayFromCenter(state, 12);
								}
							} else if (l.getType() == Entity.TYPE_CHEST) {
								// Classic chests: equal distance between teams
								boolean team0HasCells = state.getTeamEntities(0).stream().anyMatch(e -> e.getCell() != null);
								boolean team1HasCells = teams.size() > 1 && state.getTeamEntities(1).stream().anyMatch(e -> e.getCell() != null);
								c = (team0HasCells && team1HasCells) ? map.getCellEqualDistance(state) : map.getRandomCell(state);
							} else {
								c = map.getRandomCell(state, t == 0 ? 1 : 4);
							}
						}
						if (c == null) continue;

						map.setEntity(l, c);
						leeks.add(l);

						// If turret, remove obstacles 5 cells around
						if (l.getType() == Entity.TYPE_TURRET) {
							for (Cell cell : map.getCellsInCircle(c, 5)) {
								// Sur l'échiquier, une pièce touchée part en entier (jamais à moitié)
								map.removeObstacle(chess >= 0 ? map.obstacleAnchor(cell) : cell);
							}
						}
					}
				}

				// Les tourelles viennent peut-être de déblayer des obstacles : on ne
				// numérote les composantes qu'une fois la carte définitive.
				map.computeComposantes();

				// Check paths
				valid = true;
				if (leeks.size() > 0) {
					int composante = map.getEntityCell(leeks.get(0)).getComposante();
					for (int i = 1; i < leeks.size(); i++) {
						if (composante != map.getEntityCell(leeks.get(i)).getComposante()) {
							valid = false;
							break;
						}
					}
				}
			}
		}

		// Generate type (tiré dans tous les cas : la suite aléatoire des combats ne bouge pas)
		map.setType(state.getRandom().getInt(0, 4));

		if (typeOnly) {
			map.setType(custom_map.get("type").intValue());
		} else if (context == State.CONTEXT_TEST) {
			map.setType(-1); // Nexus
		} else if (context == State.CONTEXT_TOURNAMENT) {
			map.setType(5); // Arena
		} else if (custom_map != null && custom_map.has("type")) {
			map.setType(custom_map.get("type").intValue());
		}
		// map.drawMap();
		return map;
	}

	/**
	 * Pose les obstacles d'une carte fixe ({cellule: id d'obstacle}). Publique pour le worker,
	 * qui place des entités sur une carte fixe avant le combat.
	 */
	public void placeObstacles(ObjectNode obstacles) {
		for (var c : obstacles.properties()) {
			try {
				int cell_id = Integer.parseInt(c.getKey());
				Cell cell = getCell(cell_id);
				// Une map de test peut garder des obstacles hors de la grille : rien à poser
				if (cell != null && cell.available(this)) {
					if (c.getValue().isBoolean()) {
						cell.setObstacle(1, 1);
					} else {
						int id = c.getValue().intValue();
						ObstacleInfo info = ObstacleInfo.get(id);
						if (info == null) {
							// Marqueur générique de l'éditeur de map de test (valeur 1)
							// ou id d'obstacle inconnu : obstacle de taille 1 par défaut.
							cell.setObstacle(1, 1);
						} else {
							// Toute l'emprise est vérifiée avant d'en marquer une case : un obstacle
							// qui déborde de la grille est ignoré en entier, pas posé à moitié.
							Cell[] covered = coveredCells(cell, info.size);
							if (covered != null) {
								cell.setObstacle(id, info.size);
								for (int i = 0; i < covered.length; i++) {
									// Un 2x2 numérote ses trois cases (est -1, sud -2, sud-est -3)
									covered[i].setObstacle(0, info.size == 2 ? -1 - i : -1);
								}
							}
						}
					}
				}
			} catch (Exception e) {
				// Obstacle de map custom malforme : on saute cet obstacle (resilience)
				// mais on remonte l'erreur a la table au lieu de la cracher sur stdout.
				Generator.reportException(e);
			}
		}
	}

	public Map(int width, int height) {
		this(width, height, 0);
	}

	public Map(int width, int height, int id) {

		this.width = width;
		this.height = height;
		this.id = id;

		nb_cells = (width * 2 - 1) * height - (width - 1);
		entityByCell = new Entity[nb_cells];

		cells = new ArrayList<Cell>(nb_cells);
		for (int i = 0; i < nb_cells; i++) {
			Cell c = new Cell(this, i, cells);
			cells.add(c);
			if (min_x == -1 || c.getX() < min_x)
				min_x = c.getX();
			if (max_x == -1 || c.getX() > max_x)
				max_x = c.getX();
			if (min_y == -1 || c.getY() < min_y)
				min_y = c.getY();
			if (max_y == -1 || c.getY() > max_y)
				max_y = c.getY();

		}
		int sx = max_x - min_x + 1;
		int sy = max_y - min_y + 1;
		coord = new Cell[sx][sy];
		for (int i = 0; i < nb_cells; i++) {
			Cell c = cells.get(i);
			coord[c.getX() - min_x][c.getY() - min_y] = c;
		}
		for (Cell c : cells) c.around = computeCellsAround(c);
	}

	public Map(Map map, State state) {
		this.id = map.id;
		this.width = map.width;
		this.height = map.height;
		this.nb_cells = map.nb_cells;
		this.cells = map.cells;
		this.coord = map.coord;
		this.min_x = map.min_x;
		this.max_x = map.max_x;
		this.min_y = map.min_y;
		this.max_y = map.max_y;
		// Les cases sont partagées : leurs marques d'A* viennent des recherches de l'original
		this.astarRun = map.astarRun;
		this.entityByCell = new Entity[nb_cells];
		for (var entry : map.cellByEntity.entrySet()) {
			var entity = state.getEntity(entry.getKey().getFId());
			this.cellByEntity.put(entity, entry.getValue());
			putEntity(entry.getValue(), entity);
		}
	}

	public void setEntity(Entity entity, Cell cell) {
		putEntity(cell, entity);
		this.cellByEntity.put(entity, cell);
		entity.setCell(cell);
	}

	public void moveEntity(Entity entity, Cell cell) {
		var oldCell = this.cellByEntity.remove(entity);
		putEntity(oldCell, null);
		putEntity(cell, entity);
		this.cellByEntity.put(entity, cell);
		entity.setCell(cell);
	}

	public void removeEntity(Entity entity) {
		var cell = this.cellByEntity.remove(entity);
		putEntity(cell, null);
		entity.setCell(null);
	}

	public void invertEntities(Entity entity1, Entity entity2) {
		var cell1 = this.cellByEntity.get(entity1);
		var cell2 = this.cellByEntity.get(entity2);
		this.cellByEntity.put(entity1, cell2);
		this.cellByEntity.put(entity2, cell1);
		putEntity(cell1, entity2);
		putEntity(cell2, entity1);
		entity1.setCell(cell2);
		entity2.setCell(cell1);
	}

	public int getNbCell() {
		return nb_cells;
	}

	public int getType() {
		return type;
	}

	public void setType(int type) {
		this.type = type;
	}

	public Cell getCell(int id) {
		if (id < 0 || id >= cells.size())
			return null;
		return cells.get(id);
	}

	public List<Cell> getCells() {
		return cells;
	}

	public Cell getCell(int x, int y) {
		// Hors carte : cas courant des zones et des fuites en bord de carte, une exception rattrapée
		// par case s'y paierait en microsecondes
		if (x < min_x || x > max_x || y < min_y || y > max_y) {
			return null;
		}
		return coord[x - min_x][y - min_y];
	}

	/**
	 * Cases couvertes par un obstacle de taille `size` ancré en `anchor`, hors ancrage, dans
	 * l'ordre de marquage. Null si l'une d'elles sort de la grille, ou pour une taille inconnue :
	 * l'obstacle n'est alors pas posé du tout.
	 */
	Cell[] coveredCells(Cell anchor, int size) {
		Cell[] cells;
		switch (size) {
			case 1:
				return new Cell[0];
			case 2: {
				Cell south = getCellByDir(anchor, Pathfinding.SOUTH);
				cells = new Cell[] { getCellByDir(anchor, Pathfinding.EAST), south, getCellByDir(south, Pathfinding.EAST) };
				break;
			}
			case 3: {
				cells = new Cell[8];
				int i = 0;
				for (int x = -1; x <= 1; ++x) {
					for (int y = -1; y <= 1; ++y) {
						if (x != 0 || y != 0)
							cells[i++] = getNextCell(anchor, x, y);
					}
				}
				break;
			}
			case 4:
				cells = new Cell[] { getNextCell(anchor, -3, 0) };
				break;
			case 5:
				// [[0, -1], [0, 0], [0, 3], [2, -1], [2, 0], [2, 3]]
				cells = new Cell[] {
					getNextCell(anchor, 0, -1), getNextCell(anchor, 0, 3),
					getNextCell(anchor, 2, -1), getNextCell(anchor, 2, 0), getNextCell(anchor, 2, 3)
				};
				break;
			default:
				return null;
		}
		for (Cell c : cells) {
			if (c == null) return null;
		}
		return cells;
	}

	public Cell getNextCell(Cell cell, int dx, int dy) {
		return getCell(cell.x + dx, cell.y + dy);
	}

	public Cell[] getObstacles() {
		if (mObstacles == null) {
			ArrayList<Cell> obstacles = new ArrayList<Cell>();
			for (Cell c : cells) {
				if (!c.isWalkable())
					obstacles.add(c);
			}
			mObstacles = new Cell[obstacles.size()];
			for (int i = 0; i < obstacles.size(); i++) {
				mObstacles[i] = obstacles.get(i);
			}
		}
		return mObstacles;
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	public void clear() {
		for (Cell c : cells) {
			c.setObstacle(0, 0);
			c.setWalkable(true);
		}
	}

	/**
	 * Case libre tirée au hasard, null si la carte n'en a aucune. Au plus 66 tirages (la borne haute
	 * de getInt est incluse : nb_cells, hors carte, est retiré) ; s'ils tombent tous sur une case
	 * prise, la première case libre en partant du dernier tirage. Les tirages restent ceux d'avant
	 * le repli, pour que les combats déjà joués se rejouent à l'identique.
	 */
	public Cell getRandomCell(State state) {
		int id = 0;
		for (int nb = 0; nb <= 65; nb++) {
			id = state.getRandom().getInt(0, nb_cells);
			var cell = getCell(id);
			if (cell != null && cell.available(this)) return cell;
		}
		return firstAvailableCell(id, null);
	}

	/** Comme getRandomCell(state), dans la bande `part` (1 à 4) de la largeur de la carte, puis sur toute la carte. */
	public Cell getRandomCell(State state, int part) {
		int id = 0;
		for (int nb = 0; nb <= 65; nb++) {
			id = randomCellIdInPart(state, part);
			var cell = getCell(id);
			if (cell != null && cell.available(this)) return cell;
		}
		var cell = firstAvailableCell(id, part);
		return cell != null ? cell : firstAvailableCell(id, null);
	}

	private int randomCellIdInPart(State state, int part) {
		int y = state.getRandom().getInt(0, height - 1);
		int x = state.getRandom().getInt(0, width / 4);
		return y * (width * 2 - 1) + (part - 1) * width / 4 + x;
	}

	/** Première case libre à partir de `from` (en boucle), dans la bande `part` si non null. */
	private Cell firstAvailableCell(int from, Integer part) {
		int start = Math.floorMod(from, nb_cells);
		for (int i = 0; i < nb_cells; i++) {
			int id = (start + i) % nb_cells;
			var cell = getCell(id);
			if (cell != null && cell.available(this) && (part == null || inPart(id, part))) return cell;
		}
		return null;
	}

	/** La case `id` est-elle une de celles que randomCellIdInPart peut tirer. */
	private boolean inPart(int id, int part) {
		int row = width * 2 - 1;
		int x = id % row - (part - 1) * width / 4;
		return id / row <= height - 1 && x >= 0 && x <= width / 4;
	}

	public Cell getCellEqualDistance(State state) {
		// Cellule à distance éguale des deux équipes
		var possible = new ArrayList<Cell>();
		for (var cell : cells) {
			if (cell.available(this) && Math.abs(getDistanceWithTeam(state, 0, cell) - getDistanceWithTeam(state, 1, cell)) < 2) {
				possible.add(cell);
			}
		}
		if (possible.size() > 0) {
			int i = state.getRandom().getInt(0, possible.size() - 1);
			return possible.get(i);
		}
		return getRandomCell(state);
	}

	public List<Cell> getCellsEqualDistance(Cell cell1, Cell cell2) {
		var result = new ArrayList<Cell>();
		for (var cell : cells) {
			if (cell.isWalkable() && Math.abs(Pathfinding.getCaseDistance(cell, cell1) - Pathfinding.getCaseDistance(cell, cell2)) < 2) {
				result.add(cell);
			}
		}
		return result;
	}

	public int getDistanceWithTeam(State state, int team, Cell cell) {
		int min = Integer.MAX_VALUE;
		for (var entity : state.getTeamEntities(team)) {
			int d = Pathfinding.getCaseDistance(entity.getCell(), cell);
			if (d < min) {
				min = d;
			}
		}
		return min;
	}

	public Cell getTeamBarycenter(State state, int team) {
		int tx = 0;
		int ty = 0;
		var entities = state.getTeamEntities(team);
		for (var entity : entities) {
			tx += entity.getCell().x;
			ty += entity.getCell().y;
		}
		return getCell(tx / entities.size(), ty / entities.size());
	}

	public Cell getRandomCellNearCenter(State state, int maxDistance) {
		Cell center = getCell(nb_cells / 2);
		var possible = new ArrayList<Cell>();
		for (var cell : cells) {
			if (cell.available(this) && Pathfinding.getCaseDistance(cell, center) <= maxDistance) {
				possible.add(cell);
			}
		}
		if (possible.size() > 0) {
			return possible.get(state.getRandom().getInt(0, possible.size() - 1));
		}
		return getRandomCell(state);
	}

	public Cell getRandomCellAwayFromCenter(State state, int minDistance) {
		Cell center = getCell(nb_cells / 2);
		var possible = new ArrayList<Cell>();
		for (var cell : cells) {
			if (cell.available(this) && Pathfinding.getCaseDistance(cell, center) >= minDistance) {
				possible.add(cell);
			}
		}
		if (possible.size() > 0) {
			return possible.get(state.getRandom().getInt(0, possible.size() - 1));
		}
		return getRandomCell(state);
	}

	/**
	 * Numérote les composantes connexes : deux cellules portent le même numéro si et
	 * seulement si on passe de l'une à l'autre en ne traversant que des cellules de
	 * même nature (toutes marchables, ou toutes obstacles).
	 *
	 * À rappeler après toute modification de la marchabilité (les obstacles retirés
	 * autour d'une tourelle, par exemple) : le trophée Planqué compare ces numéros, et
	 * un numéro périmé le débloque sur une case parfaitement accessible à pied.
	 */
	public void computeComposantes() {
		var connexe = new int[this.coord.length][this.coord[0].length];
		for (var column : connexe) {
			Arrays.fill(column, 0); // 0 = pas encore visitée
		}
		int ni = 0;
		var stack = new ArrayDeque<Cell>();
		for (var start : this.cells) {
			if (connexe[start.getX() - this.min_x][start.getY() - this.min_y] != 0) {
				continue;
			}
			ni++;
			connexe[start.getX() - this.min_x][start.getY() - this.min_y] = ni;
			stack.push(start);
			while (!stack.isEmpty()) {
				var cell = stack.pop();
				for (var dir : COMPOSANTE_NEIGHBORS) {
					var next = getCell(cell.getX() + dir[0], cell.getY() + dir[1]);
					if (next == null || next.isWalkable() != start.isWalkable()) continue;
					if (connexe[next.getX() - this.min_x][next.getY() - this.min_y] != 0) continue;
					connexe[next.getX() - this.min_x][next.getY() - this.min_y] = ni;
					stack.push(next);
				}
			}
		}
		for (var cell : this.cells) {
			cell.composante = connexe[cell.getX() - this.min_x][cell.getY() - this.min_y];
		}
	}

	private final static int[][] COMPOSANTE_NEIGHBORS = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };

	public void drawMap() {
		drawMap(new ArrayList<Cell>());
	}

	public void drawMap(List<Cell> area) {

		int WIDTH = 1300;
		int HEIGHT = 1300;

		BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
		Graphics2D g2d = (Graphics2D) img.getGraphics();
		var f = new Font("Roboto", Font.BOLD, 12);
		g2d.setFont(f);
		g2d.setBackground(Color.WHITE);
		g2d.clearRect(0, 0, WIDTH, HEIGHT);

		int larg = WIDTH / (max_x - min_x + 1);
		int lng = HEIGHT / (max_y - min_y + 1);

		for (int x = 0; x <= (max_x - min_x); x++) {
			g2d.drawLine(x * larg, 0, x * larg, WIDTH);
		}
		for (int y = 0; y <= (max_y - min_y); y++) {
			g2d.drawLine(0, y * lng, HEIGHT, y * lng);
		}
		for (int x = 0; x <= (max_x - min_x); x++) {
			for (int y = 0; y <= (max_y - min_y); y++) {
				Cell c = getCell(x + min_x, y + min_y);
				if (c != null) {
					var textColor = Color.BLACK;
					if (c.getPlayer(this) != null) {
						textColor = Color.WHITE;
						if (c.getPlayer(this).getTeam() == 0) {
							g2d.setColor(Color.BLUE);
						} else {
							g2d.setColor(Color.RED);
						}
					} else if (area.contains(c)) {
						if (c.available(this)) {
							g2d.setColor(Color.GREEN);
						} else {
							g2d.setColor(Color.ORANGE);
						}
					} else if (!c.available(this)) {
						g2d.setColor(Color.GRAY);
					} else {
						g2d.setColor(Color.LIGHT_GRAY);
					}
					g2d.fillRect(x * larg + 1, y * lng + 1, larg - 1, lng - 1);

					g2d.setColor(textColor);
					// g2d.drawString((c.getX() - 17) + "," + c.getY(), x * larg + 2, y * lng + 15);
					g2d.drawString(c.getId() + " ", x * larg + 6, y * lng + 24);
					// g2d.drawString(c.getComposante() + "", x * larg + 2, y * lng + 30);
				}
			}
		}

		try {
			ImageIO.write(img, "png", new File("Img.png"));
		} catch (IOException e) {
			e.printStackTrace();
		}

		JFrame frame = new JFrame("Leek Wars map");
		frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
		frame.getContentPane().add(new JLabel(new ImageIcon(img)), BorderLayout.CENTER);
		frame.pack();
		frame.setLocationRelativeTo(null);
		frame.setVisible(true);
		frame.addKeyListener(new KeyListener() {
			@Override
			public void keyPressed(KeyEvent arg0) {
				System.exit(0);
			}
			@Override
			public void keyReleased(KeyEvent arg0) {}
			@Override
			public void keyTyped(KeyEvent arg0) {}
		});
	}

	public void drawPath(List<Cell> path, Cell start, Cell end) {
		String GREEN = "\033[0;32m";
		String END_COLOR = "\033[0m";

		System.out.print("Draw path: [");
		for (Cell c : path) System.out.print(c.getId() + " -> ");
		System.out.println("] length " + path.size());
		int sx = (width - 1) * 2 + 1;
		int sy = (width - 1) * 2 + 1;

		for (int x = 0; x < sx; ++x) {
			for (int y = 0; y < sy; ++y) {
				Cell c = coord[y][x];
				boolean inPath = path.contains(c);
				if (c == null) {
					System.out.print("  ");
				} else if (c == start) {
					System.out.print("S ");
				} else if (c == end) {
					System.out.print("E ");
				} else if (inPath) {
					System.out.print(GREEN + "▓▓" + END_COLOR);
				} else if (c.isWalkable()) {
					System.out.print("░░");
				} else {
					System.out.print("▓▓");
				}
			}
			System.out.println("");
		}
	}

	/**
	 * Les positions sur le terrain ont changé, on clear le cache de path
	 */
	public void positionChanged() {
//		mPathCache.clear();
	}

	public List<Cell> getPathBetween(Cell start, Cell end, List<Cell> cells_to_ignore) {
		if (start == null || end == null)
			return null;
		/*
		String key = start.getId() + "__" + end.getId();
		if (cells_to_ignore != null) {
			for (Cell c1 : cells_to_ignore) {
				if (c1 == null)
					continue;
				key += "_" + c1.getId();
			}
		}
		if (mPathCache.containsKey(key)) {
			return mPathCache.get(key);
		}
		*/
		List<Cell> r = getAStarPath(start, new Cell[] { end }, cells_to_ignore);
//		mPathCache.put(key, r);
		return r;
	}

	private List<Cell> getCellsInCircle(Cell cell, int radius) {
		List<Cell> cells = new ArrayList<>();
		for (int x = cell.x - radius; x <= cell.x + radius; ++x) {
			for (int y = cell.y - radius; y <= cell.y + radius; ++y) {
				Cell c = getCell(x, y);
				if (c != null) cells.add(c);
			}
		}
		return cells;
	}

	/** Case d'ancrage de l'obstacle qui couvre `cell` (elle-même hors d'un 2x2). */
	Cell obstacleAnchor(Cell cell) {
		return switch (cell.getObstacleSize()) {
			case -1 -> getCellByDir(cell, Pathfinding.WEST);
			case -2 -> getCellByDir(cell, Pathfinding.NORTH);
			case -3 -> getCellByDir(getCellByDir(cell, Pathfinding.WEST), Pathfinding.NORTH);
			default -> cell;
		};
	}

	private void removeObstacle(Cell cell) {
		if (cell.getObstacleSize() > 0) {
			if (cell.getObstacleSize() == 2) {
				Cell c2 = getCellByDir(cell, Pathfinding.EAST);
				Cell c3 = getCellByDir(cell, Pathfinding.SOUTH);
				Cell c4 = getCellByDir(c3, Pathfinding.EAST);
				c2.setObstacle(0, 0);
				c2.setWalkable(true);
				c3.setObstacle(0, 0);
				c3.setWalkable(true);
				c4.setObstacle(0, 0);
				c4.setWalkable(true);
			}
			cell.setObstacle(0, 0);
			cell.setWalkable(true);
		}
	}

	public boolean isCustom() {
		return custom_map != null;
	}

	public Entity getEntity(Cell cell) {
		return isOwnCell(cell) ? entityByCell[cell.getId()] : null;
	}

	private void putEntity(Cell cell, Entity entity) {
		if (isOwnCell(cell)) entityByCell[cell.getId()] = entity;
	}

	/**
	 * Une case de cette carte (ou d'une de ses copies, qui partagent ses cases) : une case d'une autre
	 * carte n'a pas d'entité ici, comme avec la HashMap par identité d'avant.
	 */
	private boolean isOwnCell(Cell cell) {
		return cell != null && cell.owner == cells;
	}

	public Cell getEntityCell(Entity entity) {
		return this.cellByEntity.get(entity);
	}

	public Cell getCellByDir(Cell c, byte dir) {

		if (c == null)
			return null;

		if (dir == NORTH && c.hasNorth())
			return getCell(c.getId() - width + 1);
		else if (dir == WEST && c.hasWest())
			return getCell(c.getId() - width);
		else if (dir == EAST && c.hasEast())
			return getCell(c.getId() + width);
		else if (dir == SOUTH && c.hasSouth())
			return getCell(c.getId() + width - 1);
		return null;
	}

	public boolean verifyLoS(Cell start, Cell end, Attack attack) {

		List<Cell> ignoredCells = new ArrayList<Cell>();
		ignoredCells.add(start);

		// Ignore first entity in area for Area first in line
		if (attack.getArea() == Area.TYPE_FIRST_IN_LINE) {
			Cell cell = getFirstEntity(start, end, attack.getMinRange(), attack.getMaxRange());
			if (cell != null) {
				ignoredCells.add(cell);
			}
		}
		return verifyLoS(start, end, attack, ignoredCells);
	}

	public boolean verifyLoS(Cell start, Cell end, Attack attack, List<Cell> ignoredCells) {

		boolean needLos = attack == null ? true : attack.needLos();
		if (!needLos) {
			return true;
		}

		int a = Math.abs(start.getY() - end.getY());
		int b = Math.abs(start.getX() - end.getX());
		int dx = start.getX() > end.getX() ? -1 : 1;
		int dy = start.getY() < end.getY() ? 1 : -1;
		// Par colonne : la première ligne et le nombre de cases traversées
		int[] path = new int[(b + 1) * 2];
		int k = 0;

		if (b == 0) {
			path[k++] = 0;
			path[k++] = a + 1;
		} else {
			double d = (double) a / (double) b / 2.0;
			int h = 0;
			for (int i = 0; i < b; ++i) {
				double y = 0.5 + (i * 2 + 1) * d;
				path[k++] = h;
				path[k++] = (int) Math.ceil(y - 0.00001) - h;
				h = (int) Math.floor(y + 0.00001);
			}
			path[k++] = h;
			path[k++] = a + 1 - h;
		}

		for (int p = 0; p < path.length; p += 2) {
			for (int i = 0; i < path[p + 1]; ++i) {

				Cell cell = getCell(start.getX() + (p / 2) * dx, start.getY() + (path[p] + i) * dy);

				if (cell == null)
					return false;

				if (needLos) {
					if (!cell.isWalkable()) {
						return false;
					}
					if (!cell.available(this)) {
						// Première ou dernière cellule occupée par quelqu'un,
						// c'est OK
						if (cell.getId() == start.getId()) {
							continue;
						}
						if (cell.getId() == end.getId()) {
							return true;
						}
						if (!ignoredCells.contains(cell)) {
							return false;
						}
					}
				}
			}
		}
		return true;
	}


	public Cell[] getCellsAround(Cell c) {
		return isOwnCell(c) ? c.around.clone() : computeCellsAround(c);
	}

	/** Les voisines, sans copie : à ne pas modifier. */
	private Cell[] cellsAround(Cell c) {
		return isOwnCell(c) ? c.around : computeCellsAround(c);
	}

	private Cell[] computeCellsAround(Cell c) {
		return new Cell[] { getCellByDir(c, SOUTH), getCellByDir(c, WEST), getCellByDir(c, NORTH), getCellByDir(c, EAST) };
	}

	public List<Cell> getPathTowardLine(Cell start, Cell linecell1, Cell linecell2) {
		// Crée un path pour aller plus près de la ligne partant de linecell1 et
		// passant par linecell2

		// On crée la liste des cellules à rejoindre
		List<Cell> line_cell = new ArrayList<Cell>();
		// On trouve la ligne
		int dx = (int) Math.signum(linecell2.getX() - linecell1.getX());
		int dy = (int) Math.signum(linecell2.getY() - linecell1.getY());
		if (dx == 0 && dy == 0)
			return null;
		// On prolonge la ligne
		Cell curent = linecell1;
		while (curent != null) {
			line_cell.add(curent);
			curent = getCell(curent.getX() + dx, curent.getY() + dy);
		}
		curent = getCell(linecell1.getX() - dx, linecell1.getY() - dy);
		while (curent != null) {
			line_cell.add(curent);
			curent = getCell(curent.getX() - dx, curent.getY() - dy);
		}
		// Puis on crée un path qui va vers de ces cellules
		return getAStarPath(start, line_cell);
	}

	public List<Cell> getPathAwayFromLine(Cell start, Cell linecell1, Cell linecell2, int max_distance) {
		// Crée un path pour partir loin de la ligne partant de linecell1 et
		// passant par linecell2

		if (start == null) {
			return null;
		}

		// On crée la liste des cellules à fuir
		List<Cell> line_cell = new ArrayList<Cell>();
		// On trouve la ligne
		int dx = (int) Math.signum(linecell2.getX() - linecell1.getX());
		int dy = (int) Math.signum(linecell2.getY() - linecell1.getY());
		if (dx == 0 && dy == 0)
			return null;
		// On prolonge la ligne
		Cell current = linecell1;
		while (current != null) {
			line_cell.add(current);
			current = getCell(current.getX() + dx, current.getY() + dy);
		}
		current = getCell(linecell1.getX() - dx, linecell1.getY() - dy);
		while (current != null) {
			line_cell.add(current);
			current = getCell(current.getX() - dx, current.getY() - dy);
		}
		// Puis on crée un path qui va loin de ces cellules

		List<Cell> cells = getPathAway(start, line_cell, max_distance);

		return cells;
	}

	public List<Cell> getPathAway(Cell start, List<Cell> bad_cells, int max_distance) {
		if (start == null)
			return null;
		int curent_distance = getDistance2(start, bad_cells);
		List<CellDistance> potential_targets = new ArrayList<CellDistance>();
		int[][] cells = MaskAreaCell.generateCircleMask(1, max_distance);
		if (cells == null)
			return null;
		int x = start.getX(), y = start.getY();
		for (int i = 0; i < cells.length; i++) {
			Cell c = getCell(x + cells[i][0], y + cells[i][1]);
			if (c == null || !c.available(this))
				continue;
			int distance = getDistance2(c, bad_cells);
			if (distance > curent_distance)
				potential_targets.add(new CellDistance(c, distance));
		}
		if (potential_targets.size() == 0)
			return null;
		Collections.sort(potential_targets, new CellDistanceComparator());
		List<Cell> path = null;
		for (CellDistance c : potential_targets) {
			// Calcule des path
			path = getAStarPath(start, new Cell[] { c.getCell() });
			if (path != null && path.size() <= max_distance)
				break;
			else
				path = null;
		}
		// if (DEBUG)
		// 	System.out.println("Time : " + (System.currentTimeMillis() - startt));
		return path;
	}

	public int getDistance2(Cell c1, List<Cell> cells) {
		int dist = -1;
		for (Cell c2 : cells) {
			int d = (c1.getX() - c2.getX()) * (c1.getX() - c2.getX()) + (c1.getY() - c2.getY()) * (c1.getY() - c2.getY());
			if (dist == -1 || d < dist)
				dist = d;
		}
		return dist;
	}

	private static class CellDistanceComparator implements Comparator<CellDistance> {
		@Override
		public int compare(CellDistance cell1, CellDistance cell2) {
			if (cell1.getDistance() > cell2.getDistance())
				return -1;
			else if (cell1.getDistance() == cell2.getDistance())
				return 0;
			return 1;
		}
	}

	private static class CellDistance {

		private final Cell mCell;
		private final int mDistance;

		public CellDistance(Cell cell, int distance) {
			mCell = cell;
			mDistance = distance;
		}

		public Cell getCell() {
			return mCell;
		}

		public int getDistance() {
			return mDistance;
		}
	}

	public List<Cell> getPathAwayMin(Map map, Cell start, List<Cell> bad_cells, int max_distance) {
		long startt;
		if (DEBUG)
			startt = System.currentTimeMillis();
		int curent_distance = getDistance2(start, bad_cells);
		List<CellDistance> potential_targets = new ArrayList<CellDistance>();
		int[][] cells = MaskAreaCell.generateCircleMask(1, max_distance);
		int x = start.getX(), y = start.getY();
		for (int i = 0; i < cells.length; i++) {
			Cell c = map.getCell(x + cells[i][0], y + cells[i][1]);
			if (c == null || !c.available(map))
				continue;
			int distance = getDistance2(c, bad_cells);
			if (distance > curent_distance)
				potential_targets.add(new CellDistance(c, distance));
		}
		if (potential_targets.size() == 0)
			return null;
		Collections.sort(potential_targets, new CellDistanceComparator());
		List<Cell> path = null;
		for (CellDistance c : potential_targets) {
			// Calcule des path
			path = getAStarPath(start, new Cell[] { c.getCell() });
			if (path != null && path.size() <= max_distance)
				break;
			else
				path = null;
		}
		if (DEBUG)
			System.out.println("Time : " + (System.currentTimeMillis() - startt));
		return path;
	}

	public boolean available(Cell c, List<Cell> cells_to_ignore) {
		if (c == null)
			return false;
		if (c.available(this))
			return true;
		if (cells_to_ignore != null && cells_to_ignore.contains(c))
			return true;
		return false;
	}

	public long getSearchedCells() {
		return searchedCells;
	}

	public List<Cell> getAStarPath(Cell c1, Cell[] cell, List<Cell> cells_to_ignore) {
		return getAStarPath(c1, Arrays.asList(cell), cells_to_ignore);
	}

	public List<Cell> getAStarPath(Cell c1, Cell[] cell) {
		return getAStarPath(c1, Arrays.asList(cell), null);
	}

	public List<Cell> getAStarPath(Cell c1, List<Cell> endCells) {
		return getAStarPath(c1, endCells, null);
	}

	public List<Cell> getAStarPath(Cell c1, List<Cell> endCells, List<Cell> cells_to_ignore) {
		if (c1 == null || endCells == null || endCells.isEmpty())
			return null;
		if (endCells.contains(c1))
			return null;

		// Wrap-around guard: at MAX_VALUE, reset all cell run-ids to 0 and restart
		// at 1 — otherwise the next ++astarRun would overflow to MIN_VALUE then
		// eventually back to 0, colliding with the default value of fresh cells.
		if (++astarRun == Integer.MAX_VALUE) {
			for (Cell c : cells) {
				c.astarVisitedRun = 0;
				c.astarClosedRun = 0;
			}
			astarRun = 1;
		}
		final int run = astarRun;

		// Cases d'arrivée en tableau, parcouru par l'heuristique à chaque empilement et pour
		// l'appartenance (par identité, comme List.contains : Cell n'a pas d'equals)
		final Cell[] ends = endCells.toArray(new Cell[0]);

		heapSize = 0;
		c1.cost = 0;
		c1.astarVisitedRun = run;
		heapAdd(c1, 0);

		while (heapSize > 0) {
			Cell u = heapPoll();
			// Lazy deletion : la première fois qu'une case sort du tas, son coût est
			// optimal (heuristique consistante + poids figés) ; on la ferme. Les
			// entrées périmées d'une case déjà fermée qui remontent ensuite sont
			// ignorées ici.
			if (u.astarClosedRun == run) continue;
			u.astarClosedRun = run;
			searchedCells++;

			if (containsCell(ends, u)) {
				List<Cell> result = new ArrayList<>(u.cost);
				int s = u.cost;
				while (s-- >= 1) {
					result.add(u);
					u = u.parent;
				}
				Collections.reverse(result);
				Cell last = result.get(result.size() - 1);
				boolean inIgnore = cells_to_ignore != null && cells_to_ignore.contains(last);
				if (last.getPlayer(this) != null && !inIgnore) {
					result.remove(result.size() - 1);
				}
				return result;
			}

			for (Cell c : cellsAround(u)) {
				if (c == null || c.astarClosedRun == run || !c.isWalkable()) continue;
				if (c.getPlayer(this) != null) {
					boolean inIgnore = cells_to_ignore != null && cells_to_ignore.contains(c);
					boolean inEnd = containsCell(ends, c);
					if (!inIgnore && !inEnd) continue;
				}

				boolean visited = c.astarVisitedRun == run;
				if (!visited || u.cost + 1 < c.cost) {
					c.cost = (short) (u.cost + 1);
					c.parent = u;
					c.astarVisitedRun = run;
					heapAdd(c, c.cost + Pathfinding.getCaseDistance(c, ends));
				}
			}
		}
		return null;
	}

	private static boolean containsCell(Cell[] cells, Cell cell) {
		for (Cell c : cells) if (c == cell) return true;
		return false;
	}

	/** PriorityQueue.offer (siftUpUsingComparator), le poids pour comparateur. */
	private void heapAdd(Cell cell, int weight) {
		int k = heapSize;
		if (k >= heapCells.length) {
			heapCells = Arrays.copyOf(heapCells, k * 2);
			heapWeights = Arrays.copyOf(heapWeights, k * 2);
		}
		while (k > 0) {
			int parent = (k - 1) >>> 1;
			if (weight >= heapWeights[parent]) break;
			heapCells[k] = heapCells[parent];
			heapWeights[k] = heapWeights[parent];
			k = parent;
		}
		heapCells[k] = cell;
		heapWeights[k] = weight;
		heapSize++;
	}

	/** PriorityQueue.poll (siftDownUsingComparator). */
	private Cell heapPoll() {
		Cell result = heapCells[0];
		int n = --heapSize;
		Cell x = heapCells[n];
		int weight = heapWeights[n];
		if (n > 0) {
			int k = 0, half = n >>> 1;
			while (k < half) {
				int child = (k << 1) + 1;
				int right = child + 1;
				if (right < n && heapWeights[child] > heapWeights[right]) child = right;
				if (weight <= heapWeights[child]) break;
				heapCells[k] = heapCells[child];
				heapWeights[k] = heapWeights[child];
				k = child;
			}
			heapCells[k] = x;
			heapWeights[k] = weight;
		}
		return result;
	}


	/**
	 * Cases de `cells` que {@link #getAStarPath(Cell, List, List)} peut atteindre depuis `start`,
	 * sans limite de longueur, dans leur ordre : par des cases praticables, libres ou à ignorer.
	 * Les cases d'arrivée qu'admet aussi l'A* sont de celles-là pour des cases de lancement
	 * (getPossibleCastCellsForTarget ne garde que des cases libres ou à ignorer). Le parcours
	 * s'arrête dès que toutes les cases de `cells` sont atteintes.
	 */
	public List<Cell> getReachableCells(Cell start, List<Cell> cells, List<Cell> cells_to_ignore) {
		var result = new ArrayList<Cell>();
		if (start == null || cells.isEmpty()) return result;
		var wanted = new boolean[nb_cells];
		int remaining = 0;
		for (var c : cells) if (!wanted[c.getId()]) { wanted[c.getId()] = true; remaining++; }
		var passable = new boolean[nb_cells];
		if (cells_to_ignore != null) for (var c : cells_to_ignore) if (c != null) passable[c.getId()] = true;
		var reached = new boolean[nb_cells];
		reached[start.getId()] = true;
		if (wanted[start.getId()]) remaining--;
		var queue = new ArrayDeque<Cell>();
		queue.add(start);
		while (remaining > 0 && !queue.isEmpty()) {
			for (Cell c : cellsAround(queue.poll())) {
				if (c == null || reached[c.getId()] || !c.isWalkable()) continue;
				if (c.getPlayer(this) != null && !passable[c.getId()]) continue;
				reached[c.getId()] = true;
				if (wanted[c.getId()]) remaining--;
				queue.add(c);
			}
		}
		for (var c : cells) if (reached[c.getId()]) result.add(c);
		return result;
	}

	public List<Cell> getPossibleCastCellsForTarget(Attack attack, Cell target, List<Cell> cells_to_ignore) {

		long start = 0;
		if (DEBUG) {
			start = System.currentTimeMillis();
		}
		if (target == null) {
			return null;
		}
		List<Cell> possible = new ArrayList<Cell>();

		if (target.isWalkable()) {

			if (attack.getLaunchType() == Attack.LAUNCH_TYPE_LINE) {
				var line = new boolean[] { true, true, true, true };
				int x = target.getX(), y = target.getY();
				if (attack.getMinRange() == 0 && available(target, cells_to_ignore))
					possible.add(target);
				for (int i = 1; i <= attack.getMaxRange(); i++) {
					for (int dir = 0; dir < 4; dir++) {
						if (!line[dir])
							continue;
						var c = getCell(x + i * COMPOSANTE_NEIGHBORS[dir][0], y + i * COMPOSANTE_NEIGHBORS[dir][1]);
						if (c == null) {
							line[dir] = false;
							continue;
						}
						boolean free = available(c, cells_to_ignore);
						if (attack.needLos() && (!free || !c.isWalkable()))
							line[dir] = false;
						else if (attack.getMinRange() <= i && free)
							possible.add(c);
					}
				}
			} else {
				var mask = attack.getCastMask();
				int x = target.getX();
				int y = target.getY();
				Cell cell;
				for (var mask_cell : mask) {
					cell = getCell(x + mask_cell[0], y + mask_cell[1]);
					if (cell == null || !available(cell, cells_to_ignore))
						continue;
					if (!verifyLoS(cell, target, attack, cells_to_ignore))
						continue;
					possible.add(cell);
				}
			}
		}
		if (DEBUG) {
			System.out.println("Time : " + (System.currentTimeMillis() - start));
		}
		return possible;
	}


	public Cell getFirstEntity(Cell from, Cell target, int minRange, int maxRange) {
		int dx = (int) Math.signum(target.x - from.x);
		int dy = (int) Math.signum(target.y - from.y);
		Cell current = from.next(this, dx, dy);
		int range = 1;
		while (current != null && current.isWalkable() && range <= maxRange) {
			if (range >= minRange && getEntity(current) != null) {
				return current;
			}
			current = current.next(this, dx, dy);
			range++;
		}
		return null;
	}

	public Cell getPushLastAvailableCell(Cell entity, Cell target, Cell caster) {
		// Delta caster --> entity
		int cdx = (int) Math.signum(entity.x - caster.x);
		int cdy = (int) Math.signum(entity.y - caster.y);
		// Delta entity --> target
		int dx = (int) Math.signum(target.x - entity.x);
		int dy = (int) Math.signum(target.y - entity.y);
		// Check deltas (must be pushed in the correct direction)
		if (cdx != dx || cdy != dy) return entity; // no change
		Cell current = entity;
		while (current != target) {
			Cell next = current.next(this, dx, dy);
			if (!next.available(this)) {
				return current;
			}
			current = next;
		}
		return current;
	}

	/**
	 * Repousse une entité de `distance` cases en s'éloignant du lanceur, et s'arrête net
	 * sur le premier obstacle. Contrairement à getPushLastAvailableCell, la distance est
	 * bornée et ne dépend pas de la case visée : c'est ce que porte EFFECT_REPEL.
	 */
	public Cell getRepelLastAvailableCell(Cell entity, Cell caster, int distance) {
		int dx = (int) Math.signum(entity.x - caster.x);
		int dy = (int) Math.signum(entity.y - caster.y);
		if (dx == 0 && dy == 0) return entity; // même case : pas de direction
		Cell current = entity;
		for (int i = 0; i < distance; ++i) {
			Cell next = current.next(this, dx, dy);
			if (next == null || !next.available(this)) break;
			current = next;
		}
		return current;
	}

	public Cell getAttractLastAvailableCell(Cell entity, Cell target, Cell caster) {
		// Delta caster --> entity
		int cdx = (int) Math.signum(entity.x - caster.x);
		int cdy = (int) Math.signum(entity.y - caster.y);
		// Delta entity --> target
		int dx = (int) Math.signum(target.x - entity.x);
		int dy = (int) Math.signum(target.y - entity.y);
		// Check deltas (must be attracted in the correct direction)
		if (cdx != -dx || cdy != -dy) return entity; // no change
		Cell current = entity;
		while (current != target) {
			Cell next = current.next(this, dx, dy);
			if (!next.available(this)) {
				return current;
			}
			current = next;
		}
		return current;
	}


	public boolean canUseAttack(Cell caster, Cell target, Attack attack) {
		// Portée
		if (!verifyRange(caster, target, attack)) {
			return false;
		}
		return verifyLoS(caster, target, attack);
	}

	public boolean verifyRange(Cell caster, Cell target, Attack attack) {

		if (target == null || caster == null) {
			return false;
		}
		int dx = caster.getX() - target.getX();
		int dy = caster.getY() - target.getY();
		int distance = Math.abs(dx) + Math.abs(dy);

		// Pour tous les types : vérification de la distance
		if (distance > attack.getMaxRange() || distance < attack.getMinRange()) {
			return false;
		}
		// Même cellule, OK
		if (caster == target) return true;

		// Vérification de chaque type de lancé
		if ((attack.getLaunchType() & 1) == 0 && (dx == 0 || dy == 0)) return false; // Ligne
		if ((attack.getLaunchType() & 2) == 0 && Math.abs(dx) == Math.abs(dy)) return false; // Diagonale
		if ((attack.getLaunchType() & 4) == 0 && Math.abs(dx) != Math.abs(dy) && dx != 0 && dy != 0) return false; // Reste

		return true;
	}

	/**
	 * Plus court chemin depuis `from` vers la case atteignable la plus proche de `target`
	 * (distance en cases), si elle en est strictement plus proche que `from` ; null sinon.
	 * Mêmes règles que l'A* : ni obstacle ni entité. Pour un obstacle isolé, le chemin
	 * mène à l'un de ses voisins libres.
	 */
	public List<Cell> getPathToClosestReachableCell(Cell from, Cell target) {
		int best = Pathfinding.getCaseDistance(from, target);
		// Aucune case atteignable ne fait mieux que `floor` : le parcours s'arrête dès qu'il y
		// arrive, et ne part pas si `from` y est déjà (une IA qui rappelle moveTowardCell à
		// chaque tour vers un obstacle au cœur d'un bloc n'explore plus toute la carte).
		int floor = closestAvailableDistance(from, target, best);
		if (best <= floor) return null;
		// Parcours en largeur : la première case trouvée à une distance est la moins profonde
		Cell[] parent = new Cell[nb_cells];
		parent[from.getId()] = from;
		ArrayDeque<Cell> queue = new ArrayDeque<>();
		queue.add(from);
		Cell goal = null;
		while (!queue.isEmpty() && best > floor) {
			Cell u = queue.poll();
			searchedCells++;
			for (Cell c : cellsAround(u)) {
				if (c == null || parent[c.getId()] != null || !c.available(this)) continue;
				parent[c.getId()] = u;
				queue.add(c);
				int d = Pathfinding.getCaseDistance(c, target);
				if (d < best) {
					best = d;
					goal = c;
				}
			}
		}
		if (goal == null) return null;
		List<Cell> path = new ArrayList<>();
		for (Cell c = goal; c != from; c = parent[c.getId()]) path.add(c);
		Collections.reverse(path);
		return path;
	}

	/**
	 * Distance à `target` de la case libre la plus proche dans la composante de `from`, au plus
	 * `max`. Toute case atteignable depuis `from` est dans sa composante : c'est un minorant
	 * de ce que trouve le parcours, obtenu en balayant les anneaux autour de `target`.
	 */
	private int closestAvailableDistance(Cell from, Cell target, int max) {
		for (int r = 1; r < max; r++) {
			for (int dx = -r; dx <= r; dx++) {
				int dy = r - Math.abs(dx);
				if (isAvailableIn(getNextCell(target, dx, dy), from)
						|| (dy != 0 && isAvailableIn(getNextCell(target, dx, -dy), from))) {
					return r;
				}
			}
		}
		return max;
	}

	private boolean isAvailableIn(Cell c, Cell from) {
		return c != null && c.getComposante() == from.getComposante() && c.available(this);
	}

	public static double getDistance(Cell c1, Cell c2) {
		return Math.sqrt(getDistance2(c1, c2));
	}

	public static int getDistance2(Cell c1, Cell c2) {
		return (c1.getX() - c2.getX()) * (c1.getX() - c2.getX()) + (c1.getY() - c2.getY()) * (c1.getY() - c2.getY());
	}

	public int getId() {
		return id;
	}

	public ArrayNode getPattern() {
		return pattern;
	}

	public State getState() {
		return state;
	}

	public HashMap<Entity, Cell> getEntities() {
		return cellByEntity;
	}
}
