package com.leekwars.generator.area;

import java.util.ArrayList;
import java.util.List;

import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Map;
import com.leekwars.generator.state.Entity;

/**
 * La cellule visée et ses deux voisines perpendiculaires à l'axe lanceur → cible : une
 * ligne de 3 cellules en travers du coup (garde croisée). L'axe est celui où l'écart est
 * le plus grand ; si les deux écarts sont égaux (diagonale exacte, ou cible sur le
 * lanceur), il n'y a pas d'axe et seule la cellule visée est touchée.
 */
public class AreaPerpendicularLine extends Area {

	public AreaPerpendicularLine(Attack attack) {
		super(attack);
	}

	@Override
	public List<Cell> getArea(Map map, Cell launchCell, Cell targetCell, Entity caster) {
		ArrayList<Cell> cells = new ArrayList<Cell>();
		int x = targetCell.getX(), y = targetCell.getY();
		int dx = Math.abs(x - launchCell.getX());
		int dy = Math.abs(y - launchCell.getY());
		// Pas de côté : (0, 1) si le coup suit l'axe X, (1, 0) s'il suit l'axe Y
		int sx = dy > dx ? 1 : 0;
		int sy = dx > dy ? 1 : 0;
		add(cells, map.getCell(x, y));
		if (sx != 0 || sy != 0) {
			add(cells, map.getCell(x - sx, y - sy));
			add(cells, map.getCell(x + sx, y + sy));
		}
		return cells;
	}

	private static void add(List<Cell> cells, Cell c) {
		if (c != null && c.isWalkable()) cells.add(c);
	}
}
