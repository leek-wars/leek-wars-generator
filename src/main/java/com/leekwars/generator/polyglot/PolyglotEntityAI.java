package com.leekwars.generator.polyglot;

import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.SourceSection;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;

import com.leekwars.generator.Generator;
import com.leekwars.generator.Log;
import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.state.Entity;

import leekscript.AILog;
import leekscript.common.Error;
import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;
import leekscript.runner.LeekFunctions;
import leekscript.runner.LeekRunException;
import leekscript.runner.Session;
import leekscript.runner.values.GenericArrayLeekValue;

/**
 * IA executee via GraalVM Polyglot (JavaScript / Python) plutot que compilee en Java
 * depuis LeekScript. Branche parallele au pipeline LeekScript : meme surface
 * {@link EntityAI} (le moteur de combat l'utilise sans le savoir), mais
 * {@link #runIA(Session)} delegue a {@code context.eval(languageId, source)}.
 *
 * Modele d'execution multi-tours (le contexte est reutilise tout le combat) :
 *   - IA avec etat : definir une fonction {@code turn()}. Le source est evalue une fois (classes,
 *     champs static = memoire persistante), puis {@code turn()} est rejouee chaque tour.
 *   - IA simple : ecrire le code directement (sans {@code turn()}). Il est rejoue chaque tour.
 *     En JS le corps est rejoue dans une IIFE (variables top-level fraiches chaque tour, pas de
 *     persistance ; pas de {@code return} au top-level). En Python le source est re-evalue tel quel
 *     dans le contexte reutilise : les variables de module PERSISTENT entre les tours. turn() reste
 *     recommandee pour un etat explicite (attributs de classe).
 *
 * Deux gardes complementaires bornent l'execution d'une IA non fiable :
 *   - le compteur d'operations de l'image isolate (cf {@link StatementCounter}) borne tout le code
 *     guest du joueur, boucles pures comprises ;
 *   - le comptage d'operations LeekScript reste ACTIF (on n'override pas {@code ops()}) :
 *     les fonctions de combat couteuses chargent {@code ai.ops(...)} avant leur travail hote.
 *     Le budget d'ops est remis a zero a chaque tour par {@code runTurn()} (resetCounter), sauf
 *     au tour 1 quand {@code beforeFight()} l'a deja entame (cf {@link #invokeHook}), et les
 *     limites cumulatives du contexte (temps CPU) le sont ici via {@link Context#resetLimits()}.
 */
public class PolyglotEntityAI extends EntityAI {

	/** Nom de la fonction d'entree (optionnelle) appelee a chaque tour, pour un etat persistant. */
	private static final String TURN_FUNCTION = "turn";
	/** Detecte une IA JS multi-fichiers (modules ES) : import/export en debut de ligne. */
	private static final Pattern ES_MODULE = Pattern.compile("(?m)^\\s*(import\\s[^(]|export[\\s{*])");
	/**
	 * Ajoute au fichier d'entree charge en module ES. Un `function turn()` (ou un hook) de premier niveau
	 * y est module-scoped : sans `export`, le moteur ne le voyait pas et l'IA ne jouait plus apres le
	 * chargement, sans erreur. On le publie sur globalThis, sauf si le joueur l'y a mis lui-meme ;
	 * `typeof` ne leve pas sur un nom absent. En fin de fichier : les lignes du joueur ne bougent pas.
	 */
	private static final String MODULE_EPILOGUE = moduleEpilogue();

	/**
	 * Backstop wall-clock par tour : annule un tour qui depasse cette duree. Genereux (un tour
	 * legitime est borne BIEN avant par sa limite d'operations) : ne sert qu'a couper le travail
	 * natif que les operations ne comptent pas (ex: {@code 'x'*10**9}). Cf {@link PolyglotSandbox}.
	 *
	 * NB determinisme : une coupure wall-clock est NON deterministe (depend de la charge machine), alors
	 * que le reste du moteur est reproductible (cf les gardes de determinisme RNG/horloge). Acceptable car
	 * une IA legitime ne declenche JAMAIS ce backstop (elle est bornee bien avant par ses operations) :
	 * la reproductibilite tient pour tous les combats non abusifs ; seul un tour pathologique (deja en
	 * train de saturer le worker) peut etre coupe a un instant dependant de la charge.
	 */
	private static final long DEFAULT_TURN_WALL_CLOCK_LIMIT_MS = 5_000;
	/**
	 * Au-dela de ce nombre de depassements wall-clock sur le combat, l'IA est neutralisee : sinon une
	 * IA malveillante paierait la limite a CHAQUE tour (x64). Une IA legitime ne depasse jamais (bornee
	 * par ses operations), donc ce compteur ne la touche pas.
	 */
	private static final int MAX_WALL_CLOCK_TIMEOUTS = 3;
	/**
	 * Duree, depuis le tir du watchdog, au-dela de laquelle l'interruption n'a pas pris : le tour etait
	 * dans un natif que Truffle ne coupe pas (parseur JS...) et l'a mene a son terme. Un tour
	 * interruptible s'arrete en quelques millisecondes ; celui-ci a pu bloquer le worker longtemps et
	 * recommencerait au tour suivant. L'IA est neutralisee des le premier. C'est la grace de
	 * l'interruption : au-dela, elle aussi conclut a un echec.
	 */
	private static final long NATIVE_OVERSHOOT_MS = PolyglotSandbox.INTERRUPT_GRACE_MS;
	/**
	 * Temps BLOQUE (temps mur moins temps CPU du thread de combat, moins son attente d'un CPU libre, cf
	 * {@link #runQueueNanos}) toléré par tour avant d'être compté.
	 * Une IA qui attend sans calculer ({@code time.sleep}, {@code Event.wait}, {@code Lock.acquire(timeout)}
	 * en Python) ne consomme ni statements ni CPU : sous l'échéance wall-clock, elle immobiliserait le
	 * worker jusqu'à ~5 s par tour sans rien déclencher. L'image isolate refuse les attentes connues
	 * ({@link #WAIT_FORBIDDEN_MESSAGE}) : cette mesure reste le filet d'une attente qu'elle ne couvrirait pas.
	 */
	private static final long IDLE_TURN_TOLERANCE_NANOS = 100_000_000L;
	/**
	 * Message de l'erreur Python levee par toute attente (image isolate : sleep, verrous, files, pipes ;
	 * prelude : time.sleep), traduite en {@link Error#WAIT_FORBIDDEN}. Identique a celui de LwNoWait
	 * dans patches/graalpython.patch de graal-isolate.
	 */
	private static final String WAIT_FORBIDDEN_MESSAGE = "waiting is not allowed in Leek Wars";
	/** Message de l'exception guest correspondante, tel que GraalPy le formate. */
	private static final String WAIT_FORBIDDEN_ERROR = "RuntimeError: " + WAIT_FORBIDDEN_MESSAGE;
	/**
	 * Erreur de la limite d'operations du tour, levee par l'instrument (statements, expressions) ou par
	 * GraalPy (PythonContext.lwCharge, natif), telle que le guest la formate.
	 */
	private static final String OPERATION_LIMIT_ERROR = "RuntimeError: " + StatementCounter.LIMIT_MESSAGE;
	/**
	 * Temps bloqué cumulé sur le combat (au-delà de la tolérance par tour) au-delà duquel l'IA est
	 * neutralisée. Ne compte que les tours qui ont plus attendu que calculé. Budget large : la préemption
	 * et le GC de l'isolate partagé (cf gcWaitNanos) sont retirés de la mesure, pas ses autres arrêts
	 * (safepoints) que provoquent les autres combats. Coupure NON déterministe, comme le backstop wall-clock.
	 */
	private static final long IDLE_FIGHT_BUDGET_NANOS = PolyglotEntityAI.DEFAULT_UNEXPLAINED_FIGHT_BUDGET_NANOS;
	/** Statistiques d'ordonnancement du thread courant (Linux) : temps sur CPU, temps d'attente d'un CPU, en ns. */
	private static final Path SCHEDSTAT = Path.of("/proc/thread-self/schedstat");
	/**
	 * Temps CPU accorde par operation comptee. Mesure sur les IA des tests (JS et Python) : 12 a
	 * 70 ns en regime etabli, 300 au pire au 1er tour (chargement du module). Le temps CPU au-dela
	 * de ce que les ops payent est du travail natif non facture (BigInt.toString, bytes.find,
	 * JSON.parse...) : quelques ops qui en occupent des secondes, sous le watchdog.
	 */
	private static final long CPU_NANOS_PER_OP = 250;
	/** Temps CPU inexplique tolere par tour. */
	private static final long UNEXPLAINED_TURN_TOLERANCE_NANOS = 250_000_000L;
	/**
	 * Tolerance de l'execution qui charge l'entree : parsing et imports, sans ops en face. Une base (modules importes,
	 * stdlib comprise) plus le parsing de l'entree au caractere (mesure : ~10 us en GraalPy en comptant
	 * l'execution, ~1 us en GraalJS ; marges incluses). Seule l'entree compte : les autres fichiers du
	 * compte ne sont pas forcement importes, et le joueur les choisit. Proportionnelle et non forfaitaire :
	 * une petite IA dont le chargement brule ses 5 s de watchdog en natif est neutralisee des le 1er
	 * depassement (cf WATCHDOG_UNEXPLAINED_NANOS). Accordee une fois par combat (un prechargement de hook
	 * jete la rend, cf discardHookLoad) et plafonnee sous le watchdog (LOAD_TOLERANCE_MAX_NANOS) : un
	 * rechargement (contexte ferme par le watchdog, le cap RAM, la limite d'operations) n'y a pas droit,
	 * sinon chaque tour qui fait fermer le contexte rechargerait l'entree en echappant au garde-fou.
	 */
	private static final long LOAD_TOLERANCE_BASE_NANOS = 1_000_000_000L;
	private static final long LOAD_NANOS_PER_SOURCE_CHAR_PYTHON = 5_000;
	private static final long LOAD_NANOS_PER_SOURCE_CHAR_JS = 2_000;
	/** Plafond de la tolerance de chargement : en deca du watchdog du tour, quelle que soit la taille de l'entree. */
	private static final long LOAD_TOLERANCE_MAX_NANOS = 3_000_000_000L;
	/** Temps de transpilation des imports TS au build, au-dela duquel le reste est transpile a la lecture. */
	private static final long TS_PREFETCH_BUDGET_NANOS = 5_000_000_000L;
	/**
	 * Au-dela de ce temps CPU inexplique cumule sur le combat, l'IA est neutralisee. Une IA legitime en
	 * accumule aussi : le code froid des premiers tours d'un contexte coute 1 a 16 us par operation, et
	 * les natifs que l'image ne compte pas (copies, recherches lineaires) ne payent rien. Le budget reste loin de ce qu'une IA
	 * peut bruler en calcul compte (64 tours d'un budget d'ops entier a CPU_NANOS_PER_OP, plusieurs
	 * minutes) : il borne l'abus sans couper une recherche qui s'appuie sur ces natifs.
	 */
	private static final long DEFAULT_UNEXPLAINED_FIGHT_BUDGET_NANOS = 15_000_000_000L;
	/**
	 * Un tour coupe par le watchdog dont au moins ce temps est du calcul inexplique neutralise l'IA aussitot,
	 * quel que soit le budget du combat : il a brule l'echeance en natif et recommencerait a chaque tour.
	 */
	private static final long WATCHDOG_UNEXPLAINED_NANOS = 1_000_000_000L;
	/** Temps CPU accorde par appel de l'API de combat : traversee de la frontiere isolate et marshalling. */
	private static final long CPU_NANOS_PER_HOST_CALL = 5_000;

	private final String languageId;
	private final String source;
	private final PolyglotSandbox sandbox;
	private final String entryPath;            // chemin LeekScript de l'entree (null = mono-fichier)
	private String retainedKey;                // nom de cette IA dans RetainedSources, null = son code compile n'est pas garde
	private final PolyglotFileSystem fileSystem; // fichiers du joueur montes (null = mono-fichier)
	private final boolean jsModule;            // entree JS chargee comme module ES
	private Context context;
	/** Cap RAM guest (sandbox.MaxHeapMemory, octets) du contexte courant : donne aussi maxRAM (System.maxRAM), et sert aux journaux de depassement. */
	private long guestRamCap;
	private int contextGeneration;             // incremente a chaque fermeture : date les Value guest capturees
	private boolean initialized;
	private Value entry;                       // fonction turn() si definie
	private Value jsModuleNamespace;           // namespace du module ES (exports), pour resoudre `export function turn()`

	private long turnWallClockLimitMs = DEFAULT_TURN_WALL_CLOCK_LIMIT_MS;
	private int wallClockTimeouts;             // nb de tours coupes par le watchdog sur ce combat
	private boolean disabled;                  // IA neutralisee apres trop de depassements wall-clock ou d'attente
	private boolean opsExhausted;              // budget d'ops du tour epuise : le guest a pu attraper l'exception, cf ops(int)
	private long idleNanos;                    // temps bloque compte sur le combat, cf chargeIdleTime
	private long unexplainedNanos;             // temps CPU non paye par des ops sur le combat, cf chargeUnexplainedTime
	private long unexplainedFightBudgetNanos = DEFAULT_UNEXPLAINED_FIGHT_BUDGET_NANOS;
	private long hostCalls;                    // appels de l'API de combat depuis le debut de l'execution
	private long loadToleranceNanos;           // tolerance du chargement de l'entree dans l'execution, cf LOAD_TOLERANCE_BASE_NANOS
	private boolean loadToleranceUsed;         // tolerance de chargement deja accordee : une seule fois par combat

	/**
	 * Fraction du budget wall-clock du tour a laquelle le compteur d'operations synthetique atteint
	 * {@code getMaxOperations()}. A 0.5, une IA qui surveille son budget (garde
	 * {@code getOperations() > seuil}) s'arrete vers la moitie de l'echeance, laissant une marge
	 * confortable avant le backstop dur. Cf {@link #getOperations()}.
	 */
	private static final double OPS_TIME_BUDGET_FRACTION = 0.5;
	// Terme d'ops synthetique (sous isolate, faute d'instrument deterministe) : base sur le TEMPS CPU du
	// thread de combat passe dans le tour -> plus honnete que le temps mur (exclut GC / ordonnancement).
	private static final ThreadMXBean THREAD_MX = ManagementFactory.getThreadMXBean();
	private static final boolean CPU_TIME_SUPPORTED = enableCpuTime();
	private static boolean enableCpuTime() {
		if (THREAD_MX.isThreadCpuTimeSupported()) {
			THREAD_MX.setThreadCpuTimeEnabled(true);
			return true;
		}
		return false;
	}
	private long turnStartNanos;               // temps mur de debut de tour (repli si temps CPU indispo)
	private long turnOperations;               // total d'ops du tour (guest + hote) fige en fin de tour, cf operations()
	private long turnThreadId;                 // id du thread de combat du tour (pour lire son temps CPU)
	private long turnStartCpuNanos = -1L;      // temps CPU du thread au debut du tour (base du terme synthetique)
	// Budget temps (ns) au bout duquel le compteur synthetique atteint getMaxOperations(). Derive de
	// turnWallClockLimitMs (recalcule dans le setter) ; pre-calcule car getOperations() est sur le hot path.
	private long opsBudgetNanos = (long) (DEFAULT_TURN_WALL_CLOCK_LIMIT_MS * 1_000_000L * OPS_TIME_BUDGET_FRACTION);
	// Compteur d'operations guest DETERMINISTE : executable publie par l'instrument StatementCounter
	// de l'image isolate custom dans les polyglot bindings du contexte (commandes : cf StatementCounter).
	// Refetche a chaque (re)construction de contexte par ensureContext ; null si l'image ne l'embarque
	// pas, ou sans son lecteur (image anterieure a combined-11) -> fallback temps CPU (non reproductible).
	private Value statementCounter;
	// Cellule native ou l'hote ecrit ses operations pour ce compteur (cf HostOperationsCell), detenue par le
	// sandbox ; null en isolate externe ou avec une image sans la commande "cell" :
	// syncHostOperations traverse alors.
	private HostOperationsCell hostCell;
	// Faux : jamais de cellule, la traversee seule (cf setHostCellEnabled)
	private boolean hostCellEnabled = true;
	// Memoire retenue par le contexte (System.usedRAM), publiee par le meme instrument ; null sans
	// l'image qui la publie. Refetchee avec le contexte, derniere mesure gardee (cf getUsedRAM).
	private Value heapSize;
	private boolean heapMeasured;              // une mesure existe pour ce contexte
	private long usedHeapBytes;
	private long heapMeasureNanos;             // duree de la derniere mesure
	private long heapMeasuredAtOwnNanos;       // temps de calcul de l'IA a la fin de cette mesure
	private long ownNanos;                     // temps de calcul de l'IA dans ses tours et hooks finis
	/** Image isolate sans la mesure du tas, signalee une fois par processus (cf ensureContext). */
	private static final AtomicBoolean HEAP_BINDING_MISSING_LOGGED = new AtomicBoolean();
	private static final AtomicBoolean JS_COPIES_UNBILLED_LOGGED = new AtomicBoolean();
	// Fonction guest __lw_flush (accumulateur de facturation des builtins/natifs), capturee a la
	// construction du contexte et retiree du scope guest : l'hote la joue en fin de tour.
	private Value chargeFlush;
	// Python : __graalpython__.lw_run_weakref_callbacks, capturee puis retiree du module (cf runWeakrefCallbacks)
	private Value weakrefCallbacks;
	// Rappels de weakref de fin de tour en cours : l'API du jeu est refusee (cf refuseAfterTurn)
	private boolean afterTurn;
	// Natifs factures aux rappels de fin de tour, sur leur budget (cf chargeAfterTurn)
	private long afterTurnOps;
	// Appelle turn() et jette son resultat COTE GUEST : une valeur qui sort de l'isolate y est copiee
	private Value discardCall;
	// Engine en isolate processus EXTERNE (repli une-lib-par-JVM, cf PolyglotSandbox.engineFor) :
	// le guest tourne dans un AUTRE process, le temps CPU du thread de combat ne mesure plus son
	// travail -> le terme d'ops synthetique doit passer au temps MUR (sinon la garde getOperations()
	// ne monte jamais et chaque tour epuise son budget de statements, ~1,6 s/tour constate).
	private boolean externalIsolate;

	/**
	 * CALIBRATION FAIRNESS INTER-LANGAGES (ops). LeekScript compte des OPERATIONS (granularite
	 * expression : {@code s += i} ~ 4 ops). L'instrument compte, pour JS ET Python, les STATEMENTS +
	 * EXPRESSIONS (chaque operateur/lecture/appel d'une ligne complexe compte, comme LeekScript).
	 * GraalJS tague nativement ; GraalPy ne taguait que les statements (une ligne = un evenement,
	 * d'ou un ancien facteur 5.0 et des one-liners/comprehensions gratuits) : depuis l'image isolate
	 * v25.1.3-combined-3, patches/graalpython.patch (repo leek-wars-graal-isolate) ouvre un
	 * Tag(Expression) sur chaque noeud d'expression et un Tag(Statement) par statement execute ;
	 * depuis combined-4 les preludes (sources lw:, cf evalPrelude) ne sont plus comptes.
	 * Consequence mesuree (TestOpsCalibration, 2026-09) : a travail identique, JS compte ~1.7x PLUS
	 * d'evenements que LeekScript d'ops et Python ~1.0x (mediane ; fib recursif x2.4, flottant x0.6).
	 * On multiplie le terme guest de {@link #getOperations()} par ce facteur pour rendre le
	 * compteur COMPARABLE entre langages.
	 *
	 * <p>Facteurs = mediane des workloads combat-typiques (entiers/branches/appels ; le flottant et
	 * les strings ont un ratio different, non couvrable par une constante). AJUSTABLES (game design) :
	 * augmenter = plus severe (moins de calcul autorise). 1.0 = LeekScript (reference, non scale).
	 */
	private static double opsFactor(String languageId) {
		switch (languageId) {
			case "python": return 1.0; // mediane brute x1.0 (image expressions, 2026-09)
			case "js":     return 0.6; // 1/1.67 : mediane brute x1.67 (image expressions, 2026-07)
			default:       return 1.0;
		}
	}
	private final double opsFactor;
	// Facteur applique par chargeProxy a la facturation des builtins natifs (JS : sort, fill...),
	// cf le commentaire dans chargeProxy : 1.0 (parite boucle explicite/LeekScript sous la
	// granularite expression, en JS comme en Python).
	private final double builtinOpsFactor;

	/**
	 * Octets de cap guest par unite de RAM LeekScript. LeekScript compte une unite par valeur (2 par
	 * entree de map ou champ d'objet, 10 par caractere du Java compile) et l'affiche en octets, x 8 :
	 * c'est le System.maxRAM de tous les langages. Le cap guest est ce meme nombre d'octets RETENUS
	 * par le contexte, runtime, modules de la stdlib importes et code du joueur compris : la RAM
	 * annoncee est la RAM disponible, et les bibliotheques du langage se paient dessus comme le code
	 * compile se paie en LeekScript.
	 *
	 * <p>CALIBRATION (25/10/2026, retenu mesure par sandbox.TraceLimits, cf TestRamCalibration), en
	 * octets retenus par unite LeekScript selon la forme des donnees :
	 * <pre>
	 *   forme                JS/TS   Python
	 *   entiers                5,0      5,5
	 *   grille [][100]         6,8      8,1
	 *   reels                  8,9     11,0
	 *   instances (3 champs)  16,2     17,7
	 *   objets / dicts {x,y}  22,6     53,7
	 *   map int -&gt; int        71       40
	 *   chaines courtes       97      101
	 *   ensemble d'entiers   136       65
	 * </pre>
	 * LeekScript ne facture pas les chaines et peu les maps et ensembles : aucun facteur ne fait la
	 * parite sur toutes les formes. A 8, un tableau de nombres tient autant ou plus qu'en LeekScript,
	 * une map ou des chaines nettement moins. Sur une IA reelle, c'est le code qui domine : Quantum
	 * coute 26 M unites en LeekScript, son code compile presque entier, et retient 49 Mo en JS.
	 *
	 * <p>HISTORIQUE : jusqu'au 25/10/2026, le cap valait RAM / 3,8 octets, d'apres une calibration ou
	 * LeekScript butait sur sa limite d'operations et non sur sa RAM : 30x moins que System.maxRAM,
	 * ~20x moins de donnees qu'en LeekScript. Python y ajoutait une base de 128 Mo pour
	 * son runtime, sans objet a ce niveau de cap : un contexte Python monte retient 13 Mo, 19 avec
	 * quatorze modules de la stdlib.
	 */
	private static final long BYTES_PER_RAM_UNIT = 8;

	/** Plancher du cap guest dans la limite de PolyglotSandbox.maxContextHeap, pour une entite sans RAM (scenario local, test) : de quoi monter le runtime. */
	private static final long MIN_HEAP_BYTES = 64_000_000L;

	public PolyglotEntityAI(String languageId, String source, PolyglotSandbox sandbox) {
		this(languageId, source, null, null, sandbox);
	}

	@Override
	protected void playerFileWarning(Error error, String name) {
		addSystemLog(AILog.WARNING, error, new String[] { name });
	}

	/**
	 * Contenu d'un fichier du joueur pour fileRead / getLoadout : chemin relatif au module qui appelle
	 * (/ai/..., trouvé par le prélude dans la pile) ou à l'entrée. Lu une fois par combat (contenu
	 * figé), facturé à la première lecture, mêmes bornes qu'en LeekScript. null, avec un avertissement
	 * au rapport (une fois), si le fichier est introuvable, hors du dossier du joueur ou trop gros.
	 */
	public String readPlayerFile(String callerModule, String path) throws LeekRunException {
		// Cache, plafonds, coût et avertissement : la lecture commune à LeekScript (AI.playerFile)
		String leekPath = fileSystem == null ? null : fileSystem.resolveDataPath(callerModule, path);
		return playerFile(leekPath != null ? leekPath : String.valueOf(path), String.valueOf(path), () -> {
			String content = leekPath == null ? null : fileSystem.readFile(leekPath);
			return content == null ? null : new PlayerFile(leekPath, content);
		});
	}

	public PolyglotEntityAI(String languageId, String source, String entryPath, PolyglotFileSystem fileSystem, PolyglotSandbox sandbox) {
		super(0, LeekScript.LATEST_VERSION);
		this.languageId = languageId;
		this.source = source;
		this.entryPath = entryPath;
		this.fileSystem = fileSystem;
		this.sandbox = sandbox;
		this.opsFactor = opsFactor(languageId);
		this.builtinOpsFactor = 1.0;
		this.jsModule = entryPath != null && usesEsModules(languageId, source);
		if (jsModule && fileSystem != null) {
			fileSystem.setEpilogue(entryPath, MODULE_EPILOGUE);
		}
		this.valid = true;
	}

	private static String moduleEpilogue() {
		return java.util.stream.Stream.concat(java.util.stream.Stream.of(TURN_FUNCTION), HOOK_NAMES.stream().sorted())
			.map(name -> String.format("if (typeof %1$s === 'function' && globalThis.%1$s === undefined) globalThis.%1$s = %1$s;", name))
			.collect(java.util.stream.Collectors.joining("", "\n;", "\n"));
	}

	boolean isPython() {
		return "python".equals(languageId);
	}

	/** IA JS multi-fichiers : l'entree utilise des modules ES (import/export en debut de ligne). */
	private static boolean usesEsModules(String languageId, String source) {
		return "js".equals(languageId) && ES_MODULE.matcher(source).find();
	}

	/**
	 * Detecte le langage polyglot a partir de l'extension du fichier (null = LeekScript).
	 * Comparaison insensible a la casse : le serveur et le client classent .JS/.Py via strtolower /
	 * toLowerCase (sauter le daemon LeekScript), donc le moteur doit reconnaitre la meme chose,
	 * sinon un "Bot.JS" serait sauve comme polyglot mais compile ici comme LeekScript (erreur muette).
	 */
	public static String detectLanguage(String path) {
		if (path == null) {
			return null;
		}
		String lower = path.toLowerCase();
		// .mjs (module ES explicite) accepte au meme titre que .js.
		if (lower.endsWith(".js") || lower.endsWith(".mjs")) {
			return "js";
		}
		// TypeScript : pas de moteur guest "ts" -> transpile en JS au build, execute par le moteur js.
		if (isTypeScript(path)) {
			return "js";
		}
		if (lower.endsWith(".py")) {
			return "python";
		}
		return null;
	}

	/** true si le fichier est du TypeScript (a transpiler en JS avant execution). Source unique : {@link #tsAlias}. */
	public static boolean isTypeScript(String path) {
		return tsAlias(path) != null;
	}

	/** Probleme de syntaxe d'une IA polyglot : message + localisation (lignes 1-based, colonnes 0-based,
	 *  pour coller a la convention des "problems" LeekScript que le client decale de +1). */
	public static final class SyntaxProblem {
		public final String message;
		public final int startLine, startColumn, endLine, endColumn;
		private SyntaxProblem(String message, int startLine, int startColumn, int endLine, int endColumn) {
			this.message = message;
			this.startLine = startLine;
			this.startColumn = startColumn;
			this.endLine = endLine;
			this.endColumn = endColumn;
		}
		static SyntaxProblem from(PolyglotException e) {
			String msg = e.getMessage() != null ? e.getMessage() : "syntax error";
			SourceSection loc = e.getSourceLocation();
			if (loc != null && loc.isAvailable()) {
				// GraalVM expose des colonnes 1-based ; on revient en 0-based (le client rajoute +1).
				return new SyntaxProblem(msg, loc.getStartLine(), Math.max(0, loc.getStartColumn() - 1),
						loc.getEndLine(), Math.max(0, loc.getEndColumn() - 1));
			}
			return new SyntaxProblem(msg, 1, 0, 1, 0); // localisation inconnue -> debut du fichier
		}
		/**
		 * Probleme localise par un offset caractere dans le source (convention des diagnostics tsc).
		 * On derive ligne (1-based) / colonne (0-based) en parcourant le source. start &lt; 0 -&gt; debut.
		 */
		static SyntaxProblem atOffset(String source, String message, int start, int length) {
			if (start < 0 || source == null) {
				return new SyntaxProblem(message, 1, 0, 1, 0);
			}
			int line = 1, col = 0;
			int max = source.length();
			for (int i = 0; i < start && i < max; i++) {
				if (source.charAt(i) == '\n') { line++; col = 0; } else { col++; }
			}
			int endLine = line, endCol = col;
			for (int i = start; i < start + length && i < max; i++) {
				if (source.charAt(i) == '\n') { endLine++; endCol = 0; } else { endCol++; }
			}
			return new SyntaxProblem(message, line, col, endLine, endCol);
		}
	}

	/**
	 * Valide la SYNTAXE d'une IA polyglot sans l'executer ({@code context.parse}). Renvoie null si OK,
	 * sinon le probleme (message + localisation). Reutilisable : le build de combat l'appelle (parite
	 * LeekScript), et le daemon d'analyse l'appelle pour remonter les erreurs a l'editeur.
	 *
	 * Une entree JS module (import/export en tete) n'est PAS parsable comme un script (l'import est
	 * illegal hors module) -> on ne valide pas (null), les erreurs remonteront au chargement du module.
	 * Le contexte sonde est cree puis ferme ET retire du suivi du sandbox (pas de retention).
	 */
	public static SyntaxProblem validateSyntax(String languageId, String source, PolyglotSandbox sandbox) {
		return validateSyntax(languageId, source, sandbox, 0);
	}

	/**
	 * Verdicts de syntaxe par empreinte du source : une IA rejouee combat apres combat n'est parsee
	 * qu'une fois (le parse demande un contexte isole complet). Le verdict ne depend que du source.
	 */
	private static final SourceCache<SyntaxProblem> SYNTAX_CACHE = new SourceCache<>(4096, 2_000_000L, p -> 64 + p.message.length());
	private static final SyntaxProblem SYNTAX_OK = new SyntaxProblem("", 0, 0, 0, 0);

	/** Idem, pour l'IA d'un fermier connu (compte dans le constat de saturation de l'isolate). */
	public static SyntaxProblem validateSyntax(String languageId, String source, PolyglotSandbox sandbox, int farmer) {
		if (usesEsModules(languageId, source)) {
			return null;
		}
		String key = SourceCache.key(languageId, source);
		SyntaxProblem cached = SYNTAX_CACHE.get(key);
		if (cached != null) {
			return cached == SYNTAX_OK ? null : cached;
		}
		Context probe = null;
		PolyglotException outOfMemory;
		try {
			probe = sandbox.createContext(languageId);
			probe.parse(languageId, source);
			SYNTAX_CACHE.put(key, SYNTAX_OK);
			return null;
		} catch (PolyglotException e) {
			// Isolate a court de memoire : pas une erreur du joueur. La sonde juge ; s'il l'est encore au
			// premier tour, celui-ci le traduira en OUT_OF_MEMORY.
			if (PolyglotSandbox.isOutOfMemory(e)) {
				outOfMemory = e;
			} else if (probe == null) {
				throw e; // contexte impossible a creer pour une autre raison : pas une erreur de syntaxe
			} else {
				SyntaxProblem problem = SyntaxProblem.from(e);
				if (e.isSyntaxError() && !e.isCancelled() && !e.isInterrupted()) {
					SYNTAX_CACHE.put(key, problem); // une annulation ou une limite tient au moment, pas au source
				}
				return problem;
			}
		} finally {
			if (probe != null) {
				sandbox.closeAndForget(probe, false);
			}
		}
		// Apres la fermeture du contexte de parse : encore ouvert, il fausserait la sonde vers « sature ».
		PolyglotSandbox.probeIsolateAfterOutOfMemory(sandbox.isolateOf(languageId), outOfMemory, farmer);
		return null;
	}

	/**
	 * Validation de syntaxe orientee FICHIER (pour les diagnostics editeur via le daemon) : route selon
	 * l'extension. TypeScript -&gt; diagnostics tsc (transpilation) ; JS/Python -&gt; parse GraalVM ;
	 * extension non polyglot -&gt; null (rien a signaler). Renvoie null si OK, sinon le 1er probleme.
	 */
	public static SyntaxProblem validateSyntaxForFile(String path, String source, PolyglotSandbox sandbox) {
		if (isTypeScript(path)) {
			return TypeScriptTranspiler.transpile(source, path).firstDiagnostic();
		}
		String lang = detectLanguage(path);
		if (lang == null) {
			return null;
		}
		return validateSyntax(lang, source, sandbox);
	}

	/**
	 * Construit une IA polyglot pour une entite, en reutilisant le sandbox du combat.
	 * Erreur de construction -&gt; IA vide (l'entite n'agira pas), comme le chemin LeekScript.
	 */
	public static EntityAI build(Generator generator, AIFile file, Entity entity, String languageId) {
		try {
			Fight fight = (Fight) entity.getFight();
			PolyglotSandbox sandbox = fight.getPolyglotSandbox(languageId);
			sandbox.requireEngine(languageId);

			String source = file.getCode();
			if (isTypeScript(file.getPath())) {
				// TypeScript : on efface les types au build ; l'artefact JS repart dans le pipeline
				// polyglot identique (memes gardes). Les diagnostics tsc = erreur joueur -> IA invalide.
				TypeScriptTranspiler.Result tr = TypeScriptTranspiler.transpile(source, file.getPath());
				if (!tr.ok()) {
					SyntaxProblem p = tr.firstDiagnostic();
					((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.INVALID_AI, new String[] { p.message });
					return new EntityAI(entity, (LeekLog) entity.getLogs());
				}
				source = tr.js;
			} else {
				// Validation syntaxique au build (parite avec LeekScript). Une erreur de parse vient du code
				// joueur -> IA invalide (erreur utilisateur), jamais le chemin "erreur serveur" du catch externe.
				SyntaxProblem problem = validateSyntax(languageId, source, sandbox, entity.getFarmer());
				if (problem != null) {
					((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.INVALID_AI, new String[] { problem.message });
					return new EntityAI(entity, (LeekLog) entity.getLogs());
				}
			}

			// Multi-fichiers : on monte les fichiers du joueur (enumeres via la FileSystem LeekScript)
			// pour que les import/require de l'IA resolvent leurs voisins, en lecture seule. Apres la
			// validation de l'entree : une IA invalide ne fait pas transpiler ses imports.
			PolyglotFileSystem fs = buildFileSystem(file, languageId);

			// TS : l'entree est importee via son alias .js/.mjs (graaljs charge un module par extension).
			String entryPath = isTypeScript(file.getPath()) ? tsAlias(file.getPath()) : file.getPath();
			PolyglotEntityAI ai = new PolyglotEntityAI(languageId, source, entryPath, fs, sandbox);
			ai.setEntity(entity);
			ai.setLogs((LeekLog) entity.getLogs());
			ai.retainedKey = languageId + ":" + file.getOwner() + ":" + entryPath;
			return ai;
		} catch (PolyglotSandbox.LanguageUnavailableException e) {
			// Moteur du langage absent de ce serveur (image isolate manquante, plateforme non prise en
			// charge) : ni une erreur de compilation ni un bug a rapporter a chaque combat.
			((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.INVALID_AI, new String[] { e.getMessage() });
			return new EntityAI(entity, (LeekLog) entity.getLogs());
		} catch (Exception e) {
			generator.exception(e, (Fight) entity.getFight(), entity.getFarmer(), file);
			((LeekLog) entity.getLogs()).addSystemLog(LeekLog.SERROR, Error.COMPILE_JAVA);
			return new EntityAI(entity, (LeekLog) entity.getLogs());
		}
	}

	/**
	 * Monte les fichiers du joueur (proprietaire de l'IA) en lecture seule, pour le multi-fichiers.
	 * Enumeration via la FileSystem LeekScript (la meme capacite que les includes LeekScript) ;
	 * si elle n'enumere pas, on retombe sur le seul fichier d'entree (mono-fichier).
	 */
	private static PolyglotFileSystem buildFileSystem(AIFile entry, String languageId) {
		// Python : on delegue la stdlib GraalPy (sinon un FS nu la casserait). Si on ne sait pas la
		// localiser, on renonce au FS pour Python (mono-fichier, stdlib lue en interne).
		Path passthrough = null;
		if ("python".equals(languageId)) {
			passthrough = PolyglotSandbox.pythonStdlibRoot();
			if (passthrough == null) {
				return null;
			}
		}
		final Path pass = passthrough;

		// Enumere les fichiers du joueur + lecture paresseuse (chemin LeekScript -> contenu).
		Set<String> realPaths = new HashSet<>();
		realPaths.add(entry.getPath());
		Function<String, String> rawRead;
		try {
			var lfs = LeekScript.getFileSystem();
			int owner = entry.getOwner();
			var root = lfs.getRoot(owner);
			for (AIFile f : lfs.listAllFiles(owner)) {
				realPaths.add(f.getPath());
			}
			rawRead = path -> {
				try {
					AIFile f = root.resolve(path);
					return f != null ? f.getCode() : null;
				} catch (Exception e) {
					return null;
				}
			};
		} catch (Exception e) {
			// Enumeration impossible (FS sans listing, owner inconnu...) : on retombe sur le seul
			// fichier d'entree (mono-fichier). Jamais une erreur serveur pour autant.
			realPaths.clear();
			realPaths.add(entry.getPath());
			rawRead = path -> {
				try {
					return entry.getPath().equals(path) ? entry.getCode() : null;
				} catch (Exception ex) {
					return null;
				}
			};
		}

		if (!isTypeScript(entry.getPath())) {
			// Probing des imports sans extension pour JS uniquement (jamais Python, cf JS_PROBE_EXTENSIONS).
			var probe = "js".equals(languageId) ? PolyglotFileSystem.JS_PROBE_EXTENSIONS : java.util.List.<String>of();
			return new PolyglotFileSystem(realPaths, rawRead, pass, probe, entry.getPath());
		}

		// TypeScript multi-fichiers : on transpile chaque .ts/.mts a la lecture, et on expose un alias
		// .js/.mjs pour chaque .ts/.mts (l'usage TS importe en .js/.mjs meme quand le voisin est en .ts).
		// L'import extensionless n'est pas supporte (comme Node ESM) : utiliser une extension explicite.
		final Map<String, String> aliasToReal = new HashMap<>();
		Set<String> mounted = new HashSet<>(realPaths);
		for (String p : realPaths) {
			String alias = tsAlias(p);
			if (alias != null && !realPaths.contains(alias)) {
				mounted.add(alias);
				aliasToReal.put(alias, p);
			}
		}
		final Function<String, String> baseRead = rawRead;
		// Memoisation par fichier : le module loader peut relire un meme fichier (resolution + lecture,
		// voisin importe par plusieurs fichiers), on ne le transpile qu'une fois par chargement d'IA.
		final Map<String, String> transpileCache = new HashMap<>();
		final Map<String, List<String>> importsOf = new HashMap<>();
		Function<String, String> tsRead = path -> {
			String real = aliasToReal.getOrDefault(path, path);
			String cached = transpileCache.get(real);
			if (cached != null) {
				return cached;
			}
			String code = baseRead.apply(real);
			if (code == null) {
				return null;
			}
			String result;
			if (isTypeScript(real)) {
				TypeScriptTranspiler.Result tr = TypeScriptTranspiler.transpile(code, real);
				importsOf.put(real, tr.imports);
				// Erreur de compilation dans un fichier importe : on emet un module qui leve, pour que la
				// rejection d'import() remonte le diagnostic (sinon un outputText partiel le masquerait).
				result = tr.ok() ? tr.js
						: "throw new Error(" + jsStringLiteral(real + ": " + tr.firstDiagnostic().message) + ");";
			} else {
				result = code;
			}
			transpileCache.put(real, result);
			return result;
		};
		PolyglotFileSystem fs = new PolyglotFileSystem(mounted, tsRead, pass, PolyglotFileSystem.JS_PROBE_EXTENSIONS, entry.getPath());
		prefetchTsImports(fs, entry.getPath(), tsRead, importsOf, aliasToReal, realPaths);
		importsOf.clear(); // ne sert qu'au prechargement ; tsRead reste en vie tout le combat
		return fs;
	}

	/**
	 * Les modules TS que l'entree importe (transitivement) sont transpiles ICI, au build : sinon le
	 * chargeur les lirait au 1er tour, transpilation comprise, sous le watchdog de l'IA. Un import
	 * calcule (import(variable)), ou au-dela du budget, reste transpile a la lecture.
	 */
	private static void prefetchTsImports(PolyglotFileSystem fs, String entryPath, Function<String, String> tsRead,
			Map<String, List<String>> importsOf, Map<String, String> aliasToReal, Set<String> realPaths) {
		ArrayDeque<String> pending = new ArrayDeque<>();
		Set<String> seen = new HashSet<>();
		pending.add(entryPath);
		seen.add(entryPath);
		long deadline = System.nanoTime() + TS_PREFETCH_BUDGET_NANOS;
		while (!pending.isEmpty() && System.nanoTime() - deadline < 0) {
			String file = pending.poll();
			tsRead.apply(file);
			for (String specifier : importsOf.getOrDefault(file, List.of())) {
				String target = fs.resolveImport(file, specifier);
				if (target == null) continue;
				String real = aliasToReal.getOrDefault(target, target);
				if (isTypeScript(real) && realPaths.contains(real) && seen.add(real)) {
					pending.add(real);
				}
			}
		}
	}

	/** Encode une chaine en litteral JS entre guillemets (message d'un module de fallback, chemin d'import). */
	private static String jsStringLiteral(String s) {
		StringBuilder b = new StringBuilder("\"");
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '"': b.append("\\\""); break;
				case '\\': b.append("\\\\"); break;
				case '\n': b.append("\\n"); break;
				case '\r': b.append("\\r"); break;
				default:
					if (c < 0x20 || c == '\u2028' || c == '\u2029') b.append(String.format("\\u%04x", (int) c));
					else b.append(c);
			}
		}
		return b.append('"').toString();
	}

	/** Alias module JS d'un fichier TS : foo.ts -&gt; foo.js, foo.mts -&gt; foo.mjs ; null si pas du TS. */
	private static String tsAlias(String path) {
		if (path == null) {
			return null;
		}
		String lower = path.toLowerCase();
		if (lower.endsWith(".mts")) {
			return path.substring(0, path.length() - 4) + ".mjs";
		}
		if (lower.endsWith(".ts")) {
			return path.substring(0, path.length() - 3) + ".js";
		}
		return null;
	}

	/** Le guest garde des valeurs de l'hôte sans que l'hôte le voie : elles sont suivies par références faibles. */
	@Override
	protected boolean hasKnownRamRoots() {
		return false;
	}

	/**
	 * Un seul budget RAM, celui du guest : le cap du contexte courant, fige a sa creation meme si un
	 * setLoadout de beforeFight change ensuite la RAM, sinon celui que la RAM de l'entite donnera au
	 * prochain (cf BYTES_PER_RAM_UNIT). Remis en unites dans maxRAM, que lisent System.maxRAM et le
	 * controle des valeurs LeekScript construites cote hote.
	 */
	@Override
	public void applyEntityBudgets() {
		super.applyEntityBudgets();
		if (context == null) {
			guestRamCap = Math.min(Math.max(MIN_HEAP_BYTES, ramUnits() * BYTES_PER_RAM_UNIT), PolyglotSandbox.maxContextHeap(languageId));
		}
		setMaxRAM((int) (guestRamCap / BYTES_PER_RAM_UNIT));
	}

	/**
	 * System.usedRAM : les octets que retient le contexte guest (runtime, bibliotheques et donnees du
	 * joueur, le calcul meme de sandbox.MaxHeapMemory), en unites comme maxRAM et jamais au-dela. Le
	 * calcul parcourt le tas du contexte, ~2 ms par Mo et arrete au cap : apres une mesure, la suivante
	 * attend que l'IA ait calcule quatre fois sa duree, tours precedents compris, et la derniere est
	 * rendue en attendant. Mesurer coute ainsi au plus un cinquieme du temps de l'IA, quel que soit le
	 * rythme de ses lectures ; une IA qui travaille a une valeur fraiche a chaque tour, une IA presque
	 * inactive au tas enorme moins souvent. Ce temps suit l'horloge : contrairement au
	 * getUsedRAM de LeekScript v4 et plus, la valeur n'est pas reproductible d'une execution a l'autre. Sans la mesure
	 * (image isolate anterieure), les valeurs LeekScript cote hote.
	 */
	@Override
	public long getUsedRAM() {
		if (heapSize == null) {
			return super.getUsedRAM();
		}
		long start = System.nanoTime();
		long own = ownNanos + (start - turnStartNanos);
		if (!heapMeasured || own - heapMeasuredAtOwnNanos >= 4 * heapMeasureNanos) {
			try {
				usedHeapBytes = Math.min(heapSize.execute(guestRamCap).asLong(), guestRamCap);
			} catch (RuntimeException e) {
				// Annulation ou limite atteinte : c'est au tour de s'arreter, pas a la mesure de l'avaler.
				if (e instanceof PolyglotException p && (p.isCancelled() || p.isInterrupted() || p.isResourceExhausted())) {
					throw e;
				}
				Log.w("PolyglotEntityAI", "Mesure du tas guest indisponible (" + languageId + "), System.usedRAM retombe sur l'hote : " + e);
				heapSize = null;
				return super.getUsedRAM();
			}
			heapMeasureNanos = System.nanoTime() - start;
			heapMeasuredAtOwnNanos = own + heapMeasureNanos;
			heapMeasured = true;
		}
		return usedHeapBytes / BYTES_PER_RAM_UNIT;
	}

	/**
	 * Resultat d'une fonction de combat pour le guest : un tableau devient une liste Python ou un
	 * tableau JS en un seul appel (cf PY_SEQ, JS_SEQ) au lieu d'une vue lue a travers l'isolate ; le
	 * reste comme {@link TypeMarshaller#toGuest}.
	 */
	Object toGuestResult(Object result) throws LeekRunException {
		boolean python = isPython();
		if (!(result instanceof GenericArrayLeekValue array) || seqFlat == null) {
			return TypeMarshaller.toGuest(result, python);
		}
		int size = array.size();
		Object[] elements = new Object[size];
		for (int i = 0; i < size; i++) {
			Object element = array.get(i);
			if (element instanceof GenericArrayLeekValue) {
				List<Object> tokens = new ArrayList<>();
				encodeSequence(array, tokens, python);
				return seqDecode.execute(tokens.toArray());
			}
			elements[i] = TypeMarshaller.toGuest(element, python);
		}
		return seqFlat.execute(elements);
	}

	private void encodeSequence(Object value, List<Object> tokens, boolean python) throws LeekRunException {
		if (value instanceof GenericArrayLeekValue array) {
			int size = array.size();
			tokens.add(seqMark);
			tokens.add(size);
			for (int i = 0; i < size; i++) {
				encodeSequence(array.get(i), tokens, python);
			}
		} else {
			tokens.add(TypeMarshaller.toGuest(value, python));
		}
	}

	private void installSequences(Value seq) {
		seqFlat = seq.getArrayElement(0);
		seqDecode = seq.getArrayElement(1);
		seqMark = seq.getArrayElement(2);
	}

	/** ensureContext, dont la construction (pont, preludes) est un cout fixe mesure a part du temps du code. */
	private void ensureContextTimed() {
		if (context != null) {
			return;
		}
		long setupStart = System.nanoTime();
		try {
			ensureContext();
		} finally {
			startupNanos += System.nanoTime() - setupStart;
		}
	}

	private void ensureContext() {
		if (context != null) {
			return;
		}
		// Budgets calques sur le pipeline LeekScript (cf EntityAI.build) : RAM pour les
		// LeekValue alloues cote hote, ops pour borner le travail hote des fonctions de combat.
		// Le contexte est construit au premier hook ou au premier tour : le cap RAM du guest
		// (guestRamCap, fige a la creation) suit donc l'entite d'entree, tandis que les
		// budgets hote sont rafraichis apres beforeFight() par applyEntityBudgets().
		applyEntityBudgets();
		// Multi-fichiers : le FS sert les fichiers du joueur (et, pour Python, delegue la stdlib
		// GraalPy en lecture seule). fileSystem peut etre null (mono-fichier, ou Python sans
		// stdlib localisable) -> contexte sans FS (stdlib lue en interne).
		// guestRamCap : cap RAM RETENUE du guest, en OCTETS, que applyEntityBudgets vient de calculer.
		context = sandbox.createContext(languageId, fileSystem, guestRamCap);
		// TOUT-OU-RIEN : si le setup echoue en cours de route (typiquement le cap RAM sature par
		// l'import Python du prelude), le contexte a demi construit ne doit PAS rester en place.
		// Sinon le tour suivant le retrouve non-null, saute ce bloc, et fait tourner le code du
		// joueur sans les gardes manquantes : plus de determinisme (random/horloge reels ->
		// re-simulation divergente), plus de facturation des builtins, et pour Python /ai jamais
		// monte (imports du joueur casses). On ferme donc et on relaie l'erreur, que runIA
		// traduit en erreur JOUEUR ; le tour suivant repartira d'un contexte neuf.
		try {
			// Compteur d'operations de l'image custom et son lecteur pour le guest, lies a CE contexte
			// (refetches apres chaque reconstruction). Sans lecteur (image anterieure a combined-11), le
			// compteur ne connait pas les commandes du generateur : repli temps CPU.
			Value reader = PolyglotSandbox.operationsReaderBinding(context);
			statementCounter = reader != null ? PolyglotSandbox.statementCounterBinding(context) : null;
			externalIsolate = sandbox.isExternalIsolate(languageId);
			if (hostCellEnabled && statementCounter != null && !externalIsolate) {
				attachHostCell();
			}
			PolyglotAPIBridge.install(context, languageId, this);
			installDeterminismGuards();
			heapSize = PolyglotSandbox.heapSizeBinding(context);
			heapMeasured = false;
			if (heapSize == null && statementCounter != null && HEAP_BINDING_MISSING_LOGGED.compareAndSet(false, true)) {
				// Meme instrument, compteur present mais pas la mesure : image anterieure a combined-6.
				Log.w("PolyglotEntityAI", "Image isolate sans mesure du tas guest : System.usedRAM ne voit que l'hote");
			}
			// Redirige getOperations() cote guest (perf : evite ~100k+ aller-retours hote/tour sur une
			// IA de recherche). Seulement avec l'instrument deterministe ; sinon le getOperations HOTE
			// (fallback temps CPU) reste en place.
			if (statementCounter != null && isPython()) {
				handOperationsToPython();
			}
			if (statementCounter != null) {
				installGuestGetOperations(reader);
			}
			if ("js".equals(languageId)) {
				connectJsOperations();
			}
			sweepInternalNames();
		} catch (Throwable t) {
			closeContext();
			throw t;
		}
	}

	/**
	 * Source de confiance de l'hote : nom {@code lw:<nom>} ET URI {@code lwprelude:<nom>}. Le joueur
	 * choisit le NOM de ses sources (load({name}), //# sourceURL en JS, compile() en Python), pas leur
	 * URI : l'instrument n'exempte que les deux ensemble (image combined-13).
	 */
	public static Source preludeSource(String languageId, String name, String code) {
		return RetainedSources.prelude(preludeSource(languageId, name, name, code));
	}

	private static Source preludeSource(String languageId, String name, String uri, String code) {
		return Source.newBuilder(languageId, code, StatementCounter.PRELUDE_NAME_PREFIX + name)
			.uri(java.net.URI.create(StatementCounter.PRELUDE_URI_SCHEME + ":" + uri)).buildLiteral();
	}

	/**
	 * Evalue du code de CONFIANCE du generator (preludes : API objet, gardes, enveloppes de
	 * facturation, override de System.operations, glue de chargement) sous une source nommee
	 * {@code lw:<nom>} et d'URI {@code lwprelude:<nom>} (cf {@link #preludeSource}). L'instrument
	 * StatementCounter ne compte PAS ces sources : le joueur ne paie que son code, la stdlib, le cout LeekScript des
	 * fonctions de combat et la facturation au prorata des builtins. Le code du joueur, lui, est
	 * evalue sous un nom par defaut (cf {@link #evalPlayer}), donc compte.
	 */
	private Value evalPrelude(String name, String code) {
		return context.eval(preludeSource(languageId, name, code));
	}

	/**
	 * Retire du scope du joueur tout nom interne ({@code _lw} dans le nom) que les preludes auraient laisse :
	 * un seul filet, quel que soit le prelude qui l'a pose (hooks consommes, flush capture...). En Python,
	 * globals ET builtins. Chaque prelude capture ce qu'il lui faut avant.
	 */
	private void sweepInternalNames() {
		evalPrelude("sweep", "js".equals(languageId) ? JS_SWEEP : PY_SWEEP);
	}

	/**
	 * Script qui importe l'entree, garde avec elle : un par IA (son URI), car il ne retient que le dernier module
	 * charge sous un chemin donne, et celui des autres IA avec.
	 */
	private Source moduleLoader() {
		String uri = "module-load:" + UUID.nameUUIDFromBytes(String.valueOf(retainedKey).getBytes(StandardCharsets.UTF_8));
		return RetainedSources.keep(retainedKey, RetainedSources.Role.ENTRY, preludeSource("js", "module-load", uri, JS_MODULE_LOAD));
	}

	private static final String JS_MODULE_LOAD =
		"(function(){var r={m:null,e:null};import(arguments[0]).then(function(){r.m=arguments[0];},"
		+ "function(){var e=arguments[0];try{r.e=''+(e&&e.stack?e.stack:e);}catch(x){r.e='module load failed';}});return r;})";

	private static final String JS_SWEEP =
		"(function(){Object.getOwnPropertyNames(globalThis).forEach(function(n){"
		+ "if(n.indexOf('_lw')>=0){try{delete globalThis[n];}catch(e){}}});})();";
	private static final String PY_SWEEP =
		"import builtins as _lw_sb\n"
		+ "[g.pop(n, None) for g in (globals(), _lw_sb.__dict__) for n in [k for k in list(g) if '_lw' in k]]\n";

	/**
	 * Chargement de l'entree, selon le mode (module ES / script) : au 1er tour, au prechargement d'un hook,
	 * et a chaque reconstruction du contexte. Ouvre la tolerance de chargement, cf LOAD_TOLERANCE_BASE_NANOS.
	 */
	private Value loadEntryFirstTurn() throws LeekRunException {
		loadToleranceNanos = loadToleranceUsed ? 0 : Math.min(LOAD_TOLERANCE_MAX_NANOS, LOAD_TOLERANCE_BASE_NANOS
			+ source.length() * (isPython() ? LOAD_NANOS_PER_SOURCE_CHAR_PYTHON : LOAD_NANOS_PER_SOURCE_CHAR_JS));
		loadToleranceUsed = true;
		if (jsModule) {
			// Module ES charge via le FS (import d'un chemin absolu) -> ses imports relatifs
			// resolvent contre /ai. Un `function turn()` de premier niveau y est module-scoped : l'epilogue
			// que le FS ajoute a l'entree (MODULE_EPILOGUE) le publie sur globalThis.
			// import() est asynchrone : on capture sa rejection (erreur de syntaxe/exec dans un
			// fichier importe) dans une variable, sinon elle serait silencieusement avalee. On capture
			// aussi le namespace resolu (ses exports) : il reste le seul chemin vers une fonction
			// reexportee sans nom local (`export { jouer as turn }`, `export { turn } from './x.js'`).
			// Promesse suivie par un porteur rendu a l'hote (pas de globale) ; fonctions sans parametre declare :
			// ce code tourne dans le tour 1, et GraalJS compte des evenements aux parametres.
			Value loading = context.eval(moduleLoader()).execute(PolyglotFileSystem.mountPath(entryPath));
			evalPrelude("module-drain", "void 0;"); // draine les microtasks (eval du module + le .then)
			Value loadError = loading.getMember("e");
			if (turnEnded) throw super.stopTurn();
			if (loadError != null && !loadError.isNull()) {
				throw new LeekRunException(Error.AI_INTERRUPTED, new String[] { loadError.asString() });
			}
			Value ns = loading.getMember("m");
			if (ns != null && !ns.isNull()) {
				jsModuleNamespace = ns;
			}
			return null; // un module ne renvoie pas de valeur (turn() resolue via global ou namespace)
		}
		return evalPlayer(RetainedSources.Role.ENTRY, flatSource(source)); // JS script / Python : eval direct
	}

	/** Evalue du code du joueur tel quel, sous un nom par defaut (donc compte), et garde sa source. */
	private Value evalPlayer(RetainedSources.Role role, String code) {
		return context.eval(RetainedSources.keep(retainedKey, role, Source.create(languageId, code)));
	}

	/**
	 * Resout une fonction de premier niveau definie par le joueur ({@code turn}, {@code beforeFight},
	 * {@code afterFight}) : d'abord dans le global, puis dans les exports du module ES. Dans un module ES
	 * un {@code function f()} top-level est module-scoped, mais MODULE_EPILOGUE le publie sur le global ;
	 * les exports ne servent plus qu'aux fonctions reexportees sans nom local.
	 *
	 * @return la fonction, ou null si absente / non executable / contexte inutilisable.
	 */
	private Value resolveGuestFunction(String name) {
		if (context == null) return null;
		try {
			Value fn = context.getBindings(languageId).getMember(name);
			if (fn != null && fn.canExecute()) return fn;
			if (jsModuleNamespace != null) {
				Value exported = jsModuleNamespace.getMember(name);
				if (exported != null && exported.canExecute()) return exported;
			}
		} catch (PolyglotException | IllegalStateException unusable) {
			// Contexte annule (limite atteinte) ou ferme : interroger ses bindings LEVE. C'est la
			// reponse "pas de fonction utilisable", pas une erreur a propager (cf isUnusableCallback).
			return null;
		}
		return null;
	}

	/**
	 * Source evaluee telle quelle : en combat, sa derniere expression (valeur de l'eval, ignoree) est
	 * remplacee par une valeur vide, pour ne pas etre copiee hors de l'isolate a chaque tour.
	 */
	private String flatSource(String code) {
		if (!discardsResult()) return code;
		if (discardedSource == null) discardedSource = code + ("js".equals(languageId) ? "\n;void 0;" : "\nNone\n");
		return discardedSource;
	}

	// Variantes du source qui jettent leur valeur, construites une fois (pas de copie par tour)
	private String discardedSource;
	private String discardedReplay;

	/** Tours suivants d'une IA plate (sans turn()). */
	private Value replayFlatTurn() {
		if (jsModule) {
			return null; // module en cache : deja execute (turn() requise pour agir a chaque tour)
		}
		if ("js".equals(languageId)) {
			// IIFE anonyme (scope frais) : evite la collision "already declared" d'une re-eval top-level.
			if (!discardsResult()) return context.eval(languageId, "(function(){" + source + "\n})()");
			if (discardedReplay == null) discardedReplay = "void (function(){" + source + "\n})()";
			return evalPlayer(RetainedSources.Role.REPLAY, discardedReplay);
		}
		return evalPlayer(RetainedSources.Role.ENTRY, flatSource(source)); // Python (et autres) : re-eval brut
	}

	// Math.random tire dans le binding hote __lw_random, capture puis retire du global : le joueur ne
	// voit que Math.random. Repris par la console (PolyglotConsole), qui garde l'horloge reelle.
	static final String JS_RANDOM_GUARD =
		"(function(r){Object.defineProperty(Math,'random',{value:function(){return r();},writable:false,configurable:false});})(globalThis.__lw_random);"
		+ "try{delete globalThis.__lw_random;}catch(e){}";

	// RNG seede + gele (non reassignable) + horloge murale fixe. Sinon une IA pourrait reintroduire
	// du non-determinisme (Math.random reassigne, new Date(), Date.now), cassant la reproductibilite.
	private static final String JS_DETERMINISM_GUARD =
		JS_RANDOM_GUARD
		+ "(function(){var F=0;var D=Date;var L=function(){if(arguments.length===0)return new D(F);return new D(...arguments);};"
		+ "L.now=function(){return F;};L.parse=D.parse;L.UTC=D.UTC;L.prototype=D.prototype;"
		// On scelle aussi D.prototype.constructor -> L : sinon (new Date()).constructor et Date.prototype.constructor
		// pointaient encore sur le Date d'origine, permettant de recuperer l'horloge reelle via .constructor.now().
		+ "Object.defineProperty(D.prototype,'constructor',{value:L,writable:false,configurable:false});"
		+ "globalThis.Date=L;})();"
		+ "if(typeof performance!=='undefined'){performance.now=function(){return 0;};}"
		// Le ramasse-miettes de l'isolate partage passe quand la charge du worker le decide : une cible
		// de WeakRef ou de FinalizationRegistry reste donc vivante tant que la reference (le registre)
		// l'est, sinon deref() et les rappels de finalisation varieraient d'un rejeu a l'autre.
		+ "(function(){var pins=new WeakMap(),RA=Reflect.apply,RC=Reflect.construct;"
		+ "function seal(o,n,v){Object.defineProperty(o,n,{value:v,writable:false,configurable:false});}"
		+ "function pin(k,t){var l=pins.get(k);if(!l){l=[];pins.set(k,l);}l.push(t);}"
		+ "if(typeof WeakRef==='function'){var W=WeakRef;"
		+ "var P=new Proxy(W,{construct:function(t,a,nt){var w=RC(t,a,nt);pins.set(w,a[0]);return w;}});"
		+ "seal(W.prototype,'constructor',P);globalThis.WeakRef=P;}"
		+ "if(typeof FinalizationRegistry==='function'){var FP=FinalizationRegistry.prototype,reg=FP.register;"
		+ "seal(FP,'register',function(t){var r=RA(reg,this,arguments);pin(this,t);return r;});}"
		+ "})();";

	/**
	 * FACTURATION DU TRAVAIL NATIF (JS). Les methodes natives de Array/String (sort, fill, repeat...)
	 * font O(N) de travail mais emettent ~0 statement -> l'instrument ne les voit pas (faille de
	 * fairness : LeekScript, lui, facture ses builtins). On les enveloppe pour facturer via
	 * {@code __lw_charge} au prorata de la taille traitee (le facteur de calibration par langage est
	 * applique cote hote dans {@link #chargeProxy}). On N'enveloppe PAS map/filter/reduce/forEach (leur
	 * callback guest est deja compte par element) ni indexOf/includes (court-circuit : facturer la
	 * longueur entiere sur-penaliserait un hit precoce). Deux cadences de facturation : longueur du
	 * RECEVEUR pour les parcours complets (sort/fill/reverse/join/copyWithin/splice), longueur du
	 * RESULTAT pour les copies (slice/concat/flat/from/repeat), facturee APRES pour rester exacte.
	 *
	 * <p>Accumulateur PRIVE (closure, hors globalThis -> le joueur ne peut pas le remettre a zero) :
	 * on n'appelle {@code __lw_charge} (traversee hote couteuse sous isolate) que tous les {@code FLUSH}
	 * unites, pas a chaque appel -> pas de taxe de frontiere sur les IA qui font beaucoup de petits
	 * appels. Un appel massif (ex fill(1e9)) franchit FLUSH d'un coup et facture immediatement.
	 * Wraps SCELLES (writable/configurable false, comme les gardes de determinisme).
	 */
	private static final String JS_CHARGE_GUARD =
		// Mode strict : un receveur null ou primitif arrive tel quel aux enveloppes, comme au natif.
		"(function(){'use strict';var C=globalThis.__lw_charge;if(!C)return;try{delete globalThis.__lw_charge;}catch(e){}"
		+ "var acc=0;var FLUSH=4096;function ch(n){acc+=n;if(acc>=FLUSH){C(acc);acc=0;}}"
		// Appels par Reflect.apply/construct CAPTURES ici : o.apply se resolvait sur Function.prototype au
		// moment de l'appel, et un apply redefini par le joueur sautait la facturation des copies.
		+ "var RA=Reflect.apply,RC=Reflect.construct,DP=Object.defineProperty;"
		+ "function seal(o,n,v){DP(o,n,{value:v,writable:false,configurable:false});}"
		// Longueur d'un receveur facture : ToLength (jusqu'a 2^53-1 pour un array-like), pas >>>0 qui
		// ramenait {length: 2**32} a 0.
		+ "var N=Number,MF=Math.floor,MM=Math.min,MAXS=9007199254740991;"
		+ "var E=[];function L(o){var n=o.length;if((n>>>0)===n)return n;n=N(n);return n>0?MM(MF(n),MAXS):0;}"
		// parcours complet -> cout = longueur du receveur (facture AVANT le travail)
		+ "function wrapLen(P,name,cost){var o=P[name];if(!o)return;"
		+ "seal(P,name,function(){ch(cost(this));return RA(o,this,arguments);});}"
		// copie -> cout = longueur du RESULTAT (facture APRES, exact)
		+ "function wrapRes(P,name){var o=P[name];if(!o)return;"
		+ "seal(P,name,function(){var r=RA(o,this,arguments);ch(r==null?0:L(r));return r;});}"
		+ "var AP=Array.prototype;"
		+ "['sort','fill','reverse','join','copyWithin','splice','toSorted','toReversed','toSpliced','with'].forEach(function(n){wrapLen(AP,n,L);});"
		+ "['slice','concat','flat'].forEach(function(n){wrapRes(AP,n);});"
		+ "wrapRes(Array,'from');"
		// Chaines : convertie UNE fois et passee telle quelle au natif (un toString du joueur ne repond
		// pas une chaine courte a la facture et une longue au travail), facturee avant. Receveur null
		// ou Symbol : le natif leve, comme sans l'enveloppe.
		+ "var SP=String.prototype;"
		+ "var S0=String,SR=Symbol.replace,SS=Symbol.split;"
		+ "function str(o){return typeof o==='string'?o:S0(o);}"
		+ "function bad(o){return o==null||typeof o==='symbol';}"
		+ "function wrapStr(P,name){var o=P[name];if(!o)return;seal(P,name,function(){"
		+ "if(bad(this))return RA(o,this,arguments);var s=str(this);ch(s.length);return RA(o,s,arguments);});}"
		+ "['repeat','padStart','padEnd','concat'].forEach(function(n){wrapRes(SP,n);});"
		+ "['toUpperCase','toLowerCase','toLocaleUpperCase','toLocaleLowerCase','normalize','trim','trimStart','trimEnd','toWellFormed'].forEach(function(n){wrapStr(SP,n);});"
		// Remplacement et decoupage : la chaine facturee avant, la copie produite apres ; un remplaceur
		// fonction voit chacun de ses resultats facture au fil des appels (rien d'impaye s'il leve en
		// route), et un appel interrompu par la longueur maximale d'une chaine (RangeError) a pu copier
		// jusqu'a elle : facturee telle quelle. Un motif objet qui a sa methode
		// Symbol.replace/split la voit appelee, lue UNE fois (un getter ne repond pas deux choses) ;
		// la RegExp passe ainsi par sa methode facturee ci-dessous. Tout autre motif est converti une
		// fois en chaine et passe tel quel.
		+ "var XP=RegExp.prototype,SRC=Object.getOwnPropertyDescriptor(XP,'source').get,SM=Symbol.match,IO=SP.indexOf,MAXSTR=1073741824;"
		+ "var RE=RangeError;function copy(f,t,a){var y=a[1],fn=typeof y==='function';"
		+ "if(fn)a=[a[0],function(){var r=str(RA(y,undefined,arguments));ch(r.length);return r;}];"
		+ "var v;try{v=RA(f,t,a);}catch(e){if(e instanceof RE)ch(MAXSTR);throw e;}if(!fn)ch(v.length);return v;}"
		+ "[SR,SS].forEach(function(k){var o=XP[k];if(!o)return;seal(XP,k,function(x,y){"
		+ "if(typeof x==='symbol')return RA(o,this,arguments);var s=str(x);ch(s.length);"
		+ "return copy(o,this,arguments.length>1?[s,y]:[s]);});});"
		+ "function isRegExp(x){var m=x[SM];if(m!==undefined)return !!m;try{RA(SRC,x,E);return x!==XP;}catch(e){return false;}}"
		+ "function wrapReplace(P,name,K,all){var o=P[name];if(!o)return;seal(P,name,function(x,y){"
		+ "if(bad(this))return RA(o,this,arguments);var s=str(this),n=arguments.length;"
		+ "if(x!=null&&(typeof x==='object'||typeof x==='function')){"
		+ "if(all&&isRegExp(x)){var fl=x.flags;if(fl==null||RA(IO,str(fl),['g'])<0)throw new TypeError('replaceAll must be called with a global RegExp');}"
		+ "var f=x[K];if(f!=null)return RA(f,x,n>1?[s,y]:[s]);}"
		+ "var p=K===SS&&x===undefined?x:str(x);ch(s.length);"
		+ "return copy(o,s,n>1?[p,K===SS||typeof y==='function'?y:str(y)]:[p]);});}"
		+ "wrapReplace(SP,'replace',SR,false);wrapReplace(SP,'replaceAll',SR,true);wrapReplace(SP,'split',SS,false);"
		+ "wrapRes(JSON,'stringify');"
		+ "(function(){var o=JSON.parse;seal(JSON,'parse',function(x,y){if(typeof x==='symbol')return RA(o,JSON,arguments);"
		+ "var s=str(x);ch(s.length);return RA(o,JSON,arguments.length>1?[s,y]:[s]);});})();"
		// Tableaux types : memes parcours natifs que Array, longueur du receveur facturee avant.
		// Longueur interne ([[ArrayLength]]) par le getter d'origine : this.length se redefinit.
		+ "var TA=Object.getPrototypeOf(Int8Array.prototype),TL=Object.getOwnPropertyDescriptor(TA,'length').get,TB=Object.getOwnPropertyDescriptor(TA,'buffer').get;"
		+ "function tl(o){return RA(TL,o,E);}"
		+ "['sort','fill','reverse','join','copyWithin','set','toSorted','toReversed','with'].forEach(function(n){wrapLen(TA,n,tl);});"
		// Allocations de tampons : 1 unite par 8 octets (le quad LeekScript), facturee AVANT d'allouer
		// pour qu'un budget epuise refuse l'allocation. Taille convertie UNE fois (valueOf du joueur) et
		// passee telle quelle ; au-dela de ce que le moteur alloue (2^31 octets), negative ou BigInt, non
		// facturee : le natif leve une erreur rattrapable.
		+ "var MAXB=2147483648;function size(n){return typeof n==='bigint'?n:N(n);}"
		+ "function q(n,b){return typeof n==='number'&&n>0&&n*b<=MAXB?MF(n*b/8):0;}"
		// Copie d'un tampon ou d'un tableau type (slice) : facturee AVANT, quel que soit le constructeur
		// d'espece choisi par le joueur ; le credit evite que l'enveloppe du constructeur la refacture.
		// La plage [debut, fin[ est convertie ici (valueOf du joueur une fois) et passee telle quelle.
		+ "var credit=0;function charge(c){if(credit>0){var d=MM(c,credit);credit-=d;c-=d;}ch(c);}"
		+ "function rel(v,n,d){if(v===undefined)return d;v=N(v);v=v!==v?0:v<0?-MF(-v):MF(v);return v<0?(n+v>0?n+v:0):(v<n?v:n);}"
		+ "function wrapCopy(P,name,lengthOf,units){var o=P[name];if(!o)return;seal(P,name,function(a,b){"
		+ "if(typeof a==='bigint'||typeof b==='bigint')return RA(o,this,arguments);"
		+ "var n=lengthOf(this),i=rel(a,n,0),j=rel(b,n,n),c=units(j>i?j-i:0);ch(c);var prev=credit;credit=c;try{return RA(o,this,[i,j]);}finally{credit=prev;}});}"
		+ "function wrapCtor(name,construct){var K=globalThis[name];if(!K)return;"
		+ "var P=new Proxy(K,{construct:construct});seal(K.prototype,'constructor',P);seal(globalThis,name,P);}"
		+ "['ArrayBuffer','SharedArrayBuffer'].forEach(function(name){wrapCtor(name,function(t,a,nt){"
		+ "var n=size(a[0]);var o=a[1];var m=o!=null&&typeof o==='object'?o.maxByteLength:undefined;"
		+ "if(m===undefined){charge(q(n,1));return RC(t,[n],nt);}"
		+ "m=size(m);var c=q(n,1),cm=q(m,1);charge(cm>c?cm:c);return RC(t,[n,{maxByteLength:m}],nt);});});"
		// Tableau type : longueur primitive facturee avant ; vue sur un tampon existant, rien ; copie
		// d'une source (tableau, iterable), ses elements apres.
		+ "['Int8Array','Uint8Array','Uint8ClampedArray','Int16Array','Uint16Array','Int32Array','Uint32Array','Float32Array','Float64Array','BigInt64Array','BigUint64Array','Float16Array']"
		+ ".forEach(function(name){var K=globalThis[name];if(!K)return;var B=K.BYTES_PER_ELEMENT;wrapCtor(name,function(t,a,nt){var x=a[0];"
		+ "if(typeof x!=='object'&&typeof x!=='function'&&x!==undefined){var n=size(x);charge(q(n,B));return RC(t,[n],nt);}"
		+ "var r=RC(t,a,nt);if(RA(TB,r,E)!==x)ch(tl(r));return r;});});"
		+ "wrapCopy(TA,'slice',tl,function(n){return n;});"
		// Agrandir ou transferer un tampon : sa nouvelle taille, convertie une fois
		+ "function wrapGrow(P,name,current){var o=P[name];if(!o)return;seal(P,name,function(x){"
		+ "if(x===undefined){ch(q(RA(current,this,E),1));return RA(o,this,[]);}var n=size(x);ch(q(n,1));return RA(o,this,[n]);});}"
		+ "var ABP=ArrayBuffer.prototype,BL=Object.getOwnPropertyDescriptor(ABP,'byteLength').get;"
		+ "['resize','transfer','transferToFixedLength'].forEach(function(n){wrapGrow(ABP,n,BL);});"
		+ "function bytes8(n){return q(n,1);}wrapCopy(ABP,'slice',function(o){return RA(BL,o,E);},bytes8);"
		+ "if(typeof SharedArrayBuffer!=='undefined'){var SBP=SharedArrayBuffer.prototype,SL=Object.getOwnPropertyDescriptor(SBP,'byteLength').get;"
		+ "wrapGrow(SBP,'grow',SL);wrapCopy(SBP,'slice',function(o){return RA(SL,o,E);},bytes8);}"
		// Enveloppe facturee d'un natif a cout fixe, pour JS_NATIVE_COSTS : meme compte que ch(c) puis l'appel, mais
		// l'accumulation ecrite dans l'enveloppe. Appeler ch() la doublait d'un appel de fonction que le compilateur
		// n'incorporait pas dans le code du joueur instrumente : +20 % sur nbody, ou Math.sqrt est en boucle.
		+ "var M=Math;function bill(o,c){return function(){if((acc+=c)>=FLUSH){C(acc);acc=0;}return RA(o,M,arguments);};}"
		// Hooks consommes (puis retires du global) par JS_NATIVE_COSTS, l'override de System.operations
		// (pending : charges accumulees pas encore flushees, pour un compteur exact a la lecture) et
		// l'hote (flush en fin de tour, cf captureChargeFlush).
		+ "globalThis.__lw_bill=bill;globalThis.__lw_pending=function(){return acc;};globalThis.__lw_flush=function(){if(acc>0){C(acc);acc=0;}};"
		+ "})();";

	/**
	 * FACTURATION DU TRAVAIL NATIF (Python). Les elements que les builtins parcourent ou trient en Java
	 * sont comptes par l'image depuis combined-10 (cf {@link #handOperationsToPython}). Ce prelude ne fait plus que
	 * poser l'accumulateur PRIVE de {@code __lw_charge} (+ flush) dont se servent PY_NATIVE_COSTS (math,
	 * random) et l'override de System.operations (charges en attente), et neutralise gc.collect.
	 * Contournable par reflexion.
	 */
	private static final String PY_CHARGE_GUARD =
		"import builtins as _lwb\n"
		+ "def _lw_install():\n"
		+ "    _acc = [0]\n"
		+ "    _FLUSH = 4096\n"
		+ "    _C = __lw_charge\n"
		// gc.collect() force un GC complet de l'isolate partage (~40 ms de CPU, plus 15 ms de pause) pour
		// une dizaine d'operations : en boucle, il occupe le worker et gele les autres combats Python.
		+ "    import gc\n"
		+ "    gc.collect = lambda generation=2: 0\n"
		// Hooks consommes (puis retires de builtins) par PY_NATIVE_COSTS, l'override de
		// System.operations (pending) et l'hote (flush en fin de tour, cf captureChargeFlush).
		+ "    def _flush():\n"
		+ "        if _acc[0] > 0:\n"
		+ "            _C(_acc[0]); _acc[0] = 0\n"
		// Enveloppe facturee d'un natif a cout fixe, pour PY_NATIVE_COSTS : n ajoutes a l'accumulateur (vide vers
		// l'hote a FLUSH), puis l'appel. L'accumulation est ecrite dans l'enveloppe (cf bill de JS_CHARGE_GUARD).
		+ "    def _bill(orig, n):\n"
		+ "        def f(*a, **k):\n"
		+ "            _acc[0] += n\n"
		+ "            if _acc[0] >= _FLUSH:\n"
		+ "                _C(_acc[0]); _acc[0] = 0\n"
		+ "            return orig(*a, **k)\n"
		+ "        f.__name__ = getattr(orig, '__name__', 'f')\n"
		+ "        f.__qualname__ = getattr(orig, '__qualname__', f.__name__)\n"
		+ "        f.__doc__ = getattr(orig, '__doc__', None)\n"
		+ "        return f\n"
		+ "    _lwb.__lw_bill = _bill\n"
		+ "    _lwb.__lw_pending = lambda: _acc[0]\n"
		+ "    _lwb.__lw_flush = _flush\n"
		+ "_lw_install()\n"
		// _C garde la reference : ni le binding hote ni l'installeur n'ont a rester visibles du joueur.
		+ "for _lw_n in ('__lw_charge', '_lw_install', '_lwb', '_lw_n'):\n"
		+ "    globals().pop(_lw_n, None)\n";


	/**
	 * ALIGNEMENT DES COUTS DE LA STDLIB (2026-09). LeekScript facture chaque fonction de sa bibliotheque
	 * au cout du registre ({@link LeekFunctions}, valeurs mesurees par BenchStdlibCosts) ; en JS et en
	 * Python les equivalents sont des natifs de l'hote (Math.cos, math.cos...) qui ne coutaient que
	 * leurs expressions. On enveloppe les natifs qui ont un equivalent LeekScript de cout > 1 pour leur
	 * facturer le MEME cout, via l'accumulateur du charge guard (pas d'aller-retour hote par appel).
	 * Les couts arrivent par {@code __lw_stdcosts_json} (registre LeekScript serialise par l'hote) :
	 * une seule source de verite. Evalue APRES objects.js/py (math.cbrt est un shim du prelude Python)
	 * et sous une source lw: (non comptee). Math.random en JS est scelle par la garde de determinisme
	 * (non configurable) : non facturable, cout 3 non applique.
	 */
	private static final String JS_NATIVE_COSTS =
		"(function(){var bill=globalThis.__lw_bill;try{delete globalThis.__lw_bill;}catch(e){}"
		+ "var j=globalThis.__lw_stdcosts_json;try{delete globalThis.__lw_stdcosts_json;}catch(e){}"
		+ "if(!bill||!j)return;var costs=JSON.parse(j);"
		+ "var T={cos:'cos',sin:'sin',tan:'tan',acos:'acos',asin:'asin',atan:'atan',atan2:'atan2',sqrt:'sqrt',cbrt:'cbrt',"
		+ "exp:'exp',log:'log',log2:'log2',log10:'log10',pow:'pow',hypot:'hypot',rand:'random'};"
		+ "Object.keys(T).forEach(function(ls){var c=costs[ls]|0;var n=T[ls];var o=Math[n];"
		+ "if(c>1&&typeof o==='function'){try{Object.defineProperty(Math,n,{value:bill(o,c),writable:false,configurable:false});}catch(e){}}});"
		+ "})();";
	private static final String PY_NATIVE_COSTS =
		"import builtins as _lwnb, math as _lwnm, random as _lwnr\n"
		+ "def _lw_bill_natives():\n"
		+ "    _bill = getattr(_lwnb, '__lw_bill', None)\n"
		+ "    if _bill is None:\n"
		+ "        return\n"
		+ "    costs = eval(__lw_stdcosts_json, {'__builtins__': {}}, {})\n"
		// (nom LeekScript, module, attribut natif). pow : builtin ET math.pow ; randInt : randrange ET randint.
		+ "    table = [('cos', _lwnm, 'cos'), ('sin', _lwnm, 'sin'), ('tan', _lwnm, 'tan'), ('acos', _lwnm, 'acos'),\n"
		+ "        ('asin', _lwnm, 'asin'), ('atan', _lwnm, 'atan'), ('atan2', _lwnm, 'atan2'), ('sqrt', _lwnm, 'sqrt'),\n"
		+ "        ('cbrt', _lwnm, 'cbrt'), ('exp', _lwnm, 'exp'), ('log', _lwnm, 'log'), ('log2', _lwnm, 'log2'),\n"
		+ "        ('log10', _lwnm, 'log10'), ('pow', _lwnm, 'pow'), ('pow', _lwnb, 'pow'), ('hypot', _lwnm, 'hypot'),\n"
		+ "        ('toRadians', _lwnm, 'radians'), ('toDegrees', _lwnm, 'degrees'), ('rand', _lwnr, 'random'),\n"
		+ "        ('randInt', _lwnr, 'randrange'), ('randInt', _lwnr, 'randint'), ('randReal', _lwnr, 'uniform'),\n"
		+ "        ('binString', _lwnb, 'bin'), ('hexString', _lwnb, 'hex')]\n"
		+ "    for ls, mod, attr in table:\n"
		+ "        c = costs.get(ls, 0)\n"
		+ "        orig = getattr(mod, attr, None)\n"
		+ "        if c > 1 and orig is not None:\n"
		+ "            setattr(mod, attr, _bill(orig, c))\n"
		+ "_lw_bill_natives()\n"
		+ "try:\n"
		+ "    delattr(_lwnb, '__lw_bill')\n"
		+ "except Exception:\n"
		+ "    pass\n"
		+ "for _lwn in ('_lw_bill_natives', '_lwnb', '_lwnm', '_lwnr', '__lw_stdcosts_json', '_lwn'):\n"
		+ "    try:\n"
		+ "        del globals()[_lwn]\n"
		+ "    except Exception:\n"
		+ "        pass\n";

	private static String stdCostsJson;

	/** Registre LeekScript des fonctions standard serialise en JSON {nom: cout}, calcule une fois. */
	private static synchronized String stdCostsJson() {
		if (stdCostsJson == null) {
			StringBuilder sb = new StringBuilder("{");
			for (Map.Entry<String, LeekFunctions> e : LeekFunctions.getStandardFunctions().entrySet()) {
				if (sb.length() > 1) sb.append(',');
				sb.append('"').append(e.getKey()).append("\":").append(e.getValue().getOperations());
			}
			stdCostsJson = sb.append('}').toString();
		}
		return stdCostsJson;
	}

	// graaljs fournit bien `console`, mais sa sortie part dans le nullOutputStream du sandbox (jetee) :
	// une IA qui fait console.log ne verrait donc RIEN. On reroute console.* vers debug() (le log de
	// combat, visible dans le rapport, avec ses propres limites anti-spam) -> les IA JS/TS peuvent
	// deboguer avec le console.log familier. warn/error partent vers debugW/debugE (niveaux du log).
	// Les fonctions sont capturees depuis le sac __lw (encore present : ce prelude tourne avant
	// objects.js, qui le retire) -- il n'y a plus de globale debug().
	private static final String JS_CONSOLE_SETUP =
		"(function(){"
		+ "var lw=globalThis.__lw;var D=lw?lw.debug:null;var W=lw?lw.debugW:null;var E=lw?lw.debugE:null;"
		// try/catch autour de debug() : il peut lever (ex: contexte de combat incomplet) ; on ne veut
		// JAMAIS que console.log fasse echouer l'IA. Visible quand debug marche, silencieux sinon.
		+ "var mk=function(f){return function(){try{(f||D)(Array.prototype.map.call(arguments,String).join(' '));}catch(e){}};};"
		+ "var L=mk(D);"
		+ "try{globalThis.console={log:L,info:L,debug:L,warn:mk(W),error:mk(E)};}"
		+ "catch(e){try{console.log=L;console.info=L;console.debug=L;console.warn=mk(W);console.error=mk(E);}catch(e2){}}"
		+ "})();";

	// GraalPython fournit print, mais sa sortie part dans le nullOutputStream du sandbox (jetee) : une IA
	// qui fait print() ne verrait RIEN. On reroute print vers debug() (le log de combat, visible dans le
	// rapport, avec ses limites anti-spam) -> les IA Python peuvent debuguer avec le print familier.
	// debug est capture en CLOSURE depuis le sac __lw (encore present : ce prelude tourne avant
	// objects.py, qui le retire) -- plus de globale debug(), et objects.py nettoie _lw_mk_print/_lwc.
	private static final String PY_CONSOLE_SETUP =
		"import builtins as _lwc\n"
		+ "def _lw_mk_print(_d):\n"
		+ "    def _lw_print(*a, sep=' ', end='\\n', file=None, flush=False):\n"
		// try/except autour de debug() : il peut lever (ex: contexte de combat incomplet) ; print ne doit
		// JAMAIS faire echouer l'IA. Visible quand debug marche, silencieux sinon.
		+ "        try:\n"
		+ "            _d(sep.join(str(_x) for _x in a))\n"
		+ "        except Exception:\n"
		+ "            pass\n"
		+ "    return _lw_print\n"
		+ "_lwc.print = _lw_mk_print(getattr(__lw, 'debug', None))\n";

	// Montage des fichiers du joueur en TETE de sys.path, evalue en DERNIER (apres tous les preludes de
	// confiance : guard determinisme, charge, console, objects.py). Ainsi les modules sensibles sont deja
	// importes+patches+caches dans sys.modules (non masquables), les preludes ont tourne avec la priorite
	// stdlib, et seul le code du JOUEUR voit ces chemins en premier -> un fichier test.py / utils.py
	// resout vers le fichier du joueur (et non un module stdlib homonyme).
	//
	// On monte DEUX chemins : le DOSSIER de l'entree (pour les imports FRERES quand l'IA est dans un
	// sous-dossier, ex entryPath "MonIA/main.py" -> /ai/MonIA) en priorite, puis /ai (racine, pour les
	// imports de package "MonIA.x" et les IA a plat). entryPath vient d'un chemin joueur -> echappe.
	private static String pythonMountGuard(String entryPath) {
		String dir = "/ai";
		if (entryPath != null) {
			int slash = entryPath.lastIndexOf('/');
			if (slash >= 0) dir = PolyglotFileSystem.MOUNT + "/" + entryPath.substring(0, slash);
		}
		StringBuilder sb = new StringBuilder("import sys\n");
		sb.append("for _p in [").append(pyStr("/ai")).append(", ").append(pyStr(dir)).append("]:\n");
		sb.append("    while _p in sys.path: sys.path.remove(_p)\n");
		sb.append("sys.path.insert(0, ").append(pyStr("/ai")).append(")\n");
		if (!dir.equals("/ai")) sb.append("sys.path.insert(0, ").append(pyStr(dir)).append(")\n");
		return sb.toString();
	}

	// Litteral chaine Python sur pour un chemin (echappe backslash et quote simple ; un chemin de fichier
	// ne contient pas de saut de ligne).
	private static String pyStr(String s) {
		return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
	}

	// API de combat orientee objet (me, Entity, Cell, Fight...) : couche guest au-dessus de l'API plate,
	// chargee une fois depuis les resources et evaluee dans chaque contexte JS apres le bridge. Style LS5.
	private static final String JS_OBJECT_API = loadResource("/polyglot/objects.js");
	private static final String PY_OBJECT_API = loadResource("/polyglot/objects.py");

	/**
	 * Fabriques de listes Python pour les tableaux que rendent les fonctions de combat, cf
	 * {@link #toGuestResult}. Un tableau hote (ProxyArray) se lit element par element a travers
	 * l'isolate, et GraalPy recalcule les traits de chaque nouvel objet etranger : ~35 us pour
	 * parcourir 3 elements. Ici un seul appel : list(a) pour un tableau plat, et pour un tableau
	 * imbrique une suite de jetons (marque, taille, elements...) que dec remet en listes.
	 */
	private static final String PY_SEQ =
		"def _lw_seq():\n"
		+ "    class _Mark:\n"
		+ "        __slots__ = ()\n"
		+ "    mark = _Mark()\n"
		+ "    def flat(*a): return list(a)\n"
		+ "    def dec(*t):\n"
		+ "        stack = [[]]\n"
		+ "        want = [-1]\n"
		+ "        i = 0\n"
		+ "        n = len(t)\n"
		+ "        while i < n:\n"
		+ "            x = t[i]\n"
		+ "            i += 1\n"
		+ "            if x is mark:\n"
		+ "                stack.append([])\n"
		+ "                want.append(t[i])\n"
		+ "                i += 1\n"
		+ "            else:\n"
		+ "                stack[-1].append(x)\n"
		+ "            while len(stack) > 1 and len(stack[-1]) == want[-1]:\n"
		+ "                want.pop()\n"
		+ "                v = stack.pop()\n"
		+ "                stack[-1].append(v)\n"
		+ "        return stack[0][0]\n"
		+ "    return (flat, dec, mark)\n"
		+ "_lw_seq()\n";

	/**
	 * Meme chose en JS (un tableau hote s'y lit a ~1 us par element) : boucles du prelude, non comptees,
	 * et sans copie native facturee au joueur (spread, Array.from).
	 */
	private static final String JS_SEQ =
		"(function(){var mark={};"
		+ "function flat(){var n=arguments.length,r=new Array(n);for(var i=0;i<n;i++)r[i]=arguments[i];return r;}"
		+ "function dec(){var t=arguments,n=t.length,stack=[[]],want=[-1],i=0;while(i<n){var x=t[i++];"
		+ "if(x===mark){stack[stack.length]=[];want[want.length]=t[i++];}else{var top=stack[stack.length-1];top[top.length]=x;}"
		+ "while(stack.length>1&&stack[stack.length-1].length===want[want.length-1]){want.length--;var v=stack[stack.length-1];stack.length--;"
		+ "var up=stack[stack.length-1];up[up.length]=v;}}return stack[0][0];}"
		+ "return [flat,dec,mark];})()";

	/** Fabrique d'un tableau plat, decodeur de jetons et sa marque (cf PY_SEQ, JS_SEQ). */
	private Value seqFlat, seqDecode, seqMark;

	private static String loadResource(String path) {
		try (InputStream in = PolyglotEntityAI.class.getResourceAsStream(path)) {
			return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * OPTIM System.operations COTE GUEST. Une IA de recherche lit {@code System.operations} des dizaines
	 * de milliers de fois par tour pour borner son alpha-beta ; implemente en fonction HOTE bridgee, chaque
	 * lecture = un aller-retour hote + une lecture du compteur de statements dans l'isolate (~2,4 us,
	 * profilé a ~360 ms/tour sur le port Quantum). On branche donc (hook one-shot {@code __lw_setOps} /
	 * {@code __lw_set_ops} pose par objects.js/objects.py) une implementation GUEST :
	 * le lecteur du compteur (passe en argument), le total du tour lu LOCALEMENT (il vit dans l'isolate, cote guest -> pas
	 * d'aller-retour) sur la facade en lecture seule du compteur (StatementCounter.ReaderObject) : ops
	 * HOTE (mOperations, transmises apres chaque appel de fonction de combat / facturation, cf
	 * {@link #syncHostOperations}) + compteur x facteur. Deterministe et identique a l'implementation hote
	 * (meme formule) -> replays preserves. Actif seulement si l'instrument est la.
	 */
	// Le lecteur arrive en argument (pas en globale) : l'hote appelle la fonction rendue avec lui.
	private static final String JS_GETOPS_OVERRIDE =
		"(function(c){"
		// pending : charges de builtins/natifs accumulees dans le charge guard, pas encore flushees.
		+ "var p=globalThis.__lw_pending||function(){return 0;};"
		// c() : total du tour (hote + compteur x facteur), lu par l'instrument, cf StatementCounter.ReaderObject
		+ "var g=function(){return c()+p();};"
		// Branche l'implementation guest sur System.operations via le hook one-shot pose par objects.js
		+ "if(typeof globalThis.__lw_setOps==='function'){globalThis.__lw_setOps(g);}})";
	private static final String PY_GETOPS_OVERRIDE =
		"import builtins as _lw_ops_b\n"
		+ "def _lw_install_getops(counter):\n"
		// pending = charges accumulees non flushees, cf JS_GETOPS_OVERRIDE
		+ "    pending = getattr(_lw_ops_b, '__lw_pending', lambda: 0)\n"
		+ "    def ops():\n"
		+ "        return counter() + pending()\n"
		// Branche l'implementation guest sur System.operations via le hook one-shot pose par objects.py
		+ "    setter = getattr(_lw_ops_b, '__lw_set_ops', None)\n"
		+ "    if setter is not None:\n"
		+ "        setter(ops)\n"
		+ "_lw_install_getops\n";

	/** Fetch les bindings guest + branche System.operations cote guest (si l'instrument deterministe est la). */
	private void installGuestGetOperations(Value reader) {
		try {
			Value install = evalPrelude("ops-override", "js".equals(languageId) ? JS_GETOPS_OVERRIDE : PY_GETOPS_OVERRIDE);
			if (install == null || !install.canExecute()) {
				Log.w("PolyglotEntityAI", "getOperations guest-side indisponible (" + languageId + ") : prelude sans fonction");
				return;
			}
			install.execute(reader);
		} catch (Exception e) {
			// Best effort : si l'override echoue, le getOperations HOTE (bridge) reste en place.
			Log.w("PolyglotEntityAI", "getOperations guest-side indisponible (" + languageId + ") : " + e.getMessage());
		}
	}

	/**
	 * Branche une cellule native sur le compteur, avant le premier tour (l'instrument refuse ensuite).
	 * L'instrument la relit pour le total lu par le guest (exact) et tous les CHECK_INTERVAL operations
	 * comptees au plus : la limite tombe avec ce retard au plus, deterministe. Le PID de ce processus ecarte
	 * un isolate externe, qui n'a pas notre espace d'adresses. Image anterieure (commande "cell" inconnue,
	 * ou "attach" sans points de controle) : syncHostOperations traverse.
	 */
	private void attachHostCell() {
		HostOperationsCell cell = sandbox.acquireHostCell(context);
		cell.write(super.getOperations());
		boolean attached;
		try {
			attached = statementCounter.execute("cell", cell.address(), ProcessHandle.current().pid()).asBoolean();
		} catch (RuntimeException e) {
			// Annule, interrompu ou a court de ressources : l'erreur remonte, le contexte est ferme. Sinon,
			// une image qui ne connait pas la commande : la traversee reste. Dans le doute, la cellule reste au
			// sandbox jusqu'a la fermeture du contexte (rendue tout de suite, un autre combat la prendrait).
			if (e instanceof PolyglotException p && (p.isCancelled() || p.isInterrupted() || p.isResourceExhausted())) {
				throw e;
			}
			return;
		}
		if (attached) {
			hostCell = cell;
		} else {
			sandbox.releaseHostCell(context, true);
		}
	}

	private void writeHostCell() {
		hostCell.write(super.getOperations());
	}

	/**
	 * Apres un appel de l'API de combat, abouti ou non : transmet les ops hote au compteur (un appel qui a
	 * facture puis leve, rattrape par le guest, ne lui laisse pas une limite trop haute) ; seul un appel
	 * abouti compte pour le garde-fou CPU (CPU_NANOS_PER_HOST_CALL).
	 */
	void afterHostCall(boolean done) {
		if (done) {
			hostCalls++;
		}
		syncHostOperations();
	}

	/**
	 * Transmet au compteur les operations HOTE du tour. Appele apres chaque appel de fonction de combat
	 * (cf PolyglotAPIBridge) et de facturation, et en debut de tour : mOperations ne change QUE dans
	 * {@code ops()}, donc entre deux tels appels le total lu par le guest et la limite sont exacts.
	 */
	void syncHostOperations() {
		// Le total lu par le guest et la limite du compteur suivent les operations de l'hote
		transmitHostOperations(super.getOperations());
	}

	/** Ops hote vues par le compteur : dans la cellule native si elle est branchee, sinon par une traversee. */
	private void transmitHostOperations(long operations) {
		if (hostCell != null) {
			hostCell.write(operations);
		} else if (statementCounter != null) {
			try { statementCounter.execute("host", operations); } catch (Exception ignore) {}
		}
	}

	/**
	 * Fonction hote {@code __lw_charge(n)} exposee au guest : facture {@code n} operations sur le
	 * compteur reel (via {@link leekscript.runner.AI#ops(int)}, qui jette {@code TOO_MUCH_OPERATIONS}
	 * au dela du budget). Sert au comptage du travail NATIF/builtin que l'instrument (granularite
	 * statement) ne voit pas : JS_CHARGE_GUARD enveloppe les builtins couteux (sort, fill...) et
	 * PY_NATIVE_COSTS les fonctions de math et random, pour facturer au prorata de la taille d'entree, comme
	 * LeekScript facture ses propres builtins. Deterministe (la taille l'est). L'exception d'ops est
	 * emballee en RuntimeException -> deballee par runIA via {@link #unwrapLeekRunException}.
	 */
	private ProxyExecutable chargeProxy() {
		return (Value... args) -> {
			if (args.length > 0) {
				long n;
				try { n = args[0].fitsInLong() ? args[0].asLong() : 0L; } catch (Exception e) { n = 0L; }
				if (n > 0) {
					// Facteur BUILTIN, distinct du facteur statements (opsFactor) : l'invariant est
					// « un builtin coute comme la boucle explicite equivalente du MEME langage, et
					// comme le builtin LeekScript ». Sous la granularite expression (JS et Python
					// depuis v25.1.3-combined-3), une boucle explicite revient a ~1 op/element APRES
					// calibration -> facturer 1.0/element (scaler par opsFactor=0.6 en JS
					// sous-facturerait les builtins de 40%).
					long scaled = (long) Math.min((double) n * builtinOpsFactor, Integer.MAX_VALUE);
					if (scaled > 0) {
						if (afterTurn) {
							chargeAfterTurn(scaled);
						} else {
							try {
								ops((int) scaled);
							} catch (LeekRunException e) {
								throw new RuntimeException(e);
							} finally {
								syncHostOperations(); // la charge a bouge mOperations -> la transmettre au compteur
							}
						}
					}
				}
			}
			return 0L;
		};
	}

	/**
	 * Neutralise les sources de non-determinisme atteignables par le guest, sinon les IA JS/Python
	 * ne seraient pas reproductibles a partir de la seed du combat (re-simulation / verification) :
	 * generateur aleatoire seede et fige, et horloge murale fixe.
	 */
	private void installDeterminismGuards() {
		if ("js".equals(languageId)) {
			context.getBindings(languageId).putMember("__lw_random", (ProxyExecutable) args -> getRandom().getDouble());
			context.getBindings(languageId).putMember("__lw_charge", chargeProxy());
			context.getBindings(languageId).putMember("__lw_stdcosts_json", stdCostsJson());
			evalPrelude("determinism", JS_DETERMINISM_GUARD);
			evalPrelude("charge", JS_CHARGE_GUARD);
			evalPrelude("console", JS_CONSOLE_SETUP);
			if (JS_OBJECT_API != null) {
				evalPrelude("objects", JS_OBJECT_API);
			}
			evalPrelude("native-costs", JS_NATIVE_COSTS);
			installSequences(evalPrelude("seq", JS_SEQ));
			captureChargeFlush();
		} else if ("python".equals(languageId)) {
			// Plage bornee a l'int : getLong caste en int et un (max-min+1) qui overflow renvoie 0.
			long seed = getRandom().getLong(0, Integer.MAX_VALUE - 1);
			context.getBindings(languageId).putMember("__lw_charge", chargeProxy());
			context.getBindings(languageId).putMember("__lw_stdcosts_json", stdCostsJson());
			evalPrelude("determinism", PY_DETERMINISM_GUARD).execute(seed);
			evalPrelude("charge", PY_CHARGE_GUARD);
			evalPrelude("console", PY_CONSOLE_SETUP);
			if (PY_OBJECT_API != null) {
				evalPrelude("objects", PY_OBJECT_API);
			}
			evalPrelude("native-costs", PY_NATIVE_COSTS);
			installSequences(evalPrelude("seq", PY_SEQ));
			captureChargeFlush();
			// EN DERNIER : monte /ai + le dossier de l'entree en tete de path pour le code du joueur.
			evalPrelude("mount", pythonMountGuard(entryPath));
		}
	}

	/**
	 * Capture la fonction guest {@code __lw_flush} du charge guard (vide l'accumulateur de facturation
	 * vers l'hote), que sweepInternalNames retire ensuite du scope guest : seul l'hote la joue, en fin de tour, pour que les
	 * charges de builtins/natifs du tour soient dans le compteur reel avant le snapshot du rapport.
	 */
	private void captureChargeFlush() {
		chargeFlush = null;
		try {
			if ("js".equals(languageId)) {
				chargeFlush = evalPrelude("flush-capture", "globalThis.__lw_flush");
			} else {
				chargeFlush = evalPrelude("flush-capture", "__lw_flush");
			}
			if (chargeFlush != null && !chargeFlush.canExecute()) chargeFlush = null;
		} catch (Exception e) {
			chargeFlush = null;
		}
		try {
			discardCall = evalPrelude("discard-call", "js".equals(languageId) ? "(function(f){f();})" : "lambda f: (f(), None)[1]");
			if (!discardCall.canExecute()) discardCall = null;
		} catch (Exception e) {
			discardCall = null;
		}
	}

	/** Fin de tour : pousse les charges accumulees vers le compteur hote (best effort, contexte peut etre ferme). */
	private void flushPendingCharges() {
		if (chargeFlush == null) return;
		try {
			chargeFlush.execute();
		} catch (Exception ignore) {
			// contexte annule/ferme, ou budget depasse au flush : le tour est fini, rien a interrompre
		}
	}

	/**
	 * Garde Python : seede random, ET re-route les sources d'entropie OS (os.urandom, posix.urandom,
	 * random._urandom, SystemRandom, random.seed(), random.Random() ou _random.Random() sans argument, et
	 * uuid4 par transitivite via os.urandom) vers un PRNG
	 * seede, et fige l'horloge. Sans cela un simple {@code import os; os.urandom(1)} contournerait
	 * silencieusement la seed.
	 */
	private static final String PY_DETERMINISM_GUARD =
			// On importe+patche ICI les modules sensibles (random/os/time ; datetime en Python pur) AVANT tout
			// montage des fichiers du joueur : une fois en cache dans sys.modules, un `import random`
			// renverra la version seedee meme si le joueur a un fichier random.py (Python consulte
			// sys.modules avant sys.path). Le montage de /ai se fait ensuite en TETE de path (PY_MOUNT_AI,
			// apres tous les preludes de confiance) pour que les fichiers du joueur (test.py, utils.py...)
			// resolvent bien vers leur fichier, sans pouvoir masquer les modules deja proteges.
			// PAS d'import de uuid ici : sous l'engine partage, `import uuid` retient ~8 Mo PAR
			// CONTEXTE dans l'isolate GraalPy, jamais rendus a la fermeture (le module appelle
			// platform.system() au chargement). Quelque 180 poireaux Python plus tard, l'isolate
			// (4 Go) est plein et TOUTE IA Python meurt au setup jusqu'au redemarrage du worker : c'est
			// la panne d'isolate Python plein. Mesure par TestPythonSetupPressure (bissection des
			// etapes du setup) : sans cet import, 300 contextes ne fuient plus rien. uuid4 reste
			// deterministe sans patch : il tire ses 16 octets de os.urandom, patche ci-dessous.
			// Corps dans une fonction, rendue (et retiree des globals) a la fin : aucun nom _lw ne reste au
			// joueur. Source CONSTANTE (compilee une fois par l'engine partage), l'hote l'appelle avec la graine.
			"import sys\n"
			+ "import os, random, time\n"
			+ "def _lw_determinism(seed):\n"
			// Classe capturee : le joueur rebinde le nom global random (from random import random)
			+ "    Random = random.Random\n"
			+ "    r = Random(seed)\n"
			+ "    def urandom(n):\n        return bytes(r.getrandbits(8) for _ in range(n))\n"
			// random et os gardent chacun leur reference (random._urandom, posix.urandom) : toutes reroutees
			+ "    os.urandom = urandom\n"
			+ "    random._urandom = urandom\n"
			+ "    if 'posix' in sys.modules:\n        sys.modules['posix'].urandom = urandom\n"
			+ "    random.SystemRandom = Random\n"
			+ "    module_seed = random.seed\n"
			+ "    def seed_guard(a=None, *ar, **kw):\n        return module_seed(seed if a is None else a, *ar, **kw)\n"
			+ "    random.seed = seed_guard\n"
			+ "    random.seed(seed)\n"
			// Instance sans graine (random.Random(), SystemRandom(), r.seed()) : seedee depuis l'OS sans
			// passer par os.urandom. Flux a part, cree au premier besoin (os.urandom inchange).
			+ "    instances = []\n"
			+ "    def fresh_seed():\n"
			+ "        if not instances:\n"
			+ "            instances.append(Random(seed + 1))\n"
			+ "        return instances[0].getrandbits(64)\n"
			+ "    instance_seed = Random.seed\n"
			+ "    def instance_seed_guard(self, a=None, version=2):\n"
			+ "        return instance_seed(self, fresh_seed() if a is None else a, version)\n"
			+ "    Random.seed = instance_seed_guard\n"
			// La classe C (_random.Random) est immuable : son module publie a sa place random.Random, qui
			// en herite et se seede comme ci-dessus.
			+ "    sys.modules[Random.__mro__[1].__module__].Random = Random\n"
			+ "    time.time = lambda: 0.0\n    time.monotonic = lambda: 0.0\n    time.perf_counter = lambda: 0.0\n"
			+ "    time.time_ns = lambda: 0\n    time.monotonic_ns = lambda: 0\n    time.perf_counter_ns = lambda: 0\n"
			// Temps processeur : il depend de la charge du worker, comme l'horloge murale (GraalPy n'a ni
			// clock_gettime ni os.times).
			+ "    time.process_time = lambda: 0.0\n    time.thread_time = lambda: 0.0\n"
			+ "    time.process_time_ns = lambda: 0\n    time.thread_time_ns = lambda: 0\n"
			// Attendre est interdit : l'image isolate refuse deja sleep, verrous, files et pipes avec ce
			// message (cf WAIT_FORBIDDEN_MESSAGE) ; doublon pour une image qui ne le ferait pas.
			+ "    def sleep(secs):\n        raise RuntimeError('" + WAIT_FORBIDDEN_MESSAGE + "')\n"
			+ "    time.sleep = sleep\n"
			// Heure locale et UTC figees, et ce qui les formate sans date
			+ "    frozen = time.struct_time((2020, 1, 1, 0, 0, 0, 2, 1, 0))\n"
			+ "    strftime, asctime = time.strftime, time.asctime\n"
			+ "    time.gmtime = lambda secs=None: frozen\n"
			+ "    time.localtime = lambda secs=None: frozen\n"
			+ "    time.strftime = lambda format, t=None: strftime(format, frozen if t is None else t)\n"
			+ "    time.asctime = lambda t=None: asctime(frozen if t is None else t)\n"
			+ "    time.ctime = lambda secs=None: asctime(frozen)\n"
			// datetime en Python pur : sans _datetime, datetime.py charge _pydatetime a son premier import
			// (pas ici : ~50 ms par contexte), dont les classes lisent l'heure par le module time fige.
			+ "sys.modules.pop('datetime', None)\n"
			+ "sys.modules['_datetime'] = None\n"
			+ "(_lw_determinism, globals().pop('_lw_determinism'))[0]\n";

	@Override
	public Object runIA(Session session) throws LeekRunException {
		if (disabled) {
			return null; // IA neutralisee (trop de depassements wall-clock) : n'agit plus, ne consomme plus.
		}
		markTurnStart(); // bases (temps mur + temps CPU) du terme d'ops synthetique, cf getOperations
		// SETUP DU TOUR, hors du try/watchdog ci-dessous mais tout aussi faillible : la construction du
		// contexte (createContext + bridge + prelude de determinisme) peut saturer le cap RAM guest AVANT
		// la premiere ligne du joueur, surtout en Python (importlib). Sans ce mapping, l'annulation
		// remontait BRUTE jusqu'a EntityAI -> combat plante + rapport d'erreur serveur, pour une erreur
		// qui appartient au joueur. On la traduit ici comme n'importe quelle limite atteinte en cours de tour.
		try {
			ensureContextTimed();
			// Compteur remis a zero a chaque tour, avec le budget et les ops hote : 0 (reset par runTurn), ou ce
			// qu'a consomme beforeFight() au tour 1
			beginCounterTurn();
			// Limites par tour : le contexte est reutilise entre tours (etat statique guest persistant)
			// mais ses limites GraalVM (temps CPU) sont cumulatives sur la vie du contexte.
			context.resetLimits();
		} catch (PolyglotException e) {
			throw mapException(e);
		} catch (Throwable t) {
			if (!PolyglotSandbox.isMemoryExhaustion(t)) {
				throw t; // erreur moteur inconnue : on ne la masque pas
			}
			throw outOfMemory(t);
		}

		// Garde-fou wall-clock : un tour qui depasse l'echeance (typiquement du travail natif que les
		// operations ne comptent pas, ex: 'x'*10**9) est coupe. Le watchdog et le tour se disputent un
		// UNIQUE CAS, resolu dans le finally (donc pour TOUTE sortie : succes, erreurs, ET Error non
		// capturee comme StackOverflow). Invariants :
		//   - interruptAsync n'est declenche QUE si le watchdog gagne le CAS ;
		//   - si le watchdog gagne, le tour PERD le CAS dans le finally et passe par onWallClockTimeout(),
		//     qui FERME le contexte -> le tour suivant en reconstruit un neuf. Donc l'interruption asynchrone
		//     (qui vise l'ancien contexte) ne peut JAMAIS toucher le contexte d'un tour suivant ;
		//   - si le tour gagne, le watchdog ne declenche jamais rien (son CAS echoue) et on l'annule.
		final Execution execution = armWatchdog();
		try {
			Value value;
			if (!initialized) {
				// 1er tour : on charge l'entree une fois (definit classes / globalThis.turn / fonction turn()).
				// On marque initialized tot : meme si le chargement echoue (et leve), on ne recharge pas
				// (les tours suivants passeront par replayFlatTurn, inertes, plutot que de boucler).
				initialized = true;
				Value top = loadEntryFirstTurn();
				Value turnFn = resolveGuestFunction(TURN_FUNCTION);
				warnAboutSkippedHooks(turnFn != null); // hook defini mais jamais appele : on le dit
				if (turnFn != null) {
					// IA avec etat : le top-level (classes + statics) n'etait que du setup execute
					// une fois ; turn() est rejouee chaque tour (les statics de classe persistent).
					entry = turnFn;
					value = executeTurn();
				} else {
					// IA "plate" (sans turn()) : le source EST la logique de tour, et vient de
					// s'executer. turn() est donc OPTIONNELLE.
					value = top;
				}
			} else if (entry != null) {
				value = executeTurn(); // IA avec etat : turn() rejouee chaque tour
			} else {
				value = replayFlatTurn(); // IA plate sans turn() : tours suivants
			}
			// La valeur de retour de runIA est IGNOREE par le moteur en combat. Or une IA plate finissant
			// sur None / un import / une affectation renvoie None ou les globals du module, dont le
			// marshalling recurse dans les objets internes Python (__builtins__, me cyclique via
			// cell.entity, modules patches comme os.environ...) et heurte la garde de profondeur
			// (Error.STACKOVERFLOW) ou une operation interop non supportee (RuntimeException hote).
			// Un echec de marshalling du RETOUR ne doit donc PAS interrompre l'IA (l'eval, lui, a deja
			// reussi ; une vraie recursion du code joueur leve pendant l'eval, hors de ce try).
			try {
				return discardReturn ? null : TypeMarshaller.toJava(value, this);
			} catch (LeekRunException | RuntimeException marshallingIgnored) {
				return null;
			} finally {
				throwIfOpsExhausted();
			}
		} catch (PolyglotException e) {
			LeekRunException mapped = mapException(e);
			if (!initialized) closeContext(); // echec de setup (tour 1) : repartir sur un contexte neuf
			throw mapped;
		} catch (RuntimeException e) {
			// Filet : erreur hote inattendue pendant le marshalling du retour (hors eval).
			if (!initialized) closeContext();
			LeekRunException unwrapped = unwrapLeekRunException(e);
			throw unwrapped != null ? unwrapped : new LeekRunException(Error.AI_INTERRUPTED, new String[] { String.valueOf(e.getMessage()) });
		} catch (Throwable t) {
			// Depassement du cap RAM remonte en Throwable BRUT (CancelExecution Truffle, hors taxonomie
			// PolyglotException/RuntimeException) : erreur JOUEUR, on la traduit. Tout le reste (dont
			// StackOverflowError, traite par EntityAI) est relance tel quel : le finally resout la course.
			if (!PolyglotSandbox.isMemoryExhaustion(t)) {
				throw t;
			}
			throw outOfMemory(t);
		} finally {
			// Resolution UNIQUE de la course, pour TOUTE sortie du tour : succes, exception verifiee
			// (LeekRunException du marshalling/chargement, non capturee ci-dessus), erreur hote, ET
			// java.lang.Error (StackOverflow...) hors taxonomie des catch. Le tour gagne -> on annule le
			// watchdog. Le WATCHDOG gagne -> il a interrompu le contexte du tour ; onWallClockTimeout() FERME le
			// contexte (le tour suivant en reconstruit un neuf, donc l'interruption ne touche aucun tour
			// suivant) et SUBSTITUE un depassement a l'issue du tour. Le throw depuis le finally n'est PAS
			// re-capturable par les catch ci-dessus -> pas de double comptage.
			refreshHooks(execution, AFTER_TURN_HOOKS); // meme apres une erreur du tour (limite d'ops...) : afterFight reste connu
			flushPendingCharges(); // charges de builtins/natifs du tour -> compteur reel, avant le snapshot
			snapshotTurnOperations(); // avant la resolution de la course : elle peut lever
			long callbackOps = runWeakrefCallbacks(execution);
			settle(execution, turnOperations + callbackOps); // le temps des rappels est paye par leurs operations
		}
	}

	/**
	 * Hooks resolus a la fin de la derniere execution gardee (tour, hook). Lire un membre guest peut
	 * executer du code joueur (getter sur {@code afterFight}) : {@link #hasHook}, appele HORS chien de
	 * garde (Fight.runHooks, EntityAI.runHook), ne lit plus que ce cache.
	 */
	private final Map<String, Value> hooks = new HashMap<>();

	/**
	 * A appeler sous le chien de garde, apres l'execution de code joueur qui a pu (re)definir un hook.
	 * Rien si le chien de garde a deja tire : plus rien n'interromprait un getter qui bloque.
	 */
	private void refreshHooks(Execution execution) {
		refreshHooks(execution, HOOK_NAMES);
	}

	/** Apres un tour, seul afterFight peut encore etre appele : une resolution, pas deux. */
	private static final Set<String> AFTER_TURN_HOOKS = Set.of("afterFight");

	private void refreshHooks(Execution execution, Set<String> names) {
		if (execution.settled().get()) {
			hooks.clear();
			return;
		}
		try {
			for (String name : names) {
				Value fn = resolveGuestFunction(name);
				if (fn != null) hooks.put(name, fn); else hooks.remove(name);
			}
		} catch (Throwable unusable) {
			// Appele dans des finally : ne doit pas masquer l'issue de l'execution (RAM, pile...)
			hooks.clear();
		}
	}

	private Value executeTurn() {
		return discardsResult() ? callDiscarding(entry) : entry.execute();
	}

	/** Tour de combat en cours : sa valeur de retour, ignoree, n'est pas copiee cote hote. */
	private boolean discardReturn = false;

	/** Valeur de l'execution ignoree (tour de combat, hook) : jetee cote guest, pas copiee hors de l'isolate. */
	private boolean discardsResult() {
		return discardReturn || isInHook();
	}

	private Value callDiscarding(Value fn) {
		return discardCall != null ? discardCall.execute(fn) : fn.execute();
	}

	/**
	 * En combat, le retour de turn() n'est pas lu : le convertir copiait une chaine du joueur (jusqu'a la
	 * taille de son tas guest) sur le tas de la JVM, pour quelques operations, a chaque tour.
	 */
	@Override
	protected void runTurnIA() throws LeekRunException {
		discardReturn = true;
		try {
			runIA(null);
		} finally {
			discardReturn = false;
		}
	}

	/**
	 * Hooks de combat ({@code beforeFight} / {@code afterFight}) pour une IA polyglot : la fonction est
	 * cherchee dans le global du guest (ou les exports du module ES), la ou LeekScript cherche une methode
	 * {@code f_<name>} sur la classe compilee.
	 *
	 * <p><b>Pourquoi un pre-filtre textuel.</b> Savoir si le guest definit {@code beforeFight} demande
	 * d'avoir EVALUE le source, or il ne l'est qu'au 1er tour ({@code initialized}) — et le charger pour
	 * tout le monde changerait le modele d'execution des IA "plates" (sans {@code turn()}), dont le source
	 * EST la logique de tour : il tournerait pendant la phase de hook, ou les actions de combat sont
	 * interdites. On ne charge donc en avance que si le nom du hook APPARAIT dans les sources du joueur —
	 * ET le nom {@code turn}, car sans {@code turn()} le top-level est la logique de tour et n'a rien a
	 * faire avant le combat. Les deux pre-filtres ont le meme faux negatif (impossible en pratique : pour
	 * etre appelable, le nom doit etre ecrit quelque part) et le meme faux positif (nom cite en
	 * commentaire), sans consequence : le chargement speculatif de {@link #invokeHook} est jete des qu'il
	 * ne trouve pas de {@code turn()}.
	 */
	@Override
	public boolean hasHook(String name) {
		if (disabled || !HOOK_NAMES.contains(name)) {
			return false;
		}
		if (initialized) {
			return hooks.containsKey(name);
		}
		return sourceMentionsIdentifier(name) && sourceMentionsIdentifier(TURN_FUNCTION);
	}

	/** Memoise le pre-filtre textuel : au plus un scan des sources par identifiant et par combat. */
	private final Map<String, Boolean> hookMentions = new HashMap<>();

	/** Vrai si le nom apparait comme identifiant dans l'entree ou dans un fichier importable. */
	private boolean sourceMentionsIdentifier(String name) {
		return hookMentions.computeIfAbsent(name, n -> {
			if (mentionsIdentifier(source, n)) {
				return true;
			}
			// Multi-fichiers : le hook peut etre pose depuis un module importe (globalThis.beforeFight = ...).
			if (fileSystem != null) {
				for (String path : fileSystem.filePaths()) {
					if (mentionsIdentifier(fileSystem.readFile(path), n)) {
						return true;
					}
				}
			}
			return false;
		});
	}

	/** {@code contains} d'abord : le motif teste chaque position, bien plus lent sur les fichiers ou le nom n'est pas ecrit. */
	private static boolean mentionsIdentifier(String content, String name) {
		return content != null && content.contains(name)
				&& Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(content).find();
	}

	/**
	 * Execute le hook guest avec LES MEMES gardes qu'un tour ({@link #runIA}) : compteur de statements et
	 * limites du contexte remis a zero, backstop wall-clock, exceptions guest traduites en
	 * {@link LeekRunException} (rapportee par {@code EntityAI.runHook}). La phase de hook, qui interdit les
	 * actions de combat, est deja installee par l'appelant.
	 *
	 * <p>Pour {@code beforeFight} le source n'a pas encore ete evalue : on le charge ici, mais de facon
	 * SPECULATIVE et reversible ({@link #preloadEntryForHook}) — le top-level du joueur n'a le droit de
	 * tourner en phase de hook que s'il n'est que du setup.
	 */
	@Override
	protected void invokeHook(String name) throws Throwable {
		if (disabled) {
			return;
		}
		markTurnStart();
		// Setup faillible (construction du contexte, cf runIA) : une saturation RAM ici appartient au joueur.
		try {
			ensureContextTimed();
			beginCounterTurn();
			context.resetLimits();
		} catch (PolyglotException e) {
			throw mapException(e);
		} catch (Throwable t) {
			if (!PolyglotSandbox.isMemoryExhaustion(t)) {
				throw t;
			}
			throw outOfMemory(t);
		}

		final Execution execution = armWatchdog();
		try {
			if (!initialized) {
				if (!preloadEntryForHook()) {
					return; // chargement jete : l'IA sera chargee au tour 1, comme si le hook n'existait pas
				}
				refreshHooks(execution);
			}
			Value hook = hooks.get(name);
			if (hook == null) {
				return; // hook cite dans le source mais pas defini : rien a faire
			}
			markHookRun(name); // avant l'appel : un hook qui LEVE a bien tourne (l'erreur est rapportee)
			try {
				// Valeur de retour ignoree : jetee cote guest, comme celle de turn()
				callDiscarding(hook);
			} finally {
				refreshHooks(execution); // beforeFight peut definir ou retirer afterFight
			}
			throwIfOpsExhausted();
		} catch (PolyglotException e) {
			throw mapException(e);
		} catch (RuntimeException e) {
			LeekRunException unwrapped = unwrapLeekRunException(e);
			throw unwrapped != null ? unwrapped : new LeekRunException(Error.AI_INTERRUPTED, new String[] { String.valueOf(e.getMessage()) });
		} catch (Throwable t) {
			if (!PolyglotSandbox.isMemoryExhaustion(t)) {
				throw t; // dont StackOverflowError, traite par EntityAI.runHook
			}
			throw outOfMemory(t);
		} finally {
			snapshotTurnOperations();
			// Le tour 1 reprend le compteur de beforeFight() (cf EntityAI.runTurn) mais repart de zero
			// cote guest (compteur de statements, limites du contexte, bases de temps) : le total du hook
			// passe donc dans le compteur hote, le seul qui survive d'une execution a l'autre.
			mOperations = turnOperations;
			settle(execution, turnOperations);
		}
	}

	/**
	 * Chargement SPECULATIF de l'entree pendant {@code beforeFight} : a ce moment le source n'a jamais
	 * ete evalue, et rien ne dit que son top-level est du setup. Il peut aussi bien ETRE la logique de
	 * tour (IA "plate", sans {@code turn()}) : la faire tourner ici lui ferait perdre toutes ses actions,
	 * refusees par la phase de hook — c'est la regression #1 des hooks polyglot, un
	 * "setWeapon() ne peut pas etre appelee dans un hook" sur du code a la racine du fichier.
	 *
	 * <p>On charge donc a l'essai, et on ne GARDE le chargement que s'il est inoffensif : {@code turn()}
	 * resolue (le top-level n'etait que du setup) et aucune action de combat tentee en chemin. Sinon on
	 * jette tout ({@link #closeContext} remet {@code initialized}, {@code entry} et le namespace du
	 * module a zero, et le contexte guest part avec ses effets de bord) : le tour 1 rechargera le source
	 * dans un contexte neuf, actions autorisees, exactement comme si les hooks n'existaient pas. Un echec
	 * de chargement (syntaxe, RAM, recursion) se jette pareil et sera rapporte UNE fois, au tour 1.
	 *
	 * <p>Corollaire assume : une IA dont le top-level agit ne peut pas avoir de hook — l'appeler
	 * demanderait d'evaluer ce top-level avant le combat. Les hooks supposent une IA avec {@code turn()}.
	 *
	 * <p>Limite connue : seuls le contexte guest et les ACTIONS de combat sont annules par le rejet. Un
	 * top-level qui ecrit un registre, un log de debug ou une notification avant d'etre jete l'a fait
	 * pour de bon (et le refera au tour 1). Il faut pour cela une IA plate qui cite {@code turn} sans en definir : le
	 * pre-filtre de {@link #hasHook} ecarte deja tout le reste.
	 *
	 * <p>Le rejet n'est pas muet pour autant : la raison est retenue ({@link #hookSkip}) et devient un
	 * avertissement au tour 1 ({@link #warnAboutSkippedHooks}), une fois le source charge pour de bon —
	 * c'est le seul moment ou on sait AVEC CERTITUDE que le joueur a bien ecrit un hook.
	 *
	 * @return true si le chargement est conserve (l'appelant peut invoquer le hook), false s'il a ete
	 *         jete (rien n'a bouge : ni action, ni log, ni contexte).
	 */
	private boolean preloadEntryForHook() {
		initialized = true; // comme dans runIA : un chargement qui echoue ne doit pas boucler
		beginHookLoad();    // les actions du top-level sont refusees EN SILENCE, et notees
		boolean acted;
		try {
			loadEntryFirstTurn();
			entry = resolveGuestFunction(TURN_FUNCTION);
		} catch (Throwable loadFailed) {
			// L'erreur elle-meme sera levee et rapportee au tour 1, en rechargeant : pas d'avertissement
			// de hook par-dessus, qui ne ferait que brouiller le vrai diagnostic.
			hookSkip = HookSkip.LOAD_FAILED;
			discardHookLoad();
			return false;
		} finally {
			acted = endHookLoad();
		}
		if (entry == null || acted) {
			hookSkip = acted ? HookSkip.TOP_LEVEL_ACTS : HookSkip.NO_TURN;
			discardHookLoad();
			return false;
		}
		return true;
	}

	/** Chargement anticipe jete : le chargement du 1er tour garde sa tolerance (une seule fois, preload compris). */
	private void discardHookLoad() {
		closeContext();
		loadToleranceUsed = false;
	}

	/** Pourquoi le chargement speculatif d'un hook a ete jete (cf {@link #warnAboutSkippedHooks}). */
	private enum HookSkip { NONE, NO_TURN, TOP_LEVEL_ACTS, LOAD_FAILED }
	private HookSkip hookSkip = HookSkip.NONE;
	private boolean hookWarningDone = false;

	/**
	 * Avertit le joueur, au chargement du tour 1, d'un hook qu'il a bien defini mais que le combat n'a
	 * pas pu appeler. C'est ici (et pas dans le hook) que l'information est SURE : le source vient
	 * d'etre evalue, donc {@code resolveGuestFunction} repond exactement, la ou la phase de hook ne
	 * disposait que d'un pre-filtre textuel. Sans cela le hook serait ignore en silence.
	 *
	 * @param hasTurn si {@code turn()} a ete resolue par ce chargement.
	 */
	private void warnAboutSkippedHooks(boolean hasTurn) {
		if (hookWarningDone || hookSkip == HookSkip.LOAD_FAILED) {
			return; // le tour 1 va rapporter l'erreur de chargement elle-meme
		}
		// Une SEULE fois par combat : ce chemin est celui du (re)chargement de l'entree, et il est
		// rejoue a chaque tour par une IA dont le contexte est reconstruit (depassement wall-clock,
		// cap RAM) — sans ce verrou, l'avertissement se repeterait jusqu'a 64 fois.
		hookWarningDone = true;
		for (String name : HOOK_NAMES) {
			if (!isHookOfferedButNotRun(name) || resolveGuestFunction(name) == null) {
				continue;
			}
			if (hookSkip == HookSkip.TOP_LEVEL_ACTS) {
				addSystemLog(AILog.WARNING, FarmerLog.HOOK_TOP_LEVEL_ACTS, new String[] { name });
			} else if (!hasTurn) {
				addSystemLog(AILog.WARNING, FarmerLog.HOOK_REQUIRES_TURN, new String[] { name });
			}
		}
	}

	/**
	 * Une execution gardee (tour, hook ou callback) : sa course avec le watchdog et les bases de sa
	 * mesure d'attente ({@code startCpuNanos} &lt; 0 : pas de mesure ; {@code startGcNanos} &lt; 0 : pas de temps
	 * de GC de l'isolate ; {@code countedGcNanos} : celui deja compte pour le combat). {@code schedstat} : statistiques d'ordonnancement de son thread, lisibles d'un autre
	 * thread (null hors Linux) ; {@code extendedNanos} : report de l'echeance deja accorde, cf {@link #onDeadline}.
	 */
	private record Execution(AtomicBoolean settled, AtomicReference<ScheduledFuture<?>> watchdog, long startNanos, long startCpuNanos,
			long startRunQueueNanos, long startGcNanos, long countedGcNanos, long threadId, Path schedstat, AtomicLong extendedNanos, AtomicLong firedNanos) {}

	/**
	 * Arme le backstop wall-clock d'une execution et pose la base de sa mesure d'attente : APRES la
	 * construction du contexte, dont les attentes (verrou de l'engine partage) ne sont pas le fait du
	 * joueur. En isolate externe, le guest tourne dans un autre processus : temps CPU inutilisable.
	 */
	private Execution armWatchdog() {
		turnEnded = false;
		hostCalls = 0;
		loadToleranceNanos = 0;
		final Context running = context;
		final AtomicBoolean settled = new AtomicBoolean(false);
		long startGc = PolyglotSandbox.isolateGcNanos(isolate());
		Path schedstat = THREAD_SCHEDSTAT.get();
		long startCpu = !externalIsolate && CPU_TIME_SUPPORTED ? THREAD_MX.getCurrentThreadCpuTime() : -1L;
		long startRunQueue = runQueueNanos(schedstat);
		Execution execution = new Execution(settled, new AtomicReference<>(), System.nanoTime(), startCpu, startRunQueue, startGc, sandbox.getIsolateGcNanos(),
			Thread.currentThread().threadId(), schedstat, new AtomicLong(), new AtomicLong());
		execution.watchdog().set(PolyglotSandbox.scheduleDeadline(() -> onDeadline(execution, running), turnWallClockLimitMs));
		return execution;
	}

	/**
	 * Echeance d'une execution, sur le thread du timer. Le temps que son thread a passe immobile pendant le GC de
	 * l'isolate (cf {@link #gcWaitNanos}) n'est pas le sien : l'echeance est repoussee d'autant, de
	 * {@link #GC_DEADLINE_EXTENSION_SHARE} fois la limite du tour au plus, et remesuree a la nouvelle echeance. Sinon
	 * le watchdog interrompt le tour.
	 */
	private void onDeadline(Execution execution, Context running) {
		if (execution.settled().get()) {
			return;
		}
		long extended = execution.extendedNanos().get();
		long cap = (long) (turnWallClockLimitMs * 1_000_000L * GC_DEADLINE_EXTENSION_SHARE);
		long extension = Math.min(gcWaitNanos(execution, blockedNanos(execution)), cap) - extended;
		if (extension >= MIN_DEADLINE_EXTENSION_NANOS) {
			execution.extendedNanos().set(extended + extension);
			execution.watchdog().set(PolyglotSandbox.scheduleDeadline(() -> onDeadline(execution, running), (extension + 999_999) / 1_000_000));
		} else if (execution.settled().compareAndSet(false, true)) {
			execution.firedNanos().set(System.nanoTime());
			PolyglotSandbox.interruptAsync(running);
		}
	}

	/**
	 * Report d'echeance pour le GC attendu, au plus, en part de la limite du tour : sous forte pression du GC de
	 * l'isolate, un report d'une limite entiere allongeait beaucoup les combats. Au-dela, le GC attendu coupe le tour
	 * comme un depassement de l'IA.
	 */
	private static final double GC_DEADLINE_EXTENSION_SHARE = 0.5;

	/** Report d'echeance en dessous duquel le watchdog n'attend plus : le GC n'a presque rien pris depuis le dernier. */
	private static final long MIN_DEADLINE_EXTENSION_NANOS = 1_000_000L;

	/** Isolate ou tourne cette IA (cf PolyglotSandbox.isolateOf). */
	private String isolate() {
		return sandbox.isolateOf(languageId);
	}

	/**
	 * Temps que le thread de l'execution a passe immobile pendant le GC de l'isolate depuis son debut, en ns : le
	 * temps de GC de l'isolate, au plus {@code blocked} (son temps bloque, cf {@link #blockedNanos}, ou son temps mur). Le GC de l'isolate
	 * arrete tous ses threads ; celui qui le declenche le fait sur son temps CPU, qui reste compte. 0 sans mesure.
	 */
	private long gcWaitNanos(Execution execution, long blocked) {
		long gc = execution.startGcNanos() < 0 ? -1L : PolyglotSandbox.isolateGcNanos(isolate());
		return gc < 0 ? 0 : Math.max(0, Math.min(gc - execution.startGcNanos(), blocked));
	}

	/**
	 * Temps bloque de l'execution depuis son debut, en ns : temps mur moins temps CPU de son thread et moins son
	 * attente d'un CPU libre. Lisible du thread du watchdog. -1 sans mesure du temps CPU.
	 */
	private static long blockedNanos(Execution execution) {
		if (execution.startCpuNanos() < 0) {
			return -1L;
		}
		long blocked = System.nanoTime() - execution.startNanos() - (THREAD_MX.getThreadCpuTime(execution.threadId()) - execution.startCpuNanos());
		long nowRunQueue = runQueueNanos(execution.schedstat());
		if (nowRunQueue >= 0 && execution.startRunQueueNanos() >= 0) {
			blocked -= nowRunQueue - execution.startRunQueueNanos();
		}
		return blocked;
	}

	/**
	 * Fin d'une execution, dans son finally : resout la course avec le watchdog (cf {@link #runIA}) puis
	 * compte le temps bloque. Une IA qui a epuise son budget d'attente est neutralisee.
	 */
	private void settle(Execution execution, long ops) throws LeekRunException {
		sandbox.countIsolateGc(execution.countedGcNanos(), gcWaitNanos(execution, System.nanoTime() - execution.startNanos()));

		// Temps CPU du thread de combat pendant l'execution ; sans mesure fiable, rien n'est compte.
		long nowCpu = execution.startCpuNanos() < 0 ? -1L : THREAD_MX.getCurrentThreadCpuTime();
		long cpu = nowCpu < 0 ? -1L : nowCpu - execution.startCpuNanos();
		boolean idleExhausted = cpu >= 0 && chargeIdleTime(execution, cpu);
		long unexplained = unexplainedTime(cpu, ops);
		boolean nativeExhausted = chargeUnexplainedTime(unexplained);
		if (!winRace(execution.settled(), execution.watchdog().get())) {
			throw onWallClockTimeout(execution, unexplained);
		}
		if (idleExhausted || nativeExhausted) {
			closeContext();
			throw new LeekRunException(Error.TOO_MUCH_OPERATIONS);
		}
	}

	/**
	 * Resout la course tour/watchdog en fin d'execution (tour, hook ou callback, cf {@link #settle}). Renvoie
	 * true si LE TOUR gagne (l'echeance n'a pas encore expire) : on annule alors le watchdog (il ne
	 * declenchera rien). Renvoie false si le WATCHDOG a deja gagne (echeance expiree, interruption en
	 * cours) -&gt; l'appelant doit traiter un depassement.
	 */
	private static boolean winRace(AtomicBoolean settled, ScheduledFuture<?> watchdog) {
		if (settled.compareAndSet(false, true)) {
			watchdog.cancel(false);
			return true;
		}
		return false;
	}

	/**
	 * Tour coupe par le watchdog wall-clock. On ferme le contexte (repart neuf au prochain tour) et,
	 * apres trop de depassements sur le combat, on neutralise l'IA pour borner le cout total ; des le 1er
	 * si le tour a brule l'echeance en natif (NATIVE_OVERSHOOT_MS, WATCHDOG_UNEXPLAINED_NANOS).
	 */
	private LeekRunException onWallClockTimeout(Execution execution, long unexplained) {
		// Avant la fermeture du contexte, qui prend son temps : seul compte le retard du tour sur le tir.
		long overshootMs = (System.nanoTime() - execution.firedNanos().get()) / 1_000_000;
		closeContext();
		if (overshootMs > NATIVE_OVERSHOOT_MS) {
			disable("apres un tour fini " + overshootMs + " ms apres l'interruption : travail natif qu'elle ne coupe pas");
		}
		if (unexplained >= WATCHDOG_UNEXPLAINED_NANOS) {
			disable("apres un tour coupe par le watchdog avec " + unexplained / 1_000_000 + " ms de calcul natif que ses operations ne payent pas");
		}
		// Python seul : GraalPy retient de la memoire dans l'isolate partage a chaque contexte, a
		// proportion du code execute, jusqu'au redemarrage du processus ; GraalJS non.
		if (isPython()) {
			PolyglotSandbox.recordWallClockTimeout(isolate(), farmerId());
		}
		if (++wallClockTimeouts >= MAX_WALL_CLOCK_TIMEOUTS) {
			disable("apres " + wallClockTimeouts + " depassements wall-clock (" + turnWallClockLimitMs
				+ " ms/tour) : probable travail natif non borne par les operations");
		}
		return new LeekRunException(Error.TOO_MUCH_OPERATIONS);
	}

	/**
	 * Execute une fonction guest (callback de summon, cf {@link com.leekwars.generator.fight.entity.BulbAI})
	 * avec LES MEMES gardes par-tour que {@link #runIA} : reset du compteur d'operations + des limites du
	 * contexte, backstop wall-clock, et mapping des exceptions guest en {@link LeekRunException}
	 * (closeContext defensif). Le bulbe ne passe PAS par runIA ; sans ces gardes, le callback contournerait
	 * son budget (les limites du contexte sont cumulatives : il epuiserait un tour ULTERIEUR de
	 * l'invocateur) et le backstop wall-clock (un travail natif lourd bloquerait le worker). Appelee par le
	 * wrapper de {@link TypeMarshaller#wrapGuestFunction} via {@code mAIFunction.run(mOwnerAI, ...)} : a ce
	 * moment {@code mEntity} pointe deja sur le bulbe (BulbAI.runIA), donc {@code getEntity()} (et {@code me}
	 * une fois rendu dynamique) renvoie le bulbe.
	 *
	 * @param fn         la fonction guest a rejouer (liee au contexte de l'invocateur).
	 * @param guestArgs  arguments deja marshalles Java -&gt; guest (null/vide pour le callback de summon).
	 * @param generation {@link #contextGeneration} au moment ou {@code fn} a ete capturee.
	 * @return la valeur de retour marshallee guest -&gt; Java, ou {@code null} si l'IA est neutralisee, le
	 *         contexte ferme, ou le callback n'est plus executable (degradation gracieuse : le bulbe cesse
	 *         d'agir, le combat continue).
	 */
	Object runGuestCallback(Value fn, Object[] guestArgs, int generation) throws LeekRunException {
		if (disabled || context == null || fn == null || isUnusableCallback(fn, generation)) {
			return null;
		}
		markTurnStart();

		final Execution execution = armWatchdog();
		try {
			// Setup DANS le try, comme runIA : lui aussi peut echouer sur une limite atteinte, et une
			// annulation qui s'echapperait d'ici planterait le combat au lieu d'etre une erreur joueur.
			beginCounterTurn();
			// Contexte reutilise entre tours (limites cumulatives) : on remet le budget a zero pour le
			// tour du bulbe, exactement comme runIA pour un tour normal.
			context.resetLimits();
			// HostAccess.NONE ne gene PAS un appel host -> guest d'une Value executable (il ne gate que
			// l'acces du guest aux objets hote) ; cf entry.execute() de runIA, meme contexte.
			Value value = (guestArgs == null || guestArgs.length == 0) ? fn.execute() : fn.execute(guestArgs);
			throwIfOpsExhausted();
			return TypeMarshaller.toJava(value, this);
		} catch (PolyglotException e) {
			throw mapException(e);
		} catch (RuntimeException e) {
			LeekRunException unwrapped = unwrapLeekRunException(e);
			throw unwrapped != null ? unwrapped : new LeekRunException(Error.AI_INTERRUPTED, new String[] { String.valueOf(e.getMessage()) });
		} catch (Throwable t) {
			// Cf runIA : cap RAM depasse remonte hors taxonomie -> erreur joueur, pas erreur moteur.
			if (!PolyglotSandbox.isMemoryExhaustion(t)) {
				throw t;
			}
			throw outOfMemory(t);
		} finally {
			settle(execution, safeOperations());
		}
	}

	/**
	 * Vrai si ce callback ne peut plus etre rejoue : Value PERIMEE, ou simplement pas executable.
	 *
	 * <p>Perimee : la Value est liee AU CONTEXTE qui l'a produite, or le callback d'un bulbe SURVIT a ce
	 * contexte — l'invocateur en reconstruit un neuf apres toute fermeture (limite d'ops atteinte,
	 * depassement wall-clock, cap RAM sature, cf {@link #closeContext}). L'executer viserait alors un
	 * contexte MORT pendant que les gardes du tour (resetLimits, watchdog) visent le neuf. Deux
	 * detecteurs pour ce meme fait : la GENERATION date la Value (toute fermeture par closeContext
	 * l'incremente), et l'interrogation gardee rattrape les contextes fermes sans elle (fin de combat par
	 * {@link PolyglotSandbox#close()}, Value d'origine externe) : sur une Value morte {@code canExecute()}
	 * LEVE ({@link PolyglotException} "Context execution was cancelled" si le contexte a ete annule par
	 * une limite, {@link IllegalStateException} s'il est ferme), ce qu'on traite comme la reponse "plus
	 * executable" qu'elle signifie. Sans cela l'exception traversait BulbAI, ressortait en erreur INCONNUE
	 * cote EntityAI et produisait un rapport d'erreur SERVEUR pour une situation normale du cote joueur.
	 */
	private boolean isUnusableCallback(Value fn, int generation) {
		if (generation != contextGeneration) {
			return true;
		}
		try {
			return !fn.canExecute();
		} catch (PolyglotException | IllegalStateException stale) {
			return true;
		}
	}

	/** Date des Value guest capturees sur le contexte courant, cf {@link #runGuestCallback}. */
	int contextGeneration() {
		return contextGeneration;
	}

	/** Regle le budget de temps CPU inexplique du combat (defaut {@value #DEFAULT_UNEXPLAINED_FIGHT_BUDGET_NANOS} ns). */
	public void setUnexplainedFightBudgetNanos(long nanos) {
		this.unexplainedFightBudgetNanos = nanos;
	}

	/**
	 * Faux : pas de cellule des operations hote, la traversee seule (tests : memes comptes par les deux
	 * chemins). Avant le premier tour : lu a la construction du contexte.
	 */
	public void setHostCellEnabled(boolean enabled) {
		this.hostCellEnabled = enabled;
	}

	/** Adresse de la cellule des operations hote branchee, 0 sans (tests). */
	public long hostCellAddress() {
		return hostCell == null ? 0 : hostCell.address();
	}

	/** Regle le backstop wall-clock par tour (defaut {@value #DEFAULT_TURN_WALL_CLOCK_LIMIT_MS} ms). */
	public void setTurnWallClockLimitMs(long ms) {
		this.turnWallClockLimitMs = ms;
		this.opsBudgetNanos = (long) (ms * 1_000_000L * OPS_TIME_BUDGET_FRACTION);
	}

	/**
	 * Compteur d'operations expose au guest, augmente d'un terme SYNTHETIQUE base sur le temps ecoule
	 * dans le tour.
	 *
	 * <p>En LeekScript natif, chaque statement incremente le compteur : une IA de recherche (alpha-beta,
	 * etc.) borne son exploration avec {@code getOperations() > seuil}. Sous le runtime polyglot, le
	 * calcul pur guest (boucles JS/Python) n'incremente PAS {@code mOperations} (seul le travail hote des
	 * fonctions de combat appelle {@code ops()}). Sans correctif, la garde de l'IA ne se declenche jamais,
	 * l'exploration sature les 5 s du backstop wall-clock et l'IA finit neutralisee sans avoir agi.
	 *
	 * <p>On surface donc un budget proportionnel au TEMPS : il atteint {@link #getMaxOperations()} a
	 * {@link #OPS_TIME_BUDGET_FRACTION} du budget wall-clock du tour. La garde de l'IA se declenche ainsi
	 * naturellement, bien avant le backstop dur, et l'IA rend sa meilleure action. L'enforcement reel du
	 * budget (jet de {@code TOO_MUCH_OPERATIONS} dans {@code ops()}) reste base sur {@code mOperations}
	 * brut : ce terme synthetique ne sert qu'a la LECTURE par le guest.
	 *
	 * <p>NB determinisme : comme le backstop wall-clock, ce terme depend de la charge machine ; une IO de
	 * recherche polyglot n'est donc pas bit-reproductible entre machines. Acceptable pour faire tourner /
	 * terminer des combats ; a affiner (compteur de statements guest) pour des combats classes.
	 */
	/**
	 * Debut de tour du compteur : compte a zero, budget, facteur et ops hote (cf StatementCounter).
	 * Si le contexte est mort (annule/ferme), on abandonne le compteur pour ce contexte : repli sur le
	 * terme temps CPU (ensureContext refetchera un binding neuf avec le prochain contexte).
	 */
	private void beginCounterTurn() {
		if (statementCounter == null) {
			return;
		}
		if (hostCell != null) {
			writeHostCell();
		}
		try {
			statementCounter.execute("turn", getMaxOperations(), opsFactor, super.getOperations());
		} catch (Exception e) {
			statementCounter = null;
		}
	}

	/**
	 * Confie le compteur d'operations a GraalJS (Graal.lwSetOperations, image combined-23) : ses copies
	 * natives (spread, restes, Map/Set construits d'un iterable, Object.keys/values/entries/assign...) y
	 * ajoutent leurs elements. La fonction est retiree du global dans tous les cas, avant le code du
	 * joueur.
	 */
	private void connectJsOperations() {
		// Echelle : l'instrument multiplie son compte par opsFactor ; une copie doit couter comme un builtin
		boolean connected = evalPrelude("operations-handover", JS_OPERATIONS_HANDOVER).execute(statementCounter, builtinOpsFactor / opsFactor).asBoolean();
		if (!connected && statementCounter != null && JS_COPIES_UNBILLED_LOGGED.compareAndSet(false, true)) {
			Log.w("PolyglotEntityAI", "Image isolate sans Graal.lwSetOperations : copies natives JS non facturees");
		}
	}

	private static final String JS_OPERATIONS_HANDOVER =
		"(function(c,k){var g=globalThis.Graal,f=g&&g.lwSetOperations;if(typeof f!=='function')return false;"
		+ "delete g.lwSetOperations;return f(c,k);})";

	/**
	 * Confie a GraalPy le compteur de l'instrument (combined-11) : il y ajoute les elements que ses
	 * builtins parcourent ou trient en Java, et leve l'erreur de la limite au-dela. La fonction est
	 * retiree du module : avec elle, le joueur debrancherait son compteur. Sans elle (image anterieure),
	 * le natif n'est pas compte.
	 */
	private void handOperationsToPython() {
		weakrefCallbacks = null;
		try {
			weakrefCallbacks = connectPythonOperations(context, statementCounter);
		} catch (IllegalStateException refused) {
			// Image et generateur desaccordes : une seule erreur serveur, l'IA ne rejoue plus
			disable(": " + refused.getMessage());
			throw refused;
		}
	}

	/**
	 * Confie le compteur d'operations a GraalPy et retire du module les fonctions de l'hote (le joueur
	 * debrancherait son compteur). Depuis combined-19, le code Python n'est compte que par GraalPy, dans ce
	 * compteur (l'instrument ne le voit plus) : refuse, il leve, l'IA tournerait sans limite. Rend le lanceur des
	 * rappels de weakref, ou null (image anterieure : les rappels partent au passage du GC, comptes dans le tour).
	 */
	static Value connectPythonOperations(Context context, Value counter) {
		Value taken = context.eval(preludeSource("python", "operations-handover", PY_OPERATIONS_HANDOVER));
		Value connect = taken.getArrayElement(0);
		if (!connect.canExecute() || !connect.execute(counter).asBoolean()) {
			throw new IllegalStateException("GraalPy refuse le compteur d'operations");
		}
		Value callbacks = taken.getArrayElement(1);
		return callbacks.canExecute() ? callbacks : null;
	}

	private static final String PY_OPERATIONS_HANDOVER =
		"def _lw_take(g, n):\n"
		+ "    f = getattr(g, n, None)\n"
		+ "    if f is not None:\n"
		+ "        delattr(g, n)\n"
		+ "    return f\n"
		+ "(lambda g: (_lw_take(g, 'lw_set_operations'), _lw_take(g, 'lw_run_weakref_callbacks'), globals().pop('_lw_take')))(__import__('__graalpython__'))\n";

	/** Operations comptees au plus pour les rappels de weakref d'une fin de tour (cf runWeakrefCallbacks). */
	static final long WEAKREF_CALLBACK_OPS = 5000;

	/**
	 * Fin de tour Python : lance les rappels de weakref dus pendant le tour. Le GC les declenche a un moment
	 * qui ne depend pas de l'IA : comptes dans le tour, ils le rendaient non reproductible. Ils ne sont pas
	 * comptes au joueur (le total du tour est deja fige), sous un budget a part de WEAKREF_CALLBACK_OPS
	 * operations, natifs compris (cf chargeAfterTurn) : au-dela, les rappels restants attendent la fin du tour
	 * suivant. L'API du jeu leur est refusee (cf refuseAfterTurn) : appeles en nombre variable, ils n'agissent
	 * pas sur le combat (l'etat Python qu'ils changent reste, lui, celui du joueur). Leur temps reste dans celui
	 * du tour, sous le chien de garde ; rend les operations qu'ils ont faites (cf settle).
	 */
	private long runWeakrefCallbacks(Execution execution) {
		if (weakrefCallbacks == null || statementCounter == null || execution.settled().get()) {
			return 0;
		}
		afterTurn = true;
		afterTurnOps = 0;
		try {
			if (!weakrefCallbacks.execute(false).asBoolean()) {
				return 0; // rien en attente : une seule traversee
			}
			if (hostCell != null) {
				hostCell.write(0); // sinon les ops hote du tour entameraient le budget des rappels ("turn" pose l'autre cas)
			}
			statementCounter.execute("turn", WEAKREF_CALLBACK_OPS, 1.0, 0L);
			try {
				weakrefCallbacks.execute(true);
			} finally {
				flushPendingCharges(); // charges en attente des rappels : sur leur budget, pas reportees au tour suivant
			}
			return statementCounter.execute().asLong() + afterTurnOps;
		} catch (Throwable t) {
			// Budget des rappels epuise, refus de l'API du jeu, contexte annule : le tour est deja fini. Memoire
			// saturee : contexte ferme, le tour suivant en reconstruit un neuf.
			if (PolyglotSandbox.isMemoryExhaustion(t)) {
				outOfMemory(t);
			}
			return WEAKREF_CALLBACK_OPS;
		} finally {
			afterTurn = false;
		}
	}

	/**
	 * Natifs factures par le guest pendant les rappels de fin de tour : sur le budget des rappels, transmis au
	 * compteur comme des ops hote (relues aux points de controle), sans lever cote hote (le compteur leve).
	 */
	private void chargeAfterTurn(long n) {
		afterTurnOps = Math.min(afterTurnOps + n, Integer.MAX_VALUE);
		transmitHostOperations(afterTurnOps);
	}

	// endTurn() ou surrender() a fini le tour : le guest peut attraper l'exception, plus rien ne lui repond
	private boolean turnEnded = false;

	@Override
	public LeekRunException stopTurn() {
		turnEnded = true;
		return super.stopTurn();
	}

	/** Appel de l'API du jeu depuis un rappel de weakref de fin de tour, ou apres endTurn() : refuse (cf runWeakrefCallbacks). */
	void refuseAfterTurn() {
		if (turnEnded) throw new RuntimeException(super.stopTurn());
		if (afterTurn) {
			throw new IllegalStateException("Game functions are not available in a weakref callback");
		}
	}

	/** Limite du compteur depassee, meme si le guest a attrape l'erreur (cf StatementCounter). */
	private boolean counterExhausted() {
		try {
			return statementCounter != null && statementCounter.execute("exceeded").asBoolean();
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * Compte le temps bloque de l'execution qui s'acheve (tour, hook ou callback), cf
	 * {@link #IDLE_TURN_TOLERANCE_NANOS}. Vrai si l'IA vient d'epuiser son budget : elle est alors
	 * neutralisee pour le reste du combat. Sans temps CPU fiable, rien n'est mesure (cf {@link #armWatchdog}).
	 */
	private boolean chargeIdleTime(Execution execution, long cpu) {
		long wall = System.nanoTime() - execution.startNanos();
		long idle = wall - cpu;
		if (idle <= IDLE_TURN_TOLERANCE_NANOS || idle * 2 <= wall) {
			return false;
		}
		// Lu seulement ici, cas rare : retirer la preemption et le GC de l'isolate ne peut que baisser l'attente.
		long blocked = blockedNanos(execution);
		idle = Math.min(idle, blocked - gcWaitNanos(execution, blocked));
		if (idle <= IDLE_TURN_TOLERANCE_NANOS || idle * 2 <= wall) {
			return false;
		}
		idleNanos += idle - IDLE_TURN_TOLERANCE_NANOS;
		if (idleNanos < IDLE_FIGHT_BUDGET_NANOS) {
			return false;
		}
		disable(": " + idleNanos / 1_000_000 + " ms passees a attendre sans calculer (sleep, verrou...)");
		return true;
	}

	/**
	 * Temps cumule du thread courant a attendre un CPU libre (pret mais preempte), en ns, ou -1 hors Linux.
	 * Une rafale de combats sur le worker en ajoute des secondes a un tour qui ne fait que calculer.
	 */
	private static long runQueueNanos(Path schedstat) {
		if (schedstat == null) {
			return -1L;
		}
		try {
			return Long.parseLong(Files.readString(schedstat).split(" ")[1]);
		} catch (Exception e) {
			return -1L;
		}
	}

	/**
	 * Statistiques d'ordonnancement du thread courant, sous un chemin lisible d'un autre thread (le watchdog), ou
	 * null hors Linux. Resolu une fois par thread (un appel systeme).
	 */
	private static final ThreadLocal<Path> THREAD_SCHEDSTAT = ThreadLocal.withInitial(() -> {
		try {
			return SCHEDSTAT.getParent().toRealPath().resolve("schedstat");
		} catch (Exception e) {
			return null;
		}
	});

	/**
	 * Temps CPU de l'execution qui s'acheve que ses operations et ses tolerances ne payent pas, cf
	 * {@link #CPU_NANOS_PER_OP} (0 sans mesure). Une IA lente mais qui calcule en code guest est payee par
	 * ses ops ; une IA qui remplit ses tours d'ops pour masquer du natif reste bornee par son budget d'ops,
	 * comme une IA legitime.
	 */
	private long unexplainedTime(long cpu, long ops) {
		// Sans compteur deterministe, getOperations() derive lui-meme du temps CPU : rien a comparer.
		if (cpu < 0 || statementCounter == null) {
			return 0;
		}
		long paid = Math.max(0, ops) * CPU_NANOS_PER_OP + hostCalls * CPU_NANOS_PER_HOST_CALL;
		return Math.max(0, cpu - paid - UNEXPLAINED_TURN_TOLERANCE_NANOS - loadToleranceNanos);
	}

	/** Cumule le temps inexplique de l'execution sur le combat. Vrai si le budget est epuise : l'IA est neutralisee. */
	private boolean chargeUnexplainedTime(long unexplained) {
		unexplainedNanos += unexplained;
		if (unexplainedNanos < unexplainedFightBudgetNanos) {
			return false;
		}
		disable(": " + unexplainedNanos / 1_000_000 + " ms de calcul natif que ses operations ne payent pas");
		return true;
	}

	private int farmerId() {
		return mEntity != null ? mEntity.getFarmer() : 0;
	}

	/** Neutralise l'IA pour le reste du combat (une seule trace, meme si deux limites tombent ensemble). */
	private void disable(String reason) {
		if (!disabled) {
			disabled = true;
			// Hors Log (coupe dans le worker) : une neutralisation est rare et doit se voir dans les journaux.
			System.out.println("[PolyglotEntityAI] IA polyglot (" + languageId + ") de l'eleveur "
				+ (farmerId()) + " neutralisee " + reason);
		}
	}

	/** Pose les bases (temps mur + temps CPU du thread de combat) du terme d'ops synthetique, en debut de tour. */
	private void markTurnStart() {
		opsExhausted = false;
		turnStartNanos = System.nanoTime();
		turnThreadId = Thread.currentThread().threadId();
		turnStartCpuNanos = CPU_TIME_SUPPORTED ? THREAD_MX.getThreadCpuTime(turnThreadId) : -1L;
	}

	@Override
	public long getOperations() {
		long real = super.getOperations();
		// Terme DETERMINISTE : nombre de statements guest executes ce tour, compte par l'instrument
		// embarque dans l'image isolate custom et lu a travers la frontiere (~3 us). Reproductible
		// (meme code + memes entrees -> meme compte), donc les IA de recherche qui se bornent sur
		// getOperations() sont bit-reproductibles (replays fiables, arene classee).
		if (statementCounter != null) {
			try {
				// Terme guest * facteur de calibration par langage (cf opsFactor) : rend getOperations()
				// comparable a LeekScript pour la fairness arene.
				return real + (long) (statementCounter.execute().asLong() * opsFactor);
			} catch (Exception e) {
				// Contexte annule/ferme en cours de tour : repli temps CPU pour le reste du tour.
				statementCounter = null;
			}
		}
		// Fallback sous isolate : terme proportionnel au TEMPS CPU du thread de combat passe dans ce tour
		// -> plus honnete que le temps mur (exclut pauses GC / ordonnancement). Repli sur le temps mur si
		// le temps CPU est indisponible. NON reproductible (depend de la charge machine).
		if (opsBudgetNanos <= 0) {
			return real;
		}
		long elapsed = -1L;
		// En isolate externe, le guest ne tourne PAS sur ce thread : temps CPU inutilisable (reste
		// proche de 0 pendant que le guest calcule dans son process) -> temps mur directement.
		if (!externalIsolate && CPU_TIME_SUPPORTED && turnStartCpuNanos >= 0) {
			long nowCpu = THREAD_MX.getThreadCpuTime(turnThreadId);
			if (nowCpu >= 0) {
				elapsed = nowCpu - turnStartCpuNanos;
			}
		}
		if (elapsed < 0) { // temps CPU indispo -> repli sur le temps mur
			if (turnStartNanos == 0) {
				return real;
			}
			elapsed = System.nanoTime() - turnStartNanos;
		}
		if (elapsed < 0) {
			elapsed = 0;
		}
		long synthetic = (long) ((double) getMaxOperations() * elapsed / opsBudgetNanos);
		return real + synthetic;
	}

	/**
	 * Operations du tour REPORTEES au moteur (statistiques du combat, ops cumulees de l'entite).
	 *
	 * <p>Le compteur HOTE {@code mOperations} ne compte que le travail hote (fonctions de combat +
	 * facturation des builtins) : pour une IA polyglotte, tout le calcul guest est compte par
	 * l'instrument de statements, terme ajoute par {@link #getOperations()}. Sans cet override, le
	 * rapport affichait quelques milliers d'operations pour un tour ou l'IA lisait 10M sur
	 * {@code System.operations}. On renvoie donc le MEME total que celui vu par l'IA.
	 *
	 * <p>La valeur est figee en fin de tour ({@link #snapshotTurnOperations()}) plutot que relue ici :
	 * le moteur appelle {@code operations()} deux fois apres le tour, et le terme de repli (temps CPU)
	 * continuerait de grimper entre les deux lectures.
	 */
	@Override
	public long operations() {
		return turnOperations;
	}

	/**
	 * Remise a zero par tour du total reporte, en meme temps que le compteur hote (le moteur appelle
	 * {@code resetCounter()} au debut de chaque tour / hook) : un tour ou l'IA ne tourne pas
	 * (neutralisee apres depassements wall-clock) doit reporter 0, pas le total du tour precedent.
	 */
	@Override
	public void resetCounter() {
		super.resetCounter();
		turnOperations = 0;
	}

	/** Fige le total d'operations du tour (guest + hote), lu par le moteur apres le tour, et cumule son temps (cf getUsedRAM). */
	private void snapshotTurnOperations() {
		ownNanos += System.nanoTime() - turnStartNanos;
		turnOperations = safeOperations();
		if (opsExhausted) {
			// Une facturation saturee ajoute jusqu'a Integer.MAX_VALUE d'un coup : le tour a consomme son budget, pas plus.
			turnOperations = Math.min(turnOperations, getMaxOperations());
		}
	}

	/**
	 * L'exception de budget epuise traverse le guest, qui peut l'attraper (try/catch autour d'une
	 * fonction de combat ou d'un builtin facture) et continuer a calculer. On la retient ici pour finir
	 * le tour sur la meme erreur qu'en LeekScript.
	 */
	@Override
	public void ops(int nb) throws LeekRunException {
		try {
			super.ops(nb);
		} catch (LeekRunException e) {
			opsExhausted = true;
			throw e;
		}
	}

	/** Total guest + hote, ou le seul compteur hote si le guest ne repond plus (contexte annule). */
	private long safeOperations() {
		try {
			return getOperations();
		} catch (Exception e) {
			return super.getOperations();
		}
	}

	/** Tour fini apres un budget epuise puis attrape par le guest : l'erreur du tour reste un depassement. */
	private void throwIfOpsExhausted() throws LeekRunException {
		if (!opsExhausted && counterExhausted()) {
			opsExhausted = true; // le total du tour est plafonne au budget, cf snapshotTurnOperations
		}
		if (opsExhausted) {
			throw new LeekRunException(Error.TOO_MUCH_OPERATIONS);
		}
	}

	/**
	 * Cap RAM guest sature : contexte ferme (le tour suivant en reconstruit un neuf), erreur JOUEUR.
	 *
	 * <p>Le message GraalVM est journalise AVANT d'etre traduit : il contient la taille retenue
	 * mesuree ("Current memory at least Y bytes"), seule mesure en prod du retenu reel d'un contexte :
	 * ce chiffre n'existe que sous pression de l'isolate.
	 */
	private LeekRunException outOfMemory(Throwable cause) {
		String message = PolyglotSandbox.memoryExhaustionMessage(cause);
		Log.w("PolyglotEntityAI", "Cap RAM guest sature (" + languageId + ", cap " + guestRamCap / 1_000_000L
				+ " Mo, RAM " + (mEntity != null ? mEntity.getRAM() : -1) + ", tour " + (fight != null ? fight.getTurn() : -1)
				+ ") : " + (message != null ? message : String.valueOf(cause)));
		closeContext();
		// Joueur trop gourmand, ou isolate a bout ? La sonde tranche, et son verdict est
		// lu par le worker pour se recycler : sans elle, un isolate sature ne produit que des erreurs
		// joueur et le processus reste empoisonne jusqu'au prochain seuil RSS.
		PolyglotSandbox.probeIsolateAfterOutOfMemory(isolate(), cause, farmerId());
		return new LeekRunException(Error.OUT_OF_MEMORY);
	}

	private LeekRunException mapException(PolyglotException e) {
		// RAM saturee, sous l'une ou l'autre de ses formes. La confondre avec la limite d'operations
		// affichait "trop d'operations" a un joueur qui avait en fait sature sa RAM : message trompeur,
		// et l'IA repartait au tour suivant pour re-saturer aussitot. OUT_OF_MEMORY dit la verite et
		// EntityAI.handleLeekRunException coupe l'IA pour le combat (parite LeekScript).
		if (PolyglotSandbox.isOutOfMemory(e)) {
			return outOfMemory(e);
		}
		// Limite atteinte : le contexte passe en etat "cancelled", son close() auto relancerait
		// l'exception -> on le ferme defensivement ici (le prochain tour en reconstruira un neuf).
		if (e.isResourceExhausted() || e.isCancelled()) {
			closeContext();
			return new LeekRunException(Error.TOO_MUCH_OPERATIONS);
		}
		// Erreur interne (observe avec GraalPy + statement limit sur le runtime interprete :
		// l'interruption d'une boucle remonte en erreur interne). La boucle est bornee ; on ferme
		// le contexte par securite et on signale une erreur d'IA. On loggue cote serveur pour
		// garder la visibilite sur un eventuel vrai bug GraalVM (sinon masque en erreur joueur).
		if (e.isInternalError()) {
			Log.w("PolyglotEntityAI", "Erreur interne polyglot (" + languageId + "), souvent une limite de ressource sur le runtime interprete: " + e.getMessage());
			closeContext();
			return new LeekRunException(Error.AI_INTERRUPTED, new String[] { String.valueOf(e.getMessage()) });
		}
		// Erreur hote remontee par le bridge (ex: LeekRunException issue d'une fonction de combat).
		if (e.isHostException()) {
			LeekRunException unwrapped = unwrapLeekRunException(e.asHostException());
			if (unwrapped != null) {
				return unwrapped;
			}
		}
		String message = String.valueOf(e.getMessage());
		if (message.equals(WAIT_FORBIDDEN_ERROR)) {
			return new LeekRunException(Error.WAIT_FORBIDDEN);
		}
		if (message.equals(OPERATION_LIMIT_ERROR) || message.equals(StatementCounter.LIMIT_MESSAGE)) {
			opsExhausted = true;
			return new LeekRunException(Error.TOO_MUCH_OPERATIONS);
		}
		// Erreur guest (JS/Python) : erreur utilisateur classique.
		return new LeekRunException(Error.AI_INTERRUPTED, new String[] { message });
	}

	private static LeekRunException unwrapLeekRunException(Throwable t) {
		while (t != null) {
			if (t instanceof LeekRunException) {
				return (LeekRunException) t;
			}
			t = t.getCause();
		}
		return null;
	}

	private void closeContext() {
		chargeFlush = null;
		discardCall = null;
		if (context != null) {
			sandbox.closeAndForget(context, true); // cancelIfExecuting : ferme sans relancer
			context = null;
			contextGeneration++; // toute Value capturee sur ce contexte (callback de bulbe) est desormais perimee
			statementCounter = null; // binding lie au contexte ferme ; refetche par ensureContext
			heapSize = null;
			hostCell = null; // rendue au pool par closeAndForget si la fermeture a abouti
		}
		// Le prochain ensureContext reconstruira un contexte neuf : on re-evaluera le source
		// (entry et le namespace du module pointaient vers l'ancien contexte ferme ; garder ce dernier
		// ferait lire ses exports via getMember sur un contexte mort -> IllegalStateException).
		initialized = false;
		entry = null;
		jsModuleNamespace = null;
		hooks.clear();
	}

	/** A appeler en fin de combat pour liberer le contexte (sinon ferme par PolyglotSandbox.close). */
	public void dispose() {
		closeContext();
	}
}
