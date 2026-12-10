package com.leekwars.generator.action;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.leekwars.generator.util.Json;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Map;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.statistics.StatisticsManager;
import com.leekwars.generator.weapons.Weapon;

public class Actions {

	/**
	 * Version du format des combats, pour que le lecteur du client rejoue chaque combat
	 * avec les règles de son époque. Absente des combats plus anciens, elle vaut alors 0.
	 * 1 — les effets périodiques se décomptent à chaque coup, au tour de leur cible
	 *     (cf. PeriodicEffect), et non plus au tour de leur lanceur.
	 */
	public static final int VERSION = 1;

	private final List<Action> actions;

	private final List<Entity> entities = new ArrayList<Entity>();
	private final ArrayNode leeks = Json.createArray();
	public final ObjectNode map = Json.createObject();
	public ObjectNode dead = Json.createObject();
	public ObjectNode ops = Json.createObject();
	public ObjectNode times = Json.createObject();

	private int mNextEffectId = 0;

	public Actions() {
		this.actions = new ArrayList<Action>();
	}

	public Actions(Actions actions) {
		this.actions = new ArrayList<>(actions.actions);
	}

	public int getEffectId() {
		return mNextEffectId++;
	}

	public void log(Action log) {
		actions.add(log);
	}

	public int getNextId() {
		return actions.size();
	}

	public int currentID() {
		return actions.size() - 1;
	}

	public ObjectNode toJSON() {

		ArrayNode json = Json.createArray();

		for (Action log : actions) {
			json.add(log.getJSON());
		}
		ObjectNode retour = Json.createObject();
		retour.put("version", VERSION);
		retour.set("leeks", leeks);
		retour.set("map", map);
		retour.set("actions", json);
		retour.set("dead", dead);
		retour.set("ops", ops);

		return retour;
	}

	public void addOpsAndTimes(StatisticsManager statistics) {
		for (var entry : statistics.getOperationsByEntity().entrySet()) {
			ops.put(String.valueOf(entry.getKey()), entry.getValue());
		}
	}

	/**
	 * `pseudonym` : en combat anonyme, le nom que getName() rend aux autres éleveurs pour ce
	 * poireau (Pseudonyms) ; le rapport et le lecteur l'affichent pour qu'il corresponde aux logs.
	 */
	public void addEntity(Entity entity, boolean critical, String pseudonym) {

		entities.add(entity);

		ObjectNode object = Json.createObject();

		object.put("id", entity.getFId());
		object.put("level", entity.getLevel());
		object.put("skin", entity.getSkin());
		object.put("hat", (entity.getHat() > 0) ? entity.getHat() : null);
		object.put("metal", entity.getMetal());
		object.put("face", entity.getFace());
		// Sang et plaques de couleur : absents = vert et gris, pour ne pas grossir chaque combat
		if (entity.getBlood() != 0) object.put("blood", entity.getBlood());
		if (entity.getMetalColor() != 0) object.put("metal_color", entity.getMetalColor());

		object.put("life", entity.getLife());
		object.put("strength", entity.getStat(Entity.STAT_STRENGTH));
		object.put("wisdom", entity.getStat(Entity.STAT_WISDOM));
		object.put("agility", entity.getStat(Entity.STAT_AGILITY));
		object.put("resistance", entity.getStat(Entity.STAT_RESISTANCE));
		object.put("frequency", entity.getStat(Entity.STAT_FREQUENCY));
		object.put("science", entity.getStat(Entity.STAT_SCIENCE));
		object.put("magic", entity.getStat(Entity.STAT_MAGIC));
		object.put("cores", entity.getCores());
		object.put("ram", entity.getRAM());
		object.put("tp", entity.getTP());
		object.put("mp", entity.getMP());

		object.put("team", entity.getTeam() + 1);
		object.put("name", entity.getName());
		if (pseudonym != null) object.put("pseudonym", pseudonym);
		object.put("cellPos", entity.getCell() != null ? entity.getCell().getId() : null);
		object.put("farmer", entity.getFarmer());
		object.put("type", entity.getType());
		object.put("orientation", entity.getOrientation());

		object.put("summon", entity.isSummon());
		if (entity.isSummon()) {
			object.put("owner", entity.getSummoner().getFId());
			object.put("critical", critical);
		}
		if (entity.getType() == Entity.TYPE_LEEK) {
			object.set("equipment", equipment(entity));
		}

		leeks.add(object);
	}

	/**
	 * Équipement avec lequel le poireau joue, après les setLoadout() de beforeFight() : le
	 * rapport et le lecteur l'affichent, puisqu'il peut changer d'un combat à l'autre.
	 * Objets désignés par leur id d'item, comme dans l'inventaire.
	 */
	private static ObjectNode equipment(Entity entity) {
		ObjectNode equipment = Json.createObject();
		ArrayNode weapons = Json.createArray();
		for (Weapon w : entity.getWeapons()) weapons.add(w.getId());
		equipment.set("weapons", weapons);
		ArrayNode chips = Json.createArray();
		for (Chip c : entity.getChips()) chips.add(c.getId());
		equipment.set("chips", chips);
		ArrayNode components = Json.createArray();
		for (int template : entity.getComponentTemplates()) {
			ObjectNode component = Json.createObject();
			component.put("template", template);
			var piece = entity.getHeldComponent(template);
			if (piece != null && !piece.getStats().isEmpty()) component.set("stats", piece.statsJSON());
			components.add(component);
		}
		equipment.set("components", components);
		// Nom de l'ensemble posé par setLoadout(), vide pour un équipement construit sans nom.
		if (entity.getLoadoutName() != null) equipment.put("loadout", entity.getLoadoutName());
		return equipment;
	}

	public void addMap(Map map) {

		ObjectNode obstacles = Json.createObject();
		for (int i = 0; i < (map.getWidth() * 2 - 1) * map.getHeight(); i++) {
			Cell c = map.getCell(i);
			if (c != null && !c.isWalkable() && c.getObstacleSize() > 0) {

				if (map.getId() != 0) {
					obstacles.put(String.valueOf(c.getId()), c.getObstacle());
				} else {
					ArrayNode obstacle = Json.createArray();
					obstacle.add(c.getObstacle());
					obstacle.add(c.getObstacleSize());

					if (map.isCustom()) {
						obstacles.set(String.valueOf(c.getId()), obstacle);
					} else {
						obstacles.put(String.valueOf(c.getId()), c.getObstacleSize());
					}
				}
			}
		}
		if (map.getId() != 0) {
			this.map.put("id", map.getId());
		}
		this.map.set("obstacles", obstacles);
		this.map.put("type", map.getType());
		this.map.put("width", map.getWidth());
		this.map.put("height", map.getHeight());
		if (map.getPattern() != null) {
			this.map.set("pattern", map.getPattern());
		}
	}
}
