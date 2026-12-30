package com.leekwars.generator;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.leekwars.generator.util.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.IntNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;
import com.leekwars.generator.bulbs.BulbTemplate;
import com.leekwars.generator.bulbs.Bulbs;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.chips.ChipType;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.component.Component;
import com.leekwars.generator.component.Components;
import com.leekwars.generator.leek.RegisterManager;
import com.leekwars.generator.weapons.Weapon;
import com.leekwars.generator.weapons.Weapons;
import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.fight.FightListener;
import com.leekwars.generator.fight.StatisticsManager;
import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.outcome.Outcome;
import com.leekwars.generator.scenario.EntityInfo;
import com.leekwars.generator.scenario.Scenario;
import com.leekwars.generator.state.Entity;

import java.util.Map;

import leekscript.compiler.AIFile;
import leekscript.compiler.IACompiler;
import leekscript.compiler.IACompiler.AnalyzeResult;
import leekscript.compiler.IACompiler.MultiAnalyzeResult;
import leekscript.compiler.LeekScript;
import leekscript.runner.LeekConstants;
import leekscript.runner.LeekFunctions;
import leekscript.common.Error;

public class Generator {

	private static final String TAG = Generator.class.getSimpleName();

	private static ErrorManager errorManager = null;
	// Règles d'un équipement construit en code, fournies par le serveur (null = setLoadout(objet) indisponible).
	private static com.leekwars.generator.state.LoadoutRules loadoutRules = null;

	public static void setLoadoutRules(com.leekwars.generator.state.LoadoutRules rules) {
		loadoutRules = rules;
	}

	public static com.leekwars.generator.state.LoadoutRules getLoadoutRules() {
		return loadoutRules;
	}

	public boolean use_leekscript_cache = true;

	/**
	 * Compte la RAM des IA LeekScript et applique leur limite. Coupé pour un banc local seulement
	 * (`--noram`) : une référence faible par conteneur alloué pèse sur le tas et sur le GC.
	 */
	public boolean track_ram = true;

	/**
	 * Éleveurs qui peuvent compiler en version pas encore publique de LeekScript (`// @version:5`) :
	 * LEEKSCRIPT_UNRELEASED_FARMERS, des ids séparés par des virgules, 1 par défaut.
	 */
	private static Set<Integer> unreleasedVersionFarmers() {
		var value = System.getenv().getOrDefault("LEEKSCRIPT_UNRELEASED_FARMERS", "1");
		var farmers = new HashSet<Integer>();
		for (var id : value.split(",")) {
			if (id.isBlank()) continue;
			try {
				farmers.add(Integer.parseInt(id.trim()));
			} catch (NumberFormatException e) {
				// Une valeur mal formée n'ouvre rien, sans empêcher le générateur de démarrer
				Log.e(TAG, "LEEKSCRIPT_UNRELEASED_FARMERS : id ignoré « " + id.trim() + " »");
			}
		}
		return farmers;
	}

	public Generator() {
		LeekFunctions.setExtraFunctions(FightFunctions.getFunctions(), "com.leekwars.generator.classes.*");
		LeekFunctions.setEntryPointFunctions(EntityAI.HOOK_NAMES);
		LeekConstants.setExtraConstants("com.leekwars.generator.FightConstants");
		LeekScript.setUnreleasedAccess(unreleasedVersionFarmers()::contains);
		loadWeapons();
		loadChips();
		loadSummons();
		loadComponents();
	}

	/**
	 * Analyse un fichier en tenant compte de tous ses entrypoints (includes transitifs).
	 * Orchestre la compilation multi-entrypoints et la déduplication des erreurs.
	 * Les opérations spécifiques au daemon (invalidateFile, trophées) restent à la charge de l'appelant.
	 */
	public MultiAnalyzeResult analyzeFile(AIFile ai, int farmer) {
		Log.i(TAG, "Analyze file " + ai + "..." + ai.hashCode());
		try {
			long t = System.currentTimeMillis();
			// Trop d'erreurs (TOO_MUCH_ERRORS) : déjà dans le résultat montré au joueur, pas une erreur serveur
			var result = IACompiler.analyzeWithIncludes(ai);
			long time = System.currentTimeMillis() - t;
			Log.s(TAG, "Time: " + ((double) time / 1000) + " seconds");
			return result;
		} catch (StackOverflowError e) {
			Log.e(TAG, "AI " + ai + " not analyzed: compiler stack overflow");
			reportCompilerStackOverflow(e, 0, farmer, ai);
		} catch (Exception e) {
			e.printStackTrace();
			Log.e(TAG, "AI " + ai + " not analyzed");
			report(e, 0, farmer, ai);
		}
		var result = internalErrorResult(StringNode.valueOf(ai != null ? ai.getPath() : ""));
		return new MultiAnalyzeResult(result, Map.of(ai, result));
	}

	/**
	 * Analyze an AI task: read a AI code and check for validity. Returns whether
	 * the AI is valid, or returns the list of errors.
	 *
	 * @param file    The AI file name.
	 * @param context The AI resolver context (real folder or DB virtual folder).
	 * @return a object representing the analysis results: success or list of
	 *         errors.
	 */
	public AnalyzeResult analyzeAI(AIFile ai, int farmer) {
		Log.i(TAG, "Analyze AI " + ai + "..." + ai.hashCode());
		try {
			long t = System.currentTimeMillis();
			AnalyzeResult result = new IACompiler().analyze(ai);
			long time = System.currentTimeMillis() - t;
			Log.s(TAG, "Time: " + ((double) time / 1000) + " seconds");
			Log.s(TAG, "Analyze success!");
			return result;
		} catch (StackOverflowError e) {
			Log.e(TAG, "AI " + ai + " not compiled: compiler stack overflow");
			reportCompilerStackOverflow(e, 0, farmer, ai);
		} catch (Exception e) {
			e.printStackTrace();
			Log.e(TAG, "AI " + ai + " not compiled");
			if (e.getMessage() != null) {
				Log.e(TAG, e.getMessage());
			}
			Log.e(TAG, "Compile failed!");
			report(e, 0, farmer, ai);
		}
		return internalErrorResult(IntNode.valueOf(ai != null ? ai.getId() : 0));
	}

	/**
	 * Résultat d'une analyse qui n'a pas abouti : une seule erreur interne, en tête du fichier
	 * désigné par `file` (son chemin ou son id, selon ce qu'attend l'appelant).
	 */
	private static AnalyzeResult internalErrorResult(JsonNode file) {
		AnalyzeResult result = new AnalyzeResult();
		result.success = false;
		result.informations = Json.createArray();
		ArrayNode error = Json.createArray();
		error.add(0); error.add(file);
		error.add(1); error.add(0); error.add(1); error.add(0);
		error.add(Error.INTERNAL_ERROR.ordinal());
		result.informations.add(error);
		return result;
	}

	/**
	 * Runs a scenario.
	 *
	 * @param scenario the scenario to run.
	 * @return the fight outcome generated.
	 */
	public Outcome runScenario(Scenario scenario, FightListener listener, RegisterManager registerManager, StatisticsManager statisticsManager) {

		Outcome outcome = new Outcome();

		Fight fight = new Fight(this, listener);
		fight.getState().setRegisterManager(registerManager);
		fight.setStatisticsManager(statisticsManager);
		fight.setId(scenario.fightID);
		fight.setBoss(scenario.boss);
		fight.setMaxTurns(scenario.maxTurns);
		fight.getState().setType(scenario.type);
		fight.getState().setContext(scenario.context);
		fight.getState().setBatch(scenario.batch);
		fight.getState().setCustomMap(scenario.map);
		fight.getState().seed(scenario.seed);
		fight.getState().setLoadouts(scenario.loadouts);
		fight.getState().setAnonymous(scenario.anonymous);
		for (var farmer : scenario.farmers.values()) {
			fight.getState().setTrophies(farmer.id, farmer.trophies);
			// Poireaux imposés : ni potion, ni pot de pièces, l'inventaire de l'éleveur reste hors du combat.
			if (!scenario.loadouts) continue;
			fight.getState().setRestatPotionsAvailable(farmer.id, farmer.restatPotions);
			// Pot commun des pièces améliorées libres : les setLoadout() de ses poireaux s'y
			// servent, premier arrivé premier servi, le temps du combat.
			fight.getState().setFreeComponents(farmer.id, farmer.componentStock);
		}

		// Create logs and compile AIs
		int t = 0;
		for (List<EntityInfo> team : scenario.entities) {
			for (EntityInfo entityInfo : team) {

				// Create farmer logs
				int aiOwner = entityInfo.aiOwner;
				if (entityInfo.type == Entity.TYPE_MOB) aiOwner = 0;
				// Turret logs are keyed by -team so all team members can see
				// them, regardless of the AI owner's per-farmer logs_level.
				if (entityInfo.type == Entity.TYPE_TURRET && entityInfo.team > 0) aiOwner = -entityInfo.team;
				if (!outcome.logs.containsKey(aiOwner)) {
					outcome.logs.put(aiOwner, new FarmerLog(fight, entityInfo.farmer));
				}
				// Create entity
				var entity = entityInfo.createEntity(this, scenario, fight);
				fight.getState().addEntity(t, entity);
				entity.setFight(fight);
				entity.setBirthTurn(1);

				// Resolve AI
				entity.setLogs(new LeekLog(outcome.logs.get(aiOwner), entity));
				entity.setAIFile(EntityAI.resolve(this, entityInfo, entity));
			}
			t++;
		}

		try {
			Log.i(TAG, "Start fight...");
			fight.startFight(scenario.drawCheckLife);
			fight.finishFight();

			outcome.fight = fight.getState().getActions();
			outcome.fight.dead = fight.getState().getDeadReport();
			outcome.winner = fight.getWinner();
			outcome.duration = fight.getDuration();
			outcome.statistics = statisticsManager;
			outcome.restatPotionsConsumed.putAll(fight.getState().getRestatPotionsConsumed());
			outcome.notifications.addAll(fight.getNotifications());
			// Mémoire d'ensemble de chaque poireau joueur : ce qu'il a joué, et s'il a payé.
			// Les poireaux qui n'ont rien posé y figurent AUSSI, avec un capital null : c'est
			// ainsi qu'un combat joué sans setLoadout efface la mémoire, et que revenir à
			// l'ensemble d'avant coûte de nouveau une potion.
			for (var entity : fight.getState().getEntities().values()) {
				if (entity.isSummon() || entity.getFarmer() <= 0 || entity.getType() != com.leekwars.generator.state.Entity.TYPE_LEEK) continue;
				outcome.loadouts.put(entity.getId(), new Outcome.LoadoutOutcome(
					entity.getFarmer(), entity.getAppliedLoadoutCapital(), entity.isRestatCharged()));
			}
			for (var entity : fight.getState().getEntities().values()) {
				if (entity.getAI() != null) {
					outcome.analyzeTime += ((EntityAI) entity.getAI()).getAnalyzeTime();
					outcome.compilationTime += ((EntityAI) entity.getAI()).getCompileTime();
				}
			}
			outcome.executionTime = fight.executionTime;

			// Save registers
			for (var entity : fight.getState().getEntities().values()) {
				if (!entity.isSummon() && entity.getRegisters() != null	&& (entity.getRegisters().isModified() || entity.getRegisters().isNew())) {
					registerManager.saveRegisters(entity.getId(), entity.getRegisters().toJSONString(), entity.getRegisters().isNew());
				}
			}
			// Sérialise tout le combat, logs compris
			Log.i(TAG, () -> "SHA-1: " + Util.sha1(outcome.toString()));
			Log.s(TAG, "Fight generated!");

			return outcome;

			// Write to file
			// try (Writer writer = new BufferedWriter(new OutputStreamWriter(new
			// FileOutputStream("../client/src/report.json"), "utf-8"))) {
			// writer.write(report.toString());
			// }
		} catch (Exception e) {
			outcome.exception = e;
			e.printStackTrace();
			Log.e(TAG, "Error during fight generation!");
			return outcome;
		} finally {
			// Garantit la fermeture du sandbox polyglot meme si startFight a leve (fuite Engine sinon).
			fight.closePolyglotSandbox();
		}
	}

	private void loadWeapons() {
		try {
			Log.start(TAG, "- Loading weapons... ");
			ObjectNode weapons = Json.parseObject(Util.readFile(dataFile("weapons.json")));
			for (var entry : weapons.properties()) {
				String id = entry.getKey();
				ObjectNode weapon = (ObjectNode) entry.getValue();
				Weapons.addWeapon(new Weapon(weapon.get("item").intValue(), weapon.get("cost").intValue(),
						weapon.get("min_range").intValue(), weapon.get("max_range").intValue(), (ArrayNode) weapon.get("effects"),
						(byte) weapon.get("launch_type").intValue(), (byte) weapon.get("area").intValue(),
						(weapon.get("los").isBoolean() ? weapon.get("los").booleanValue() : weapon.get("los").intValue() != 0),
						weapon.get("template").intValue(), weapon.get("name").asString(), (ArrayNode) weapon.get("passive_effects"),
						(weapon.has("max_uses") ? weapon.get("max_uses").intValue() : -1),
						weapon.has("forgotten") && weapon.get("forgotten").booleanValue()));
			}
			Log.end(weapons.size() + " weapons loaded.");
		} catch (Exception e) {
			Log.end();
			Log.e(TAG, "Error loading weapons! cwd: " + System.getProperty("user.dir") + ", e: " + e);
			exception(e);
		}
	}

	private void loadChips() {
		try {
			Log.start(TAG, "- Loading chips... ");
			ObjectNode chips = Json.parseObject(Util.readFile(dataFile("chips.json")));
			for (var entry : chips.properties()) {
				String id = entry.getKey();
				ObjectNode chip = (ObjectNode) entry.getValue();
				// System.out.println("New chip " + chip.get("name").asString() + " " + id + " " + chip.get("template").intValue());
				Chips.addChip(new Chip(Integer.parseInt(id), chip.get("cost").intValue(), chip.get("min_range").intValue(),
						chip.get("max_range").intValue(), (ArrayNode) chip.get("effects"), (byte) chip.get("launch_type").intValue(),
						(byte) chip.get("area").intValue(),
						(chip.get("los").isBoolean() ? chip.get("los").booleanValue() : chip.get("los").intValue() != 0), chip.get("cooldown").intValue(),
						chip.get("team_cooldown").booleanValue(), chip.get("initial_cooldown").intValue(), chip.get("level").intValue(),
						chip.get("template").intValue(), chip.get("name").asString(), ChipType.values()[chip.get("type").intValue()],
					(chip.has("max_uses") ? chip.get("max_uses").intValue() : -1)));
			}
			Log.end(chips.size() + " chips loaded.");
		} catch (Exception e) {
			Log.end();
			Log.e(TAG, "Error loading chips! cwd: " + System.getProperty("user.dir") + ", e: " + e);
			exception(e);
		}
	}

	private void loadSummons() {
		try {
			Log.start(TAG, "- Loading bulbs... ");
			ObjectNode summons = Json.parseObject(Util.readFile(dataFile("summons.json")));
			for (var entry : summons.properties()) {
				String id = entry.getKey();
				ObjectNode summon = (ObjectNode) entry.getValue();
				Bulbs.addInvocationTemplate(new BulbTemplate(Integer.parseInt(id), summon.get("name").asString(),
						(ArrayNode) summon.get("chips"), (ObjectNode) summon.get("characteristics"),
						summon.has("states") ? (ArrayNode) summon.get("states") : null,
						summon.has("zone") ? summon.get("zone").intValue() : 0));
			}
			Log.end(summons.size() + " summons loaded.");
		} catch (Exception e) {
			Log.end();
			Log.e(TAG, "Error loading summons! cwd: " + System.getProperty("user.dir") + ", e: " + e);
			exception(e);
		}
	}

	private void loadComponents() {
		try {
			Log.start(TAG, "- Loading components... ");
			ObjectNode components = Json.parseObject(Util.readFile(dataFile("components.json")));
			for (var entry : components.properties()) {
				String id = entry.getKey();
				// Garde-fou : un data/components.json corrompu (ex: enveloppe d'erreur
				// API écrite par un ancien checkData() sans validation) ne doit pas
				// faire planter tout le chargement. On ignore l'entrée invalide.
				if (!entry.getValue().isObject()) {
					Log.e(TAG, "Composant ignoré (valeur non-objet) : " + id + " = " + entry.getValue());
					continue;
				}
				ObjectNode component = (ObjectNode) entry.getValue();
				Components.addComponent(new Component(Integer.parseInt(id), component.get("name").asString(), (ArrayNode) component.get("stats"), component.get("template").intValue()));
			}
			Log.end(components.size() + " components loaded.");
		} catch (Exception e) {
			Log.end();
			Log.e(TAG, "Error loading components! cwd: " + System.getProperty("user.dir") + ", e: " + e);
			exception(e);
		}
	}

	public void setCache(boolean cache) {
		this.use_leekscript_cache = cache;
	}

	/**
	 * Compile an AI task (debug purposes)
	 */
	/*
	public String compileAI(String file, ResolverContext context) {
		Log.i(TAG, "Compile AI " + file + "...");
		try {
			AI ai = LeekScript.compileFileContext(file, "com.leekwars.generator.fight.entity.EntityAI", context, false);
			return ai != null ? "success" : "failure";
		} catch (LeekScriptException e) {
			System.out.println("LeekScriptException " + e.getType());
			e.printStackTrace();
			return e.getMessage();
		} catch (LeekCompilerException e) {
			System.out.println("LeekCompilerException");
			e.printStackTrace();
			return e.getMessage();
		} catch (Exception e) {
			System.out.println("Exception");
			e.printStackTrace();
			return e.getMessage();
		}
	}
	*/

	public String downloadAI(AIFile ai) {
		Log.i(TAG, "Download AI " + ai + "...");
		try {
			return LeekScript.mergeFile(ai);
		} catch (StackOverflowError e) {
			Log.e(TAG, "AI " + ai + " not merged: compiler stack overflow");
			return compilerStackOverflowMessage(ai);
		} catch (Exception e) {
			System.out.println("Exception " + e.getMessage());
			e.printStackTrace();
			return e.getMessage();
		}
	}

	/**
	 * IA dont le débordement de pile du compilateur est déjà signalé. Bornée : vidée si elle
	 * grossit trop (au pire, un nouveau signalement par IA).
	 */
	private static final Set<String> COMPILER_STACK_OVERFLOW_REPORTED = ConcurrentHashMap.newKeySet();
	private static final int COMPILER_STACK_OVERFLOW_REPORTED_MAX = 10_000;

	/**
	 * Le compilateur LeekScript est récursif : une expression imbriquée très profondément déborde
	 * sa pile. C'est le code du joueur, pas une panne du serveur ; mais tant que le compilateur ne
	 * le rend pas en erreur joueur, on garde une trace des IA touchées. Signalé une seule fois par
	 * IA et par processus, sinon une erreur serveur à chaque combat et pour chaque entité.
	 */
	public static void reportCompilerStackOverflow(StackOverflowError e, int fightID, int farmer, AIFile file) {
		if (errorManager == null) {
			return;
		}
		if (COMPILER_STACK_OVERFLOW_REPORTED.size() >= COMPILER_STACK_OVERFLOW_REPORTED_MAX) {
			COMPILER_STACK_OVERFLOW_REPORTED.clear();
		}
		if (COMPILER_STACK_OVERFLOW_REPORTED.add(file != null ? file.getJavaClass() : "")) {
			errorManager.exception(e, fightID, farmer, file);
		}
	}

	/** Message joueur d'une IA qui déborde la pile du compilateur (texte libre : pas de clé de traduction). */
	public static String compilerStackOverflowMessage(AIFile file) {
		return (file != null ? file.getPath() + " : " : "") + "expression too deeply nested for the compiler";
	}

	public static void setErrorManager(ErrorManager manager) {
		errorManager = manager;
	}

	// Backend bytecode de leekscript en mode `compare` (-Dleekscript.bytecode=compare) : un écart avec
	// les classes de javac, ou une erreur interne du backend, est une erreur serveur ; l'IA se joue
	// alors avec les classes de javac. La compilation n'a lieu qu'à un défaut de cache : un signalement
	// par compilation.
	static {
		leekscript.compiler.bytecode.BytecodeBackend.reporter = (file, problem) -> {
			if (errorManager == null) {
				Log.e(TAG, "Backend bytecode : " + problem);
				return;
			}
			errorManager.exception(new IllegalStateException("Backend bytecode : " + problem), -1, file != null ? file.getOwner() : 0, file);
		};
	}

	// Report depuis un contexte statique (ex. generation de map) : route vers
	// l'ErrorManager du worker (table error) au lieu du stub stdout de leekscript.
	// Ne lève jamais : les appelants signalent depuis un catch ou une sonde qui doit
	// continuer, même si l'ErrorManager échoue (base indisponible...).
	public static void reportException(Throwable e) {
		if (errorManager != null) {
			try {
				errorManager.exception(e, -1);
			} catch (Exception failure) {
				Log.e(TAG, "Signalement impossible de " + e + " : " + failure);
			}
		}
	}

	/** Signale une erreur à l'ErrorManager du serveur ; sans lui (ligne de commande), rien. */
	private static void report(Throwable e, int fightID, int farmer, AIFile file) {
		if (errorManager != null) {
			errorManager.exception(e, fightID, farmer, file);
		}
	}

	/**
	 * Un fichier de données (armes, puces…) : `data/<name>` du dossier courant, sinon celui d'à côté
	 * du jar, pour un générateur lancé depuis un autre dossier.
	 */
	public static File dataFile(String name) {
		var local = new File("data", name);
		if (local.exists()) return local;
		try {
			var jar = new File(Generator.class.getProtectionDomain().getCodeSource().getLocation().toURI());
			var besideJar = new File(jar.getParentFile(), "data" + File.separator + name);
			if (besideJar.exists()) return besideJar;
		} catch (Exception e) {
			// Emplacement du jar inconnu : le chemin relatif, dont l'absence se signalera au chargement
		}
		return local;
	}

	public void exception(Throwable e) {
		if (errorManager != null) {
			errorManager.exception(e, -1);
		}
	}
	public void exception(Throwable e, Fight fight) {
		if (errorManager != null) {
			errorManager.exception(e, fight.getId());
		}
	}
	public void exception(Throwable e, Fight fight, int farmer, AIFile file) {
		if (errorManager != null) {
			errorManager.exception(e, fight.getId(), farmer, file);
		}
	}
}
