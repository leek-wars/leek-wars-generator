package com.leekwars.generator.scenario;

import tools.jackson.databind.node.ObjectNode;
import com.leekwars.generator.util.Json;

public class FarmerInfo {
	public int id;
	public String name;
	public String country;
	/** Nombre de potions de restat possédées au début du combat — utilisé par setLoadout(). */
	public int restatPotions;
	/** Codes de ses trophées au début du combat (`fighter`), lus par hasTrophy(). */
	public java.util.Set<String> trophies = java.util.Set.of();
	/**
	 * Pièces AMÉLIORÉES du stock libre de l'éleveur : le pot commun dans lequel les
	 * setLoadout() de ses poireaux se servent, premier arrivé premier servi. Ce que ses
	 * poireaux PORTENT n'y est pas — ils le tiennent (EntityInfo.heldComponents).
	 */
	public java.util.List<com.leekwars.generator.state.ComponentInstance> componentStock;

	public ObjectNode toJson() {
		ObjectNode json = Json.createObject();
		json.put("id", id);
		json.put("name", name);
		json.put("country", country);
		json.put("restat_potions", restatPotions);
		if (!trophies.isEmpty()) {
			var array = json.putArray("trophies");
			new java.util.TreeSet<>(trophies).forEach(array::add);
		}
		return json;
	}
}