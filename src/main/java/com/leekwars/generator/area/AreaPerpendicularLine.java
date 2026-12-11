package com.leekwars.generator.area;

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

	/** Coup selon l'axe X : la garde couvre (x, y ± 1) ; selon l'axe Y : (x ± 1, y). */
	private static final int[][] ALONG_X = { { 0, 0 }, { 0, -1 }, { 0, 1 } };
	private static final int[][] ALONG_Y = { { 0, 0 }, { -1, 0 }, { 1, 0 } };
	private static final int[][] TARGET_ONLY = { { 0, 0 } };

	public AreaPerpendicularLine(Attack attack) {
		super(attack);
	}

	@Override
	public List<Cell> getArea(Map map, Cell launchCell, Cell targetCell, Entity caster) {
		int dx = Math.abs(targetCell.getX() - launchCell.getX());
		int dy = Math.abs(targetCell.getY() - launchCell.getY());
		int[][] offsets = dx > dy ? ALONG_X : dy > dx ? ALONG_Y : TARGET_ONLY;
		return cellsAt(map, targetCell.getX(), targetCell.getY(), offsets);
	}
}
