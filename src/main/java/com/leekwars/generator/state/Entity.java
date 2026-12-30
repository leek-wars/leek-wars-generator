package com.leekwars.generator.state;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.Map.Entry;
import java.util.TreeMap;
import java.util.function.Function;

import com.leekwars.generator.util.Json;
import tools.jackson.databind.node.ObjectNode;
import com.leekwars.generator.action.ActionNovaVitality;
import com.leekwars.generator.action.ActionRemoveEffect;
import com.leekwars.generator.action.ActionUpdateEffect;
import com.leekwars.generator.action.ActionUpdateEffectTurns;
import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.attack.DamageType;
import com.leekwars.generator.attack.EntityState;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.effect.EffectParameters;
import com.leekwars.generator.effect.EffectPoison;
import com.leekwars.generator.effect.EffectRawShackleStrength;
import com.leekwars.generator.effect.EffectShackleAgility;
import com.leekwars.generator.effect.EffectShackleMP;
import com.leekwars.generator.effect.EffectShackleMagic;
import com.leekwars.generator.effect.EffectShackleStrength;
import com.leekwars.generator.effect.EffectShackleTP;
import com.leekwars.generator.effect.EffectShackleWisdom;
import com.leekwars.generator.effect.PeriodicEffect;
import com.leekwars.generator.items.Item;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.Registers;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Pathfinding;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.weapons.Weapon;
import com.leekwars.generator.weapons.Weapons;

public abstract class Entity {

	public static final int SAY_LIMIT_TURN = 2;
	public static final int SHOW_LIMIT_TURN = 5;

	public static final int TYPE_LEEK = 0;
	public static final int TYPE_BULB = 1;
	public static final int TYPE_TURRET = 2;
	public static final int TYPE_CHEST = 3;
	public static final int TYPE_MOB = 4;
	// v2.50 — les plantes (Maïs, Piment, Prototaxite) sont des invocations, mais pas des bulbes :
	// enracinées, elles ne jouent pas leur tour. Type à part pour que l'IA les distingue.
	public static final int TYPE_PLANT = 5;
	// Capture du drapeau : invincible, ne joue jamais, hors des équipes. Ne bouge que poussé,
	// attiré, repoussé ou permuté par les autres.
	public static final int TYPE_FLAG = 6;

	// Stats constants
	public final static int STAT_LIFE = 0;
	public final static int STAT_TP = 1;
	public final static int STAT_MP = 2;
	public final static int STAT_STRENGTH = 3;
	public final static int STAT_AGILITY = 4;
	public final static int STAT_FREQUENCY = 5;
	public final static int STAT_WISDOM = 6;
	public final static int STAT_ABSOLUTE_SHIELD = 9;
	public final static int STAT_RELATIVE_SHIELD = 10;
	public final static int STAT_RESISTANCE = 11;
	public final static int STAT_SCIENCE = 12;
	public final static int STAT_MAGIC = 13;
	public final static int STAT_DAMAGE_RETURN = 14;
	public final static int STAT_POWER = 15;
	public final static int STAT_CORES = 16;
	public final static int STAT_RAM = 17;

	/** Nom JSON des caractéristiques d'un équipement (celui du client), dans l'ordre d'affichage. */
	public static final Map<String, Integer> STAT_NAMES;
	static {
		var names = new LinkedHashMap<String, Integer>();
		names.put("life", STAT_LIFE);
		names.put("strength", STAT_STRENGTH);
		names.put("wisdom", STAT_WISDOM);
		names.put("agility", STAT_AGILITY);
		names.put("resistance", STAT_RESISTANCE);
		names.put("science", STAT_SCIENCE);
		names.put("magic", STAT_MAGIC);
		names.put("frequency", STAT_FREQUENCY);
		names.put("tp", STAT_TP);
		names.put("mp", STAT_MP);
		names.put("cores", STAT_CORES);
		names.put("ram", STAT_RAM);
		STAT_NAMES = Collections.unmodifiableMap(names);
	}

	/** Caractéristiques en objet par nom, dans l'ordre de STAT_NAMES et sans les zéros ; {@code value} lit la valeur d'un nom. */
	public static ObjectNode statsJSON(Function<String, Integer> value) {
		var out = Json.createObject();
		for (var stat : STAT_NAMES.keySet()) {
			var v = value.apply(stat);
			if (v != null && v != 0) out.put(stat, v);
		}
		return out;
	}

	// Characteristics
	protected Cell cell;
	protected final Stats mBaseStats;
	protected final Stats mBuffStats;
	protected String name;
	protected int mId;
	protected int mFarmer;
	protected int mLevel;
	protected int mSkin;
	protected int mHat;
	protected boolean mMetal;
	protected int mFace;
	protected int mBlood;
	protected int mMetalColor;
	protected String mFarmerName = "";
	protected String mFarmerCountry;
	protected String mTeamName = "";
	protected String mCompositionName = null;
	protected String mAIName;
	protected int mTeamId;
	protected int mAIId;
	protected int mTotalLife;
	protected int mInitialLife;
	protected boolean mStatic;
	protected int resurrected = 0;
	protected long totalOperations = 0;
	public int saysTurn = 0;
	public int showsTurn = 0;
	protected int mBirthTurn = 1;

	// Current effects on the entity (effects and launchedEffects are final;
	// passiveEffects and mCooldown are reassigned in the copy constructor, so
	// their views are non-final and must be rebound there).
	protected final ArrayList<Effect> effects = new ArrayList<Effect>();
	private final List<Effect> effectsView = Collections.unmodifiableList(effects);

	private final ArrayList<Effect> launchedEffects = new ArrayList<Effect>();
	private final List<Effect> launchedEffectsView = Collections.unmodifiableList(launchedEffects);

	private ArrayList<EffectParameters> passiveEffects = new ArrayList<EffectParameters>();
	private List<EffectParameters> passiveEffectsView = Collections.unmodifiableList(passiveEffects);

	protected Map<Integer, Integer> mCooldown = new TreeMap<Integer, Integer>();
	private Map<Integer, Integer> cooldownsView = Collections.unmodifiableMap(mCooldown);

	// EnumSet : itération dans l'ordre des ordinaux, identique d'un processus à l'autre (getStates v1-3 renvoie cet ordre)
	private final Set<EntityState> states = EnumSet.noneOf(EntityState.class);

	// Éveil des plantes : ids des entités qui ont déjà réveillé cette plante. Une entité
	// n'y figure qu'une fois — elle ne réveille la plante qu'à sa PREMIÈRE entrée dans la
	// zone —, et son id est retiré au début de son propre tour, pas au tour de combat :
	// une entité poussée dans la zone pendant le tour d'en face réveille la plante, et
	// pourra la réveiller encore en y entrant à son tour.
	private final Set<Integer> awakenedBy = new HashSet<Integer>();

	// Entité qui a déclenché le réveil en cours, le temps que l'IA de la plante tourne.
	// Portée par l'entité et non par son IA : la fonction confiée au summon() est une
	// fermeture exécutée par l'IA de l'invocateur, qui ne sait rien de la plante à part
	// ce que getEntity() lui en dit.
	private Entity awakeningTrigger = null;

	protected int team;

	public State state;

	private TreeMap<Integer, Chip> mChips = new TreeMap<Integer, Chip>();
	private Collection<Chip> chipsView = Collections.unmodifiableCollection(mChips.values());

	private List<Weapon> mWeapons = null;
	private Weapon weapon = null;
	private HashMap<Integer, Integer> itemUses = new HashMap<>();
	private HashMap<String, FightLoadout> mLoadouts = new HashMap<>();
	/** Part des stats de départ issue du capital investi (hors base de niveau, hors composants),
	 * par stat. null quand l'information n'est pas fournie (scénarios de test). */
	private Map<Integer, Integer> mCapitalStats = null;
	/**
	 * Répartition de capital avec laquelle le poireau a joué son DERNIER combat, quand elle
	 * venait d'un ensemble posé par setLoadout(). C'est la référence de facturation d'une
	 * potion : rejouer le même ensemble ne coûte rien, en changer coûte. null = le poireau
	 * est dans sa configuration persistante, celle de mCapitalStats.
	 */
	private Map<Integer, Integer> mLastFightCapital = null;
	/** Répartition de capital posée par setLoadout() dans CE combat, à mémoriser après lui.
	 * null = aucune, le poireau a joué avec ses caractéristiques persistantes. */
	private Map<Integer, Integer> mAppliedLoadoutCapital = null;
	/** Répartition avec laquelle le poireau joue en ce moment : celle du dernier setLoadout() qui
	 * l'a changée, null pour la sienne (mCapitalStats). */
	private Map<Integer, Integer> mCurrentCapital = null;
	/** Vrai si ce combat a bien consommé une potion pour poser l'ensemble. */
	private boolean mRestatCharged = false;
	/** Nom de l'ensemble posé par le dernier setLoadout() (vide pour un équipement construit
	 * en code sans nom), null si le poireau joue avec son équipement d'avant combat. */
	private String mLoadoutName = null;
	/**
	 * Pièces AMÉLIORÉES que ce poireau tient, le temps du combat : au départ celles qu'il
	 * porte, puis celles que son dernier setLoadout() a prises dans le pot de l'éleveur.
	 * Tant qu'il n'appelle pas setLoadout(), il ne rend rien — son équipement est à lui.
	 */
	private List<ComponentInstance> mHeldComponents = new ArrayList<>();
	/** Modèles des composants portés (de base ou améliorés) : un exemplaire par poireau, cf State#availableCopies. */
	private List<Integer> mComponentTemplates = new ArrayList<>();
	// Effets posés à l'entrée dans le combat, irréductibles et sans fin : {type, valeur}
	private List<int[]> mStartEffects = new ArrayList<>();

	private int usedTP;
	private int usedMP;
	private int life;

	private Registers mRegister = null;
	/** Le RegisterManager a été consulté : sans registres enregistrés, on ne le redemande pas. */
	private boolean mRegisterFetched = false;

	private boolean mHasMoved = false;
	private int fight_id;

	private Object ai;
	private Object logs;
	private Object fight;
	private Object aiFile;
	// Faux si aucune IA n'est équipée, à distinguer d'une IA introuvable ou invalide, qui plante
	// (cf EntityAI.resolve)
	private boolean aiEquipped = true;
	private Integer initialCell = null;
	private int orientation = -1;

	public Entity() {
		this(0, "");
	}

	public Entity(Integer id, String name, int farmer, int level, int life, int turn_point, int move_point, int force, int agility, int frequency, int wisdom, int resistance, int science, int magic, int cores, int ram, int skin, boolean metal, int face, int team_id, String team_name, int ai_id, String ai_name, String farmer_name, String farmer_country, int hat) {

		mId = id;
		this.name = name;
		mLevel = level;
		mFarmer = farmer;
		mSkin = skin;
		mHat = hat;
		mMetal = metal;
		mFace = face;

		mBuffStats = new Stats();
		mBaseStats = new Stats();
		mBaseStats.setStat(STAT_LIFE, life);
		mBaseStats.setStat(STAT_TP, turn_point);
		mBaseStats.setStat(STAT_MP, move_point);
		mBaseStats.setStat(STAT_STRENGTH, force);
		mBaseStats.setStat(STAT_AGILITY, agility);
		mBaseStats.setStat(STAT_FREQUENCY, frequency);
		mBaseStats.setStat(STAT_WISDOM, wisdom);
		mBaseStats.setStat(STAT_RESISTANCE, resistance);
		mBaseStats.setStat(STAT_SCIENCE, science);
		mBaseStats.setStat(STAT_MAGIC, magic);
		mBaseStats.setStat(STAT_CORES, cores);
		mBaseStats.setStat(STAT_RAM, ram);

		mTotalLife = mBaseStats.getStat(STAT_LIFE);
		mInitialLife = mTotalLife;
		this.life = mTotalLife;

		mWeapons = new ArrayList<Weapon>();

		mTeamName = team_name;
		mTeamId = team_id;
		mFarmerName = farmer_name;
		mFarmerCountry = farmer_country;
		mAIName = ai_name;
		mAIId = ai_id;

		endTurn();
	}

	public Entity(Integer id, String name) {
		mId = id;
		this.name = name;
		mLevel = 1;
		mFarmer = 0;
		mSkin = 0;
		mHat = -1;

		mBuffStats = new Stats();
		mBaseStats = new Stats();
		mBaseStats.setStat(STAT_LIFE, 0);
		mBaseStats.setStat(STAT_TP, 0);
		mBaseStats.setStat(STAT_MP, 0);
		mBaseStats.setStat(STAT_STRENGTH, 0);
		mBaseStats.setStat(STAT_AGILITY, 0);
		mBaseStats.setStat(STAT_FREQUENCY, 0);
		mBaseStats.setStat(STAT_WISDOM, 0);
		mBaseStats.setStat(STAT_RESISTANCE, 0);
		mBaseStats.setStat(STAT_SCIENCE, 0);
		mBaseStats.setStat(STAT_MAGIC, 0);
		mBaseStats.setStat(STAT_CORES, 0);
		mBaseStats.setStat(STAT_RAM, 0);

		mTotalLife = mBaseStats.getStat(STAT_LIFE);
		this.life = mTotalLife;

		mWeapons = new ArrayList<Weapon>();

		endTurn();
	}

	public Entity(Entity entity) {

		mId = entity.getId();
		this.fight_id = entity.fight_id;
		name = entity.getName();
		team = entity.getTeam();
		mLevel = entity.mLevel;
		mFarmer = entity.getFarmer();
		mBuffStats = new Stats(entity.mBuffStats);
		mBaseStats = new Stats(entity.mBaseStats);
		mInitialLife = entity.mInitialLife;
		mTotalLife = entity.mTotalLife;
		mStatic = entity.mStatic;
		saysTurn = entity.saysTurn;
		showsTurn = entity.showsTurn;
		resurrected = entity.resurrected;
		this.cell = entity.cell;
		this.life = entity.getLife();
		// Defensive copies: addWeapon / applyLoadout mutate these.
		this.mWeapons = new ArrayList<>(entity.mWeapons);
		this.mChips = new TreeMap<>(entity.mChips);
		this.chipsView = Collections.unmodifiableCollection(this.mChips.values());
		this.weapon = entity.weapon;
		this.mCooldown = new TreeMap<>(entity.mCooldown);
		this.cooldownsView = Collections.unmodifiableMap(this.mCooldown);
		this.usedTP = entity.usedTP;
		this.usedMP = entity.usedMP;
		this.passiveEffects = new ArrayList<>(entity.passiveEffects);
		this.passiveEffectsView = Collections.unmodifiableList(this.passiveEffects);
		this.mHeldComponents = new ArrayList<>(entity.mHeldComponents);
		this.mComponentTemplates = new ArrayList<>(entity.mComponentTemplates);
		this.mStartEffects = entity.mStartEffects;
		// effects and launchedEffects are final fields, each Entity gets a fresh empty list.
	}

	public Leek getLeek() {
		return null;
	}

	public abstract int getType();

	public void setCell(Cell cell) {
		this.cell = cell;
	}

	public void setRegisters(Registers registre) {
		mRegister = registre;
	}

	public Registers getRegisters() {
		return mRegister;
	}
	/** Registres enregistrés de l'entité, lus au premier appel ; null si elle n'en a aucun. */
	private Registers storedRegisters() {
		if (mRegister == null && !mRegisterFetched) {
			mRegisterFetched = true;
			String v = state.getRegisterManager().getRegisters(getId());
			if (v != null) {
				mRegister = Registers.fromJSONString(v);
			}
		}
		return mRegister;
	}

	/** Registres de l'entité ; sans registres enregistrés, des neufs, insérés en fin de combat. */
	private Registers registers() {
		if (storedRegisters() == null) {
			mRegister = new Registers(true);
		}
		return mRegister;
	}

	public String getRegister(String key) {
		return registers().get(key);
	}
	public Map<String, String> getAllRegisters() {
		return registers().getValues();
	}
	public boolean setRegister(String key, String value) {
		Registers registers = registers();
		state.statistics.registerWrite(this, key, value);
		return registers.set(key, value);
	}
	public void deleteRegister(String key) {
		// Sans registres enregistrés, rien à supprimer : pas de registres neufs, qui seraient
		// insérés ('{}') en fin de combat alors que rien n'a changé.
		Registers registers = storedRegisters();
		if (registers != null) {
			registers.delete(key);
		}
	}

	public int getHat() {
		return mHat;
	}

	public int getTeamId() {
		return mTeamId;
	}

	public String getTeamName() {
		return mTeamName;
	}

	public String getCompositionName() {
		return mCompositionName;
	}

	public String getAIName() {
		return mAIName;
	}

	public int getAIId() {
		return mAIId;
	}

	public String getFarmerName() {
		return mFarmerName;
	}

	public String getFarmerCountry() {
		if (mFarmerCountry == null) {
			return "?";
		}
		return mFarmerCountry;
	}

	public void addWeapon(Weapon w) {
		mWeapons.add(w);
		passiveEffects.addAll(w.getPassiveEffects());
	}

	public void addLoadout(FightLoadout loadout) {
		mLoadouts.put(loadout.getName(), loadout);
	}

	public FightLoadout getLoadout(String name) {
		return mLoadouts.get(name);
	}

	public static class LoadoutApplyResult {
		/** Picked forgotten weapon id (or null if none — either no candidates listed
		 * or all candidates were reserved by teammates). */
		public final Integer chosenForgotten;
		/** True iff the loadout had forgotten candidates but none were available. */
		public final boolean noForgottenAvailable;
		public LoadoutApplyResult(Integer chosenForgotten, boolean noForgottenAvailable) {
			this.chosenForgotten = chosenForgotten;
			this.noForgottenAvailable = noForgottenAvailable;
		}
	}

	public void setCapitalStats(Map<Integer, Integer> capitalStats) {
		mCapitalStats = capitalStats;
	}

	public void setLastFightCapital(Map<Integer, Integer> capital) {
		mLastFightCapital = capital;
	}

	/** Bonus de stats tirés du capital investi, en ce moment. null si l'information manque. */
	public Map<Integer, Integer> getCurrentCapitalStats() {
		return mCurrentCapital != null ? mCurrentCapital : mCapitalStats;
	}

	/** Répartition posée par setLoadout() dans ce combat, null si le poireau a gardé la sienne. */
	public Map<Integer, Integer> getAppliedLoadoutCapital() {
		return mAppliedLoadoutCapital;
	}

	public String getLoadoutName() {
		return mLoadoutName;
	}

	public void setLoadoutName(String name) {
		mLoadoutName = name;
	}

	/** Pièces améliorées que ce poireau tient en ce moment. */
	public List<ComponentInstance> getHeldComponents() {
		return mHeldComponents;
	}

	public List<Integer> getComponentTemplates() {
		return mComponentTemplates;
	}

	/** Pièce tenue pour ce modèle de composant, null s'il n'en tient pas (un exemplaire par poireau). */
	public ComponentInstance getHeldComponent(int template) {
		for (var piece : mHeldComponents) {
			if (piece.getTemplate() == template) return piece;
		}
		return null;
	}

	public void setComponentTemplates(List<Integer> templates) {
		mComponentTemplates = templates == null ? new ArrayList<>() : new ArrayList<>(templates);
	}

	public List<int[]> getStartEffects() {
		return mStartEffects;
	}

	public void setStartEffects(List<int[]> effects) {
		mStartEffects = effects == null ? new ArrayList<>() : new ArrayList<>(effects);
	}

	/** Pièces améliorées portées à l'entrée dans le combat : il les tient d'emblée. */
	public void setHeldComponents(List<ComponentInstance> instances) {
		mHeldComponents = instances == null ? new ArrayList<>() : new ArrayList<>(instances);
	}

	public boolean isRestatCharged() {
		return mRestatCharged;
	}

	public void setRestatCharged(boolean charged) {
		mRestatCharged = charged;
	}

	/** True si au moins une stat finale du loadout diffère des stats actuelles de l'entity. */
	public boolean loadoutStatsDiffer(FightLoadout loadout) {
		for (Map.Entry<Integer, Integer> e : loadout.getStats().entrySet()) {
			if (mBaseStats.getStat(e.getKey()) != e.getValue()) return true;
		}
		return false;
	}

	/**
	 * True si appliquer ce loadout impose de *réduire* le capital investi sur au moins une
	 * stat — le seul cas qui coûte une potion de restat, comme côté UI. Un loadout qui
	 * n'ajoute que des composants, ou qui ne fait qu'investir du capital libre, s'applique
	 * gratuitement.
	 *
	 * La référence n'est pas le capital persistant du poireau mais celui de son DERNIER
	 * combat (mLastFightCapital) quand il venait déjà d'un ensemble : un poireau qui
	 * enchaîne dix combats avec le même ensemble ne paie que le premier, alors qu'une
	 * répartition posée en combat n'est jamais enregistrée et devrait donc se refacturer
	 * à chaque fois.
	 * Changer d'ensemble entre deux combats, ou en revenir, repasse à la caisse.
	 *
	 * Sans information de capital (scénarios de test), on retombe sur l'ancien critère :
	 * toute différence de stat finale.
	 */
	public boolean loadoutRequiresRestat(FightLoadout loadout) {
		var loadoutCapital = loadout.getCapitalStats();
		var current = mLastFightCapital != null ? mLastFightCapital : mCapitalStats;
		if (current == null || loadoutCapital == null) {
			return loadoutStatsDiffer(loadout);
		}
		for (Map.Entry<Integer, Integer> e : current.entrySet()) {
			if (loadoutCapital.getOrDefault(e.getKey(), 0) < e.getValue()) return true;
		}
		return false;
	}

	public LoadoutApplyResult applyLoadout(FightLoadout loadout, Set<Integer> reservedForgottenWeaponIds, boolean applyStats) {
		Set<Integer> reserved = reservedForgottenWeaponIds == null ? Collections.emptySet() : reservedForgottenWeaponIds;

		// Snapshot the currently-equipped forgotten weapon (max one per leek) before
		// clearing — needed for the sticky check below.
		Integer currentForgotten = null;
		for (Weapon w : mWeapons) {
			if (w.isForgotten()) { currentForgotten = w.getId(); break; }
		}

		mWeapons.clear();
		mChips.clear();
		passiveEffects.clear();
		weapon = null;

		boolean statsRecomputed = false;
		if (applyStats) {
			for (Map.Entry<Integer, Integer> e : loadout.getStats().entrySet()) {
				mBaseStats.setStat(e.getKey(), e.getValue());
			}
			// Répartition à mémoriser après le combat : c'est elle que le combat SUIVANT
			// comparera pour savoir s'il doit une potion. Sans information de capital
			// (scénarios de test), rien à mémoriser.
			mAppliedLoadoutCapital = loadout.getCapitalStats();
			mCurrentCapital = loadout.getCapitalStats();
			statsRecomputed = true;
		} else if (mCapitalStats != null && loadout.getCapitalStats() != null) {
			// Capital inchangé (pas de restat), mais les composants du loadout s'équipent
			// quand même : stat = base de niveau + composants du loadout + capital actuel.
			for (Map.Entry<Integer, Integer> e : loadout.getStats().entrySet()) {
				int withoutCapital = e.getValue() - loadout.getCapitalStats().getOrDefault(e.getKey(), 0);
				mBaseStats.setStat(e.getKey(), withoutCapital + mCapitalStats.getOrDefault(e.getKey(), 0));
			}
			mCurrentCapital = null;
			statsRecomputed = true;
		}

		// Pot commun des pièces améliorées de l'éleveur : le poireau REND ce qu'il tenait —
		// il se rééquipe — puis y PREND ce que l'ensemble demande, premier arrivé premier
		// servi. Un poireau qui n'appelle jamais setLoadout() ne passe pas ici, donc ne rend
		// rien : son équipement d'avant combat reste à lui. Rien n'est écrit en base.
		//
		// Les stats de l'ensemble comptent déjà les stats de BASE des composants ; seule
		// l'amélioration se dispute, et elle s'ajoute par-dessus. Si les stats n'ont PAS été
		// recalculées, elles portent encore les améliorations que le poireau avait à l'entrée :
		// il ne rend rien et ne prend rien, sinon les siennes compteraient deux fois.
		if (statsRecomputed) {
			mComponentTemplates = new ArrayList<>();
			for (FightLoadout.ComponentChoice choice : loadout.getComponents()) mComponentTemplates.add(choice.template);
			if (!loadout.getComponents().isEmpty() && state != null) {
				List<ComponentInstance> previous = mHeldComponents;
				mHeldComponents = new ArrayList<>();
				state.releaseComponents(mFarmer, previous);
				for (FightLoadout.ComponentChoice choice : loadout.getComponents()) {
					ComponentInstance taken = state.takeComponent(mFarmer, choice.template, choice.stats, previous);
					if (taken == null) continue;
					mHeldComponents.add(taken);
					for (Map.Entry<Integer, Integer> e : taken.getStats().entrySet()) {
						mBaseStats.setStat(e.getKey(), mBaseStats.getStat(e.getKey()) + e.getValue());
					}
				}
			}
		}

		// Resolve which forgotten weapon (if any) this leek ends up with.
		// Sticky: if the leek already wore one of the listed candidates and it isn't
		// reserved by a teammate, keep it (avoids disruptive swaps).
		// Otherwise: take the first candidate that isn't reserved.
		Integer chosenForgotten = null;
		List<Integer> alts = loadout.getForgottenWeapons();
		if (alts != null && !alts.isEmpty()) {
			if (currentForgotten != null && alts.contains(currentForgotten) && !reserved.contains(currentForgotten)) {
				chosenForgotten = currentForgotten;
			} else {
				for (Integer alt : alts) {
					if (!reserved.contains(alt)) {
						chosenForgotten = alt;
						break;
					}
				}
			}
		}
		boolean noForgottenAvailable = (alts != null && !alts.isEmpty() && chosenForgotten == null);

		if (loadout.getWeapons() != null) {
			for (Integer weaponId : loadout.getWeapons()) {
				Weapon w = Weapons.getWeapon(weaponId);
				if (w != null) addWeapon(w);
			}
		}
		if (chosenForgotten != null) {
			Weapon w = Weapons.getWeapon(chosenForgotten);
			if (w != null) addWeapon(w);
		}
		if (loadout.getChips() != null) {
			for (Integer chipId : loadout.getChips()) {
				addChip(Chips.getChip(chipId));
			}
		}

		mTotalLife = mBaseStats.getStat(STAT_LIFE);
		mInitialLife = mTotalLife;
		life = mTotalLife;
		mLoadoutName = loadout.getName() == null ? "" : loadout.getName();
		return new LoadoutApplyResult(chosenForgotten, noForgottenAvailable);
	}

	public Stats getBaseStats() {
		return mBaseStats;
	}

	public Cell getCell() {
		return cell;
	}

	/**
	 * Returns the id related to this fight
	 */
	public int getFId() {
		return fight_id;
	}
	/**
	 * Returns the real entity id
	 */
	public int getId() {
		return mId;
	}
	public void setId(int id) {
		mId = id;
	}
	public int getLevel() {
		return mLevel;
	}
	public int getLife() {
		return life;
	}

	public int getTotalLife() {
		return mTotalLife;
	}

	/**
	 * Vie max en plus, sans soin (Nova vitalité, Vitalité sur un insoignable, passif dégâts → vie
	 * max) : le client rejoue l'action sans toucher à la vie courante.
	 */
	public void gainMaxLife(int value, Entity caster) {
		state.log(new ActionNovaVitality(this, value));
		addTotalLife(value, caster);
	}

	public void addTotalLife(int vitality, Entity caster) {
		mTotalLife += vitality;
		state.statistics.vitality(this, caster, vitality);
		// Un buff de vie max (Vitalité, Nova Vitalité...) doit ré-évaluer les trophées de
		// caractéristiques tout de suite, comme addLife/updateBuffStats : sinon le trophée de
		// vie (Tank...) ne se déclenche qu'au prochain event sans rapport (soin, boost de
		// bouclier) au lieu du moment où la vie max franchit le seuil.
		state.statistics.characteristics(this);
	}

	public void setTotalLife(int vitality) {
		mTotalLife = vitality;
		mInitialLife = vitality;
	}

	public int getInitialLife() {
		return mInitialLife;
	}

	public void setName(String name) {
		this.name = name;
	}
	public String getName() {
		return name;
	}
	public int getStat(int id) {
		return mBaseStats.getStat(id) + mBuffStats.getStat(id);
	}

	public int getStrength() {
		return getStat(Entity.STAT_STRENGTH);
	}

	public int getAgility() {
		return getStat(Entity.STAT_AGILITY);
	}

	public int getResistance() {
		return getStat(Entity.STAT_RESISTANCE);
	}

	public int getScience() {
		return getStat(Entity.STAT_SCIENCE);
	}

	public int getMagic() {
		return getStat(Entity.STAT_MAGIC);
	}

	public int getWisdom() {
		return getStat(Entity.STAT_WISDOM);
	}

	public int getRelativeShield() {
		return getStat(Entity.STAT_RELATIVE_SHIELD);
	}

	public int getAbsoluteShield() {
		return getStat(Entity.STAT_ABSOLUTE_SHIELD);
	}

	public int getDamageReturn() {
		return getStat(Entity.STAT_DAMAGE_RETURN);
	}

	public int getFrequency() {
		return getStat(Entity.STAT_FREQUENCY);
	}

	public int getCores() {
		return getStat(Entity.STAT_CORES);
	}

	public int getRAM() {
		return getStat(Entity.STAT_RAM);
	}

	public int getTotalTP() {
		return getStat(Entity.STAT_TP);
	}

	public int getTotalMP() {
		return getStat(Entity.STAT_MP);
	}

	public int getMP() {
		return getTotalMP() - usedMP;
	}

	public int getTP() {
		return getTotalTP() - usedTP;
	}

	public int getPower() {
		return getStat(Entity.STAT_POWER);
	}

	public int getTeam() {
		return team;
	}

	public Weapon getWeapon() {
		return weapon;
	}

	public boolean hasWeapon(int id_tmp) {
		for (Weapon w : mWeapons) {
			if (w.getId() == id_tmp)
				return true;
		}
		return false;
	}

	public List<Weapon> getWeapons() {
		return mWeapons;
	}

	public boolean isDead() {
		return life <= 0;
	}

	public void removeLife(int pv, int erosion, Entity attacker, DamageType type, Effect effect, Item item) {

		if (isDead()) return;

		if (pv < 0) pv = 0;
		if (erosion < 0) erosion = 0;
		if (pv > life) {
			pv = life;
		}
		life -= pv;

		// Add erosion
		mTotalLife -= erosion;
		if (mTotalLife < 1) mTotalLife = 1;

		if (pv > 0) {
			state.statistics.damage(this, attacker, pv, type, effect);
		}
		if (erosion > 0) {
			state.statistics.damage(this, attacker, erosion, DamageType.NOVA, effect);
		}

		if (life <= 0) {
			state.onPlayerDie(this, attacker, item);
			die();
		}
	}

	public void onDirectDamage(int damage) {
		if (isDead()) return;
		for (Weapon weapon : mWeapons) {
			for (EffectParameters effect : weapon.getPassiveEffects()) {
				activateOnDamagePassiveEffect(effect, weapon.getAttack(), damage);
			}
		}
	}
	public void onNovaDamage(int damage) {
		if (isDead()) return;
		for (Weapon weapon : mWeapons) {
			for (EffectParameters effect : weapon.getPassiveEffects()) {
				activateOnNovaDamagePassiveEffect(effect, weapon.getAttack(), damage);
			}
		}
	}
	public void onPoisonDamage(int damage) {
		if (isDead()) return;
		for (Weapon weapon : mWeapons) {
			for (EffectParameters effect : weapon.getPassiveEffects()) {
				activateOnPoisonDamagePassiveEffect(effect, weapon.getAttack(), damage);
			}
		}
	}

	public void onMoved(Entity by) {
		if (isDead()) return;
		if (by == this) return; // Déplacement subi uniquement
		for (Weapon weapon : mWeapons) {
			for (EffectParameters effect : weapon.getPassiveEffects()) {
				activateOnMovedPassiveEffect(effect, weapon.getAttack());
			}
		}
	}

	public void onAllyKilled() {
		if (isDead()) return;
		for (Weapon weapon : mWeapons) {
			for (EffectParameters effect : weapon.getPassiveEffects()) {
				activateOnAllyKilledPassiveEffect(effect, weapon.getAttack());
			}
		}
	}

	public void onCritical() {
		if (isDead()) return;
		for (Weapon weapon : mWeapons) {
			for (EffectParameters effect : weapon.getPassiveEffects()) {
				activateOnCriticalPassiveEffect(effect, weapon.getAttack());
			}
		}
	}

	public void onKill() {
		if (isDead()) return;
		for (Weapon weapon : mWeapons) {
			for (EffectParameters effect : weapon.getPassiveEffects()) {
				activateOnKillPassiveEffect(effect, weapon.getAttack());
			}
		}
	}

	public void activateOnMovedPassiveEffect(EffectParameters effect, Attack attack) {
		if (effect.getId() == Effect.TYPE_MOVED_TO_MP) {
			double value = effect.getValue1();
			boolean stackable = (effect.getModifiers() & Effect.MODIFIER_STACKABLE) != 0;
			Effect.createEffect(this.state, Effect.TYPE_RAW_BUFF_MP, effect.getTurns(), 1, value, 0, false, this, this, attack, 0, stackable, 0, 1, 0, effect.getModifiers());
		}
	}

	public void activateOnDamagePassiveEffect(EffectParameters effect, Attack attack, int inputValue) {
		if (effect.getId() == Effect.TYPE_DAMAGE_TO_ABSOLUTE_SHIELD) {
			double value = inputValue * (effect.getValue1() / 100);
			boolean stackable = (effect.getModifiers() & Effect.MODIFIER_STACKABLE) != 0;
			Effect.createEffect(this.state, Effect.TYPE_RAW_ABSOLUTE_SHIELD, effect.getTurns(), 1, value, 0, false, this, this, attack, 0, stackable, 0, 0, 0, effect.getModifiers());
		}
		else if (effect.getId() == Effect.TYPE_DAMAGE_TO_STRENGTH) {
			double value = inputValue * (effect.getValue1() / 100);
			boolean stackable = (effect.getModifiers() & Effect.MODIFIER_STACKABLE) != 0;
			Effect.createEffect(this.state, Effect.TYPE_RAW_BUFF_STRENGTH, effect.getTurns(), 1, value, 0, false, this, this, attack, 0, stackable, 0, 0, 0, effect.getModifiers());
		}
		else if (effect.getId() == Effect.TYPE_DAMAGE_TO_RESISTANCE) {
			double value = inputValue * (effect.getValue1() / 100);
			boolean stackable = (effect.getModifiers() & Effect.MODIFIER_STACKABLE) != 0;
			Effect.createEffect(this.state, Effect.TYPE_RAW_BUFF_RESISTANCE, effect.getTurns(), 1, value, 0, false, this, this, attack, 0, stackable, 0, 0, 0, effect.getModifiers());
		}
		else if (effect.getId() == Effect.TYPE_DAMAGE_TO_VITALITY) {
			// Vie max seulement, sans soin : la vie courante ne bouge pas.
			int value = (int) Math.round(inputValue * (effect.getValue1() / 100));
			if (value > 0) gainMaxLife(value, this);
		}
	}

	public void activateOnNovaDamagePassiveEffect(EffectParameters effect, Attack attack, int inputValue) {
		if (effect.getId() == Effect.TYPE_NOVA_DAMAGE_TO_MAGIC) {
			double value = inputValue * (effect.getValue1() / 100);
			boolean stackable = (effect.getModifiers() & Effect.MODIFIER_STACKABLE) != 0;
			Effect.createEffect(this.state, Effect.TYPE_RAW_BUFF_MAGIC, effect.getTurns(), 1, value, 0, false, this, this, attack, 0, stackable, 0, 0, 0, effect.getModifiers());
		}
	}

	public void activateOnPoisonDamagePassiveEffect(EffectParameters effect, Attack attack, int inputValue) {
		if (effect.getId() == Effect.TYPE_POISON_TO_SCIENCE) {
			double value = inputValue * (effect.getValue1() / 100);
			boolean stackable = (effect.getModifiers() & Effect.MODIFIER_STACKABLE) != 0;
			Effect.createEffect(this.state, Effect.TYPE_RAW_BUFF_SCIENCE, effect.getTurns(), 1, value, 0, false, this, this, attack, 0, stackable, 0, 0, 0, effect.getModifiers());
		}
	}

	public void activateOnAllyKilledPassiveEffect(EffectParameters effect, Attack attack) {
		if (effect.getId() == Effect.TYPE_ALLY_KILLED_TO_AGILITY) {
			double value = effect.getValue1();
			boolean stackable = (effect.getModifiers() & Effect.MODIFIER_STACKABLE) != 0;
			Effect.createEffect(this.state, Effect.TYPE_RAW_BUFF_AGILITY, effect.getTurns(), 1, value, 0, false, this, this, attack, 0, stackable, 0, 0, 0, effect.getModifiers());
		}
	}

	public void activateOnCriticalPassiveEffect(EffectParameters effect, Attack attack) {
		if (effect.getId() == Effect.TYPE_CRITICAL_TO_HEAL) {
			if (this.getLife() < this.getTotalLife()) {
				double value1 = effect.getValue1();
				double value2 = effect.getValue2();
				double jet = state.getRandom().getDouble();
				Effect.createEffect(this.state, Effect.TYPE_RAW_HEAL, 0, 1, value1, value2, false, this, this, attack, jet, false, 0, 1, 0, effect.getModifiers());
			}
		}
	}

	public void activateOnKillPassiveEffect(EffectParameters effect, Attack attack) {
		if (effect.getId() == Effect.TYPE_KILL_TO_TP) {
			double value = effect.getValue1();
			Effect.createEffect(this.state, Effect.TYPE_RAW_BUFF_TP, effect.getTurns(), 1, value, value, false, this, this, attack, 0, true, 0, 1, 0, effect.getModifiers());
		}
	}

	public void addLife(Entity healer, int pv) {
		if (pv < 0) pv = 0;
		if (pv > getTotalLife() - life) {
			pv = getTotalLife() - life;
		}
		life += pv;
		state.statistics.heal(healer, this, pv);
		state.statistics.characteristics(this);
	}

	public void setTeam(int team) {
		this.team = team;
	}

	public void setWeapon(Weapon weapon) {
		this.weapon = weapon;
	}

	// At the start of his turn, apply effects that affects the entity at the
	// beginning of his turn (poisons, ...) and decrease duration of his launched
	// effects
	public void startTurn() {

		// Une plante à zone compte son temps en réveils, jamais en tours : ses cooldowns
		// sont décrémentés par State.awakePlant(). Le reste de l'entretien de début de
		// tour la concerne comme n'importe qui — c'est là que les poisons qu'elle subit
		// s'appliquent et que les effets non périodiques qu'elle a posés vieillissent.
		if (!hasAwakening()) {
			applyCoolDown();
		}

		state.statistics.entityTurn(this);

		ArrayList<Effect> effectsCopy = new ArrayList<Effect>(this.effects);
		for (Effect effect : effectsCopy) {
			if (!(effect instanceof PeriodicEffect periodic)) {
				continue;
			}
			periodic.applyStartTurn(state);
			if (isDead()) {
				return;
			}
			// Un tour de moins par coup, chez sa cible (cf. PeriodicEffect)
			if (periodic.getTurns() != -1) {
				loseEffectTurn(periodic);
			}
		}

		for (int e = 0; e < launchedEffects.size(); ++e) {

			Effect effect = launchedEffects.get(e);

			// Décompté chez sa cible (plus haut)
			if (effect instanceof PeriodicEffect) {
				continue;
			}

			if (effect.getTurns() != -1) { // Decrease duration
				effect.setTurns(effect.getTurns() - 1);
			}

			if (effect.getTurns() == 0) { // Effect done

				effect.getTarget().removeEffect(effect);
				launchedEffects.remove(e);
				e--;
			}
		}
	}

	// Restore TP and MP at the end of turn
	public void endTurn() {

		usedMP = 0;
		usedTP = 0;

		saysTurn = 0;
		showsTurn = 0;

		itemUses.clear();

		// Propagation des effets
		for (Effect effect : effects) {
			if (effect.propagate > 0) {
				Attack attack = effect.getAttack();
				EffectParameters propagation = attack.getEffects().get(0); // First effect is the propagation information
				EffectParameters original = attack.getEffects().get(1); // Second effect is the actual effect
				double jet = state.getRandom().getDouble();
				for (Entity target : getEntitiesAround(effect.propagate)) {
					if ((propagation.getModifiers() & Effect.MODIFIER_NOT_REPLACEABLE) != 0 && target.hasEffect(attack.getItemId())) {
						continue; // La cible a déjà l'effet et il n'est pas remplacable
					}
					Effect.createEffect(state, effect.getID(), original.getTurns(), 1, original.getValue1(), original.getValue2(), effect.isCritical(), target, effect.getCaster(), attack, jet, (propagation.getModifiers() & Effect.MODIFIER_STACKABLE) != 0, 0, 0, effect.propagate, effect.modifiers);
				}
			}
		}
	}

	public boolean hasEffect(int attackID) {
		for (Effect target_effect : effects) {
			if (target_effect.getAttack() != null && target_effect.getAttack().getItemId() == attackID) return true;
		}
		return false;
	}

	// When entity dies
	public void die() {

		life = 0;

		// Remove launched effects
		while (launchedEffects.size() > 0) {
			Effect effect = launchedEffects.get(0);
			effect.getTarget().removeEffect(effect);
			launchedEffects.remove(0);
		}

		// Remove effects
		while (effects.size() > 0) {
			var effect = effects.get(0);
			effect.getCaster().removeLaunchedEffect(effect);
			effects.remove(0); // Don't send remove effect action, the client will remove the effects itself
		}
		updateBuffStats(); // Update target stats

		// Kill summons
		List<Entity> entities = new ArrayList<Entity>(state.getTeamEntities(getTeam()));
		for (Entity e : entities) {
			if (e.isSummon() && e.getSummoner().getFId() == getFId()) {
				state.onPlayerDie(e, null, null);
				e.die();
			}
		}
	}

	public void updateBuffStats() {
		mBuffStats.clear();
		states.clear();
		for (Effect effect : effects) {
			if (effect.getStats() != null)
				mBuffStats.addStats(effect.getStats());
			if (effect.getState() != null) {
				states.add(effect.getState());
			}
		}
	}

	public void updateBuffStats(int id, int delta, Entity caster) {
		mBuffStats.updateStat(id, delta);
		state.statistics.characteristics(this);
		state.statistics.updateStat(this, id, delta, caster);
	}

	public void addEffect(Effect effect) {
		effects.add(effect);
	}

	/*
	 * Remove an active effect of the entity. Also add a fight log
	 */
	public void removeEffect(Effect effect) {

		state.log(new ActionRemoveEffect(effect.getLogID()));
		effects.remove(effect);

		updateBuffStats();
	}

	public void addLaunchedEffect(Effect effect) {
		launchedEffects.add(effect);
	}

	public void removeLaunchedEffect(Effect effect) {
		launchedEffects.remove(effect);
	}

	public void updateEffect(Effect effect) {
		state.log(new ActionUpdateEffect(effect.getLogID(), effect.value));
	}

	public void updateEffectTurns(Effect effect) {
		state.log(new ActionUpdateEffectTurns(effect.getLogID(), effect.getTurns()));
	}

	/** Retire un tour à un effet de l'entité. Renvoie vrai s'il tombe à 0, et disparaît. */
	public boolean loseEffectTurn(Effect effect) {
		effect.setTurns(effect.getTurns() - 1);
		if (effect.getTurns() > 0) {
			return false;
		}
		effect.getCaster().removeLaunchedEffect(effect);
		removeEffect(effect);
		return true;
	}

	public void clearEffects() {

		for (int i = 0; i < effects.size(); ++i) {

			Effect effect = effects.get(i);

			effect.getCaster().removeLaunchedEffect(effect);
			removeEffect(effect);
			i--;
		}

		effects.clear();
	}

	public void reduceEffects(double percent, Entity caster) {
		for (int i = 0; i < effects.size(); ++i) {
			var effect = effects.get(i);
			// Irreductible effect? skip
			if ((effect.getModifiers() & Effect.MODIFIER_IRREDUCTIBLE) != 0) continue;

			effect.reduce(percent, caster);
			if (effect.value <= 0) {
				effect.getCaster().removeLaunchedEffect(effect);
				removeEffect(effects.get(i));
				i--;
			} else {
				updateEffect(effects.get(i));
			}
		}
		updateBuffStats();
	}

	public void reduceEffectsTotal(double percent, Entity caster) {
		for (int i = 0; i < effects.size(); ++i) {
			var effect = effects.get(i);

			effect.reduce(percent, caster);
			if (effect.value <= 0) {
				effect.getCaster().removeLaunchedEffect(effect);
				removeEffect(effect);
				i--;
			} else {
				updateEffect(effect);
			}
		}
		updateBuffStats();
	}

	public void clearPoisons(Entity caster) {
		int poisonsRemoved = 0;
		for (int i = 0; i < effects.size(); ++i) {
			Effect effect = effects.get(i);
			if (effect instanceof EffectPoison) {
				effect.getCaster().removeLaunchedEffect(effect);
				removeEffect(effect);
				i--;
				poisonsRemoved += effect.getValue();
			}
		}
		state.statistics.antidote(this, caster, poisonsRemoved);
	}

	public void removeShackles() {
		for (int i = 0; i < effects.size(); ++i) {
			Effect effect = effects.get(i);
			// Une entrave irréductible reste, comme pour la réduction d'effets
			if ((effect.getModifiers() & Effect.MODIFIER_IRREDUCTIBLE) != 0) continue;
			if (effect instanceof EffectShackleTP || effect instanceof EffectShackleMP || effect instanceof EffectShackleAgility || effect instanceof EffectShackleMagic || effect instanceof EffectShackleStrength || effect instanceof EffectRawShackleStrength || effect instanceof EffectShackleWisdom) {
				effect.getCaster().removeLaunchedEffect(effect);
				removeEffect(effect);
				i--;
			}
		}
	}

	public void applyCoolDown() {
		decrementOrRemove(mCooldown);
	}

	/** Plante à zone d'Éveil ? Faux pour toute entité qui n'est pas une invocation à zone. */
	public boolean hasAwakening() {
		return false;
	}

	/** Rayon de la zone d'Éveil, 0 si l'entité n'en a pas. */
	public int getAwakeningZone() {
		return 0;
	}

	/** PT rendus à plein : à chaque réveil pour une plante, comme une fin de tour pour les autres. */
	public void refillTP() {
		usedTP = 0;
	}

	/** L'entité a-t-elle déjà réveillé cette plante depuis le début de son dernier tour ? */
	public boolean wasAwakenedBy(Entity trigger) {
		return awakenedBy.contains(trigger.getFId());
	}

	public void markAwakenedBy(Entity trigger) {
		awakenedBy.add(trigger.getFId());
	}

	/** Début du tour de `trigger` : elle peut de nouveau réveiller cette plante. */
	public void forgetAwakenedBy(Entity trigger) {
		awakenedBy.remove(trigger.getFId());
	}

	/** Ids des entités qui ont réveillé cette plante depuis le début de leur dernier tour. */
	public Set<Integer> getAwakenedBy() {
		return Collections.unmodifiableSet(awakenedBy);
	}

	/** Entité qui a réveillé cette plante, pendant que son IA tourne. Nulle sinon. */
	public Entity getAwakeningTrigger() {
		return awakeningTrigger;
	}

	public void setAwakeningTrigger(Entity trigger) {
		this.awakeningTrigger = trigger;
	}

	/** Decrement every cooldown by 1; remove entries that reach 0. Shared with Team. */
	static void decrementOrRemove(Map<Integer, Integer> cooldowns) {
		var it = cooldowns.entrySet().iterator();
		while (it.hasNext()) {
			Entry<Integer, Integer> chip = it.next();
			if (chip.getValue() <= 1) {
				it.remove();
			} else {
				chip.setValue(chip.getValue() - 1);
			}
		}
	}

	public void addChip(Chip chip) {
		if (chip != null) {
			if (mChips.size() < getRAM()) {
				mChips.put(chip.getId(), chip);
			}
		}
	}

	// Chip has just been used, we must store the cooldown (entity cooldown)
	public void addCooldown(Chip chip, int cooldown) {

		mCooldown.put(chip.getId(), cooldown == -1 ? State.MAX_TURNS + 2 : cooldown);
	}

	// Entity has cooldown for this chip?
	public boolean hasCooldown(int chipID) {
		return mCooldown.containsKey(chipID);
	}

	// Get current cooldown for a chip
	public int getCooldown(int chipID) {
		if (!hasCooldown(chipID)) {
			return 0;
		}
		return mCooldown.get(chipID);
	}

	public Map<Integer, Integer> getCooldowns() {
		return cooldownsView;
	}

	public int getFarmer() {
		return mFarmer;
	}

	public Chip getChip(int id) {
		return mChips.get(id);
	}

	public Collection<Chip> getChips() {
		return chipsView;
	}

	public int getSkin() {
		return mSkin;
	}

	public boolean getMetal() {
		return mMetal;
	}

	public int getFace() {
		return mFace;
	}

	public List<Effect> getEffects() {
		return effectsView;
	}

	public List<Effect> getLaunchedEffects() {
		return launchedEffectsView;
	}

	public List<EffectParameters> getPassiveEffects() {
		return passiveEffectsView;
	}

	public void setLevel(int level) {
		mLevel = level;
	}

	public void resurrect(Entity entity, double factor, boolean fullLife) {
		if (fullLife) {
			life = mTotalLife;
		} else {
			mTotalLife = Math.max(10, (int) Math.round(mTotalLife * 0.5 * factor));
			life = mTotalLife / 2;
		}
		resurrected++;
		endTurn();
	}

	public void useTP(int tp) {
		usedTP += tp;
		state.statistics.useTP(tp);
	}

	public void useMP(int mp) {
		usedMP += mp;
		state.statistics.useMP(mp);
	}

	@Override
	public String toString() {
		return name;
	}

	public boolean isAlive() {
		return !isDead();
	}

	public boolean isSummon() {
		return false;
	}

	public Entity getSummoner() {
		return null;
	}

	public void setLife(int life) {
		mBaseStats.setStat(STAT_LIFE, life);
		this.life = life;
	}
	public void setStrength(int strength) {
		mBaseStats.setStat(STAT_STRENGTH, strength);
	}
	public void setAgility(int agility) {
		mBaseStats.setStat(STAT_AGILITY, agility);
	}
	public void setWisdom(int wisdom) {
		mBaseStats.setStat(STAT_WISDOM, wisdom);
	}
	public void setResistance(int resistance) {
		mBaseStats.setStat(STAT_RESISTANCE, resistance);
	}
	public void setScience(int science) {
		mBaseStats.setStat(STAT_SCIENCE, science);
	}
	public void setMagic(int magic) {
		mBaseStats.setStat(STAT_MAGIC, magic);
	}
	public void setFrequency(int frequency) {
		mBaseStats.setStat(STAT_FREQUENCY, frequency);
	}
	public void setCores(int cores) {
		mBaseStats.setStat(STAT_CORES, cores);
	}
	public void setRAM(int ram) {
		mBaseStats.setStat(STAT_RAM, ram);
	}
	public void setTP(int tp) {
		mBaseStats.setStat(STAT_TP, tp);
	}
	public void setMP(int mp) {
		mBaseStats.setStat(STAT_MP, mp);
	}
	public void setFarmer(int farmer) {
		this.mFarmer = farmer;
	}
	public void setFarmerName(String name) {
		this.mFarmerName = name;
	}
	public void setFarmerCountry(String country) {
		this.mFarmerCountry = country;
	}
	public void setAIName(String ai) {
		this.mAIName = ai;
	}
	public void setTeamID(int team) {
		this.mTeamId = team;
	}
	public void setTeamName(String name) {
		this.mTeamName = name;
	}
	public void setCompositionName(String name) {
		this.mCompositionName = name;
	}

	public void setSkin(int skin) {
		mSkin = skin;
	}

	public void setHat(int hat) {
		mHat = hat;
	}

	public void setMetal(boolean metal) {
		mMetal = metal;
	}

	public void setFace(int face) {
		mFace = face;
	}

	public int getBlood() {
		return mBlood;
	}

	public void setBlood(int blood) {
		mBlood = blood;
	}

	public int getMetalColor() {
		return mMetalColor;
	}

	public void setMetalColor(int metalColor) {
		mMetalColor = metalColor;
	}

	public List<Entity> getSummons(boolean get_dead) {
		List<Entity> summons = new ArrayList<Entity>();
		for (Entity e : state.getTeamEntities(getTeam(), get_dead)) {
			if (e.isSummon() && e.getSummoner().getFId() == getFId()) {
				summons.add(e);
			}
		}
		return summons;
	}

	public List<Entity> getEntitiesAround(int distance) {
		List<Entity> entities = new ArrayList<Entity>();
		for (Entity entity : state.getEntities().values()) {
			if (entity != this && entity.getDistance(this) <= distance) {
				entities.add(entity);
			}
		}
		return entities;
	}

	public int getDistance(Entity entity) {
		if (isDead() || entity.isDead()) return 999;
		return Pathfinding.getCaseDistance(getCell(), entity.getCell());
	}

	public int getResurrected() {
		return this.resurrected;
	}

	public long getTotalOperations() {
		return this.totalOperations;
	}

	public Map<Integer, Integer> loot(State state) {
		return new TreeMap<>();
	}

	public void setState(State state, int fid) {
		this.state = state;
		this.fight_id = fid;
	}

	public void setAI(Object ai) {
		this.ai = ai;
	}

	public Object getAI() {
		return ai;
	}

	public Object getLogs() {
		return logs;
	}

	public void setLogs(Object logs) {
		this.logs = logs;
	}

	public Object getFight() {
		return this.fight;
	}

	public Object getAIFile() {
		return this.aiFile;
	}

	public void setFight(Object fight) {
		this.fight = fight;
	}

	public void setAIFile(Object aiFile) {
		this.aiFile = aiFile;
	}

	public boolean isAIEquipped() {
		return this.aiEquipped;
	}

	public void setAIEquipped(boolean aiEquipped) {
		this.aiEquipped = aiEquipped;
	}

	public void setRelativeShield(int shield) {
		this.mBaseStats.setStat(STAT_RELATIVE_SHIELD, shield);
	}

	public void setAbsoluteShield(int shield) {
		this.mBaseStats.setStat(STAT_ABSOLUTE_SHIELD, shield);
	}

	public boolean hasState(EntityState state) {
		return this.states.contains(state);
	}

    public void addState(EntityState state) {
		this.states.add(state);
    }

	public Set<EntityState> getStates() {
		return this.states;
	}

	public void setBirthTurn(int birthTurn) {
		mBirthTurn = birthTurn;
	}

	public int getBirthTurn() {
		return mBirthTurn;
	}

	public void addOperations(long operations) {
		this.totalOperations += operations;
	}

	public void setInitialCell(Integer cell) {
		this.initialCell = cell;
	}

	public Integer getInitialCell() {
		return initialCell;
	}

	public void setDead(boolean dead) {
		if (dead) {
			this.life = 0;
		}
	}

	public void setOrientation(int orientation) {
		this.orientation = orientation;
	}

	public int getOrientation() {
		return this.orientation;
	}

	public long getItemUses(int itemID) {
		return this.itemUses.getOrDefault(itemID, 0);
	}

	public void addItemUse(int id) {
		this.itemUses.merge(id, 1, Integer::sum);
	}

	public void startFight() {

	}

	// États permanents de l'entité (ex. Statique d'une tourelle), posés au début du combat ou
	// à l'invocation. La mort purge tous les effets : State les repose à la résurrection.
	public void applyPermanentStates() {

	}

	/**
	 * L'entité subit-elle cet effet (type, première valeur) lancé par une autre ? Oui pour toute
	 * entité, sauf le drapeau de la Capture du drapeau. Une cible qui le refuse n'est pas comptée
	 * parmi les cibles du coup.
	 */
	public boolean acceptsEffect(int effect, double value) {
		return true;
	}

	// Effet ADD_STATE infini, irréductible, auto-appliqué.
	protected void addPermanentState(EntityState s) {
		Effect.createEffect(state, Effect.TYPE_ADD_STATE, -1, 1, s.ordinal(), 0, false, this, this, null, 0, false, 0, 1, 0, Effect.MODIFIER_IRREDUCTIBLE);
	}
}
