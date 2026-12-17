package test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Before;
import org.junit.Ignore;

import com.leekwars.generator.ErrorManager;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.Generator;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.leek.RegisterManager;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.FightLoadout;
import com.leekwars.generator.test.LocalTrophyManager;
import com.leekwars.generator.util.Json;
import com.leekwars.generator.weapons.Weapon;
import com.leekwars.generator.weapons.Weapons;

import tools.jackson.databind.JsonNode;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;

/**
 * Shared scaffolding for fight tests. Subclasses get a Generator, a Fight with two
 * teams, two leeks (configurable via {@link #createLeeks()}), an in-memory
 * RegisterManager, and helpers to attach AI snippets via AIFile + run the fight.
 *
 * Tests that only probe Java-side APIs should call {@link #initFightOnly()} (skips
 * the 64-turn loop). Tests that need AI execution call {@link #runFight()}.
 */
@Ignore
public abstract class FightTestBase {

	// Single shared counter ensures unique AIFile paths across the entire test suite —
	// avoids JVM class name collisions when several tests compile within the same ms.
	private static final AtomicLong AI_COUNTER = new AtomicLong(10_000_000);

	protected Generator generator;
	protected Fight fight;
	protected FarmerLog farmerLog;
	protected final HashMap<Integer, String> registerStore = new HashMap<>();

	@Before
	public void setUp() {
		generator = new Generator();
		fight = new Fight(generator);
		fight.getState().setRegisterManager(new RegisterManager() {
			@Override public String getRegisters(int leek) { return registerStore.get(leek); }
			@Override public void saveRegisters(int leek, String registers, boolean is_new) { registerStore.put(leek, registers); }
		});
		fight.setStatisticsManager(new LocalTrophyManager());
		createLeeks();
		farmerLog = new FarmerLog(fight, 0);
		// Tous les tests poireaux ont farmer=0 ; on donne un pool large par défaut pour
		// que setLoadout(name) n'échoue pas faute de potion. Les tests qui veulent
		// vérifier le comportement "pas de potion" peuvent override à 0.
		fight.getState().setRestatPotionsAvailable(0, 999);
	}

	/** Subclasses populate fight teams here. Default: 1v1 with two stock leeks. */
	protected abstract void createLeeks();

	/**
	 * Cores must be > 0 (maxOperations = cores * 1M) — with 0 cores the very first
	 * `ops()` call past the budget throws TOO_MUCH_OPERATIONS, so only the first
	 * AI instruction succeeds per turn.
	 */
	protected static Leek defaultLeek(int id, String name) {
		return new Leek(id, name, 0, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 8, 30, 0, false, 0, 0, "", 0, "", "", "", 0);
	}

	/** Poireau des tests d'invocation : assez de PT pour invoquer et jouer dans le même tour. */
	protected static Leek summonerLeek(int id, String name) {
		return new Leek(id, name, 0, 150, 1200, 20, 6, 300, 100, 100, 100, 100, 0, 0, 8, 64, 0, false, 0, 0, "", 0, "", "", "", 0);
	}

	protected void attachAI(Leek leek, String code) {
		attachAI(leek, newAIFile(code, leek.getId()));
	}

	/** IA de test dans une version donnée de LeekScript. */
	protected void attachAI(Leek leek, int version, String code) {
		attachAI(leek, newAIFile(code, leek.getId(), version));
	}

	/** Fichier d'IA de test, à chemin (donc id) unique dans le processus. */
	protected static AIFile newAIFile(String code, int owner) {
		return newAIFile(code, owner, LeekScript.LATEST_VERSION);
	}

	protected static AIFile newAIFile(String code, int owner, int version) {
		long uid = AI_COUNTER.incrementAndGet();
		return new AIFile("<test_" + uid + ">", code, System.currentTimeMillis(), version, owner, false);
	}

	/** Attache un fichier d'IA existant (plusieurs entités peuvent partager le même). */
	protected void attachAI(Leek leek, AIFile file) {
		leek.setAIFile(file);
		leek.setLogs(new LeekLog(farmerLog, leek));
		leek.setFight(fight);
		leek.setBirthTurn(1);
	}

	/** Runs the full fight (initFight + turn loop + finishFight + register save). */
	protected void runFight() throws Exception {
		fight.startFight(true);
		// Mirror Generator.runScenario register save loop — production persists modified
		// registers to the manager at fight end.
		var rm = fight.getState().getRegisterManager();
		for (var entity : fight.getState().getEntities().values()) {
			if (!entity.isSummon() && entity.getRegisters() != null
				&& (entity.getRegisters().isModified() || entity.getRegisters().isNew())) {
				rm.saveRegisters(entity.getId(), entity.getRegisters().toJSONString(), entity.getRegisters().isNew());
			}
		}
	}

	/**
	 * Initializes the fight state without running turns. Use for tests that only
	 * probe Java-side APIs (removeLife, applyEffect, etc.) — saves 64 turns of AI
	 * execution per test.
	 */
	protected void initFightOnly() throws Exception {
		fight.initFight();
	}

	@FunctionalInterface
	protected interface ThrowingRunnable {
		void run() throws Exception;
	}

	/**
	 * Exécute `action` avec un ErrorManager qui enregistre les erreurs serveur remontées,
	 * puis le retire (même si `action` échoue). Rend les erreurs dans l'ordre de remontée.
	 */
	protected static List<Throwable> captureReportedErrors(ThrowingRunnable action) throws Exception {
		var reported = new ArrayList<Throwable>();
		Generator.setErrorManager(new ErrorManager() {
			@Override public void exception(Throwable e, int fightID) { reported.add(e); }
			@Override public void exception(Throwable e, int fightID, int farmer, AIFile file) { reported.add(e); }
		});
		try {
			action.run();
		} finally {
			Generator.setErrorManager(null);
		}
		return reported;
	}

	/**
	 * Register a synthetic Weapon for tests. Idempotent: returns the existing
	 * registration when the id is already known. Use ids in the high range (≥ 88000)
	 * to avoid collisions with the real catalog.
	 */
	protected static Weapon registerWeapon(int id, String name, boolean forgotten) {
		Weapon existing = Weapons.getWeapon(id);
		if (existing != null) return existing;
		Weapon w = new Weapon(
			id, 5, 1, 6, Json.createArray(),
			(byte) 1, (byte) 1, true, id, name, Json.createArray(), 0, forgotten);
		Weapons.addWeapon(w);
		return w;
	}

	/** Empty FightLoadout — clears equipment when applied. */
	protected static FightLoadout emptyLoadout(String name) {
		return new FightLoadout(name,
			new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
			new HashMap<>());
	}

	/** Injects an effect directly from Java, without going through a chip or a weapon. */
	protected int applyEffect(int type, int turns, double value, Entity target, Entity caster, boolean stackable) {
		// aoe=1 means full effectiveness; aoe=0 zeros out the effect value.
		return Effect.createEffect(fight.getState(), type, turns, 1, value, value, false,
			target, caster, null, 0, stackable, 0, 1, 0, 0);
	}

	/** Entrée de l'entité dans l'instantané `leeks` envoyé au client. */
	protected tools.jackson.databind.JsonNode snapshot(Entity entity) {
		for (var node : fight.getState().getActions().toJSON().get("leeks")) {
			if (node.get("name").asString().equals(entity.getName())) return node;
		}
		return null;
	}

	/** Nombre d'actions d'un type déjà écrites dans le rapport pour cette entité. */
	protected int countActions(int type, Entity entity) {
		return (int) actionsOfType(type).stream().filter(action -> action.get(1).asInt() == entity.getFId()).count();
	}

	/** Les actions d'un type dans le journal du combat, au format [type, …]. */
	protected List<JsonNode> actionsOfType(int type) {
		var result = new ArrayList<JsonNode>();
		for (var action : fight.getState().getActions().toJSON().get("actions")) {
			if (action.get(0).asInt() == type) result.add(action);
		}
		return result;
	}

	/** Codes des messages système du combat ([entité, type, erreur, code, paramètres]). */
	protected List<Integer> systemLogs() {
		var keys = new ArrayList<Integer>();
		for (var action : farmerLog.toJSON().values()) {
			for (var log : action) {
				if (log.size() >= 4 && log.get(3).isInt()) keys.add(log.get(3).asInt());
			}
		}
		return keys;
	}

	/**
	 * IA qui plante un Piment sur une case libre voisine, une fois pour le combat, et lui
	 * confie `awakening` comme corps de fonction d'Éveil. `globals` est posé au premier
	 * niveau, avant la plantation.
	 */
	protected static String summonChilliNextToMe(String globals, String awakening) {
		return globals + summonNextToMe("CHIP_CHILLI_PEPPER", "true", "function(e) {" + awakening + "}");
	}

	/** Invoque un bulbe chétif sur une case libre voisine au tour `turn`, avec `body` pour IA. */
	protected static String summonBulbAtTurn(int turn, String body) {
		return summonNextToMe("CHIP_PUNY_BULB", "getTurn() == " + turn, "function() {" + body + "}");
	}

	/**
	 * IA qui invoque `chip` (constante LeekScript) sur une case libre voisine, une fois pour
	 * le combat, au premier tour où la condition LeekScript `when` est vraie. `function` est
	 * le littéral de fonction confié à summon() ; son résultat va dans le registre
	 * `summon_result`.
	 */
	protected static String summonNextToMe(String chip, String when, String function) {
		// Code au premier niveau, rejoué à chaque tour : c'est ainsi qu'une IA Leek Wars
		// s'écrit, `global` est ce qui survit d'un tour à l'autre.
		return "global summoned = false;" + summonNextToMeIf(chip, "!summoned && " + when, function, "summoned = true;");
	}

	/**
	 * Comme {@link #summonNextToMe}, mais à chaque tour où `when` est vrai : plusieurs
	 * invocations dans le combat (le résultat de la dernière va dans `summon_result`).
	 */
	protected static String summonNextToMeWhenever(String chip, String when, String function) {
		return summonNextToMeIf(chip, when, function, "");
	}

	private static String summonNextToMeIf(String chip, String condition, String function, String onSummon) {
		return "if (" + condition + ") {"
			+ "  var x = getCellX(getCell());"
			+ "  var y = getCellY(getCell());"
			+ "  var candidates = [getCellFromXY(x + 1, y), getCellFromXY(x - 1, y), getCellFromXY(x, y + 1), getCellFromXY(x, y - 1)];"
			+ "  for (var i = 0; i < count(candidates); i++) {"
			+ "    var c = candidates[i];"
			+ "    if (c != null && isEmptyCell(c)) {"
			+ "      " + onSummon
			+ "      setRegister('summon_result', '' + summon(" + chip + ", c, " + function + "));"
			+ "      break;"
			+ "    }"
			+ "  }"
			+ "}";
	}

	/** Recharges initiales passées et assez de PT pour lancer la puce. */
	protected static void readyToCast(Entity caster, Chip chip) {
		for (int i = 0; i < 5; ++i) caster.applyCoolDown();
		caster.setTP(chip.getCost());
		caster.refillTP();
	}
}
