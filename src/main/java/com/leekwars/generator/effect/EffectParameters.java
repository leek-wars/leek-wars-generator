package com.leekwars.generator.effect;

public class EffectParameters {

	private final int id;
	private final double value1;
	private final double value2;
	private final int turns;
	private final int targets;
	private final int modifiers;
	// Bornes de la valeur, emballées une fois : les IA relisent sans cesse les effets des puces et des armes
	private final Double boxedMin;
	private final Double boxedMax;

	public EffectParameters(int id, double value1, double value2, int turns, int targets, int modifiers) {

		this.id = id;
		this.value1 = value1;
		this.value2 = value2;
		this.turns = turns;
		this.targets = targets;
		this.modifiers = modifiers;
		this.boxedMin = value1;
		this.boxedMax = value1 + value2;
	}

	public int getId() {
		return id;
	}

	public double getValue1() {
		return value1;
	}

	public double getValue2() {
		return value2;
	}

	/** Valeur minimale (value1), pour un tableau d'IA. */
	public Double getBoxedMin() {
		return boxedMin;
	}

	/** Valeur maximale (value1 + value2), pour un tableau d'IA. */
	public Double getBoxedMax() {
		return boxedMax;
	}

	public int getTurns() {
		return turns;
	}

	public int getTargets() {
		return targets;
	}

	public int getModifiers() {
		return modifiers;
	}
}
