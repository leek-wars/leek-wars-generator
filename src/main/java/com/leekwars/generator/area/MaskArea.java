package com.leekwars.generator.area;

import java.util.List;

import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Map;
import com.leekwars.generator.state.Entity;

public class MaskArea extends Area {

	private int[][] area;

	public MaskArea(Attack attack, int[][] area) {
		super(attack);
		this.area = area;
	}

	@Override
	public List<Cell> getArea(Map map, Cell launchCell, Cell targetCell, Entity caster) {
		return cellsAt(map, targetCell.getX(), targetCell.getY(), area);
	}
}
