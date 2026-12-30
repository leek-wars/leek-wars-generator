package com.leekwars.generator.fight.entity;

import java.io.FileNotFoundException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;

import com.leekwars.generator.action.ActionAIError;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.effect.EffectParameters;
import com.leekwars.generator.entity.Say;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.State;
import com.leekwars.generator.Generator;
import com.leekwars.generator.Log;
import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.scenario.EntityInfo;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;
import leekscript.compiler.LeekScriptException;
import leekscript.compiler.Options;
import leekscript.compiler.exceptions.LeekCompilerException;
import leekscript.runner.AI;
import leekscript.runner.LeekOperations;
import leekscript.runner.LeekRunException;
import leekscript.runner.Session;
import leekscript.runner.values.ArrayLeekValue;
import leekscript.runner.values.ObjectLeekValue;
import leekscript.runner.AI.NativeObjectLeekValue;
import leekscript.runner.values.SetLeekValue;
import leekscript.runner.values.GenericArrayLeekValue;
import leekscript.runner.values.LegacyArrayLeekValue;
import leekscript.runner.values.MapLeekValue;
import leekscript.AILog;
import leekscript.common.AccessLevel;
import leekscript.common.Error;

public class EntityAI extends AI {

	private static final String TAG = EntityAI.class.getSimpleName();

	public static class LeekMessage {

		private final long mAuthor;
		private final long mType;
		private final Object mMessage;
		private final AI sender; // l'IA qui a payé la copie : le message compte dans sa RAM tant qu'il est dans une boîte

		public LeekMessage(AI sender, long author, long type, Object message) {
			this.sender = sender;
			mAuthor = author;
			mType = type;
			mMessage = message;
		}

		public long getAuthor() {
			return mAuthor;
		}

		public long getType() {
			return mType;
		}

		public Object getMessage() {
			return mMessage;
		}

		public GenericArrayLeekValue getArray(EntityAI ai) throws LeekRunException {
			var m = ai.newArray();
			m.push(ai, (long) mAuthor);
			m.push(ai, (long) mType);
			m.pushNoClone(ai, copy(ai, mMessage));
			return m;
		}

		/**
		 * Copie profonde d'un message, faite à l'envoi (un instantané, payé par l'expéditeur) puis
		 * à chaque lecture (payée par le lecteur) : aucune structure n'est partagée entre deux IA.
		 * L'expéditeur peut tourner dans une autre version de LeekScript que le lecteur : ses
		 * tableaux sont convertis vers ceux de l'IA qui copie, sans quoi ses fonctions les
		 * refusent (« Array (V4+) » attendu). Un tableau LS1-3 devient un Array en LS4+, ou une
		 * Map si ses clés ne sont pas 0, 1, 2… ; un Array ou une Map devient un tableau LS1-3.
		 * Une instance de classe est copiée, champs compris, par une IA qui a sa classe (son
		 * constructeur de copie est dans cette IA) ; une IA qui ne l'a pas reçoit un objet anonyme
		 * de tous ses champs, sans ses méthodes.
		 */
		public static Object copy(EntityAI ai, Object value) throws LeekRunException {
			if (value == null || value instanceof Number || value instanceof Boolean || value instanceof String) {
				return value;
			}
			return copy(ai, value, new IdentityHashMap<>());
		}

		/** `copies` garde les cycles et les références partagées à l'intérieur du message. */
		private static Object copy(EntityAI ai, Object value, IdentityHashMap<Object, Object> copies) throws LeekRunException {
			if (value == null || value instanceof Number || value instanceof Boolean || value instanceof String) {
				return value;
			}
			var done = copies.get(value);
			if (done != null) return done;

			if (value instanceof LegacyArrayLeekValue legacy) {
				ai.ops(1 + legacy.size());
				if (ai.getVersion() >= 4 && legacy.isAssociative()) {
					var map = new MapLeekValue(ai);
					copies.put(value, map);
					for (var e : legacy) map.set(ai, e.getKey(), copy(ai, e.getValue(), copies));
					return map;
				}
				if (ai.getVersion() >= 4) {
					var array = new ArrayLeekValue(ai);
					copies.put(value, array);
					for (var e : legacy) array.pushNoClone(ai, copy(ai, e.getValue(), copies));
					return array;
				}
				var result = new LegacyArrayLeekValue(ai);
				copies.put(value, result);
				for (var e : legacy) result.getOrCreate(ai, e.getKey()).set(copy(ai, e.getValue(), copies));
				return result;
			}
			if (value instanceof ArrayLeekValue array) {
				ai.ops(1 + array.size());
				if (ai.getVersion() < 4) {
					var legacy = new LegacyArrayLeekValue(ai);
					copies.put(value, legacy);
					for (var v : array) legacy.pushNoClone(ai, copy(ai, v, copies));
					return legacy;
				}
				var result = new ArrayLeekValue(ai);
				copies.put(value, result);
				for (var v : array) result.pushNoClone(ai, copy(ai, v, copies));
				return result;
			}
			if (value instanceof MapLeekValue map) {
				ai.ops(1 + map.size());
				if (ai.getVersion() < 4) {
					var legacy = new LegacyArrayLeekValue(ai);
					copies.put(value, legacy);
					// getOrCreate normalise la clé comme un tableau LS1-3 : null → 0, réel → entier
					for (var e : map.entrySet()) legacy.getOrCreate(ai, e.getKey()).set(copy(ai, e.getValue(), copies));
					return legacy;
				}
				var result = new MapLeekValue(ai);
				copies.put(value, result);
				for (var e : map.entrySet()) result.set(ai, copy(ai, e.getKey(), copies), copy(ai, e.getValue(), copies));
				return result;
			}
			if (value instanceof SetLeekValue set) {
				ai.ops(1 + set.size());
				var result = new SetLeekValue(ai);
				copies.put(value, result);
				for (var v : set) result.setPut(ai, copy(ai, v, copies));
				return result;
			}
			if (value instanceof ObjectLeekValue object) {
				var result = new ObjectLeekValue(ai, object, 1);
				copies.put(value, result);
				for (var field : result.fields.values()) field.set(copy(ai, field.get(), copies));
				return result;
			}
			if (value instanceof NativeObjectLeekValue instance) {
				try {
					return copyInstance(ai, instance, copies);
				} catch (IllegalAccessException e) {
					throw new IllegalStateException(e);
				}
			}
			return value;
		}

		private static Object copyInstance(EntityAI ai, NativeObjectLeekValue instance, IdentityHashMap<Object, Object> copies) throws LeekRunException, IllegalAccessException {
			var owner = instance.getClass().getEnclosingClass();
			if (owner == null || !owner.isInstance(ai.userClassOwner(instance.getClass()))) {
				// Le lecteur n'a pas la classe : un objet anonyme de tous ses champs. Champ par champ
				// plutôt que par le constructeur clés/valeurs : l'objet doit être dans `copies` avant
				// la copie de ses champs, pour les cycles.
				var fields = INSTANCE_FIELDS.get(instance.getClass());
				ai.ops(1 + fields.length);
				var result = new ObjectLeekValue(ai, ai.objectClass);
				copies.put(instance, result);
				for (var field : fields) {
					result.addField(ai, field.getName(), copy(ai, field.get(instance), copies), AccessLevel.PUBLIC, false);
				}
				return result;
			}
			var result = LeekOperations.clone(ai, instance);
			if (result == null) return null;
			copies.put(instance, result);
			// Le constructeur de copie au niveau 1 garde les champs par référence
			for (var field : INSTANCE_FIELDS.get(result.getClass())) {
				if (!Modifier.isFinal(field.getModifiers())) field.set(result, copy(ai, field.get(result), copies));
			}
			return result;
		}

		/**
		 * Champs d'instance publics d'une classe LeekScript, ceux de la classe mère d'abord, dans
		 * l'ordre de déclaration : celui des clés de l'objet anonyme, à l'identique d'un combat à
		 * l'autre (Class#getFields ne garantit pas d'ordre).
		 */
		private static final ClassValue<Field[]> INSTANCE_FIELDS = new ClassValue<>() {
			@Override
			protected Field[] computeValue(Class<?> clazz) {
				var fields = new ArrayList<Field>();
				var parent = clazz.getSuperclass();
				if (parent != null && parent != NativeObjectLeekValue.class) fields.addAll(List.of(get(parent)));
				for (var field : clazz.getDeclaredFields()) {
					int modifiers = field.getModifiers();
					if (Modifier.isPublic(modifiers) && !Modifier.isStatic(modifiers)) fields.add(field);
				}
				return fields.toArray(new Field[0]);
			}
		};
	}

	// Un IARunner => égale plus ou moins à une fonction, une partie de code
	// Le LeekIA s'occuper de gérer les liens entre le code utilisateur et les fonctions du combat

	protected Entity mInitialEntity;
	protected Entity mEntity;
	protected Fight fight;
	protected final static boolean LOG_IA = true;

	protected long mIARunTime = 0;
	/** Part des tours passée à démarrer l'environnement d'exécution de l'IA (contexte polyglot), en ns. */
	protected long startupNanos = 0;
	/** Temps de beforeFight(), compté avec le 1er tour comme ses opérations, en ns. */
	private long beforeFightNanos = 0;
	protected long mIACpuRunTime = 0;

	protected String ai_name = "";

	protected final List<LeekMessage> mMessages = new ArrayList<LeekMessage>();
	private static final int MAX_MESSAGES = 200;
	private int mAllyMessages = 0;
	private int mEnemyMessages = 0;
	/** Opérations qu'un tour de lecture des messages ennemis peut coûter à la copie (cf LeekMessage.copy). */
	private static final int MAX_ENEMY_COPY_OPS = 10_000;
	private long mEnemyCopyOps = 0;
	protected final List<Say> mSays = new ArrayList<>();

	protected boolean valid = false;
	private boolean isFirstRuntimeError = true;
	private boolean staticInitialized = false;

	public enum HookPhase { NONE, BEFORE_FIGHT, AFTER_FIGHT }
	private HookPhase hookPhase = HookPhase.NONE;

	/**
	 * Top-level AI functions the engine invokes itself (by reflection, as f_&lt;name&gt;),
	 * never from user code. Registered with the analyzer so strict mode does not flag
	 * them as unused.
	 */
	public static final java.util.Set<String> HOOK_NAMES = java.util.Set.of("beforeFight", "afterFight");

	public HookPhase getHookPhase() {
		return hookPhase;
	}

	public boolean isInBeforeFightHook() {
		return hookPhase == HookPhase.BEFORE_FIGHT;
	}

	public boolean isInAfterFightHook() {
		return hookPhase == HookPhase.AFTER_FIGHT;
	}

	/** Combat actions (useChip, useWeapon, moveToward...) are gated when in a hook phase. */
	public boolean isInHook() {
		return hookPhase != HookPhase.NONE;
	}

	/**
	 * Hooks que le combat a PROPOSÉS à cette IA (tous ceux de {@link #HOOK_NAMES}, en pratique) et
	 * ceux qui ont réellement tourné. L'écart est ce qui permet d'avertir le joueur — une IA polyglot
	 * dont le hook est défini mais impossible à appeler (cf {@code PolyglotEntityAI}) le saurait sinon
	 * jamais, et le hook serait silencieusement ignoré.
	 */
	private final java.util.Set<String> hooksOffered = new java.util.HashSet<>();
	private final java.util.Set<String> hooksRun = new java.util.HashSet<>();

	/** Le combat s'apprête à jouer ce hook : à appeler AVANT {@link #hasHook}, qui peut le refuser. */
	public void offerHook(String name) {
		hooksOffered.add(name);
	}

	/** Le hook a effectivement été exécuté (renseigné par les implémentations d'{@link #invokeHook}). */
	protected void markHookRun(String name) {
		hooksRun.add(name);
	}

	/** Vrai si le combat a proposé ce hook sans qu'il tourne : candidat à un avertissement joueur. */
	protected boolean isHookOfferedButNotRun(String name) {
		return hooksOffered.contains(name) && !hooksRun.contains(name);
	}

	/**
	 * Chargement SPÉCULATIF du source pendant un hook (IA polyglot uniquement, cf
	 * {@code PolyglotEntityAI.preloadEntryForHook}) : le top-level du joueur tourne dans le seul but
	 * de découvrir si le hook existe, et sera <b>jeté puis rejoué au tour 1</b> s'il s'avère être la
	 * logique de tour. Une action de combat tentée pendant ce chargement n'est donc PAS une faute du
	 * joueur : on la refuse en silence (rien ne doit toucher le combat) et on note le fait, ce qui
	 * fait jeter le chargement à l'appelant.
	 */
	private boolean hookLoading = false;
	private boolean hookLoadActed = false;

	/** Ouvre un chargement spéculatif : les actions refusées ne sont plus reprochées au joueur. */
	protected void beginHookLoad() {
		hookLoading = true;
		hookLoadActed = false;
	}

	/** Ferme le chargement spéculatif. @return true si le top-level a tenté une action de combat. */
	protected boolean endHookLoad() {
		hookLoading = false;
		return hookLoadActed;
	}

	/** L'arrêt silencieux du tour, à lever : le même que pour une entité morte en agissant (cf handleLeekRunException). */
	public LeekRunException stopTurn() {
		return new LeekRunException(Error.ENTITY_DIED);
	}

	/**
	 * Porte des actions de combat en phase de hook, commune à toutes les fonctions concernées
	 * (useWeapon, useChip, moveToward, setWeapon, say...).
	 *
	 * @return true si l'action doit être refusée (l'appelant renvoie alors son échec).
	 */
	public boolean denyDuringHook(String funcName) {
		if (!isInHook()) return false;
		if (hookLoading) {
			hookLoadActed = true;
			return true; // chargement spéculatif : refus SILENCIEUX, le tour 1 rejouera l'action
		}
		addSystemLog(AILog.WARNING, com.leekwars.generator.leek.FarmerLog.ACTION_DENIED_IN_HOOK, new String[] { funcName });
		return true;
	}

	/** Bonus d'afterFight(), seul hook à avoir son propre budget : aucun tour ne vient après lui. */
	private static final int HOOK_OPS_BONUS = 1_000_000;

	/**
	 * beforeFight() n'a pas de budget à lui : il entame celui du tour 1, et {@link #runTurn}
	 * reprend alors le compteur là où le hook l'a laissé au lieu de le remettre à zéro.
	 */
	private boolean turnCounterStarted = false;

	public EntityAI(int instructions, int version) {
		super(instructions, version);
	}

	public EntityAI(Entity entity, LeekLog logs) {
		super(0, LeekScript.LATEST_VERSION, logs);
		setEntity(entity);
	}

	public static AIFile resolve(Generator generator, EntityInfo entityInfo, Entity entity) {

		// Aucune IA équipée (une tourelle de bots en test, une tourelle d'équipe ou un poireau
		// sans IA) : un avertissement, une seule fois, et l'entité passera ses tours sans planter.
		if (entityInfo.ai == null && entityInfo.ai_path == null) {
			((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SWARNING, Error.NO_AI_EQUIPPED);
			entity.setAIEquipped(false);
			return null;
		}

		// Resolve first
		AIFile file = null;
		try {
			if (entityInfo.ai_path != null) {
				file = LeekScript.getFileSystem().getRoot(entityInfo.aiOwner).resolve(entityInfo.ai_path);
				// Même verrou que build() : l'AIFile est partagé entre les threads, et changer son
				// mode strict en pleine compilation donne un Java mi-strict que javac refuse.
				synchronized (file) {
					file.setVersion(entityInfo.ai_version, entityInfo.ai_strict);
				}
			} else {
				// Accès au dossier ?
				var folder = LeekScript.getFileSystem().getFolderById(entityInfo.ai_folder, entityInfo.aiOwner);
				if (folder == null) {
					throw new FileNotFoundException();
				}
				file = folder.resolve(entityInfo.ai);
			}
		} catch (FileNotFoundException e) {
			// État attendu côté joueur (fichier supprimé / opération git / leek.ai_path
			// périmé) : on n'en fait qu'un log de combat, pas une exception serveur.
			((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.AI_NOT_EXISTING, new String[] { entityInfo.ai_path != null ? entityInfo.ai_path : entityInfo.ai });
		}
		return file;
	}

	/**
	 * Build an entity AI from parameters
	 * Add the correct errors in farmer logs
	 */
	public static EntityAI build(Generator generator, AIFile file, Entity entity) {
		return build(generator, file, entity, false);
	}

	/**
	 * Options de compilation d'une IA. `tests` : le module de test d'un combat de test (cf
	 * FightTestRunner), compilé en mode test (Options#tests) : les dépendances de test de son
	 * package (`depends test`) lui sont ouvertes. Jamais pour une IA de combat. La table des tests
	 * et le combat de chaque test compilent avec les mêmes options : une seule compilation en cache.
	 */
	public static Options options(Generator generator, AIFile file, boolean tests) {
		var options = new Options(file.getVersion(), file.isStrict(), generator.use_leekscript_cache, true, null, true, false, generator.track_ram);
		return tests ? options.forTests() : options;
	}

	/** `tests` : cf {@link #options}. */
	public static EntityAI build(Generator generator, AIFile file, Entity entity, boolean tests) {

		if (file == null) {
			return new EntityAI(entity, (LeekLog) entity.getLogs());
		}

		// Branche polyglot (JS/Python) : detecte via l'extension du fichier, court-circuite
		// le pipeline LeekScript (compilation Java) au profit de GraalVM.
		String language = com.leekwars.generator.polyglot.PolyglotEntityAI.detectLanguage(file.getPath());
		if (language != null) {
			return com.leekwars.generator.polyglot.PolyglotEntityAI.build(generator, file, entity, language);
		}

		Log.i(TAG, "Compile AI " + file.getPath() + " (id " + file.getId() + ")...");
		EntityAI ai = null;
		try {
			// Synchro sur le fichier pour ne pas compiler deux fois la même IA en parallèle
			synchronized (file) {
				file.setRootClass("com.leekwars.generator.fight.entity.EntityAI");
				ai = (EntityAI) file.compile(options(generator, file, tests));
			}

			Log.i(TAG, "AI " + file.getPath() + " compiled!");
			ai.valid = true;
			ai.setEntity(entity);
			ai.setLogs((LeekLog) entity.getLogs());
			ai.applyEntityBudgets();
			return ai;

		} catch (LeekScriptException e) {
			// Java compilation error : server error
			if (e.getType() == Error.CODE_TOO_LARGE) {
				((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.CODE_TOO_LARGE, new String[] { e.getLocation() });
			} else if (e.getType() == Error.CODE_TOO_LARGE_FUNCTION) {
				((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.CODE_TOO_LARGE_FUNCTION, new String[] { e.getLocation() });
			} else {
				generator.exception(e, (Fight) entity.getFight(), entity.getFarmer(), file);
				((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.COMPILE_JAVA, new String[] { e.getLocation() });
			}
			return new EntityAI(entity, (LeekLog) entity.getLogs());

		} catch (LeekCompilerException e) {
			// Analyze error : AI is not valid, user error, no need to log it
			((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.INVALID_AI, new String[] { e.getMessage() });
			return new EntityAI(entity, (LeekLog) entity.getLogs());

		} catch (StackOverflowError e) {
			// Le compilateur récursif déborde sur une expression imbriquée très profondément : code
			// du joueur. Seule cette IA est invalide, pas le combat ; signalé une fois par IA.
			Generator.reportCompilerStackOverflow(e, ((Fight) entity.getFight()).getId(), entity.getFarmer(), file);
			((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.INVALID_AI, new String[] { Generator.compilerStackOverflowMessage(file) });
			return new EntityAI(entity, (LeekLog) entity.getLogs());

		} catch (Exception e) {
			// Other error : server error
			generator.exception(e, (Fight) entity.getFight(), entity.getFarmer(), file);
			((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.COMPILE_JAVA);
			return new EntityAI(entity, (LeekLog) entity.getLogs());
		}
	}

	public Entity leek() {
		return mEntity;
	}

	public AI getUAI() {
		return this;
	}

	public void setLogs(LeekLog leekLog) {
		logs = leekLog;
	}

	public void setEntity(Entity entity) {
		mEntity = entity;
		mInitialEntity = entity;
		this.fight = (Fight) entity.getFight();
	}

	/**
	 * Budgets d'exécution dérivés des caractéristiques de l'entité : opérations par tour
	 * (cœurs) et mémoire (RAM).
	 *
	 * Appelé à la construction, puis de nouveau après les hooks beforeFight() : un
	 * setLoadout() y change les cœurs et la RAM, et le budget doit suivre l'équipement
	 * avec lequel le poireau combat, pas celui qu'il portait à l'entrée. Sinon un poireau
	 * entre avec des composants à cœurs, bascule sur un ensemble classique et garde les
	 * opérations des cœurs qu'il ne porte plus.
	 */
	public void applyEntityBudgets() {
		setMaxRAM(ramUnits());
		setMaxOperations((int) Math.min(Integer.MAX_VALUE, (long) mInitialEntity.getCores() * 1_000_000));
	}

	/** Unités de RAM (cases de 8 octets, une par valeur) que donne un point de RAM : 16 Mo. */
	public static final int RAM_UNITS_PER_POINT = 2_000_000;
	/** Au-delà, les points de RAM ne donnent plus de mémoire à l'IA. */
	public static final int MAX_RAM_POINTS = 50;

	/** RAM de l'entité en unités LeekScript (une par valeur). */
	protected int ramUnits() {
		int points = Math.min(MAX_RAM_POINTS, mInitialEntity.getRAM());
		if (testMaxRamPoints > 0) points = Math.min(points, testMaxRamPoints);
		return points * RAM_UNITS_PER_POINT;
	}

	/** Le code compilé d'une IA est chargé une fois : les entités qui exécutent la même IA s'en partagent la RAM. */
	public static void shareCompiledCode(Collection<Entity> entities) {
		var byAI = new HashMap<String, List<EntityAI>>();
		for (var entity : entities) {
			if (entity.getAI() instanceof EntityAI ai && ai.getCodeRAM() > 0) {
				byAI.computeIfAbsent(ai.getClass().getName(), c -> new ArrayList<>()).add(ai);
			}
		}
		for (var ais : byAI.values()) {
			for (var ai : ais) ai.shareCodeRAM(ais.size());
		}
	}

	public void addSystemLog(int type, Error error, String[] parameters) {
		addSystemLog(type, error.ordinal(), parameters, captureAITrace());
	}

	public void addSystemLog(int type, int error) {
		addSystemLog(type, error, new String[0], captureAITrace());
	}

	public void addSystemLog(int type, int error, String[] parameters) {
		addSystemLog(type, error, parameters, captureAITrace());
	}

	public void addSystemLog(int type, Error error, StackTraceElement[] elements) {
		addSystemLog(type, error.ordinal(), new String[0], elements);
	}
	public void addSystemLog(int type, Error error, String[] parameters, StackTraceElement[] elements) {
		addSystemLog(type, error.ordinal(), parameters, elements);
	}

	public void addSystemLog(int type, int key, String[] parameters, StackTraceElement[] elements) {
		opsNoCheck(AI.ERROR_LOG_COST);
		if (type == AILog.WARNING)
			type = AILog.SWARNING;
		else if (type == AILog.ERROR)
			type = AILog.SERROR;
		else if (type == AILog.STANDARD)
			type = AILog.SSTANDARD;

		logs.addSystemLog(type, this.getErrorMessage(elements), key, parameters);
	}

	public long getIARunTime() {
		return mIARunTime;
	}

	/** Temps de beforeFight() pas encore compté dans un tour, en ns, puis remis à zéro. */
	public long takeBeforeFightNanos() {
		long nanos = beforeFightNanos;
		beforeFightNanos = 0;
		return nanos;
	}

	/** Temps de démarrage accumulé depuis la dernière lecture, en ns, puis remis à zéro. */
	public long takeStartupNanos() {
		long nanos = startupNanos;
		startupNanos = 0;
		return nanos;
	}

	public long getIACpuRunTime() {
		return mIACpuRunTime / 1000000;
	}

	public boolean isValid() {
		return valid;
	}

	public LeekLog getLogs() {
		return (LeekLog) logs;
	}

	/** Place pour un message de plus, d'un allié ou d'un ennemi. */
	public boolean hasRoomForMessage(boolean fromAlly) {
		return (fromAlly ? mAllyMessages : mEnemyMessages) < MAX_MESSAGES;
	}

	/**
	 * Range un message reçu, s'il reste de la place : 200 messages d'alliés et 200 d'ennemis par
	 * tour, comptés à part, pour qu'un adversaire qui inonde la boîte ne fasse pas tomber les
	 * messages de l'équipe. `copyOps` : ce que la copie du message a coûté à l'expéditeur, donc ce
	 * que chaque lecture coûtera au destinataire ; borné pour l'ensemble des messages ennemis.
	 * Renvoie false si le message est refusé.
	 */
	public boolean addMessage(LeekMessage leekMessage, boolean fromAlly, long copyOps) {
		if (!hasRoomForMessage(fromAlly) || (!fromAlly && mEnemyCopyOps + copyOps > MAX_ENEMY_COPY_OPS)) {
			return false;
		}
		if (fromAlly) mAllyMessages++;
		else {
			mEnemyMessages++;
			mEnemyCopyOps += copyOps;
		}
		mMessages.add(leekMessage);
		return true;
	}

	public List<Say> getSays() {
		return mSays;
	}

	public void setFight(Fight fight) {
		this.fight = fight;
		((LeekLog) logs).setLogs(fight.getState().getActions());
	}

	// Framework de test : le test que cette IA lance à son tour, à la place de son code de combat
	private leekscript.testing.TestRun testRun = null;
	private leekscript.testing.TestResult testResult = null;
	private int testMaxRamPoints = 0;

	/**
	 * Fait de cette IA, compilée depuis un module de test, le lanceur du test `run`, avec au plus
	 * `maxRamPoints` points de RAM (0 : ceux de l'entité).
	 */
	public void setTest(leekscript.testing.TestRun run, int maxRamPoints) {
		this.testRun = run;
		this.testMaxRamPoints = maxRamPoints;
		// Dès maintenant : l'initialisation des statiques et des globales passe sous le plafond
		applyEntityBudgets();
	}

	/** Résultat du test lancé par cette IA, null tant que son tour n'est pas venu. */
	public leekscript.testing.TestResult getTestResult() {
		return testResult;
	}

	public void runTurn(int turn) {
		ramSegment(ramOwner(), () -> playTurn(turn));
	}

	/** L'IA dont ce tour utilise la RAM. */
	protected EntityAI ramOwner() {
		return this;
	}

	/** Ses messages qui attendent d'être lus, et les fonctions de ses invocations (mortes aussi : elles peuvent ressusciter). */
	@Override
	protected void addRamRoots(List<Object> roots) {
		super.addRamRoots(roots);
		if (fight == null) return;
		for (var entity : fight.getState().getEntities().values()) {
			if (entity.getAI() instanceof EntityAI ai) ai.addRamHeldFor(this, roots);
		}
	}

	/** Ce que cette IA garde et qui compte dans la RAM de `owner`. */
	protected void addRamHeldFor(EntityAI owner, List<Object> roots) {
		for (var message : mMessages) if (message.sender == owner) roots.add(message.mMessage);
	}

	private void playTurn(int turn) {

		long startTime = System.nanoTime();

		try {

			// Au tour 1 seulement : un poireau tué avant d'avoir joué puis ressuscité repart à zéro.
			if (!turnCounterStarted || turn != 1) {
				resetCounter();
			}
			turnCounterStarted = false;
			mEntity = mInitialEntity;
			if (!staticInitialized) {
				staticInit();
				staticInitialized = true;
			}
			// Lancement de tests : le tour de l'entité est celui du test, une seule fois. Son plafond
			// d'opérations est celui du test, à l'unité près (les cœurs de l'entité l'arrondissent).
			if (testRun != null) {
				if (testResult == null) {
					setMaxOperations(testRun.test().maxOperations());
					testResult = testRun.on(this);
				}
				return;
			}
			runTurnIA();

		} catch (StackOverflowError e) { // On suppose que c'est normal, ça vient de l'utilisateur

			// e.printStackTrace(System.out);
			fight.log(new ActionAIError(mEntity));
			addSystemLog(LeekLog.ERROR, Error.STACKOVERFLOW, e.getStackTrace());
			fight.getState().statistics.stackOverflow(mEntity);
			fight.getState().statistics.error(mEntity);
			// Pas de rethrow

		} catch (ArithmeticException e) { // On suppose que c'est normal, ça vient de l'utilisateur

			fight.log(new ActionAIError(mEntity));
			addSystemLog(LeekLog.ERROR, Error.AI_INTERRUPTED, new String[] { e.getMessage() }, e.getStackTrace());
			fight.getState().statistics.error(mEntity);
			// Pas de rethrow

		} catch (ConcurrentModificationException e) { // On suppose que c'est normal, ça vient de l'utilisateur

			fight.log(new ActionAIError(mEntity));
			addSystemLog(LeekLog.ERROR, Error.MODIFICATION_DURING_ITERATION, new String[0], e.getStackTrace());
			fight.getState().statistics.error(mEntity);
			// Pas de rethrow

		} catch (LeekRunException e) { // Exception de l'utilisateur, normales

			handleLeekRunException(e);

		} catch (OutOfMemoryError e) { // Plus de RAM, Erreur critique, on tente de sauver les meubles

			fight.log(new ActionAIError(mEntity));
			fight.getState().statistics.error(mEntity);
			// Premierement on coupe l'IA incriminée
			valid = false;
			addSystemLog(LeekLog.ERROR, Error.AI_INTERRUPTED, new String[] { "Out Of Memory" }, e.getStackTrace());
			System.out.println("Out Of Memory , Fight : " + fight.getId());
			fight.generator.exception(e, fight, mEntity.getFarmer(), getFile());
			throw e; // On rethrow tel quel

		} catch (RuntimeException e) { // Autre erreur, là c'est pas l'utilisateur

			// On regarde la cause si c'est pas une LeekRunException imbriquée
			// Exemple arraySort() relance une Runtime qui peut contenir une LeekRun
			if (e.getCause() instanceof LeekRunException) {
				handleLeekRunException((LeekRunException) e.getCause());
				return;
			}

			// IllegalArgumentException
			if (e instanceof IllegalArgumentException) {
				// Erreur de sort() incohérent : erreur utilisateur
				if ("Comparison method violates its general contract!".equals(e.getMessage())) {
					fight.getState().statistics.error(mEntity);
					fight.log(new ActionAIError(mEntity));
					addSystemLog(LeekLog.ERROR, Error.AI_INTERRUPTED, new String[] { e.getMessage() }, e.getStackTrace());
					return;
				}
			}

			fight.getState().statistics.error(mEntity);
			fight.log(new ActionAIError(mEntity));

			var error = throwableToError(e);
			try {
				addSystemLog(LeekLog.ERROR, error.type.ordinal(), error.parameters, e);
			} catch (LeekRunException e1) {
				// LeekRunException is always a player error (ops limit, memory, etc.), not a system error
			}
			// On signale l'erreur si elle est inconnue
			if (error.type == Error.UNKNOWN_ERROR && isFirstRuntimeError) {
				fight.generator.exception(e, fight, mEntity.getFarmer(), getFile());
				isFirstRuntimeError = false;
			}
			// throw e; // On rethrow tel quel

		} catch (Throwable e) { // Autre erreur, là c'est pas l'utilisateur

			System.out.println("[EntityAI] Unknown error (Throwable)");
			e.printStackTrace(System.out);
			fight.getState().statistics.error(mEntity);
			fight.log(new ActionAIError(mEntity));
			System.out.println("Erreur importante dans l'IA " + id + "  " + e.getMessage());
			e.printStackTrace();
			addSystemLog(LeekLog.ERROR, Error.AI_INTERRUPTED, new String[] { "Generator Error" }, e.getStackTrace());
			fight.generator.exception(e, fight, mEntity.getFarmer(), getFile());
			throw new RuntimeException("Erreur importante dans l'IA " + id + "  " + e.getMessage(), e);
		} finally {
			// Aussi après les retours anticipés sur erreur : listen() ne rend que ce qui a été dit
			// depuis la fin du tour précédent
			mSays.clear();
			mMessages.clear();
			mAllyMessages = 0;
			mEnemyMessages = 0;
			mEnemyCopyOps = 0;
			mIARunTime += System.nanoTime() - startTime;
		}
	}

	public boolean hasHook(String name) {
		return findHookMethod(this.getClass(), name) != null;
	}

	// ClassValue tied to the AI Class so the entry dies with the class. WeakHashMap
	// would leak via Method->Class strong refs (same anti-pattern fix as AI.java's
	// methodCache). Inner ConcurrentHashMap covers concurrent hook lookups.
	private static final ClassValue<java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<java.lang.reflect.Method>>> hookMethodCache = new ClassValue<>() {
		@Override
		protected java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<java.lang.reflect.Method>> computeValue(Class<?> clazz) {
			return new java.util.concurrent.ConcurrentHashMap<>();
		}
	};

	private static java.lang.reflect.Method findHookMethod(Class<?> clazz, String hookName) {
		var classCache = hookMethodCache.get(clazz);
		var cached = classCache.get(hookName);
		if (cached != null) return cached.orElse(null);

		String methodName = "f_" + hookName;
		java.lang.reflect.Method found = null;
		Class<?> current = clazz;
		outer:
		while (current != null) {
			for (var m : current.getDeclaredMethods()) {
				if (m.getName().equals(methodName) && m.getParameterCount() == 0) {
					m.setAccessible(true);
					found = m;
					break outer;
				}
			}
			current = current.getSuperclass();
		}
		classCache.put(hookName, java.util.Optional.ofNullable(found));
		return found;
	}

	/**
	 * Invocation effective du hook, une fois la phase installée. LeekScript : la méthode
	 * {@code f_<name>} de la classe compilée. Surchargée par
	 * {@code PolyglotEntityAI} pour appeler la fonction guest du même nom (JS/TS/Python).
	 */
	protected void invokeHook(String name) throws Throwable {
		var method = findHookMethod(this.getClass(), name);
		if (method == null) return;
		markHookRun(name);
		method.invoke(this);
	}

	public void runHook(String name, HookPhase phase) {

		if (!hasHook(name)) return;
		ramSegment(this, () -> playHook(name, phase));
	}

	private void playHook(String name, HookPhase phase) {

		long startTime = System.nanoTime();
		// beforeFight() tourne avec le budget du tour 1, qu'il entame ; seul afterFight() a le sien.
		long savedMaxOps = getMaxOperations();
		if (phase == HookPhase.AFTER_FIGHT) {
			long boosted = savedMaxOps + HOOK_OPS_BONUS;
			// Guard against overflow when savedMaxOps is large and against negative cast.
			if (boosted < savedMaxOps || boosted > Integer.MAX_VALUE) boosted = Integer.MAX_VALUE;
			setMaxOperations((int) boosted);
		}

		try {
			resetCounter();
			mEntity = mInitialEntity;
			if (!staticInitialized) {
				staticInit();
				staticInitialized = true;
			}
			hookPhase = phase;
			invokeHook(name);

		} catch (StackOverflowError e) {
			fight.log(new ActionAIError(mEntity));
			addSystemLog(LeekLog.ERROR, Error.STACKOVERFLOW, e.getStackTrace());
			fight.getState().statistics.stackOverflow(mEntity);
			fight.getState().statistics.error(mEntity);
		} catch (LeekRunException e) {
			// Erreur joueur remontée directement (pas via la réflexion) : IA polyglot, dont
			// invokeHook lève la LeekRunException déjà traduite (limite d'ops, RAM, wall-clock...).
			handleLeekRunException(e);
		} catch (java.lang.reflect.InvocationTargetException ite) {
			Throwable cause = ite.getCause();
			if (cause instanceof LeekRunException) {
				handleLeekRunException((LeekRunException) cause);
			} else if (cause instanceof StackOverflowError) {
				fight.log(new ActionAIError(mEntity));
				addSystemLog(LeekLog.ERROR, Error.STACKOVERFLOW, cause.getStackTrace());
				fight.getState().statistics.error(mEntity);
			} else {
				fight.log(new ActionAIError(mEntity));
				fight.getState().statistics.error(mEntity);
				addSystemLog(LeekLog.ERROR, Error.AI_INTERRUPTED, new String[] { cause == null ? "Hook error" : String.valueOf(cause.getMessage()) }, cause == null ? new StackTraceElement[0] : cause.getStackTrace());
			}
		} catch (Throwable e) {
			fight.log(new ActionAIError(mEntity));
			fight.getState().statistics.error(mEntity);
			addSystemLog(LeekLog.ERROR, Error.AI_INTERRUPTED, new String[] { String.valueOf(e.getMessage()) }, e.getStackTrace());
		} finally {
			hookPhase = HookPhase.NONE;
			setMaxOperations((int) Math.min((long) Integer.MAX_VALUE, savedMaxOps));
			// Même si le hook a levé : ce qu'il a consommé reste pris sur le tour 1. Un chargement
			// polyglot jeté, lui, ne compte pas (le hook n'a pas tourné).
			turnCounterStarted = phase == HookPhase.BEFORE_FIGHT && hooksRun.contains(name);
			long endTime = System.nanoTime();
			mIARunTime += (endTime - startTime);
			if (phase == HookPhase.BEFORE_FIGHT) {
				beforeFightNanos += endTime - startTime;
			}
		}
	}

	public void handleLeekRunException(LeekRunException e) {

		if (e.getError() == Error.ENTITY_DIED) {
			// OK, c'est normal
		} else {

			// e.printStackTrace(System.out);
			fight.log(new ActionAIError(mEntity));
			addSystemLog(LeekLog.ERROR, e.getError(), e.getParameters() == null ? new String[] { e.getMessage() } : e.getParameters(), e.getStackTrace());
			fight.getState().statistics.error(mEntity);

			if (e.getError() == Error.TOO_MUCH_OPERATIONS) {
				fight.getState().statistics.tooMuchOperations(mEntity);
				addSystemLog(LeekLog.STANDARD, Error.HELP_PAGE_LINK, new String[] { "too_much_ops" });
			} else if (e.getError() == Error.OUT_OF_MEMORY) {
				valid = false; // Si plus de RAM, IA désactivée pour tout le combat
			}
			// Pas de rethrow
		}
	}

	public Entity getEntity() {
		return mEntity;
	}

	public Fight getFight() {
		return fight;
	}

	public void putCells(List<Cell> ignore, GenericArrayLeekValue leeks_to_ignore) throws LeekRunException {
		ops(leeks_to_ignore.size());
		var seen = new BitSet();
		for (var c : ignore) seen.set(c.getId());
		if (leeks_to_ignore instanceof ArrayLeekValue) {
			for (var value : (ArrayLeekValue) leeks_to_ignore) {
				addCellOnce(ignore, seen, getState().getMap().getCell(integer(value)));
			}
		} else {
			for (var value : (LegacyArrayLeekValue) leeks_to_ignore) {
				addCellOnce(ignore, seen, getState().getMap().getCell(integer(value.getValue())));
			}
		}
	}

	/**
	 * Ajoute une case lue dans un tableau de l'IA, une seule fois : les recherches parcourent ces
	 * listes à chaque case explorée, leur taille reste ainsi bornée par la carte.
	 */
	public static void addCellOnce(List<Cell> cells, BitSet seen, Cell cell) {
		if (cell != null && !seen.get(cell.getId())) {
			seen.set(cell.getId());
			cells.add(cell);
		}
	}

	public boolean isTest() {
		return mEntity.getId() < 0;
	}

	/** Tour de combat : sa valeur de retour n'est pas lue. */
	protected void runTurnIA() throws LeekRunException {
		runIA(null);
	}

	@Override
	public Object runIA() throws LeekRunException {
		return runIA(null);
	}

	@Override
	public Object runIA(Session session) throws LeekRunException {
		return null;
	}

	public List<LeekMessage> getMessages() {
		return mMessages;
	}

	public State getState() {
		return this.fight.getState();
	}

	public GenericArrayLeekValue getFeatureArray(EffectParameters feature) throws LeekRunException {
		var effect = newArray(6);
		effect.push(this, (long) feature.getId());
		effect.push(this, feature.getBoxedMin());
		effect.push(this, feature.getBoxedMax());
		effect.push(this, (long) feature.getTurns());
		effect.push(this, (long) feature.getTargets());
		effect.push(this, (long) feature.getModifiers());
		return effect;
	}

	/** Les effets d'une puce, d'une arme ou d'un passif, un tableau par effet. */
	public ArrayLeekValue getFeatureArrays(List<EffectParameters> features) throws LeekRunException {
		var result = new ArrayLeekValue(this, features.size());
		for (var feature : features) result.pushNoClone(this, getFeatureArray(feature));
		return result;
	}

	public GenericArrayLeekValue getEffectArray(Effect effect) throws LeekRunException {
		var retour = newArray(8);
		retour.push(this, (long) effect.getId());
		retour.push(this, (long) effect.value);
		retour.push(this, (long) effect.getCaster().getFId());
		retour.push(this, (long) effect.getTurns());
		retour.push(this, effect.isCritical());
		retour.push(this, effect.getAttack() == null ? 0l : (long) effect.getAttack().getItemId());
		retour.push(this, (long) effect.getTarget().getFId());
		retour.push(this, (long) effect.modifiers);
		return retour;
	}

	@Override
	public Date getDate() {
		return getState().getDate();
	}
}
