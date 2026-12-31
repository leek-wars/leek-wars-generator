package com.leekwars.generator.fight;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import com.leekwars.generator.Generator;
import com.leekwars.generator.Log;
import com.leekwars.generator.action.Action;
import com.leekwars.generator.action.ActionAIError;
import com.leekwars.generator.action.ActionEndTurn;
import com.leekwars.generator.action.ActionEntityTurn;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.Order;
import com.leekwars.generator.state.State;
import com.leekwars.generator.bulbs.Bulbs;
import com.leekwars.generator.fight.entity.BulbAI;
import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.outcome.Outcome;

import leekscript.common.Error;
import leekscript.compiler.AIFile;
import leekscript.compiler.HotCuts;
import leekscript.runner.values.FunctionLeekValue;

public class Fight {

	public final static String TAG = Fight.class.getSimpleName();

	// Shared constants are sourced from State (single source of truth).
	// Re-exported here for the natives that reference Fight.X publicly.
	public final static int MAX_TURNS = State.MAX_TURNS;
	public static final int TYPE_SOLO_GARDEN = State.TYPE_SOLO_GARDEN;
	public static final int TYPE_SOLO_TEST = State.TYPE_SOLO_TEST;
	public static final int TYPE_NORMAL_WHAT = State.TYPE_NORMAL_WHAT;
	public static final int TYPE_TEAM_GARDEN = State.TYPE_TEAM_GARDEN;
	public static final int TYPE_SOLO_CHALLENGE = State.TYPE_SOLO_CHALLENGE;
	public static final int TYPE_FARMER_GARDEN = State.TYPE_FARMER_GARDEN;
	public static final int TYPE_SOLO_TOURNAMENT = State.TYPE_SOLO_TOURNAMENT;
	public static final int TYPE_TEAM_TEST = State.TYPE_TEAM_TEST;
	public static final int TYPE_FARMER_TOURNAMENT = State.TYPE_FARMER_TOURNAMENT;
	public static final int TYPE_TEAM_TOURNAMENT = State.TYPE_TEAM_TOURNAMENT;
	public static final int TYPE_FARMER_CHALLENGE = State.TYPE_FARMER_CHALLENGE;
	public static final int TYPE_FARMER_TEST = State.TYPE_FARMER_TEST;
	public static final int FULL_TYPE_BATTLE_ROYALE = State.FULL_TYPE_BATTLE_ROYALE;
	public final static int CONTEXT_TEST = State.CONTEXT_TEST;
	public final static int CONTEXT_CHALLENGE = State.CONTEXT_CHALLENGE;
	public final static int CONTEXT_GARDEN = State.CONTEXT_GARDEN;
	public final static int CONTEXT_TOURNAMENT = State.CONTEXT_TOURNAMENT;
	public final static int CONTEXT_AI_TOURNAMENT = State.CONTEXT_AI_TOURNAMENT;
	public final static int CONTEXT_BATTLE_ROYALE = State.CONTEXT_BATTLE_ROYALE;
	public final static int TYPE_SOLO = State.TYPE_SOLO;
	public final static int TYPE_FARMER = State.TYPE_FARMER;
	public final static int TYPE_TEAM = State.TYPE_TEAM;
	public final static int TYPE_BATTLE_ROYALE = State.TYPE_BATTLE_ROYALE;
	public final static int TYPE_WAR = State.TYPE_WAR;
	public final static int TYPE_CHEST_HUNT = State.TYPE_CHEST_HUNT;
	public final static int TYPE_COLOSSUS = State.TYPE_COLOSSUS;
	public final static int TYPE_CAPTURE_FLAG = State.TYPE_CAPTURE_FLAG;
	public final static int SUMMON_LIMIT = State.SUMMON_LIMIT;

	// Fight-specific constants
	public final static int TYPE_BOSS = 4;
	public final static int FLAG_STATIC = 1;
	public final static int FLAG_PERFECT = 2;
	public final static int MAX_LOG_COUNT = 5000;
	// Le quota du jour d'un éleveur : au-delà, le worker n'en remettrait aucune.
	public final static int MAX_NOTIFICATIONS = 50;

	private int mWinteam = -1;
	public Generator generator;
	private int mId;
	private int mBoss;
	private int mStartFarmer = -1;
	public long executionTime = 0;
	FightListener listener;
	private State state = new State();
	/** Sandbox GraalVM partage par le combat (IA JS/Python), cree paresseusement. */
	private com.leekwars.generator.polyglot.PolyglotSandbox polyglotSandbox;
	private final List<Outcome.AINotification> notifications = new ArrayList<>();
	private final java.util.Map<Integer, Integer> notificationsByFarmer = new java.util.HashMap<>();


	public Fight(Generator generator) {
		this(generator, null);
	}

	public Fight(Generator generator, FightListener listener) {

		this.generator = generator;
		this.listener = listener;
		// State sait quand une plante se réveille, Fight sait lancer une IA.
		this.state.setPlantAwakening(this::runPlantAwakening);
	}

	public void addFlag(int team, int flag) {
		state.getTeams().get(team).addFlag(flag);
	}

	public HashSet<Integer> getFlags(int team) {
		return state.getTeams().get(team).getFlags();
	}

	public int getWinner() {
		return mWinteam;
	}

	public void setTeamID(int team, int id) {
		if (team < state.getTeams().size()) {
			state.getTeams().get(team).setID(id);
		}
	}

	public void setStartFarmer(int startFarmer) {
		mStartFarmer = startFarmer;
	}

	public int getStartFarmer() {
		return mStartFarmer;
	}

	public int getTeamID(int team) {
		if (team < state.getTeams().size()) {
			return state.getTeams().get(team).getID();
		}
		return -1;
	}

	public int getId() {
		return mId;
	}

	public int getBoss() {
		return mBoss;
	}

	public void log(Action log) {
		// Capture du drapeau : le combat s'est arrêté à la capture, l'IA n'écrit plus rien
		// (say, lama, show, erreurs) au rapport
		if (state.isFlagCaptured()) return;
		state.getActions().log(log);
	}

	public List<Entity> getTeamLeeks(int team) {
		List<Entity> leeks = new ArrayList<Entity>();
		if (team < state.getTeams().size()) {
			for (Entity e : state.getTeams().get(team).getEntities()) {
				if (!e.isDead() && e.getType() == Entity.TYPE_LEEK)
					leeks.add(e);
			}
		}
		return leeks;
	}

	public List<Entity> getTeamEntities(int team) {
		return state.getTeams().get(team).getEntities();
	}

	public Entity getEntity(int id) {
		return state.getEntity(id);
	}

	public Entity getEntity(long id) {
		return state.getEntity(id);
	}

	/**
	 * Graine du générateur d'une IA : celle du combat mêlée à l'id de l'entité (finaliseur de
	 * SplitMix64). Avec la seule graine du combat, toutes les IA tiraient la même suite : quatre
	 * poireaux à la même IA obtenaient les mêmes rand() au même appel.
	 */
	private static long aiSeed(long fightSeed, int fid) {
		return com.leekwars.generator.util.Util.mix64(fightSeed * 0x9E3779B97F4A7C15L + fid);
	}

	private boolean canStartFight() {
		if (state.getTeams().size() < 2) return false;
		return true;
	}

	// Framework de test : l'entité dont l'IA lance un test à son tour (null dans un combat ordinaire)
	private Entity testEntity = null;
	private leekscript.testing.TestRun testRun = null;

	/**
	 * À appeler avant {@link #startFight} : `entity`, dont l'IA est un module de test, lancera `run`,
	 * avec au plus `maxRamPoints` points de RAM (0 : ceux de l'entité).
	 */
	public void setTest(Entity entity, leekscript.testing.TestRun run, int maxRamPoints) {
		this.testEntity = entity;
		this.testRun = run;
		this.testMaxRamPoints = maxRamPoints;
	}

	// Mémoire de l'IA du test, en points de RAM (0 : celle de l'entité, qui borne aussi ses puces)
	private int testMaxRamPoints = 0;

	public void startFight(boolean drawCheckLife) throws Exception {

		initFight();
		HotCuts.startFight();

		for (var entity : state.getEntities().values()) {

			// Build AI after the fight is ready (static init)
			// Le module de test d'un combat de test se compile en mode test, comme pour lire sa table.
			// Un drapeau (Capture du drapeau) ne joue jamais : ni IA, ni journal, ni statistiques.
			if (entity.getType() != Entity.TYPE_FLAG) {
				var ai = EntityAI.build(this.generator, (AIFile) entity.getAIFile(), entity, entity == testEntity);
				entity.setAI(ai);
				if (entity == testEntity) ai.setTest(testRun, testMaxRamPoints);
				ai.setFight(this);
				ai.init();
				ai.getRandom().seed(aiSeed(state.getSeed(), entity.getFId()));

				// Check all entities characteristics
				state.statistics.init(entity);
				state.statistics.characteristics(entity);
			}

			// Start fight for entity
			entity.startFight();
		}

		EntityAI.shareCompiledCode(state.getEntities().values());

		runHooks("beforeFight", EntityAI.HookPhase.BEFORE_FIGHT);

		// Un setLoadout() dans beforeFight() a pu changer les cœurs, la RAM et la fréquence :
		// les budgets d'exécution et l'ordre de jeu suivent l'équipement de combat, pas
		// celui porté à l'entrée (sinon les composants d'entrée profitent au vrai ensemble).
		for (var entity : state.getEntities().values()) {
			if (entity.getAI() instanceof EntityAI ai) {
				ai.applyEntityBudgets();
			}
		}
		state.refreshStartOrderAfterHooks();

		// Snapshot of initial entity state (life, stats, equipment) sent to the client
		// is captured here so that any setLoadout() applied in beforeFight() is reflected
		// in the report's max-life / displayed stats.
		state.recordInitialState();

		Log.i(TAG, "Turn 1");

		// On lance les tours
		while (getTurn() <= state.getMaxTurns() && state.getState() == State.STATE_RUNNING) {

			startTurn();

			if (state.getOrder().current() == null) {
				finishFight();
				break;
			}
		}
		// Si match nul
		if (getTurn() > state.getMaxTurns()) {
			finishFight();
		}

		// On supprime toutes les invocations
		var entities = state.getAllEntities(true);
		for (Entity e : entities) {
			if (e.isSummon())
				state.removeInvocation(e, true);
		}

		// Calcul de l'équipe gagnante
		computeWinner(drawCheckLife);

		runHooks("afterFight", EntityAI.HookPhase.AFTER_FIGHT);

		// Les drapeaux (Capture du drapeau) n'ont ni éleveur ni statistiques
		var fighters = state.getFlags().isEmpty() ? state.getEntities().values()
			: state.getEntities().values().stream().filter(e -> e.getType() != Entity.TYPE_FLAG).toList();
		state.statistics.endFight(fighters);
		if (listener != null) {
			listener.newTurn(this);
		}
		state.getActions().addOpsAndTimes(state.statistics);

		// Apres les hooks afterFight : on libere le sandbox polyglot (Engine + contextes).
		// Generator.runFight le refait dans un finally pour couvrir le chemin de crash.
		closePolyglotSandbox();
	}

	public void computeWinner(boolean drawCheckLife) {
		mWinteam = -1;

		// Abandon : la seule autre équipe encore en vie gagne
		if (state.getSurrenderedTeam() >= 0) {
			int others = 0;
			for (int t = 0; t < state.getTeams().size(); ++t) {
				if (t == state.getSurrenderedTeam() || state.getTeams().get(t).containsChest()) continue;
				if (state.getTeams().get(t).isDead() && state.getType() != State.TYPE_CAPTURE_FLAG) continue; // (ses poireaux y reviennent)
				others++;
				mWinteam = t;
			}
			if (others != 1) mWinteam = -1;
			return;
		}

		if (state.getType() == State.TYPE_CHEST_HUNT) {
			// Chest hunt (free-for-all): all alive players win if all chests are dead
			if (!state.hasAliveChestTeam()) {
				mWinteam = -2; // Special: all alive players win
			}
			return;
		}

		if (state.getType() == State.TYPE_CAPTURE_FLAG) {
			// Capture du drapeau : l'équipe qui a capturé ; au bout des tours, match nul, sans
			// départage à la vie, même si une équipe est alors entièrement morte (elle reviendrait)
			mWinteam = state.isFlagCaptured() ? state.getFlagCapturedBy() : -1;
			return;
		}

		int alive = 0;
		for (int t = 0; t < state.getTeams().size(); ++t) {
			if (!state.getTeams().get(t).isDead() && !state.getTeams().get(t).containsChest()) {
				alive++;
				mWinteam = t;
			}
		}
		if (alive != 1) {
			mWinteam = -1;
		}
		// Égalité : on regarde la vie des équipes
		if (mWinteam == -1 && drawCheckLife) {
			// Find the team with the strictly highest life among all teams. This generalizes
			// the 1v1 tiebreaker to BR / multi-team fights — the previous implementation only
			// compared teams 0 and 1, leaving teams 2+ unable to win on a life tiebreaker.
			int maxLife = Integer.MIN_VALUE;
			int winners = 0;
			int candidate = -1;
			for (int t = 0; t < state.getTeams().size(); ++t) {
				var team = state.getTeams().get(t);
				// L'équipe coffre ne gagne pas un combat : exclue du départage comme du décompte
				if (team.containsChest()) continue;
				int life = team.getLife();
				if (life > maxLife) {
					maxLife = life;
					candidate = t;
					winners = 1;
				} else if (life == maxLife) {
					winners++;
				}
			}
			if (winners == 1) {
				mWinteam = candidate;
			}
		}
	}

	public void initFight() throws FightException {

		if (state.getTeams().size() < 2) {
			throw new FightException(FightException.NOT_ENOUGHT_PLAYERS);
		}
		if (state.getTeams().get(0).size() == 0 || state.getTeams().get(1).size() == 0) {
			if (state.getContext() == Fight.CONTEXT_TOURNAMENT) {
				// Si c'est un tournoi faut un gagnant
				if (state.getTeams().get(0).size() == 0) {
					mWinteam = 1;
				} else {
					mWinteam = 0;
				}
			}
			throw new FightException(FightException.NOT_ENOUGHT_PLAYERS);
		}

		if (!canStartFight()) {
			throw new FightException(FightException.CANT_START_FIGHT);
		}

		// Init the state
		this.state.init();
	}

	/** Sandbox polyglot du combat (1 Engine partage par toutes les entites), cree au besoin. */
	public com.leekwars.generator.polyglot.PolyglotSandbox getPolyglotSandbox(String languageId) {
		if (polyglotSandbox == null) {
			// Engine partage permettant tous les langages polyglot supportes (un combat peut
			// melanger JS et Python). Les runtimes ne s'initialisent qu'a la creation d'un contexte
			// du langage concerne, donc un combat JS-only ne charge pas GraalPy.
			polyglotSandbox = new com.leekwars.generator.polyglot.PolyglotSandbox("js", "python");
		}
		return polyglotSandbox;
	}

	/**
	 * Ferme le sandbox polyglot (Engine + tous les contextes). Idempotent. Decouple de
	 * finishFight() (appele en cours de combat) : la fermeture doit avoir lieu APRES les hooks
	 * afterFight et sur TOUS les chemins (y compris crash) -> appele en fin de startFight et
	 * dans le finally de Generator.runFight.
	 */
	public void closePolyglotSandbox() {
		if (polyglotSandbox != null) {
			var sandbox = polyglotSandbox;
			polyglotSandbox = null;
			sandbox.close();
			if (state.statistics != null && sandbox.getIsolateGcNanos() > 0) state.statistics.addIsolateGc(sandbox.getIsolateGcNanos());
		}
	}

	public void finishFight() {
		state.setState(State.STATE_FINISHED);
	}

	private void runHooks(String name, EntityAI.HookPhase phase) {
		// Iterate the initial boot order: deterministic (unlike state.getEntities(),
		// a HashMap) AND inclusive of dead entities (unlike state.getOrder(), which
		// drops entities on death). afterFight() must still run for fallen leeks so
		// their registers/debug are saved, otherwise the hook is silently skipped
		// (or, worse, runs for the wrong leek).
		for (var entity : state.getInitialOrder()) {
			var ai = entity.getAI();
			if (!(ai instanceof EntityAI)) continue;
			var entityAI = (EntityAI) ai;
			if (!entityAI.isValid()) continue;
			// Proposé AVANT le filtre : une IA qui définit le hook sans pouvoir le jouer doit pouvoir
			// s'en apercevoir (avertissement au tour 1), plutôt que d'être ignorée en silence.
			entityAI.offerHook(name);
			if (!entityAI.hasHook(name)) continue;
			entityAI.setEntity(entity);
			entityAI.runHook(name, phase);
		}
	}

	public void startTurn() throws Exception {

		var current = state.getOrder().current();
		if (current == null) {
			return;
		}

		state.getActions().log(new ActionEntityTurn(current));
		if (listener != null) {
			listener.newTurn(this);
		}
		// Log.i(TAG, "Start turn of " + current.getName());

		// Son tour recommence : elle peut de nouveau réveiller chaque plante.
		state.clearPlantTriggers(current);

		current.startTurn();

		if (!current.isDead()) {

			// Une plante à zone ne joue pas de tour : elle n'agit qu'à ses réveils. Son
			// passage dans l'ordre ne sert plus qu'à l'entretien de début de tour, que
			// current.startTurn() vient de faire — poisons subis, effets non périodiques
			// posés qui vieillissent. Ses poisons, eux, se décomptent chez leurs cibles.
			var ai = current.hasAwakening() ? null : (EntityAI) current.getAI();
			if (ai != null) {
				if (ai.isValid()) {
					ai.setEntity(current);

					// System.out.println("Run " + current.getName() + " ai...");
					long startTime = System.nanoTime();
					ai.runTurn(state.getOrder().getTurn());
					// beforeFight() compte dans le 1er tour, son temps comme ses opérations
					long time = System.nanoTime() - startTime + ai.takeBeforeFightNanos();

					state.statistics.addTimes(current, time, ai.operations(), ai.takeStartupNanos());
					executionTime += time;
					current.addOperations(ai.operations());
				} else if (current.isAIEquipped()) {
					// IA invalide : plantage (sans IA équipée, resolve a déjà averti et le tour passe)
					if (getTurn() == 1) {
						((LeekLog) current.getLogs()).addSystemLog(LeekLog.SERROR, Error.INVALID_AI, new String[] { "Invalid AI" });
					}
					log(new ActionAIError(current));
					state.statistics.error(current);
				}
			}
			current.endTurn();
			state.getActions().log(new ActionEndTurn(current));
		}
		state.endTurn();
	}

	public int useChip(Entity caster, Cell target, Chip template) {

		// Invocation mais sans IA
		var summonParams = template.getAttack().getEffectParametersByType(Effect.TYPE_SUMMON);
		if (summonParams != null) {
			// Une invocation qui ne peut rien faire (aucune puce, 0 PT — ex. prototaxite)
			// n'a pas besoin d'IA : pas d'avertissement pour elle.
			var summonTemplate = Bulbs.getInvocationTemplate((int) summonParams.getValue1());
			if (summonTemplate == null || summonTemplate.canAct()) {
				((EntityAI) caster.getAI()).addSystemLog(LeekLog.WARNING, FarmerLog.BULB_WITHOUT_AI);
				((EntityAI) caster.getAI()).addSystemLog(LeekLog.STANDARD, Error.HELP_PAGE_LINK, new String[] { "summons" });
			}
			return summonEntity(caster, target, template, null);
		}

		return state.useChip(caster, target, template);
	}

	/**
	 * Fait jouer une plante qui se réveille. Même exécution qu'un tour — compteur
	 * d'opérations remis à zéro et erreurs du joueur attrapées par runTurn — mais
	 * l'entité qui vient d'entrer dans la zone est passée en argument à la fonction
	 * confiée au summon().
	 */
	private void runPlantAwakening(Entity plant, Entity trigger) {

		if (!(plant.getAI() instanceof BulbAI ai) || !ai.isValid()) {
			return;
		}
		ai.setEntity(plant);
		long startTime = System.nanoTime();
		ai.runTurn(getTurn());
		long endTime = System.nanoTime();
		state.statistics.addTimes(plant, endTime - startTime, ai.operations());
		executionTime += endTime - startTime;
		plant.addOperations(ai.operations());
	}

	public int summonEntity(Entity caster, Cell target, Chip template, FunctionLeekValue value) {
		return summonEntity(caster, target, template, value, null);
	}

	public int summonEntity(Entity caster, Cell target, Chip template, FunctionLeekValue value, String name) {

		int result = state.summonEntity(caster, target, template, name);

		// On assigne l'ia de l'invocation
		if (result > 0) {
			var summon = state.getLastEntity();
			summon.setFight(this);
			summon.setBirthTurn(getTurn());
			summon.setAI(new BulbAI(summon, (EntityAI) caster.getAI(), value));

			// Après setAI, sinon la plante réveillée n'aurait rien à exécuter.
			// Une invocation qui sort de terre dans la zone d'une plante la réveille ;
			// et une plante qui vient d'être plantée est réveillée par ce qui l'entoure.
			state.checkPlantTriggers(summon, null, summon.getCell());
			state.checkPlantPlanted(summon);
		}

		return result;
	}

	public boolean generateCritical(Entity caster) {
		return state.getRandom().getDouble() < ((double) caster.getAgility() / 1000);
	}

	public int getTurn() {
		return state.getOrder().getTurn();
	}

	public Order getOrder() {
		return state.getOrder();
	}

	public void setId(int f) {
		mId = f;
	}

	/** sendNotification() : l'éleveur n'a pas encore MAX_NOTIFICATIONS notifications dans ce combat. */
	public boolean canNotify(int farmer) {
		return notificationsByFarmer.getOrDefault(farmer, 0) < MAX_NOTIFICATIONS;
	}

	public void addNotification(int farmer, int leek, String title, String message) {
		if (!canNotify(farmer)) return;
		notificationsByFarmer.merge(farmer, 1, Integer::sum);
		notifications.add(new Outcome.AINotification(farmer, leek, title, message));
	}

	public List<Outcome.AINotification> getNotifications() {
		return notifications;
	}

	public void setBoss(int b) {
		mBoss = b;
	}

	public static int getFightContext(int type) {
		if (type == TYPE_SOLO_GARDEN || type == TYPE_TEAM_GARDEN || type == TYPE_FARMER_GARDEN) {
			return CONTEXT_GARDEN;
		} else if (type == TYPE_SOLO_TEST || type == TYPE_TEAM_TEST || type == TYPE_FARMER_TEST) {
			return CONTEXT_TEST;
		} else if (type == TYPE_TEAM_TOURNAMENT || type == TYPE_SOLO_TOURNAMENT || type == TYPE_FARMER_TOURNAMENT) {
			return CONTEXT_TOURNAMENT;
		} else if (type == FULL_TYPE_BATTLE_ROYALE) {
			return CONTEXT_BATTLE_ROYALE;
		}
		return CONTEXT_CHALLENGE;
	}

	public static int getFightType(int type) {
		if (type == TYPE_SOLO_GARDEN || type == TYPE_SOLO_CHALLENGE || type == TYPE_SOLO_TOURNAMENT || type == TYPE_SOLO_TEST) {
			return Fight.TYPE_SOLO;
		} else if (type == TYPE_FARMER_GARDEN || type == TYPE_FARMER_TOURNAMENT || type == TYPE_FARMER_CHALLENGE || type == TYPE_FARMER_TEST) {
			return Fight.TYPE_FARMER;
		} else if (type == FULL_TYPE_BATTLE_ROYALE) {
			return Fight.TYPE_BATTLE_ROYALE;
		}
		return Fight.TYPE_TEAM;
	}

	public void setMaxTurns(int max_turns) {
		state.setMaxTurns(max_turns);
	}

	public int getDuration() {
		return state.getDuration();
	}

	public State getState() {
		return this.state;
	}

	public void setStatisticsManager(StatisticsManager statisticsManager) {
		this.state.setStatisticsManager(statisticsManager);
		statisticsManager.setGeneratorFight(this);
	}
}
