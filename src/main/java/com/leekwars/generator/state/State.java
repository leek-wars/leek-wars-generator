package com.leekwars.generator.state;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.stream.Collectors;
import java.util.TreeMap;

import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.leekwars.generator.util.Json;
import com.leekwars.generator.Generator;
import com.leekwars.generator.FightConstants;
import com.leekwars.generator.classes.Pseudonyms;
import com.leekwars.generator.action.Action;
import com.leekwars.generator.action.ActionChestOpened;
import com.leekwars.generator.action.ActionEndTurn;
import com.leekwars.generator.action.ActionEntityDie;
import com.leekwars.generator.action.ActionEntityTurn;
import com.leekwars.generator.action.ActionFlagCaptured;
import com.leekwars.generator.action.ActionInvocation;
import com.leekwars.generator.action.ActionMove;
import com.leekwars.generator.action.ActionNewTurn;
import com.leekwars.generator.action.ActionPlantAsleep;
import com.leekwars.generator.action.ActionPlantAwake;
import com.leekwars.generator.action.ActionResurrect;
import com.leekwars.generator.action.ActionSetWeapon;
import com.leekwars.generator.action.ActionStartFight;
import com.leekwars.generator.action.ActionUseChip;
import com.leekwars.generator.action.ActionUseWeapon;
import com.leekwars.generator.action.Actions;
import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.attack.EntityState;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.effect.EffectParameters;
import com.leekwars.generator.entity.Bulb;
import com.leekwars.generator.entity.Flag;
import com.leekwars.generator.items.Item;
import com.leekwars.generator.items.Items;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.RegisterManager;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Map;
import com.leekwars.generator.maps.Pathfinding;
import com.leekwars.generator.statistics.StatisticsManager;
import com.leekwars.generator.util.RandomGenerator;
import com.leekwars.generator.weapons.Weapon;
import com.leekwars.generator.weapons.Weapons;

public class State {

	public final static String TAG = State.class.getSimpleName();

	// Fight full types (type + context)
	public static final int TYPE_SOLO_GARDEN = 1;
	public static final int TYPE_SOLO_TEST = 2;
	public static final int TYPE_NORMAL_WHAT = 3;
	public static final int TYPE_TEAM_GARDEN = 4;
	public static final int TYPE_SOLO_CHALLENGE = 5;
	public static final int TYPE_FARMER_GARDEN = 6;
	public static final int TYPE_SOLO_TOURNAMENT = 7;
	public static final int TYPE_TEAM_TEST = 8;
	public static final int TYPE_FARMER_TOURNAMENT = 9;
	public static final int TYPE_TEAM_TOURNAMENT = 10;
	public static final int TYPE_FARMER_CHALLENGE = 11;
	public static final int TYPE_FARMER_TEST = 12;
	public static final int FULL_TYPE_BATTLE_ROYALE = 15;
	public static final int FULL_TYPE_WAR_GARDEN = 20;
	public static final int FULL_TYPE_WAR_AUTO = 21;
	public static final int FULL_TYPE_CHEST_HUNT_GARDEN = 22;
	public static final int FULL_TYPE_CHEST_HUNT_AUTO = 23;
	public static final int FULL_TYPE_COLOSSUS_GARDEN = 24;
	public static final int FULL_TYPE_COLOSSUS_AUTO = 25;
	public static final int FULL_TYPE_CAPTURE_FLAG_GARDEN = 26;
	public static final int FULL_TYPE_CAPTURE_FLAG_AUTO = 27;

	// Fight contexts
	public final static int CONTEXT_TEST = 0;
	public final static int CONTEXT_CHALLENGE = 1;
	public final static int CONTEXT_GARDEN = 2;
	public final static int CONTEXT_TOURNAMENT = 3;
	public final static int CONTEXT_AI_TOURNAMENT = 4;
	public final static int CONTEXT_BATTLE_ROYALE = 5;

	// Fight types
	public final static int TYPE_SOLO = 0;
	public final static int TYPE_FARMER = 1;
	public final static int TYPE_TEAM = 2;
	public final static int TYPE_BATTLE_ROYALE = 3;
	public final static int TYPE_WAR = 5;
	public final static int TYPE_CHEST_HUNT = 6;
	public final static int TYPE_COLOSSUS = 7;
	public final static int TYPE_CAPTURE_FLAG = 8;

	// Capture du drapeau : rayon de la zone de chaque équipe (distance de cases, 13 cases) et
	// nombre de tours avant qu'un poireau mort revienne dans la sienne
	public final static int FLAG_ZONE_RADIUS = 2;
	public final static int FLAG_RESPAWN_TURNS = 2;

	// Summon limit
	public final static int SUMMON_LIMIT = 8;

	public final static int MAX_TURNS = 64;

	// Fight states
	public final static int STATE_INIT = 0;
	public final static int STATE_RUNNING = 1;
	public final static int STATE_FINISHED = 2;

	private RandomGenerator randomGenerator = new RandomGenerator() {
		private long n = 0;

		public void seed(long seed) {
			n = seed;
		}

		@Override
		public double getDouble() {
			n = n * 1103515245 + 12345;
			long r = (n / 65536) % 32768 + 32768;
			return (double) r / 65536;
		}

		@Override
		public int getInt(int min, int max) {
			if (max - min + 1 <= 0)
				return 0;
			return min + (int) (getDouble() * (max - min + 1));
		}

		@Override
		public long getLong(long min, long max) {
			if (max - min + 1 <= 0)
				return 0;
			return min + (long) (getDouble() * (max - min + 1));
		}
	};

	private final List<Team> teams;
	private final List<Entity> initialOrder;
	// Fréquence de chaque entité (par fId) au moment où l'ordre de jeu a été tiré, pour
	// savoir si un setLoadout() dans beforeFight() l'a rendue caduque.
	private final HashMap<Integer, Integer> startOrderFrequencies = new HashMap<>();
	private int mNextEntityId = 0;
	private final java.util.Map<Integer, Entity> mEntities;
	// Les mêmes entités par fId (0, 1, 2… : getNextEntityId), pour getEntity, appelé à chaque
	// fonction de l'API qui reçoit une entité ; mEntities garde l'ordre de getEntities(), en lecture
	// seule. Toute écriture passe par putEntity / removeEntity, qui tiennent les deux à jour
	private Entity[] entitiesById = new Entity[16];
	private int mId;
	public int mState = STATE_INIT;
	private Order order;
	private final int fullType;
	private int mStartFarmer = -1;
	private int lastTurn = 0;
	private int maxTurns = MAX_TURNS;
	private int colossusMultiplier = 0;
	// Capture du drapeau : un drapeau par équipe (hors des équipes), la zone de chaque équipe,
	// l'équipe qui a capturé (-1 tant que personne) et le tour de la mort de chaque poireau à
	// faire revenir
	private final List<Entity> flags = new ArrayList<>();
	private final List<List<Cell>> flagZones = new ArrayList<>();
	private int flagCapturedBy = -1;
	private final java.util.Map<Entity, Integer> deathTurns = new java.util.LinkedHashMap<>();
	private Date date;
	private Map map;
	private final Actions actions;
	private String mLeekDatas = "";
	private int context;
	private int type;
	/**
	 * Combat lancé dans un LOT, et non un par un.
	 *
	 * L'information ne se déduit d'aucune autre : un combat de lot a exactement le même type
	 * et le même contexte qu'un combat lancé seul. Elle vient du serveur, avec le scénario.
	 */
	private boolean batch = false;
	public ObjectNode custom_map = null;
	public StatisticsManager statistics;
	private RegisterManager registerManager;
	public long executionTime = 0;
	private int seed = 0;

	public State() {

		teams = new ArrayList<Team>();
		initialOrder = new ArrayList<Entity>();

		actions = new Actions();

		mEntities = new HashMap<Integer, Entity>();

		type = TYPE_SOLO;
		context = CONTEXT_GARDEN;
		fullType = TYPE_SOLO_GARDEN;

		date = new Date();
	}

	// Potions de restat disponibles / consommées par farmer pendant le combat.
	// setLoadout(name, true) avec stats qui diffèrent décrémente available et incrémente consumed ;
	// le worker lit consumed après le combat pour débiter l'inventaire en BDD.
	private java.util.Map<Integer, Integer> mRestatPotionsAvailable = new HashMap<>();
	private java.util.Map<Integer, Integer> mRestatPotionsConsumed = new HashMap<>();

	private final java.util.Map<Integer, java.util.Set<String>> mTrophies = new HashMap<>();

	public void setTrophies(int farmer, java.util.Set<String> trophies) {
		mTrophies.put(farmer, trophies);
	}

	/** L'éleveur avait-il ce trophée (son code, `fighter`) au début du combat ? */
	public boolean hasTrophy(int farmer, String trophy) {
		return mTrophies.getOrDefault(farmer, java.util.Set.of()).contains(trophy);
	}

	public void setRestatPotionsAvailable(int farmer, int count) {
		mRestatPotionsAvailable.put(farmer, count);
	}

	public int getRestatPotionsAvailable(int farmer) {
		return mRestatPotionsAvailable.getOrDefault(farmer, 0);
	}

	/** True si une potion a été consommée, false si stock épuisé. */
	public boolean consumeRestatPotion(int farmer) {
		int available = mRestatPotionsAvailable.getOrDefault(farmer, 0);
		if (available <= 0) return false;
		mRestatPotionsAvailable.put(farmer, available - 1);
		mRestatPotionsConsumed.merge(farmer, 1, Integer::sum);
		return true;
	}

	public java.util.Map<Integer, Integer> getRestatPotionsConsumed() {
		return mRestatPotionsConsumed;
	}

	/**
	 * Pot commun des pièces AMÉLIORÉES d'un éleveur, le temps du combat : les exemplaires
	 * qu'aucun de ses poireaux ne tient. Au départ, c'est son stock libre — ce que ses
	 * poireaux portent, ils le tiennent (cf. {@link Entity#getHeldComponents}).
	 *
	 * <p>Une pièce améliorée est un objet unique : elle ne vaut que pour un poireau. Rien
	 * n'est écrit en base, le combat suivant repart de l'équipement réel.
	 */
	private java.util.Map<Integer, java.util.List<ComponentInstance>> mFreeComponents = new HashMap<>();

	// Exemplaires possédés par modèle, par éleveur, demandés aux règles au premier besoin pour tous
	// les éleveurs du combat (une valeur null = inconnus). Partagé entre les copies de l'état :
	// c'est l'inventaire des éleveurs, il ne change pas pendant le combat.
	private java.util.Map<Integer, java.util.Map<Integer, Integer>> mFarmerItems = new HashMap<>();

	// false : combat aux poireaux imposés (Scenario#loadouts), sans équipement en code ni inventaire.
	private boolean loadouts = true;

	public void setLoadouts(boolean loadouts) {
		this.loadouts = loadouts;
	}

	public boolean allowsLoadouts() {
		return loadouts;
	}

	// true : identités des autres éleveurs cachées aux IA (Scenario#anonymous).
	private boolean anonymous = false;

	public void setAnonymous(boolean anonymous) {
		this.anonymous = anonymous;
	}

	public boolean isAnonymous() {
		return anonymous;
	}

	/** Inventaire connu d'avance (tests), sans passer par les règles. */
	public void setFarmerItems(int farmer, java.util.Map<Integer, Integer> items) {
		mFarmerItems.put(farmer, items);
	}

	/**
	 * Objets que portent les autres entités de l'éleveur de {@code entity} dans son équipe, par
	 * modèle (un combat de test peut opposer deux poireaux du même éleveur).
	 */
	public java.util.Map<Integer, Integer> wornByOthers(Entity entity) {
		var worn = new HashMap<Integer, Integer>();
		int farmer = entity.getFarmer();
		if (farmer <= 0) return worn;
		for (var other : getAllEntities(true)) {
			if (other == entity || other.getFarmer() != farmer || other.getTeam() != entity.getTeam()) continue;
			for (var w : other.getWeapons()) worn.merge(w.getId(), 1, Integer::sum);
			for (var c : other.getChips()) worn.merge(c.getId(), 1, Integer::sum);
			for (int t : other.getComponentTemplates()) worn.merge(t, 1, Integer::sum);
		}
		return worn;
	}

	/**
	 * Exemplaires dont {@code entity} dispose, par modèle (arme, puce, composant) : ceux de son
	 * éleveur moins ceux que portent ses autres entités de l'équipe ({@code worn}, cf
	 * {@link #wornByOthers}) — un exemplaire par poireau. null si la possession est inconnue.
	 */
	public java.util.Map<Integer, Integer> availableCopies(Entity entity, java.util.Map<Integer, Integer> worn) {
		// Poireaux imposés : l'inventaire de l'éleveur n'est même pas demandé aux règles.
		if (!loadouts) return null;
		int farmer = entity.getFarmer();
		if (!mFarmerItems.containsKey(farmer)) loadFarmerItems(farmer);
		var items = mFarmerItems.get(farmer);
		if (items == null) return null;
		var available = new HashMap<Integer, Integer>(items);
		worn.forEach((template, n) -> available.merge(template, -n, Integer::sum));
		return available;
	}

	public java.util.Map<Integer, Integer> availableCopies(Entity entity) {
		return availableCopies(entity, wornByOthers(entity));
	}

	/** Une seule demande aux règles pour tous les éleveurs du combat encore inconnus. */
	private void loadFarmerItems(int farmer) {
		var farmers = new HashSet<Integer>(List.of(farmer));
		for (var e : getAllEntities(true)) {
			if (!mFarmerItems.containsKey(e.getFarmer())) farmers.add(e.getFarmer());
		}
		var rules = Generator.getLoadoutRules();
		var loaded = rules == null ? java.util.Map.<Integer, java.util.Map<Integer, Integer>>of() : rules.farmerItems(farmers);
		var known = new HashSet<Integer>();
		for (int f : farmers) {
			var items = f > 0 ? loaded.get(f) : null;
			mFarmerItems.put(f, items);
			if (items != null) known.add(f);
		}
		if (rules == null || known.isEmpty()) return;
		var free = rules.freeComponents(known);
		if (free.isEmpty()) return;
		// Pièces déjà connues : celles du pot du début de combat et celles que tiennent les entités.
		var knownPieces = new HashSet<Integer>();
		for (var pool : mFreeComponents.values()) {
			for (var piece : pool) knownPieces.add(piece.getId());
		}
		// Poireaux du combat : ce qu'ils portent, ils le tiennent (même ceux dont les pièces tenues
		// ne sont pas connues) ; le pot ne reçoit que ce que portent les poireaux absents.
		var present = new HashSet<Integer>();
		for (var e : getAllEntities(true)) {
			for (var piece : e.getHeldComponents()) knownPieces.add(piece.getId());
			if (e instanceof Leek) present.add(e.getId());
		}
		// Le pot du début de combat ne couvre que les modèles des ensembles enregistrés : on le
		// complète, sans y mettre deux fois une pièce.
		free.forEach((f, pieces) -> {
			var pool = mFreeComponents.computeIfAbsent(f, k -> new ArrayList<>());
			for (var piece : pieces) {
				if (piece.getLeek() > 0 && present.contains(piece.getLeek())) continue;
				if (knownPieces.add(piece.getId())) pool.add(piece);
			}
		});
	}

	/**
	 * Pièces améliorées dont {@code entity} dispose : celles du pot de son éleveur et celles
	 * qu'elle tient déjà.
	 */
	public java.util.List<ComponentInstance> availablePieces(Entity entity) {
		var pieces = new ArrayList<ComponentInstance>(entity.getHeldComponents());
		var pool = mFreeComponents.get(entity.getFarmer());
		if (pool != null) pieces.addAll(pool);
		return pieces;
	}

	public void setFreeComponents(int farmer, java.util.List<ComponentInstance> instances) {
		mFreeComponents.put(farmer, instances == null ? new ArrayList<>() : new ArrayList<>(instances));
	}

	/** Rend au pot les pièces qu'une entité tenait — elle vient de se rééquiper. */
	public void releaseComponents(int farmer, java.util.List<ComponentInstance> instances) {
		if (instances == null || instances.isEmpty()) return;
		mFreeComponents.computeIfAbsent(farmer, k -> new ArrayList<>()).addAll(instances);
	}

	/**
	 * Prend dans le pot l'exemplaire d'un modèle le plus proche des stats voulues, et le
	 * retire du pot : premier arrivé, premier servi.
	 *
	 * <p>Sans stats voulues, l'ensemble ne désigne aucun exemplaire précis : on ne rend au
	 * poireau que celui qu'il tenait déjà ({@code previous}), jamais la pièce améliorée d'un
	 * autre. Sinon un ensemble enregistré avant les altérations — ses composants n'ont pas de
	 * stats — se servirait dans le pot sans que personne ne l'ait demandé.
	 *
	 * @param wanted delta mémorisé par l'ensemble, vide ou null pour « pas de préférence »
	 * @param previous pièces que ce poireau tenait avant de se rééquiper, prioritaires à
	 *                 distance égale
	 * @return l'exemplaire pris, ou null si le pot n'a rien à offrir
	 */
	public ComponentInstance takeComponent(int farmer, int template, java.util.Map<Integer, Integer> wanted,
			java.util.List<ComponentInstance> previous) {
		var pool = mFreeComponents.get(farmer);
		if (pool == null || pool.isEmpty()) return null;
		boolean noPreference = wanted == null || wanted.isEmpty();

		ComponentInstance best = null;
		long bestKey = Long.MAX_VALUE;
		for (var instance : pool) {
			if (instance.getTemplate() != template) continue;
			boolean wasMine = previous != null && previous.contains(instance);
			// Pas de préférence : seule la pièce que le poireau tenait déjà lui revient.
			if (noPreference && !wasMine) continue;
			int d = ComponentInstance.distance(instance.getStats(), wanted);
			// Clé composite : distance (jusqu'à ~10^6), puis la pièce déjà tenue, puis l'id.
			long key = ((long) d * 2 + (wasMine ? 0 : 1)) * 4_000_000_000L + instance.getId();
			if (best == null || key < bestKey) {
				best = instance;
				bestKey = key;
			}
		}
		if (best != null) pool.remove(best);
		return best;
	}

	public void addFlag(int team, int flag) {
		teams.get(team).addFlag(flag);
	}

	public HashSet<Integer> getFlags(int team) {
		return teams.get(team).getFlags();
	}

	public void setTeamID(int team, int id) {
		if (team < teams.size()) {
			teams.get(team).setID(id);
		}
	}

	public java.util.Map<Integer, Entity> getEntities() {
		return java.util.Collections.unmodifiableMap(mEntities);
	}

	/**
	 * Deterministic boot/turn order of all entities, captured at init and never
	 * mutated by deaths (unlike {@link #getOrder()}, which drops entities on death).
	 * Use this to iterate every participant (alive or dead) in a stable order, e.g.
	 * for the afterFight() hooks which must still run for fallen leeks.
	 */
	public List<Entity> getInitialOrder() {
		return initialOrder;
	}

	public void setStartFarmer(int startFarmer) {
		mStartFarmer = startFarmer;
	}

	public int getStartFarmer() {
		return mStartFarmer;
	}

	public int getTeamID(int team) {
		if (team < teams.size()) {
			return teams.get(team).getID();
		}
		return -1;
	}

	public int getId() {
		return mId;
	}

	public String getLeekDatas() {
		return mLeekDatas;
	}

	public void log(Action log) {
		actions.log(log);
	}

	public Map getMap() {
		return map;
	}

	public void setCustomMap(ObjectNode map) {
		custom_map = map;
	}

	/*
	 * Add Entity from json fight 'team' is whether the entity is in 'leeks1' or
	 * 'leeks2'
	 */
	public void addEntity(int t, Entity entity) {

		if (entity == null || t < 0) {
			return;
		}

		int team = t;
		if (type == State.TYPE_BATTLE_ROYALE) {
			team = teams.size();
		}

		while (teams.size() < team + 1) {
			teams.add(new Team());
		}

		entity.setTeam(team);

		teams.get(team).addEntity(entity);

		entity.setState(this, getNextEntityId());
		putEntity(entity.getFId(), entity);
	}

	public List<Entity> getEnemiesEntities(int team) {
		return getEnemiesEntities(team, false);
	}

	public List<Entity> getEnemiesEntities(int team, boolean get_deads) {
		// Fast path for the dominant 1v1 case: a single enemy team means the result
		// is just the other team's entities, which getTeamEntities can already serve
		// without allocation when no one is dead.
		if (teams.size() == 2) {
			return getTeamEntities(1 - team, get_deads);
		}
		List<Entity> enemies = new ArrayList<Entity>();
		for (int t = 0; t < teams.size(); ++t) {
			if (t != team) {
				enemies.addAll(getTeamEntities(t, get_deads));
			}
		}
		return enemies;
	}

	public List<Entity> getTeamLeeks(int team) {
		List<Entity> leeks = new ArrayList<Entity>();
		if (team < teams.size()) {
			for (Entity e : teams.get(team).getEntities()) {
				if (!e.isDead() && e.getType() == Entity.TYPE_LEEK)
					leeks.add(e);
			}
		}
		return leeks;
	}

	public List<Entity> getTeamEntities(int team) {
		return getTeamEntities(team, false);
	}

	public List<Entity> getTeamEntities(int team, boolean dead) {
		if (team >= teams.size()) return java.util.Collections.emptyList();
		Team t = teams.get(team);
		List<Entity> all = t.getEntities();
		// Reuse Team's cached read-only view when no filtering is needed — avoids
		// allocating a fresh wrapper on every getNearestEnemy / getEnemies call.
		if (dead || !anyDead(all)) {
			return t.getEntitiesView();
		}
		List<Entity> filtered = new ArrayList<Entity>(all.size());
		for (Entity e : all) {
			if (!e.isDead()) filtered.add(e);
		}
		return filtered;
	}

	/**
	 * Exécution de l'IA d'une plante qui se réveille. State sait QUAND une plante se
	 * réveille (il est seul à connaître les positions) mais pas COMMENT lancer une IA :
	 * Fight branche l'implémentation. Non branché — un State manipulé hors combat — le
	 * réveil se réduit à son effet mécanique, sans IA.
	 */
	public interface PlantAwakening {
		void run(Entity plant, Entity trigger);
	}

	private PlantAwakening plantAwakening = null;

	// Plante dont l'IA tourne en ce moment. Elle agit hors de son tour : c'est ce champ,
	// et non l'ordre de jeu, qui l'autorise à lancer ses puces (cf. canAct). Sert aussi
	// de garde de non-réentrance : un réveil ne peut pas en déclencher un autre.
	private Entity awakeningPlant = null;

	// Cases parcourues par les recherches de chemin faites pendant un réveil de plante : son IA
	// les paie elle-même, elles ne comptent pas dans les recherches de l'entité qui marche.
	private long plantSearchedCells = 0;

	/**
	 * Cases parcourues par les recherches de chemin du combat (Map#getSearchedCells), sans
	 * celles des réveils de plante. Les fonctions de déplacement facturent la différence
	 * entre deux relevés.
	 */
	public long getSearchedCells() {
		return map.getSearchedCells() - plantSearchedCells;
	}

	public void setPlantAwakening(PlantAwakening awakening) {
		this.plantAwakening = awakening;
	}

	/**
	 * L'entité a-t-elle le droit d'agir ? C'est celle dont c'est le tour, ou la plante en
	 * train de se réveiller — qui joue précisément hors de son tour. Une plante morte
	 * pendant son propre réveil (renvoi de dégâts) n'agit plus : l'ordre de jeu l'a
	 * retirée, mais `awakeningPlant` la désigne encore. En Capture du drapeau, plus personne
	 * n'agit une fois le drapeau capturé : le combat s'arrête là, au milieu du tour.
	 */
	private boolean canAct(Entity entity) {
		if (isFlagCaptured()) return false;
		if (order.current() == entity) return true;
		return awakeningPlant == entity && !entity.isDead();
	}

	public List<Entity> getAllEntities(boolean get_deads) {
		// When no team has anyone dead (or deads are wanted), we still need to
		// concatenate teams — but skip filtering and over-pre-size the dest list.
		int total = 0;
		for (Team t : teams) total += t.getEntities().size();
		List<Entity> leeks = new ArrayList<Entity>(total);
		for (Team t : teams) {
			List<Entity> teamEntities = t.getEntities();
			if (get_deads) {
				leeks.addAll(teamEntities);
			} else {
				for (Entity e : teamEntities) {
					if (!e.isDead()) leeks.add(e);
				}
			}
		}
		return leeks;
	}

	private static boolean anyDead(List<Entity> entities) {
		for (Entity e : entities) {
			if (e.isDead()) return true;
		}
		return false;
	}

	public Entity getEntity(int id) {
		return getEntity((long) id);
	}

	/** Un id hors des entiers 32 bits ne désigne aucune entité (pas l'id tronqué). */
	public Entity getEntity(long id) {
		return id >= 0 && id < entitiesById.length ? entitiesById[(int) id] : null;
	}

	private void putEntity(int id, Entity entity) {
		mEntities.put(id, entity);
		if (id >= entitiesById.length) entitiesById = java.util.Arrays.copyOf(entitiesById, Math.max(id + 1, entitiesById.length * 2));
		entitiesById[id] = entity;
	}

	private void removeEntity(int id) {
		mEntities.remove(id);
		entitiesById[id] = null;
	}

	public void init() {

		// Create level/skin list
		ObjectNode list = Json.createObject();

		for (Entity l : mEntities.values()) {

			ArrayNode data = Json.createArray();
			data.add(l.getLevel());
			data.add(l.getSkin());

			if (l.getHat() > 0) {
				data.add(l.getHat());
			} else {
				data.addNull();
			}
			list.set(String.valueOf(l.getId()), data);
		}
		mLeekDatas = list.toString();

		int obstacle_count = getRandom().getInt(30, 80);

		// Capture du drapeau : un drapeau par équipe, posé avec la carte (Map.generateMap)
		if (type == TYPE_CAPTURE_FLAG) {
			for (int t = 0; t < 2; t++) {
				Entity flag = new Flag(t);
				flag.setState(this, getNextEntityId());
				putEntity(flag.getFId(), flag);
				flags.add(flag);
			}
		}

		this.map = Map.generateMap(this, context, 18, 18, obstacle_count, teams, custom_map);

		// Initialize positions and game order
		computeStartOrder();
		for (Entity e : initialOrder) {
			// Coffre ?
			if (e.getType() == Entity.TYPE_CHEST) {
				statistics.chest();
			}
		}

		// Cooldowns initiaux : la puce n'est utilisable qu'à partir du tour
		// initialCooldown + 1. Le compteur est décrémenté au début de chaque tour de
		// l'entité, d'où le + 1.
		for (Entry<Integer, Chip> entry : Chips.getTemplates().entrySet()) {
			Chip chip = entry.getValue();
			if (chip.getInitialCooldown() > 0) {
				for (Team t : teams) {
					for (Entity entity : t.getEntities()) {
						addCooldown(entity, chip, chip.getInitialCooldown() + 1);
					}
				}
			}
		}

		this.mState = STATE_RUNNING;
	}

	/**
	 * Tire l'ordre de jeu à partir des fréquences courantes des entités des équipes
	 * (tri intra-équipe, puis tirage aléatoire des équipes), et remplit `order` et
	 * `initialOrder`. Mémorise les fréquences utilisées.
	 */
	private void computeStartOrder() {
		StartOrder bootorder = new StartOrder();
		this.order = new Order();
		this.initialOrder.clear();
		this.startOrderFrequencies.clear();

		for (Team t : teams) {
			for (Entity e : t.getEntities()) {
				bootorder.addEntity(e);
				startOrderFrequencies.put(e.getFId(), e.getFrequency());
			}
		}
		for (Entity e : bootorder.compute(this)) {
			if (e.isAlive()) {
				this.order.addEntity(e);
			}
			initialOrder.add(e);
		}
	}

	/**
	 * Retire l'ordre de jeu si un hook beforeFight() a changé la fréquence d'au moins une
	 * entité (setLoadout() sur un ensemble aux composants différents). La fréquence ne sert
	 * qu'à l'ordre de passage : sans ce recalcul, un poireau entrait avec des composants à
	 * fréquence, basculait sur son vrai ensemble et gardait la place tirée avec l'ancienne.
	 *
	 * Conditionnel pour ne consommer l'aléa du combat que dans ce cas : un combat sans
	 * changement de fréquence reste identique, graine pour graine.
	 */
	public void refreshStartOrderAfterHooks() {
		boolean changed = false;
		for (Team t : teams) {
			for (Entity e : t.getEntities()) {
				Integer before = startOrderFrequencies.get(e.getFId());
				if (before == null || before != e.getFrequency()) {
					changed = true;
				}
			}
		}
		if (changed) computeStartOrder();
	}

	/**
	 * Emits the initial-state actions (entity snapshots, map, ActionStartFight, Colossus init effect).
	 *
	 * Called by Fight#startFight after beforeFight() hooks run, so that any setLoadout()
	 * is reflected in the snapshot the client uses to seed initial life / stats / equipment.
	 */
	public void recordInitialState() {
		for (Entity e : initialOrder) {
			// Combat anonyme : chaque poireau sous le pseudonyme que rend getName(), le même pour
			// tous (graine + numéro), et que les invocations à venir ne changent pas
			var pseudonym = anonymous && e.getType() == Entity.TYPE_LEEK ? Pseudonyms.leekName(this, e) : null;
			actions.addEntity(e, false, pseudonym);
		}
		// Les drapeaux, hors des équipes, après les entités qui jouent
		for (Entity flag : flags) {
			actions.addEntity(flag, false, null);
		}
		actions.addMap(map);
		actions.log(new ActionStartFight(teams.get(0).size(), teams.get(1).size()));
		for (Entity flag : flags) {
			flag.applyPermanentStates();
		}

		// Colossus: apply initial x3 multiply stats effect on team 2 (the colossus)
		// Must be after ActionStartFight so the client processes it
		// stackable=false so each turn's new effect replaces the previous one
		if (type == TYPE_COLOSSUS && teams.size() > 1) {
			colossusMultiplier = 3;
			for (Entity e : teams.get(1).getEntities()) {
				applyColossusMultiplier(e);
			}
		}

		// Effets d'entrée dans le combat, posés par l'hôte (un malus de caractéristique à durée)
		for (Entity e : initialOrder) {
			applyStartEffects(e);
		}
	}

	// Effets d'entrée dans le combat d'une entité : irréductibles et sans fin, donc rendus aussi
	// à la résurrection, la mort les ayant purgés
	private void applyStartEffects(Entity e) {
		for (int[] effect : e.getStartEffects()) {
			Effect.createEffect(this, effect[0], -1, 1, effect[1], 0, false, e, e, null, 0, true, 0, 1, 0, Effect.MODIFIER_IRREDUCTIBLE);
		}
	}

	// Applique le multiplicateur de stats courant du Colosse à une entité (effet
	// non stackable, irréductible). Centralise l'appel partagé par l'effet initial,
	// le palier des 5 tours et l'invocation rejoignant l'équipe du colosse.
	private void applyColossusMultiplier(Entity e) {
		Effect.createEffect(this, Effect.TYPE_MULTIPLY_STATS, -1, 1, colossusMultiplier, 0, false, e, e, null, 0, false, 0, 1, 0, Effect.MODIFIER_IRREDUCTIBLE);
	}

	public void startTurn() throws Exception {

		Entity current = order.current();
		if (current == null) {
			return;
		}

		actions.log(new ActionEntityTurn(current));
		// Log.i(TAG, "Start turn of " + current.getName());

		// Son tour recommence : elle peut de nouveau réveiller chaque plante.
		clearPlantTriggers(current);

		current.startTurn();

		if (!current.isDead()) {

			// TODO entity turn

			current.endTurn();
			actions.log(new ActionEndTurn(current));
		}
		endTurn();
	}

	public void onPlayerDie(Entity entity, Entity killer, Item item) {

		var killCell = entity.getCell();

		order.removeEntity(entity);
		this.map.removeEntity(entity);

		actions.log(new ActionEntityDie(entity, killer));
		statistics.kill(killer, entity, item, killCell);

		// BR : give 10 (or 2 for bulb) power + 50% of power to the killer
		if (this.type == State.TYPE_BATTLE_ROYALE && killer != null) {
			int amount = entity.isSummon() ? 2 : 10;
			var effect = entity.getEffects().stream().filter(e -> e.getAttack() == null && e.getID() == Effect.TYPE_RAW_BUFF_POWER).findAny().orElse(null);
			if (effect != null) {
				amount += (int) (effect.value / 2);
			}
			Effect.createEffect(this, Effect.TYPE_RAW_BUFF_POWER, -1, 1, amount, 0, false, killer, killer, null, 0, true, 0, 1, 0, Effect.MODIFIER_IRREDUCTIBLE);
		}

		// Capture du drapeau : un poireau mort reviendra dans sa zone
		if (this.type == State.TYPE_CAPTURE_FLAG && entity.getType() == Entity.TYPE_LEEK && !entity.isSummon()) {
			deathTurns.put(entity, order.getTurn());
		}

		// Coffre ouvert
		if (entity.getType() == Entity.TYPE_CHEST && entity.getResurrected() == 0) {

			if (this.context != State.CONTEXT_CHALLENGE) {
				var resources = entity.loot(this);
				actions.log(new ActionChestOpened(killer, entity, resources));
				statistics.chestKilled(killer, entity, resources);
			}

			int amount = entity.getLevel() == 100 ? 10 : (entity.getLevel() == 200 ? 50 : 100);
			Effect.createEffect(this, Effect.TYPE_RAW_BUFF_POWER, -1, 1, amount, 0, false, killer, killer, null, 0, true, 0, 1, 0, Effect.MODIFIER_IRREDUCTIBLE);
		}

		// Passive effect ally killed
		if (!entity.isSummon()) {
			for (var ally : getTeamEntities(entity.getTeam())) {
				if (ally == entity) continue;
				ally.onAllyKilled();
			}
		}

		// Passive effect kill
		if (killer != null) {
			killer.onKill();
		}
	}

	/** Chest hunt: true while at least one team of chests is still alive. */
	public boolean hasAliveChestTeam() {
		for (Team team : teams) {
			if (team.containsChest() && team.isAlive()) return true;
		}
		return false;
	}

	// ----------------- Capture du drapeau -----------------

	public List<Entity> getFlags() {
		return flags;
	}

	/** Cases de la zone de l'équipe `team`, la plus proche du centre d'abord (vide hors Capture du drapeau). */
	public List<Cell> getFlagZone(int team) {
		return team >= 0 && team < flagZones.size() ? flagZones.get(team) : java.util.Collections.emptyList();
	}

	/** Équipe qui a capturé le drapeau adverse, -1 tant que personne. */
	public int getFlagCapturedBy() {
		return flagCapturedBy;
	}

	/**
	 * Pose les zones et les drapeaux sur une carte en construction, avant les poireaux (rien hors
	 * Capture du drapeau). Zones symétriques par rapport au centre de la carte : celle de l'équipe 0
	 * au milieu de la bande de gauche, où partent ses poireaux, celle de l'équipe 1 à droite. Leurs
	 * obstacles sont retirés, chaque drapeau part du centre de la sienne.
	 */
	public void placeFlags(Map map) {
		if (flags.isEmpty()) return;
		flagZones.clear();
		Cell left = map.getCell((map.getHeight() / 2) * (map.getWidth() * 2 - 1) + 2);
		Cell right = map.mirror(left);
		Cell[] centers = { left, right };
		for (int t = 0; t < 2; t++) {
			List<Cell> zone = map.getCellsInZone(centers[t], FLAG_ZONE_RADIUS);
			for (Cell cell : zone) map.clearObstacle(cell);
			flagZones.add(zone);
			map.setEntity(flags.get(t), centers[t]);
		}
	}

	/** Capture du drapeau : un drapeau a été capturé, le combat est joué. */
	public boolean isFlagCaptured() {
		return flagCapturedBy >= 0;
	}

	/** Le drapeau de l'équipe `team`, ou null hors Capture du drapeau (drapeaux créés dans l'ordre des équipes). */
	public Entity getFlag(int team) {
		return team >= 0 && team < flags.size() ? flags.get(team) : null;
	}

	/**
	 * Entités de l'équipe `team` telles que les IA les voient (getAllies, getNearestAlly…) : en
	 * Capture du drapeau, son drapeau en plus, comme une tourelle. Le moteur ne le range dans
	 * aucune équipe (ordre de jeu, fin du combat) : il passe par getTeamEntities.
	 */
	public List<Entity> getTeamEntitiesForAI(int team, boolean dead) {
		var entities = getTeamEntities(team, dead);
		Entity flag = getFlag(team);
		if (flag == null) return entities;
		var withFlag = new ArrayList<Entity>(entities.size() + 1);
		withFlag.addAll(entities);
		withFlag.add(flag);
		return withFlag;
	}

	/** Ennemis de `team` vus par les IA : drapeau adverse compris (la Capture du drapeau se joue à deux). */
	public List<Entity> getEnemiesEntitiesForAI(int team, boolean dead) {
		return teams.size() == 2 ? getTeamEntitiesForAI(1 - team, dead) : getEnemiesEntities(team, dead);
	}

	/** Toutes les entités vues par les IA : drapeaux compris, en fin de liste (ils ne meurent pas). */
	public List<Entity> getAllEntitiesForAI(boolean dead) {
		List<Entity> all = getAllEntities(dead);
		all.addAll(flags);
		return all;
	}

	/**
	 * Un drapeau vient d'être déplacé par `capturer` (Flag.onMoved : glissade ou permutation) :
	 * arrêté dans la zone de l'autre équipe, elle a gagné.
	 */
	public void flagMoved(Entity flag, Entity capturer) {
		if (isFlagCaptured()) return;
		int team = 1 - flag.getTeam();
		if (getFlagZone(team).contains(flag.getCell())) {
			flagCapturedBy = team;
			actions.log(new ActionFlagCaptured(flag, team, capturer));
			statistics.flagCaptured(flag, capturer);
		}
	}

	private int surrenderedTeam = -1;

	/** L'équipe `team` abandonne (combats de test) : le combat finit avec le tour en cours. */
	public void surrender(int team) {
		if (surrenderedTeam < 0) surrenderedTeam = team;
	}

	/** L'équipe qui a abandonné, -1 si aucune. */
	public int getSurrenderedTeam() {
		return surrenderedTeam;
	}

	/**
	 * Début d'un tour : chaque poireau mort depuis FLAG_RESPAWN_TURNS tours revient sur la case
	 * libre de sa zone la plus proche du centre, avec toute sa vie max (l'érosion subie reste). Ses
	 * invocations sont perdues. Zone pleine : il réessaie au tour suivant.
	 */
	private void respawnDeadLeeks() {
		int turn = order.getTurn();
		var it = deathTurns.entrySet().iterator();
		while (it.hasNext()) {
			var entry = it.next();
			Entity leek = entry.getKey();
			// Ressuscité entre-temps par une puce
			if (!leek.isDead()) {
				it.remove();
				continue;
			}
			if (turn < entry.getValue() + FLAG_RESPAWN_TURNS) continue;
			Cell cell = null;
			for (Cell c : getFlagZone(leek.getTeam())) {
				if (c.available(map)) {
					cell = c;
					break;
				}
			}
			if (cell == null) continue;
			it.remove();
			order.addEntityBeforeCurrent(startingIndex(leek), leek);
			leek.resurrect(leek, 1.0, true);
			revive(leek, leek, cell);
		}
	}

	/*
	 * Determines if the fight is over : only one team is alive
	 */
	public boolean isFinished() {

		if (surrenderedTeam >= 0) return true;

		// Capture du drapeau : seule la capture finit le combat, ou la limite de tours. Une équipe
		// entièrement morte ne perd pas : ses poireaux reviennent FLAG_RESPAWN_TURNS tours plus tard
		if (type == TYPE_CAPTURE_FLAG) return isFlagCaptured();

		if (type == TYPE_CHEST_HUNT) {
			// Chest hunt: finished when all chests are dead, or when no player is left to
			// open them (their effects and summons die with them: nothing can happen anymore)
			if (!hasAliveChestTeam()) return true;
			for (Team team : teams) {
				if (team.isAlive() && !team.containsChest()) return false;
			}
			return true;
		}

		int aliveTeams = 0;
		for (Team team : teams) {
			if (team.isAlive() && !team.containsChest()) {
				aliveTeams++;
				if (aliveTeams >= 2) {
					return false;
				}
			}
		}
		return true;
	}

	// ----------------- Éveil des plantes (release/300/eveil_plantes_puces.md) -----------------

	/**
	 * Une entité vient de changer de case : réveille les plantes dont elle ENTRE dans la
	 * zone. Entrer, c'est arriver à portée alors qu'on n'y était pas — le test porte sur
	 * UN PAS, pas sur un déplacement entier : marcher dans la zone suffit à réveiller la
	 * plante, sans s'y arrêter, donc `moveEntity` appelle cette méthode sur chaque case
	 * d'entrée du chemin et `checkPlantTriggersAlong` sur chaque case d'une glissade.
	 *
	 * `from` nul = apparition (invocation), donc une entrée quelle que soit la case.
	 */
	public void checkPlantTriggers(Entity entity, Cell from, Cell to) {

		if (entity == null || to == null || entity.isDead()) return;
		// Un drapeau poussé ne réveille aucune plante : il ne fait que passer
		if (entity.getType() == Entity.TYPE_FLAG) return;
		// Non-réentrance : les 4 puces de plante ne déplacent personne, aucun réveil ne
		// peut donc en déclencher un autre. La garde rend la boucle impossible plutôt
		// que simplement improbable.
		if (awakeningPlant != null) return;

		for (Entity plant : getAllEntities(false)) {
			if (plant == entity || !plant.hasAwakening() || plant.isDead()) continue;
			Cell plantCell = plant.getCell();
			if (plantCell == null) continue;
			int zone = plant.getAwakeningZone();
			if (Pathfinding.getCaseDistance(to, plantCell) > zone) continue;
			if (from != null && Pathfinding.getCaseDistance(from, plantCell) <= zone) continue;
			awakePlant(plant, entity);
		}
	}

	/**
	 * Déplacement en ligne droite subi (poussée, attraction, répulsion) : chaque case
	 * franchie compte, comme pour la marche. Contrairement à la marche on ne découpe pas
	 * le mouvement — une glissade fait une poignée de cases, l'entité finit presque
	 * toujours à portée de la zone qu'elle vient de traverser, et la plante répond une
	 * fois l'entité posée.
	 */
	public void checkPlantTriggersAlong(Entity entity, Cell start, Cell end) {

		if (entity == null || start == null || end == null || start == end) return;

		// Même pas que getPushLastAvailableCell : une glissade avance d'une case à la fois
		// dans la direction du signe des deltas. La ligne est refaite en entier AVANT de
		// réveiller quoi que ce soit — si elle ne tombe pas pile sur la case d'arrivée,
		// c'est que ce déplacement n'était pas une glissade et que les cases visitées ne
		// veulent rien dire : on retombe alors sur la seule case d'arrivée.
		int dx = (int) Math.signum(end.getX() - start.getX());
		int dy = (int) Math.signum(end.getY() - start.getY());

		List<Cell> line = new ArrayList<Cell>();
		Cell current = start;
		for (int i = Pathfinding.getCaseDistance(start, end); i > 0 && current != end; --i) {
			current = current.next(map, dx, dy);
			if (current == null) break;
			line.add(current);
		}
		if (current != end) {
			checkPlantTriggers(entity, start, end);
			return;
		}

		Cell from = start;
		for (Cell to : line) {
			checkPlantTriggers(entity, from, to);
			from = to;
		}
	}

	/**
	 * Les plantes à zone encore vivantes, ou null s'il n'y en a aucune — le cas courant,
	 * où le découpage du chemin par `moveEntity` ne doit rien coûter.
	 */
	private List<Entity> getAwakeningPlants(Entity except) {

		if (awakeningPlant != null) return null;

		List<Entity> plants = null;
		for (Entity plant : getAllEntities(false)) {
			if (plant == except || !plant.hasAwakening() || plant.isDead()) continue;
			if (plant.getCell() == null) continue;
			if (plants == null) plants = new ArrayList<Entity>(2);
			plants.add(plant);
		}
		return plants;
	}

	/**
	 * Ce pas du chemin fait-il entrer dans la zone d'une plante qui va se réveiller ? Sert
	 * à savoir où couper un déplacement. Une plante déjà réveillée par cette entité dans
	 * le tour ne rejouera pas : inutile de couper le chemin pour elle.
	 */
	private boolean entersAwakeningZone(List<Entity> plants, Entity entity, Cell from, Cell to) {

		if (plants == null || from == null || to == null) return false;

		for (Entity plant : plants) {
			Cell plantCell = plant.getCell();
			if (plantCell == null || plant.isDead()) continue;
			int zone = plant.getAwakeningZone();
			if (Pathfinding.getCaseDistance(to, plantCell) > zone) continue;
			if (Pathfinding.getCaseDistance(from, plantCell) <= zone) continue;
			if (plant.wasAwakenedBy(entity)) continue;
			return true;
		}
		return false;
	}

	/**
	 * Plante qui vient de sortir de terre : les entités déjà dans sa zone la réveillent,
	 * chacune une fois. Appelé par Fight une fois l'IA de l'invocation accrochée — avant,
	 * la plante n'aurait rien à exécuter.
	 */
	public void checkPlantPlanted(Entity plant) {

		if (plant == null || !plant.hasAwakening() || plant.isDead()) return;
		if (awakeningPlant != null) return;

		Cell plantCell = plant.getCell();
		if (plantCell == null) return;
		int zone = plant.getAwakeningZone();

		for (Entity entity : getAllEntities(false)) {
			if (entity == plant || entity.isDead() || entity.getCell() == null) continue;
			if (Pathfinding.getCaseDistance(entity.getCell(), plantCell) > zone) continue;
			awakePlant(plant, entity);
		}
	}

	/**
	 * Réveil : la plante retrouve tous ses PT, ses cooldowns baissent d'un cran, puis son
	 * IA joue avec l'entité entrante en argument. Une entité donnée ne réveille une plante
	 * donnée qu'une fois par tour (cf. Entity.awakenedBy) : entrer, sortir et rentrer dans
	 * le même tour ne vaut qu'un réveil.
	 */
	private void awakePlant(Entity plant, Entity trigger) {

		if (plant.wasAwakenedBy(trigger)) return;
		plant.markAwakenedBy(trigger);

		// Le temps d'une plante se compte en réveils : c'est ici, et nulle part ailleurs,
		// que ses cooldowns tournent (Entity.startTurn les saute pour elle). Une grosse
		// puce à cooldown 3 revient donc un réveil sur trois, pas un tour sur trois.
		plant.applyCoolDown();
		plant.refillTP();

		// Les PT rendus voyagent avec l'action : le client ne peut pas les deviner, et sans
		// eux la plante afficherait des PT négatifs dès son deuxième réveil du tour.
		actions.log(new ActionPlantAwake(plant, trigger, plant.getTP()));

		// PLANT_ASLEEP ferme la parenthèse quoi qu'il arrive, y compris sans IA à lancer :
		// entre les deux, c'est la plante qui agit. SAY et USE_CHIP ne portent pas l'entité
		// qui agit — le client la déduit du dernier LEEK_TURN — donc sans cette borne les
		// say() et les puces de la plante resteraient au compte de l'entité dont c'est le
		// tour.
		try {
			if (plantAwakening == null) return;

			awakeningPlant = plant;
			plant.setAwakeningTrigger(trigger);
			long searched = getSearchedCells();
			try {
				plantAwakening.run(plant, trigger);
			} finally {
				plantSearchedCells += getSearchedCells() - searched;
				awakeningPlant = null;
				plant.setAwakeningTrigger(null);
			}
		} finally {
			actions.log(new ActionPlantAsleep(plant));
		}
	}

	/**
	 * Début du tour de `entity` : elle peut de nouveau réveiller chaque plante. Le compteur
	 * est celui de l'entité et pas celui du combat, sinon une entité poussée dans une zone
	 * pendant le tour d'en face perdrait son réveil de son propre tour.
	 */
	public void clearPlantTriggers(Entity entity) {
		if (entity == null) return;
		for (Entity plant : getAllEntities(true)) {
			if (plant.hasAwakening()) {
				plant.forgetAwakenedBy(entity);
			}
		}
	}

	public void endTurn() {

		if (isFinished()) {
			mState = State.STATE_FINISHED;
		} else {

			if (order.next()) {

				if (lastTurn != order.getTurn() && order.getTurn() <= maxTurns) {
					actions.log(new ActionNewTurn(order.getTurn()));
					lastTurn = order.getTurn();
					// System.out.println("Turn " + order.getTurn());

					// Battle Royale powers
					if (type == State.TYPE_BATTLE_ROYALE) {
						giveBRPower();
					}
					if (type == State.TYPE_CAPTURE_FLAG) {
						respawnDeadLeeks();
					}
					// Colossus: increase multiplier by 1 every 5 turns (replaces previous effect)
					if (type == State.TYPE_COLOSSUS && teams.size() > 1 && order.getTurn() % 5 == 1) {
						colossusMultiplier++;
						for (Entity e : teams.get(1).getEntities()) {
							if (!e.isDead()) {
								applyColossusMultiplier(e);
							}
						}
					}
				}

				for (Team t : teams) {
					t.applyCoolDown();
				}
			}
		}
	}

	public void giveBRPower() {
		// X power, infinite duration
		int power = 2;
		for (var entity : getAllEntities(false)) {
			Effect.createEffect(this, Effect.TYPE_RAW_BUFF_POWER, -1, 1, power, 0, false, entity, entity, null, 0, true, 0, 1, 0, Effect.MODIFIER_IRREDUCTIBLE);
		}
	}

	// Attaques; Déplacements...
	public boolean setWeapon(int entity, Weapon weapon) {
		return setWeapon(getEntity(entity), weapon);
	}

	public boolean setWeapon(Entity entity, Weapon weapon) {

		// Une entité amputée n'a plus de mains pour tenir une arme
		if (entity.hasState(EntityState.AMPUTATED)) return false;
		if (isFlagCaptured()) return false; // Drapeau capturé : le combat est fini

		// 1 TP required
		if (entity.getTP() <= 0) return false;

		entity.setWeapon(weapon);
		entity.useTP(1);
		log(new ActionSetWeapon(weapon));
		this.statistics.setWeapon(entity, weapon);

		return true;
	}

	public int useWeapon(int launcher, int target) {
		return useWeapon(getEntity(launcher), getMap().getCell(target));
	}

	public int useWeapon(Entity launcher, Cell target) {

		if (!canAct(launcher)) {
			return Attack.USE_INVALID_TARGET;
		}

		// Entité amputée : elle a lâché son arme, l'état passe avant l'absence d'arme
		if (launcher.hasState(EntityState.AMPUTATED)) {
			return Attack.USE_INVALID_STATE;
		}

		if (launcher.getWeapon() == null) {
			return Attack.USE_INVALID_TARGET;
		}

		Weapon weapon = launcher.getWeapon();

		// Coût
		if (weapon.getCost() > launcher.getTP()) {
			return Attack.USE_NOT_ENOUGH_TP;
		}

		if (maxUsesReached(launcher, weapon)) {
			return Attack.USE_MAX_USES;
		}

		// Position : comme une puce, une arme sans ligne de vue ne vise pas un obstacle
		if (!map.canUseAttack(launcher.getCell(), target, weapon.getAttack()) || !target.isWalkable()) {
			return Attack.USE_INVALID_POSITION;
		}

		boolean critical = generateCritical(launcher);
		int result = critical ? Attack.USE_CRITICAL : Attack.USE_SUCCESS;

		var cellEntity = target.getPlayer(map);
		ActionUseWeapon log_use = new ActionUseWeapon(target, result);
		actions.log(log_use);
		if (critical) launcher.onCritical();
		List<Entity> target_leeks = weapon.getAttack().applyOnCell(this, launcher, target, critical);
		statistics.useWeapon(launcher, weapon, target, target_leeks, cellEntity);
		if (critical) statistics.critical(launcher);

		launcher.useTP(weapon.getCost());
		launcher.addItemUse(weapon.getId());

		return result;
	}

	/** Nombre d'utilisations par tour de l'objet atteint (max_uses -1 = illimité). */
	private static boolean maxUsesReached(Entity entity, Item item) {
		long maxUses = item.getAttack().getMaxUses();
		return maxUses != -1 && entity.getItemUses(item.getId()) >= maxUses;
	}

	public int useChip(int caster, int targetCell, Chip template) {

		return useChip(getEntity(caster), getMap().getCell(targetCell), template);
	}

	public int useChip(Entity caster, Cell target, Chip template) {

		if (!canAct(caster)) {
			return Attack.USE_INVALID_TARGET;
		}
		if (template.getCost() > 0 && template.getCost() > caster.getTP()) {
			return Attack.USE_NOT_ENOUGH_TP;
		}
		if (hasCooldown(caster, template)) {
			return Attack.USE_INVALID_COOLDOWN;
		}
		if (maxUsesReached(caster, template)) {
			return Attack.USE_MAX_USES;
		}
		if (!target.isWalkable() || !map.canUseAttack(caster.getCell(), target, template.getAttack())) {
			statistics.useInvalidPosition(caster, template.getAttack(), target);
			return Attack.USE_INVALID_POSITION;
		}
		// Invocation mais sans IA
		// TODO
		// if (template.getAttack().getEffectParametersByType(Effect.TYPE_SUMMON) != null) {
		// 	caster.getAI().addSystemLog(LeekLog.WARNING, FarmerLog.BULB_WITHOUT_AI);
		// 	caster.getAI().addSystemLog(LeekLog.STANDARD, Error.HELP_PAGE_LINK, new String[] { "summons" });
		// 	return summonEntity(caster, target, template, null);
		// }

		for (EffectParameters parameters : template.getAttack().getEffects()) {
			// Si c'est une téléportation on ajoute une petite vérification
			if (parameters.getId() == Effect.TYPE_TELEPORT && !target.available(map)) {
				return Attack.USE_INVALID_TARGET;
			}
		}

		var cellEntity = target.getPlayer(map);

		// Entité dense (Neutronium) : ni téléportation ni permutation, qu'elle lance la puce
		// ou qu'elle soit permutée. Rien n'est consommé.
		if (template.getAttack().blockedByDensity(caster, cellEntity)) {
			return Attack.USE_INVALID_STATE;
		}

		boolean critical = generateCritical(caster);
		int result = critical ? Attack.USE_CRITICAL : Attack.USE_SUCCESS;

		ActionUseChip log = new ActionUseChip(target, template, result);
		actions.log(log);
		if (critical) caster.onCritical();
		List<Entity> targets = template.getAttack().applyOnCell(this, caster, target, critical);
		statistics.useChip(caster, template, target, targets, cellEntity);
		if (critical) statistics.critical(caster);

		if (template.getCooldown() != 0) {
			addCooldown(caster, template);
		}

		caster.useTP(template.getCost());
		caster.addItemUse(template.getId());

		return result;
	}

	public int moveEntity(Entity entity, List<Cell> path) {

		if (isFlagCaptured()) return 0; // Drapeau capturé : le combat est fini

		if (entity.hasState(EntityState.STATIC)) return 0; // Static entity cannot move.
		if (entity.hasState(EntityState.ROOTED)) return 0; // Rooted entity cannot move.

		int size = path.size();
		if (size == 0) {
			return 0;
		}
		if (size > entity.getMP()) {
			return 0;
		}

		Cell start = entity.getCell();

		// Les PM sont payés pour le chemin demandé : le découpage qui suit est une
		// question de chronologie, pas de distance.
		entity.useMP(size);

		// Marcher dans la zone d'une plante la réveille, même sans s'y arrêter. Le chemin
		// est donc coupé sur chaque case d'entrée, pour que la plante frappe le passant là
		// où il passe et non depuis son point d'arrivée, souvent hors de portée. Sans
		// plante à traverser — le cas courant — la boucle ne s'arrête qu'à la dernière
		// case et le déplacement reste un seul ActionMove.
		List<Entity> plants = getAwakeningPlants(entity);

		int done = 0;
		for (int i = 0; i < size; ++i) {

			Cell from = i == 0 ? start : path.get(i - 1);
			Cell to = path.get(i);
			if (i < size - 1 && !entersAwakeningZone(plants, entity, from, to)) continue;

			List<Cell> step = new ArrayList<Cell>(path.subList(done, i + 1));
			actions.log(new ActionMove(entity, step));
			// La carte d'abord, comme pour une téléportation, une glissade ou une inversion :
			// les trophées de placement (Fan club, Impasse) lisent les positions d'arrivée.
			this.map.moveEntity(entity, to);
			statistics.move(entity, entity, done == 0 ? start : path.get(done - 1), step);
			done = i + 1;

			checkPlantTriggers(entity, from, to);

			// Guet-apens : une plante qui tue le passant arrête son déplacement net. Les
			// PM sont perdus, mais la distance comptée est bien celle parcourue.
			if (entity.isDead()) return done;
		}

		return size;
	}

	public void moveEntity(Entity entity, Cell cell) {

		if (entity.hasState(EntityState.STATIC)) return; // Static entity cannot move.
		if (entity.hasState(EntityState.ROOTED)) return; // Rooted entity cannot move.

		Cell start = entity.getCell();
		this.map.moveEntity(entity, cell);
		checkPlantTriggers(entity, start, entity.getCell());
	}

	public void teleportEntity(Entity entity, Cell cell, Entity caster, int itemId) {

		Cell start = entity.getCell();
		this.map.moveEntity(entity, cell);

		statistics.move(caster, entity, start, new ArrayList<>(Arrays.asList(cell)));

		if (start != cell) {
			entity.onMoved(caster);
		}

		statistics.teleportation(entity, caster, start, cell, itemId);

		checkPlantTriggers(entity, start, entity.getCell());
	}

	public void slideEntity(Entity entity, Cell cell, Entity caster) {

		if (entity.hasState(EntityState.STATIC)) return;
		// Enraciné : ni poussée, ni attraction. L'inversion (invertEntities) reste
		// possible, c'est ce qui distingue ROOTED de STATIC.
		if (entity.hasState(EntityState.ROOTED)) return;

		Cell start = entity.getCell();

		if (cell != start) {
			this.map.moveEntity(entity, cell);

			statistics.move(caster, entity, start, map.getAStarPath(start, new Cell[] { cell }, Arrays.asList(cell, start)));
			statistics.slide(entity, caster, start, cell);
			entity.onMoved(caster);

			checkPlantTriggersAlong(entity, start, entity.getCell());
		}
	}

	public void invertEntities(Entity caster, Entity target) {

		if (target.hasState(EntityState.STATIC)) return;

		Cell start = caster.getCell();
		Cell end = target.getCell();
		if (start == null || end == null) {
			return;
		}

		this.map.invertEntities(caster, target);

		statistics.move(caster, caster, start, new ArrayList<>(Arrays.asList(end)));
		statistics.move(caster, target, end, new ArrayList<>(Arrays.asList(start)));

		// Passifs
		target.onMoved(caster);
		caster.onMoved(caster);

		// Les deux entités ont bougé : chacune peut entrer dans la zone d'une plante. Une
		// plante rempotée par l'Inversion — le seul déplacement qu'un Enraciné subisse —
		// peut donc atterrir dans la zone d'une autre et la réveiller.
		checkPlantTriggers(caster, start, caster.getCell());
		checkPlantTriggers(target, end, target.getCell());
	}

	public int summonEntity(Entity caster, Cell target, Chip template) {
		return summonEntity(caster, target, template, null);
	}

	public int summonEntity(Entity caster, Cell target, Chip template, String name) {

		EffectParameters params = template.getAttack().getEffectParametersByType(Effect.TYPE_SUMMON);
		if (!canAct(caster) || params == null) {
			return Attack.USE_INVALID_TARGET;
		}
		if (template.getCost() > caster.getTP()) {
			return Attack.USE_NOT_ENOUGH_TP;
		}
		if (hasCooldown(caster, template)) {
			return Attack.USE_INVALID_COOLDOWN;
		}
		if (maxUsesReached(caster, template)) {
			return Attack.USE_MAX_USES;
		}
		if (!map.canUseAttack(caster.getCell(), target, template.getAttack())) {
			return Attack.USE_INVALID_POSITION;
		}
		if (!target.available(map)) {
			return Attack.USE_INVALID_POSITION;
		}
		if (teams.get(caster.getTeam()).getSummonCount() >= SUMMON_LIMIT) {
			return Attack.USE_TOO_MANY_SUMMONS;
		}
		// Entité stérile (sabre du désert) : ne peut plus invoquer
		if (caster.hasState(EntityState.STERILE)) {
			return Attack.USE_INVALID_STATE;
		}

		boolean critical = generateCritical(caster);
		int result = critical ? Attack.USE_CRITICAL : Attack.USE_SUCCESS;

		ActionUseChip log = new ActionUseChip(target, template, result);
		actions.log(log);
		if (critical) caster.onCritical();

		// On invoque
		Entity summon = createSummon(caster, (int) params.getValue1(), target, template.getLevel(), critical, name);

		// On balance l'action
		actions.log(new ActionInvocation(summon, result));

		// États permanents du template (ex. Enraciné pour les plantes), appliqués
		// APRÈS le log de l'ActionInvocation pour que le client rejoue l'ajout
		// d'effet sur une entité déjà apparue.
		summon.applyPermanentStates();

		// Colosse : une invocation qui rejoint l'équipe du colosse reçoit immédiatement
		// le multiplicateur courant, au lieu d'attendre le prochain palier des 5 tours
		// (forum #11869 : un bulbe invoqué entre deux paliers voyait ses stats sauter
		// d'un coup ×N au palier suivant).
		// IMPÉRATIF : après addEntity (dans createSummon), qui fige le snapshot de
		// stats lu par le client, ET après le log de l'ActionInvocation ci-dessus.
		// Logé avant l'invocation, l'effet était pris par le client pour la signature
		// des combats d'avant le correctif du snapshot (19e3ba0), qui divisait alors
		// un snapshot déjà de base : bulbe affiché à 600 PV au lieu de 1800, encore
		// vivant avec la barre de vie à zéro (forum #12080).
		if (this.type == TYPE_COLOSSUS && summon.getTeam() == 1 && colossusMultiplier > 0) {
			applyColossusMultiplier(summon);
		}

		statistics.summon(caster, summon);
		statistics.useChip(caster, template, target, new ArrayList<>(), null);

		if (template.getCooldown() != 0) {
			addCooldown(caster, template);
		}

		caster.useTP(template.getCost());
		caster.addItemUse(template.getId());

		return result;
	}

	public int resurrectEntity(Entity caster, Cell target, Chip template, Entity target_entity) {

		if (!canAct(caster)) {
			return Attack.USE_INVALID_TARGET;
		}
		if (template.getCost() > caster.getTP()) {
			return Attack.USE_NOT_ENOUGH_TP;
		}
		if (!map.canUseAttack(caster.getCell(), target, template.getAttack())) {
			return Attack.USE_INVALID_POSITION;
		}
		if (hasCooldown(caster, template)) {
			return Attack.USE_INVALID_COOLDOWN;
		}
		if (maxUsesReached(caster, template)) {
			return Attack.USE_MAX_USES;
		}
		EffectParameters params = template.getAttack().getEffectParametersByType(Effect.TYPE_RESURRECT);
		if (params == null || !target.available(map) || !target_entity.isDead()) {
			return Attack.USE_INVALID_TARGET;
		}

		if (target_entity.isSummon()) {
			// It's a summon
			if (teams.get(target_entity.getTeam()).getSummonCount() >= SUMMON_LIMIT) {
				return Attack.USE_TOO_MANY_SUMMONS;
			}
		}

		boolean critical = generateCritical(caster);
		int result = critical ? Attack.USE_CRITICAL : Attack.USE_SUCCESS;

		ActionUseChip log = new ActionUseChip(target, template, result);
		actions.log(log);
		if (critical) caster.onCritical();

		// Resurrect : Réveil ramène à pleine vie, les autres puces à la moitié
		resurrect(caster, target_entity, target, critical, template.getId() == FightConstants.CHIP_AWAKENING.getIntValue());
		statistics.useChip(caster, template, target, new ArrayList<>(), null);
		statistics.resurrect(caster, target_entity);

		if (template.getCooldown() != 0) {
			addCooldown(caster, template);
		}

		// Hardcode awekening invulnerability
		if (result > 0 && template.getId() == 415) {
			Effect.createEffect(this, Effect.TYPE_ADD_STATE, -1, 1.0, 3.0, 3.0, critical, target_entity, caster, template.getAttack(), 1.0, true, 0, 1, 0, Effect.MODIFIER_IRREDUCTIBLE);
		}

		caster.useTP(template.getCost());
		caster.addItemUse(template.getId());

		return result;
	}

	public boolean generateCritical(Entity caster) {
		return getRandom().getDouble() < ((double) caster.getAgility() / 1000);
	}

	public Bulb createSummon(Entity owner, int type, Cell target, int level, boolean critical) {
		return createSummon(owner, type, target, level, critical, null);
	}

	public Bulb createSummon(Entity owner, int type, Cell target, int level, boolean critical, String name) {

		int fid = getNextEntityId();
		Bulb invoc = Bulb.create(owner, -fid, type, level, critical, name);
		invoc.setState(this, fid);

		int team = owner.getTeam();

		invoc.setTeam(team);
		teams.get(team).addEntity(invoc);

		// On ajoute dans les tableaux
		putEntity(invoc.getFId(), invoc);

		// On ajoute dans l'ordre de jeu
		order.addSummon(owner, invoc);

		// Cooldowns initiaux de l'invocation. Ils se comptent depuis le début du
		// combat, pas depuis l'invocation : sans ça une invocation les ignorait
		// purement et simplement (bulbe tacticien lançant Inversion dès le tour 1,
		// alors que la puce a un cooldown initial de 1).
		applyInitialCooldowns(invoc);

		// On met la cellule
		this.map.setEntity(invoc, target);

		// On l'ajoute dans les infos du combat
		actions.addEntity(invoc, critical, null);

		// Colosse : le multiplicateur de l'invocation est appliqué par summonEntity,
		// APRÈS le log de l'ActionInvocation, pour que l'action d'effet suive
		// l'action d'invocation dans le déroulé rejoué par le client.

		return invoc;
	}

	/**
	 * Applique à une invocation les cooldowns initiaux restants, calculés depuis le
	 * début du combat : une puce de cooldown initial N reste indisponible jusqu'au
	 * tour N + 1 du combat, quelle que soit la date d'invocation. Une invocation
	 * apparue au tour N + 1 ou après peut donc la lancer immédiatement.
	 *
	 * L'invocation joue dans le tour courant, juste après son invocateur, et
	 * décrémentera donc ses cooldowns une fois avant de pouvoir agir : d'où le + 1,
	 * comme pour les entités présentes au lancement du combat.
	 */
	private void applyInitialCooldowns(Entity summon) {

		int turn = order.getTurn();

		for (Chip chip : Chips.getTemplates().values()) {
			// Les cooldowns d'équipe sont déjà suivis au niveau de l'équipe, qui les
			// a reçus au lancement du combat : les réécrire ici les relancerait.
			if (chip.isTeamCooldown() || chip.getInitialCooldown() < turn) {
				continue;
			}
			summon.addCooldown(chip, chip.getInitialCooldown() + 2 - turn);
		}
	}

	public void removeInvocation(Entity invoc, boolean force) {

		// Mort d'une invocation, on la retire des listes
		teams.get(invoc.getTeam()).removeEntity(invoc);

		if (force) {
			removeEntity(invoc.getFId());
		}
	}

	public void resurrect(Entity owner, Entity entity, Cell cell, boolean critical, boolean fullLife) {

		// Une invocation n'est pas dans l'ordre de départ : elle reprend sa place juste après
		// son invocateur s'il est en vie (un mort n'est plus dans l'ordre), comme à l'invocation.
		int afterSummoner = order.getEntityTurnOrder(entity.getSummoner());
		order.addEntity(afterSummoner > 0 ? afterSummoner : startingIndex(entity), entity);
		entity.resurrect(owner, critical ? Effect.CRITICAL_FACTOR : 1.0, fullLife);
		revive(owner, entity, cell);
	}

	/** Entité qui vient de ressusciter (vie et ordre de jeu déjà rendus) : sur sa case, dans le rapport, avec ses états. */
	private void revive(Entity owner, Entity entity, Cell cell) {

		// On met la cellule
		this.map.setEntity(entity, cell);

		// On balance l'action
		actions.log(new ActionResurrect(owner, entity));

		// La mort a purgé tous les effets, y compris les états permanents (ex. Enraciné
		// d'une plante, Statique d'une tourelle) et ceux d'entrée dans le combat : on les réapplique.
		entity.applyPermanentStates();
		applyStartEffects(entity);
	}

	/** Place de départ d'une entité ressuscitée : devant le premier vivant qui la suivait au départ, sinon en fin de tour. */
	private int startingIndex(Entity entity) {
		int from = initialOrder.indexOf(entity);
		if (from >= 0) {
			for (Entity e : initialOrder.subList(from + 1, initialOrder.size())) {
				if (!e.isDead()) return order.getEntityTurnOrder(e) - 1;
			}
		}
		return order.getEntities().size();
	}

	public int getTurn() {
		return order.getTurn();
	}

	public Order getOrder() {
		return order;
	}

	public Actions getActions() {
		return actions;
	}

	public int getFullType() {
		return fullType;
	}

	public void setId(int f) {
		mId = f;
	}

	public java.util.Map<Integer, Leek> getLeeks() {
		java.util.Map<Integer, Leek> retour = new TreeMap<Integer, Leek>();
		for (Entry<Integer, Entity> e : mEntities.entrySet()) {
			Leek l = e.getValue().getLeek();
			if (l != null)
				retour.put(e.getKey(), l);
		}
		return retour;
	}

	public int getNextEntityId() {
		int id = mNextEntityId;
		mNextEntityId++;
		return id;
	}

	// Add a cooldown for a chip
	public void addCooldown(Entity entity, Chip chip) {
		addCooldown(entity, chip, chip.getCooldown());
	}

	public void addCooldown(Entity entity, Chip chip, int cooldown) {
		if (chip == null) {
			return;
		}
		if (chip.isTeamCooldown()) {
			teams.get(entity.getTeam()).addCooldown(chip, cooldown);
		} else {
			entity.addCooldown(chip, cooldown);
		}
	}

	// Chip has cooldown?
	public boolean hasCooldown(Entity entity, Chip chip) {
		if (chip == null) {
			return false;
		}
		if (chip.isTeamCooldown()) {
			return teams.get(entity.getTeam()).hasCooldown(chip.getId());
		} else {
			return entity.hasCooldown(chip.getId());
		}
	}

	// Get current cooldown of a chip
	public int getCooldown(Entity entity, Chip chip) {
		if (chip == null) {
			return 0;
		}
		if (chip.isTeamCooldown()) {
			return teams.get(entity.getTeam()).getCooldown(chip.getId());
		} else {
			return entity.getCooldown(chip.getId());
		}
	}

	public int getType() {
		return type;
	}

	public int getContext() {
		return context;
	}

	public boolean isBatch() {
		return batch;
	}

	public static int getFightContext(int type) {
		if (type == TYPE_SOLO_GARDEN || type == TYPE_TEAM_GARDEN || type == TYPE_FARMER_GARDEN || type == FULL_TYPE_WAR_GARDEN || type == FULL_TYPE_CHEST_HUNT_GARDEN || type == FULL_TYPE_COLOSSUS_GARDEN || type == FULL_TYPE_CAPTURE_FLAG_GARDEN) {
			return CONTEXT_GARDEN;
		} else if (type == TYPE_SOLO_TEST || type == TYPE_TEAM_TEST || type == TYPE_FARMER_TEST) {
			return CONTEXT_TEST;
		} else if (type == TYPE_TEAM_TOURNAMENT || type == TYPE_SOLO_TOURNAMENT || type == TYPE_FARMER_TOURNAMENT || type == FULL_TYPE_WAR_AUTO || type == FULL_TYPE_CHEST_HUNT_AUTO || type == FULL_TYPE_COLOSSUS_AUTO || type == FULL_TYPE_CAPTURE_FLAG_AUTO) {
			return CONTEXT_TOURNAMENT;
		} else if (type == FULL_TYPE_BATTLE_ROYALE) {
			return CONTEXT_BATTLE_ROYALE;
		}
		return CONTEXT_CHALLENGE;
	}

	public static int getFightType(int type) {
		if (type == TYPE_SOLO_GARDEN || type == TYPE_SOLO_CHALLENGE || type == TYPE_SOLO_TOURNAMENT || type == TYPE_SOLO_TEST) {
			return State.TYPE_SOLO;
		} else if (type == TYPE_FARMER_GARDEN || type == TYPE_FARMER_TOURNAMENT || type == TYPE_FARMER_CHALLENGE || type == TYPE_FARMER_TEST) {
			return State.TYPE_FARMER;
		} else if (type == FULL_TYPE_BATTLE_ROYALE) {
			return State.TYPE_BATTLE_ROYALE;
		} else if (type == FULL_TYPE_WAR_GARDEN || type == FULL_TYPE_WAR_AUTO) {
			return State.TYPE_WAR;
		} else if (type == FULL_TYPE_CHEST_HUNT_GARDEN || type == FULL_TYPE_CHEST_HUNT_AUTO) {
			return State.TYPE_CHEST_HUNT;
		} else if (type == FULL_TYPE_COLOSSUS_GARDEN || type == FULL_TYPE_COLOSSUS_AUTO) {
			return State.TYPE_COLOSSUS;
		} else if (type == FULL_TYPE_CAPTURE_FLAG_GARDEN || type == FULL_TYPE_CAPTURE_FLAG_AUTO) {
			return State.TYPE_CAPTURE_FLAG;
		}
		return State.TYPE_TEAM;
	}

	public static boolean isTeamAIFight(int type) {
		return getFightType(type) != TYPE_SOLO;
	}

	public static boolean isTestFight(int type) {
		return getFightContext(type) == CONTEXT_TEST;
	}

	public static boolean isChallenge(int type) {
		return getFightContext(type) == CONTEXT_CHALLENGE;
	}

	public List<Team> getTeams() {
		return teams;
	}

	public ObjectNode getDeadReport() {
		ObjectNode dead = Json.createObject();
		for (Team team : teams) {
			for (Entity entity : team.getEntities()) {
				dead.put(String.valueOf(entity.getId()), entity.isDead());
			}
		}
		return dead;
	}

	public void setContext(int context) {
		this.context = context;
	}
	public void setBatch(boolean batch) {
		this.batch = batch;
	}
	public void setType(int type) {
		this.type = type;
	}

	/**
	 * Calcule la progression du combat basée sur les dégâts infligés aux équipes.
	 * Chaque équipe contribue à 1/(n-1) de la progression (n = nombre d'équipes).
	 * La progression d'une équipe est son ratio de vie perdue.
	 */
	private double getFactionProgress() {
		int teamCount = teams.size();
		if (teamCount <= 1) return 0;

		double progress = 0;
		for (Team team : teams) {
			progress += team.getLifeRatio();
		}
		return 1 - progress / teamCount;
	}

	public double getProgress() {
		if (this.order == null) return 0;

		int entityCount = this.order.getEntities().size();

		// Progression basée sur les dégâts aux factions (équipes + coffres)
		double f = getFactionProgress();
		// Nombre de "tours d'entité", racine carrée
		double t = Math.min(1, Math.pow((double) (this.getTurn() * entityCount + this.order.getPosition()) / (maxTurns * entityCount), 0.5));

		return Math.max(t, f);
	}

	public void seed(int seed) {
		this.seed = seed;
		randomGenerator.seed(seed);
	}
	public RandomGenerator getRandom() {
		return randomGenerator;
	}

	public void setRegisterManager(RegisterManager registerManager) {
		this.registerManager = registerManager;
	}

	public RegisterManager getRegisterManager() {
		return this.registerManager;
	}

	public Date getDate() {
		return date;
	}

	public int getMaxTurns() {
		return maxTurns;
	}

	// Le dernier tour joué, celui que le journal annonce en dernier (le tour 1 ne l'est pas) : un
	// combat mené jusqu'à la limite laisse le compteur de tours un cran au-delà.
	public int getDuration() {
		return Math.max(1, lastTurn);
	}

	public void setMaxTurns(int maxTurns) {
		this.maxTurns = maxTurns;
	}

	public void setStatisticsManager(StatisticsManager statisticsManager) {
		this.statistics = statisticsManager;
	}

	public Entity getLastEntity() {
		return getEntity(mNextEntityId - 1);
	}

	public int getState() {
		return mState;
	}

	public void setState(int state) {
		mState = state;
	}

	public long getSeed() {
		return this.seed;
	}

	@Override
	public String toString() {
		return "State [\n\t" +
			String.join("\n\t", this.mEntities.values().stream().map(entity -> {
				var s = (this.order.current() == entity ? "[*] ": "") + entity.getName()
					+ " life=" + entity.getLife() + "/" + entity.getTotalLife()
					+ " str=" + entity.getStrength()
					+ " agi=" + entity.getAgility()
					+ " res=" + entity.getResistance()
					+ " tp=" + entity.getTP()
					+ " mp=" + entity.getMP()
					+ " rel_sh=" + entity.getRelativeShield() + "%"
					+ " abs_sh=" + entity.getAbsoluteShield()
					+ " pos=" + entity.getCell();
				for (var cooldown : entity.getCooldowns().entrySet()) {
					if (cooldown.getValue() > 0) {
						s += " " + (Items.getType(cooldown.getKey()) == Items.TYPE_CHIP ? Chips.getChip(cooldown.getKey()).getName() : Weapons.getWeapon(cooldown.getKey()).getName()).substring(0, 4) + "=" + cooldown.getValue();
					}
				}
				return s;
			}).collect(Collectors.toList()))
		+ "\n]";
	}

	public long moveToward(int entity, long leek_id, long pm_to_use) {
		return moveToward(getEntity(entity), leek_id, pm_to_use);
	}

	public long moveToward(Entity entity, long leek_id, long pm_to_use) {

		int pm = pm_to_use == -1 ? entity.getMP() : (int) pm_to_use;
		if (pm > entity.getMP()) {
			pm = entity.getMP();
		}
		long used_pm = 0;
		if (pm > 0) {
			var target = getEntity(leek_id);
			if (target != null && !target.isDead()) {
				var path = getMap().getPathBetween(entity.getCell(), target.getCell(), null);
				if (path != null) {
					used_pm = moveEntity(entity, path.subList(0, Math.min(path.size(), pm)));
				}
			}
		}
		return used_pm;
	}

	public long moveTowardCell(int entity, long cell_id, long pm_to_use) {
		return moveTowardCell(getEntity(entity), cell_id, pm_to_use);
	}

	public long moveTowardCell(Entity entity, long cell_id, long pm_to_use) {

		int pm = pm_to_use == -1 ? entity.getMP() : (int) pm_to_use;
		if (pm > entity.getMP()) {
			pm = entity.getMP();
		}
		long used_pm = 0;
		if (pm > 0 && entity.getCell() != null) {
			Cell target = map.getCell((int) cell_id);
			if (target != null && target != entity.getCell()) {
				// Cible obstacle : s'en approcher au plus près
				List<Cell> path = target.isWalkable()
					? map.getPathBetween(entity.getCell(), target, null)
					: map.getPathToClosestReachableCell(entity.getCell(), target);

				if (path != null) {
					used_pm = moveEntity(entity, path.subList(0, Math.min(pm, path.size())));
				}
			}
		}
		return used_pm;
	}
}
