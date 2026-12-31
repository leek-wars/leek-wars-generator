package com.leekwars.generator.polyglot;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import org.graalvm.nativebridge.MarshalledException;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.SandboxPolicy;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;

import com.leekwars.generator.Generator;
import com.leekwars.generator.Log;

/**
 * Fabrique de contextes GraalVM verrouilles pour l'execution d'IA en JS/Python.
 *
 * Un {@link Engine} par langage est partage par TOUS les combats de la JVM (statique, cf le champ
 * ENGINES) : il porte l'isolate + le runtime compile (objet lourd), amorti une fois. Chaque entite
 * recoit son propre {@link Context} (scope global isole) construit via {@link #createContext}, jetable
 * en fin de combat.
 *
 * Securite : pas d'acces hote, pas d'IO, pas de threads, pas de natif, pas de process.
 * Le code guest est borne par le compteur d'operations de l'image ({@link StatementCounter}) ; le
 * travail cote hote (fonctions de combat couteuses) par le comptage d'operations LeekScript
 * ({@code ai.ops(...)}), que {@link PolyglotEntityAI} laisse ACTIF.
 *
 * Le sandbox possede les contextes qu'il cree et les ferme tous a {@link #close()},
 * pour ne pas fuiter de {@link Context} si {@link PolyglotEntityAI#dispose()} n'est
 * pas appele.
 */
public class PolyglotSandbox implements AutoCloseable {

	/** Plafond de statements guest de la console ({@link PolyglotConsole}), qui n'a pas d'autre limite d'operations. */
	public static final long DEFAULT_STATEMENT_LIMIT = 20_000_000L;
	/**
	 * Pas de {@code sandbox.MaxStatements} (sandbox des combats) : sa sonde par statement coutait ~11 % du temps
	 * des IA, et le compteur d'operations borne deja tout le code du joueur. Le travail non compte des preludes
	 * l'est comme celui des natifs : cap RAM, temps CPU inexplique, watchdog (cf TestPolyglotDoS).
	 */
	public static final long NO_STATEMENT_LIMIT = 0;

	/**
	 * Limite memoire TOTALE d'un isolate, en octets, sauf reglage propre au langage (Python, JS) ; en JS, elle fixe
	 * toujours la RAM maximale d'une IA (cf CONTEXT_ISOLATE_SHARE) : adresse RESERVEE, committee a la
	 * demande. Une IA n'en retient qu'un quart au plus (cf maxContextHeap), mais la somme
	 * des caps des combats en cours le depasse : il ne se remplit que si plusieurs IA gourmandes jouent
	 * en meme temps sur le worker, et la sonde de saturation recycle alors le worker.
	 *
	 * <p>Configurable par env POLYGLOT_MAX_ISOLATE_MB : l'Engine statique partage vit au
	 * plafond de son isolate (les contextes fermes ne sont recuperes que sous pression), donc ce
	 * plafond doit etre dimensionne par PROCESSUS HOTE : worker, cf son entrypoint.sh (depot serveur) ;
	 * daemon, 512 via son Dockerfile, sinon les isolates le tuent par le cgroup.
	 */
	private static final long MAX_ISOLATE_MEMORY = envMegabytes("POLYGLOT_MAX_ISOLATE_MB", 4000);
	/**
	 * Isolate Python seul (POLYGLOT_PYTHON_MAX_ISOLATE_MB), par defaut le meme que les autres : le
	 * daemon et les harnais qui reduisent POLYGLOT_MAX_ISOLATE_MB le reduisent donc aussi. GraalPy
	 * retient bien plus que GraalJS par contexte, c'est son isolate qui sature aux pics de combats.
	 */
	private static final long MAX_PYTHON_ISOLATE_MEMORY = envMegabytes("POLYGLOT_PYTHON_MAX_ISOLATE_MB", MAX_ISOLATE_MEMORY / 1_000_000L);

	/**
	 * Part de l'isolate qu'une seule IA peut retenir : il est partage par tous les combats du worker,
	 * une IA ne doit pas pouvoir le remplir seule. Sur le worker de prod, borne les poireaux de RAM 16
	 * et plus en JS/TS (1 Go, d'un isolate de 2,5 : cf {@link #maxContextHeap}), de RAM 20 et plus en Python (1,25 Go de 5).
	 */
	private static final int CONTEXT_ISOLATE_SHARE = 4;

	/**
	 * Limite memoire de CHAQUE isolate JS (POLYGLOT_JS_MAX_ISOLATE_MB), par defaut {@link #MAX_ISOLATE_MEMORY}.
	 * A plusieurs isolates JS, elle se regle seule : la RAM d'une IA (cf {@link #maxContextHeap}) n'en depend pas.
	 */
	private static final long MAX_JS_ISOLATE_MEMORY = envMegabytes("POLYGLOT_JS_MAX_ISOLATE_MB", MAX_ISOLATE_MEMORY / 1_000_000L);

	/**
	 * Nombre d'isolates JS entre lesquels les combats se repartissent (POLYGLOT_JS_ISOLATES), 1 par defaut. Le GC
	 * d'un isolate (Serial, un seul thread) arrete tous ses contextes : des IA qui allouent beaucoup, jouees en
	 * parallele dans un seul isolate, passent leur temps a s'attendre et n'avancent pas plus vite a 8 qu'a 2.
	 */
	private static volatile int jsIsolates = Math.max(1, Integer.parseInt(System.getenv().getOrDefault("POLYGLOT_JS_ISOLATES", "1")));

	/** Limite memoire totale d'un isolate de ce langage, en octets. */
	private static long isolateMemory(String languageId) {
		return "python".equals(languageId) ? MAX_PYTHON_ISOLATE_MEMORY : "js".equals(languageId) ? MAX_JS_ISOLATE_MEMORY : MAX_ISOLATE_MEMORY;
	}

	/**
	 * Ce qu'un contexte de ce langage peut retenir au plus, en octets, quelle que soit la RAM de l'entite : la meme
	 * chose a un ou plusieurs isolates JS, sans depasser la moitie du sien.
	 */
	public static long maxContextHeap(String languageId) {
		long share = ("python".equals(languageId) ? MAX_PYTHON_ISOLATE_MEMORY : MAX_ISOLATE_MEMORY) / CONTEXT_ISOLATE_SHARE;
		return Math.min(share, isolateMemory(languageId) / 2);
	}

	/** Lit un budget memoire en Mo depuis l'environnement (recalibrage prod sans rebuild), en OCTETS. */
	public static long envMegabytes(String variable, long defaultMb) {
		return Long.parseLong(System.getenv().getOrDefault(variable, String.valueOf(defaultMb))) * 1_000_000L;
	}

	/** Cap RAM par defaut par contexte (par poireau) si non fourni (probes de validation), en octets. */
	static final long DEFAULT_MAX_HEAP_MEMORY = 100_000_000L;

	/** Fragment stable du message GraalVM de depassement de {@code sandbox.MaxHeapMemory}. */
	private static final String HEAP_LIMIT_MARKER = "heap memory limit";
	/**
	 * Message de l'OutOfMemoryError de l'ISOLATE lui-meme (son heap, {@code engine.MaxIsolateMemory},
	 * est plein apres un GC complet) : ce n'est plus le cap d'un contexte, c'est tout le langage.
	 */
	private static final String ISOLATE_HEAP_MARKER = "Garbage-collected heap size exceeded";
	/**
	 * Nom du type d'erreur GUEST leve par GraalPy quand une allocation Python echoue (cap RAM du
	 * contexte ou memoire de l'isolate epuisee), cf {@link #isGuestOutOfMemoryMessage}.
	 */
	private static final String PYTHON_OOM_TYPE = "MemoryError";
	/** Garde-fou de traversee de la chaine de causes (cf {@link #isMemoryExhaustion}). */
	private static final int MAX_CAUSE_DEPTH = 32;

	/**
	 * Vrai si ce throwable (ou une de ses causes) est un depassement du cap RAM guest
	 * ({@code sandbox.MaxHeapMemory}), quelle que soit sa forme.
	 *
	 * <p>GraalVM remonte ce depassement sous DEUX formes selon l'endroit ou il survient : une
	 * {@code PolyglotException} "resource exhausted" quand il casse un {@code eval} du tour, mais un
	 * {@code PolyglotEngineImpl$CancelExecution} BRUT (classe interne Truffle, non convertie, et qui
	 * n'herite PAS de PolyglotException) quand il casse le setup du contexte. Sans ce test sur le
	 * MESSAGE, la seconde forme traversait tout PolyglotEntityAI, ressortait en
	 * "Erreur importante dans l'IA" cote EntityAI, faisait planter le combat et remontait un rapport
	 * d'erreur SERVEUR pour ce qui est une erreur JOUEUR (constate en prod 2026-07).
	 *
	 * <p>Le heap de l'isolate plein ({@link #isIsolateHeapExhausted}) n'en fait PAS partie : sous sa
	 * forme brute, il doit continuer de remonter au worker, qui se recycle aussitot.
	 */
	public static boolean isMemoryExhaustion(Throwable t) {
		return memoryExhaustionMessage(t) != null;
	}

	/** Vrai si ce throwable (ou une de ses causes) dit que le heap de l'isolate est plein. */
	public static boolean isIsolateHeapExhausted(Throwable t) {
		return causeMessageContaining(t, ISOLATE_HEAP_MARKER) != null;
	}

	/**
	 * Epuisement memoire d'un appel guest, sous l'une de ses formes : cap du contexte, heap de
	 * l'isolate, ou {@code MemoryError} Python leve par GraalPy (cf {@link #isGuestOutOfMemoryMessage},
	 * qu'une PolyglotException ne compte que si elle vient du guest).
	 */
	public static boolean isOutOfMemory(Throwable t) {
		boolean guest = !(t instanceof PolyglotException p) || p.isGuestException();
		return isMemoryExhaustion(t) || isIsolateHeapExhausted(t) || (guest && isGuestOutOfMemoryMessage(t.getMessage()));
	}

	/**
	 * Le message GraalVM de depassement du cap RAM guest porte par ce throwable (ou une de ses
	 * causes), null si ce n'en est pas un. Ce message est la SEULE mesure disponible de ce que le
	 * contexte retient vraiment ("Maximum heap memory limit of X bytes exceeded. Current memory at
	 * least Y bytes.") : GraalVM ne calcule la taille retenue que sous pression de l'isolate, jamais
	 * a la demande, donc on le journalise plutot que de le perdre en le traduisant en erreur joueur.
	 */
	public static String memoryExhaustionMessage(Throwable t) {
		return causeMessageContaining(t, HEAP_LIMIT_MARKER);
	}

	/** Premier message de la chaine de causes qui contient ce fragment, null sinon. */
	private static String causeMessageContaining(Throwable t, String fragment) {
		// Profondeur bornee : une chaine de causes cyclique (un throwable qui se declare sa propre
		// cause, ou un cycle a plusieurs maillons) ferait boucler la traversee a l'infini, dans un
		// chemin de gestion d'erreur ou l'on ne peut se permettre de bloquer le combat.
		Throwable cause = t;
		for (int depth = 0; cause != null && depth < MAX_CAUSE_DEPTH; depth++) {
			String message = cause.getMessage();
			if (message != null && message.contains(fragment)) {
				return message;
			}
			cause = cause.getCause();
		}
		return null;
	}

	/**
	 * Vrai si ce message d'erreur GUEST est un epuisement memoire (Python {@code MemoryError}).
	 *
	 * <p>TROISIEME forme du meme epuisement : quand l'allocation qui echoue est faite par GraalPy
	 * lui-meme, il leve un MemoryError Python ordinaire plutot que de laisser Truffle annuler le
	 * contexte. Elle ne coche donc AUCUN predicat GraalVM (ni resource exhausted, ni cancelled) et
	 * n'a pas le marqueur de {@link #isMemoryExhaustion} : sans ce tri elle tombait dans le
	 * fourre-tout AI_INTERRUPTED, sans fermeture du contexte, et l'IA repartait re-saturer au tour
	 * suivant (prod 2026-07 : 64 rapports en une semaine, tous sur le prelude d'import Python).
	 *
	 * <p>startsWith et non contains : le message d'une erreur guest est {@code "<Type>: <message>"},
	 * on veut le TYPE leve, pas un code joueur qui mentionnerait MemoryError dans son propre message.
	 */
	public static boolean isGuestOutOfMemoryMessage(String message) {
		return message != null && message.startsWith(PYTHON_OOM_TYPE);
	}

	// Limites exigees par SandboxPolicy.ISOLATED, posees GENEREUSEMENT : le vrai backstop reste le
	// watchdog wall-clock de PolyglotEntityAI + le cap RAM par poireau. Regroupees ici (memes knobs
	// que les budgets ci-dessus) plutot que dispersees en litteraux dans le builder.
	private static final String MAX_CPU_TIME = "10m";
	private static final String MAX_CPU_TIME_CHECK_INTERVAL = "10ms";
	private static final String MAX_STACK_FRAMES = "50000";
	private static final String MAX_THREADS = "1";
	private static final String MAX_AST_DEPTH = "5000";
	private static final String MAX_STREAM_SIZE = "1MB";

	/** Borne de securite des essais de {@code build()} (cf buildPastCollectedContextCleanup). */
	private static final int CONTEXT_BUILD_ATTEMPTS = 100;

	/** Borne de securite des references fautives sautees par une vidange (cf drainCollectedContexts). */
	private static final int DRAIN_FAILURES_LIMIT = 100_000;

	/**
	 * {@code Engine$CleanableReference.processReferenceQueue()}, la vidange que {@code build()} fait en fin de
	 * construction : l'appeler directement vide la file sans construire de contexte. Interne a GraalVM, donc null
	 * s'il change de forme (montee de version) : on retombe alors sur la seule reconstruction.
	 */
	private static final MethodHandle PROCESS_REFERENCE_QUEUE = processReferenceQueueHandle();

	private static MethodHandle processReferenceQueueHandle() {
		try {
			Method method = Class.forName("org.graalvm.polyglot.Engine$CleanableReference").getDeclaredMethod("processReferenceQueue");
			method.setAccessible(true);
			return MethodHandles.lookup().unreflect(method);
		} catch (ReflectiveOperationException | RuntimeException e) {
			Log.w("PolyglotSandbox", "Vidange directe des contextes collectes indisponible (" + e + "), reconstruction seule");
			return null;
		}
	}

	/** Plus grand que l'heure courante en nanosecondes (an 2255) : toute heure JS est arrondie a 0. */
	private static final String JS_FROZEN_TIMER_RESOLUTION = "9000000000000000000";
	/** Valeur de {@code sandbox.MaxStatements}, null sans plafond ({@link #NO_STATEMENT_LIMIT}). */
	private final String statementLimitOption;
	/**
	 * Les Engines (= isolates), partages par TOUS les combats de la JVM (statique) : un par langage, ou
	 * plusieurs en JS (cf {@link #jsIsolates}). Cle : le nom de l'isolate, cf {@link #isolateName}.
	 *
	 * <p>HISTORIQUE #OOM worker (2026-07) : un Engine etait cree PAR COMBAT et cense etre rendu a
	 * {@link #close()} via {@code engine.close()}. En pratique la memoire native de l'isolate (~215 Mo
	 * de commit par combat sous charge) n'etait JAMAIS rendue -> le RSS du worker montait
	 * lineairement jusqu'au SIGKILL du cgroup (reproduit par {@code TestPolyglotSandboxLeak}).
	 *
	 * <p>GraalVM concoit l'{@link Engine} comme l'objet LOURD partage (il porte l'isolate + le runtime
	 * compile), les {@link Context} comme les objets JETABLES par unite de travail. On partage donc un
	 * nombre fixe d'Engines pour toute la JVM (warmup amorti une fois, memoire native bornee par
	 * {@code engine.MaxIsolateMemory} au lieu de croitre par combat), et {@link #close()} ne ferme plus
	 * QUE les contextes du combat. L'isolation entre combats tient toujours : chaque poireau a son
	 * propre Context (globals separes) avec son propre cap {@code sandbox.MaxHeapMemory}.
	 */
	private static final Map<String, Engine> ENGINES = new ConcurrentHashMap<>();
	/** Contextes de ce sandbox pas encore fermes, et leur isolate. */
	private final Map<Context, String> contexts = new ConcurrentHashMap<>();
	/** Par isolate : contextes de combat ouverts et pas encore fermes, tous sandboxes confondus. */
	private static final Map<String, Integer> LIVE_CONTEXTS = new ConcurrentHashMap<>();

	/** Contextes de combat ouverts par isolate (« js », « js#2 », « python »), tous combats du processus confondus. */
	public static Map<String, Integer> liveContexts() {
		return new TreeMap<>(LIVE_CONTEXTS);
	}

	/** Par isolate : sandboxes (combats) qui l'utilisent. Sous son propre verrou. */
	private static final Map<String, Integer> ISOLATE_SANDBOXES = new HashMap<>();
	/** Par langage : l'isolate de ce sandbox, choisi a son premier contexte et garde jusqu'a {@link #close()}. */
	private final Map<String, String> isolates = new ConcurrentHashMap<>();

	/** Nombre d'isolates JS des prochains combats, a la place de POLYGLOT_JS_ISOLATES (tests, bancs). */
	public static void setJsIsolates(int count) {
		jsIsolates = Math.max(1, count);
	}

	/**
	 * Nom du {@code index}-ieme isolate d'un langage : le langage pour le premier, puis « js#2 », « js#3 »... Envoye
	 * tel quel a la page admin, qui regroupe par langage sur le « # » : jamais de « : », « , » ni « = ».
	 */
	private static String isolateName(String languageId, int index) {
		return index == 0 ? languageId : languageId + "#" + (index + 1);
	}

	private static String languageOf(String isolate) {
		int separator = isolate.indexOf('#');
		return separator < 0 ? isolate : isolate.substring(0, separator);
	}

	/** Isolate ou tournent les contextes de ce langage dans ce sandbox ; le premier tant qu'il n'en a cree aucun. */
	String isolateOf(String languageId) {
		return isolates.getOrDefault(languageId, languageId);
	}

	/**
	 * Attache ce sandbox a l'isolate de ce langage qui sert le moins de combats, hors isolates satures. A egalite le premier : un worker
	 * peu charge n'en remplit qu'un, ou le code des IA est deja compile. Tous les contextes du combat y vont.
	 */
	private String attachIsolate(String languageId) {
		return isolates.computeIfAbsent(languageId, language -> {
			int count = "js".equals(language) ? jsIsolates : 1;
			synchronized (ISOLATE_SANDBOXES) {
				String best = language;
				for (int i = 1; i < count; i++) {
					String isolate = isolateName(language, i);
					if (SATURATED.contains(isolate)) continue;
					if (SATURATED.contains(best) || ISOLATE_SANDBOXES.getOrDefault(isolate, 0) < ISOLATE_SANDBOXES.getOrDefault(best, 0)) {
						best = isolate;
					}
				}
				ISOLATE_SANDBOXES.merge(best, 1, Integer::sum);
				return best;
			}
		});
	}

	/** GC des isolates pendant les executions des IA de ce sandbox, en ns. Lu et ecrit par le thread du combat. */
	private long isolateGcNanos;

	/**
	 * Compte {@code nanos} de GC depuis le debut d'une execution, ou {@link #getIsolateGcNanos} valait {@code counted}. Une execution
	 * peut en contenir une autre (callback de plante) : son GC, compris dans le sien, ne compte qu'une fois.
	 */
	void countIsolateGc(long counted, long nanos) {
		isolateGcNanos = Math.max(isolateGcNanos, counted + nanos);
	}

	/** GC des isolates pendant les executions des IA de ce sandbox, en ns : il arrete toutes les IA de l'isolate. */
	public long getIsolateGcNanos() {
		return isolateGcNanos;
	}

	private void detachIsolates() {
		synchronized (ISOLATE_SANDBOXES) {
			isolates.values().forEach(isolate -> ISOLATE_SANDBOXES.merge(isolate, -1, Integer::sum));
			isolates.clear();
		}
	}

	/** Cellules des operations hote branchees sur un contexte, rendues au pool une fois ce contexte ferme. */
	private final Map<Context, HostOperationsCell> hostCells = new ConcurrentHashMap<>();

	/** Sandbox des combats : sans plafond de statements ({@link #NO_STATEMENT_LIMIT}). */
	public PolyglotSandbox(String... languages) {
		this(NO_STATEMENT_LIMIT, languages);
	}

	/** @param statementLimit plafond {@code sandbox.MaxStatements} par execution, ou {@link #NO_STATEMENT_LIMIT} */
	public PolyglotSandbox(long statementLimit, String... languages) {
		this.statementLimitOption = statementLimit > 0 ? String.valueOf(statementLimit) : null;
	}

	/** Formate un nombre d'octets en option memoire GraalVM ("&lt;n&gt;MB"). */
	static String memoryOption(long bytes) {
		return Math.max(1L, bytes / 1_000_000L) + "MB";
	}

	/**
	 * Compteur d'operations DETERMINISTE de l'image isolate custom (repo graal-isolate), publie par
	 * l'instrument {@link StatementCounter} dans les polyglot bindings de chaque contexte : un compteur
	 * propre au contexte, l'engine etant partage par les combats paralleles du worker. Renvoie
	 * l'executable (commandes : cf StatementCounter.CounterObject), ou null si l'image ne l'embarque pas
	 * (image officielle) -&gt; {@code getOperations()} retombe sur le terme temps CPU (non deterministe).
	 */
	public static Value statementCounterBinding(Context context) {
		return executableBinding(context, StatementCounter.BINDING_NAME);
	}

	/** Total d'operations du tour en lecture seule, pour le guest (cf StatementCounter.ReaderObject), ou null avant combined-11. */
	public static Value operationsReaderBinding(Context context) {
		return executableBinding(context, StatementCounter.READER_BINDING_NAME);
	}

	/** Memoire retenue par le contexte (cf StatementCounter.HeapSizeObject), ou null avant v25.1.3-combined-6. */
	public static Value heapSizeBinding(Context context) {
		return executableBinding(context, StatementCounter.HEAP_BINDING_NAME);
	}

	private static Value executableBinding(Context context, String name) {
		try {
			Value binding = context.getPolyglotBindings().getMember(name);
			return binding != null && binding.canExecute() ? binding : null;
		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * Isolates dont l'engine n'a pas le compteur d'operations (image officielle, cf engineFor) : rien n'y borne
	 * les boucles du joueur, ses contextes gardent donc sandbox.MaxStatements meme sans plafond demande.
	 */
	private static final Set<String> WITHOUT_COUNTER = ConcurrentHashMap.newKeySet();

	/** Isolates dont l'engine a du basculer en isolate processus externe (cf engineFor). Statique : suit les ENGINES partages. */
	private static final Set<String> EXTERNAL_ISOLATES = ConcurrentHashMap.newKeySet();

	/** Vrai si l'engine de ce langage tourne en isolate processus EXTERNE (mode degrade, cf engineFor). */
	public boolean isExternalIsolate(String languageId) {
		return EXTERNAL_ISOLATES.contains(isolateOf(languageId));
	}

	/**
	 * Le moteur d'un langage ne peut pas etre construit sur ce serveur : image isolate absente ou
	 * plateforme qu'elle ne couvre pas (elle n'existe qu'en linux-amd64). Le message est destine au
	 * joueur (journal du combat) ; la cause, a l'exploitant.
	 */
	public static final class LanguageUnavailableException extends IllegalStateException {
		LanguageUnavailableException(String languageId, RuntimeException cause) {
			super(("js".equals(languageId) ? "JavaScript/TypeScript" : "python".equals(languageId) ? "Python" : languageId)
					+ " AIs are not available on this server: no GraalVM isolate for " + System.getProperty("os.name")
					+ "-" + System.getProperty("os.arch") + " (built for linux-amd64 only, see libs/fetch-isolate.sh)", cause);
		}
	}

	/**
	 * Echec definitif de construction d'un engine : langage indisponible si l'image isolate n'est pas
	 * fournie pour cette plateforme, sinon l'erreur telle quelle (une panne du serveur, a rapporter).
	 */
	private static RuntimeException unavailableOr(String languageId, RuntimeException e) {
		boolean linuxAmd64 = System.getProperty("os.name", "").toLowerCase().startsWith("linux")
				&& "amd64".equals(System.getProperty("os.arch"));
		boolean bundled = PolyglotSandbox.class.getClassLoader().getResource(ISOLATE_RESOURCE_CLASS) != null;
		if (linuxAmd64 && bundled) {
			return e;
		}
		Log.w("PolyglotSandbox", "Moteur " + languageId + " indisponible : " + e);
		var unavailable = new LanguageUnavailableException(languageId, e);
		UNAVAILABLE.put(languageId, unavailable);
		return unavailable;
	}

	/** Langages sans image isolate sur cette plateforme : l'echec est definitif, inutile de reconstruire l'engine. */
	private static final Map<String, LanguageUnavailableException> UNAVAILABLE = new ConcurrentHashMap<>();

	/** Classe d'entree de l'image isolate (libs/js-isolate-resources-linux-amd64.jar). */
	private static final String ISOLATE_RESOURCE_CLASS = "com/oracle/truffle/isolate/resource/js/linux/amd64/PolyglotIsolateResource.class";

	/**
	 * Choisit l'isolate de ce sandbox pour ce langage et construit son moteur, hors du temps du joueur. Leve
	 * {@link LanguageUnavailableException} s'il ne peut pas etre construit ici.
	 */
	public void requireEngine(String languageId) {
		engineFor(attachIsolate(languageId));
	}

	/**
	 * Engine de cet isolate (SandboxPolicy.ISOLATED), cree a la demande et partage.
	 *
	 * <p>Deux replis gracieux (echelle, jamais d'echec du combat pour un probleme d'image) :
	 * <ul>
	 * <li>option {@code lw-statement-counter} inconnue (image isolate officielle SANS notre
	 * instrument, cf repo graal-isolate) -&gt; engine sans compteur deterministe, getOperations()
	 * retombe sur le temps CPU ;</li>
	 * <li>LIMITE GraalVM : UNE seule lib isolate in-process par JVM ("A native library for
	 * engine.SpawnIsolate was already loaded") : un worker qui a deja charge l'isolate js ne peut
	 * plus charger l'isolate python (et inversement) -&gt; bascule de ce langage en isolate
	 * PROCESSUS EXTERNE ({@code engine.IsolateMode=external}) : coexistence retablie, isolation
	 * renforcee, MAIS {@code sandbox.MaxHeapMemory} par contexte n'y est PAS applique (verifie par
	 * TestPolyglotRamLimit) -&gt; la RAM n'est plus bornee que par {@code engine.MaxIsolateMemory}
	 * (par combat-langage) ; le worker reste a l'abri (process a part).</li>
	 * </ul>
	 */
	private static Engine engineFor(String isolate) {
		String lang = languageOf(isolate);
		LanguageUnavailableException unavailable = UNAVAILABLE.get(lang);
		if (unavailable != null) {
			throw unavailable;
		}
		return ENGINES.computeIfAbsent(isolate, name -> {
			// L'image isolate combinee (js+python) embarque l'instrument pour TOUS ses langages ;
			// si une image officielle (sans instrument) est revenue, l'echelle de replis ci-dessous
			// retire simplement l'option.
			boolean withCounter = true;
			boolean external = false;
			while (true) {
				try {
					Engine engine = buildEngine(lang, external, withCounter);
					ENGINE_BUILT_AT.put(name, System.currentTimeMillis());
					return engine;
				} catch (IllegalArgumentException e) {
					if (!withCounter) {
						throw unavailableOr(lang, e);
					}
					WITHOUT_COUNTER.add(name);
					Log.w("PolyglotSandbox", "Instrument " + StatementCounter.ID
							+ " indisponible (image isolate officielle ?) : " + e.getMessage());
					withCounter = false;
				} catch (IllegalStateException e) {
					if (external) {
						throw unavailableOr(lang, e);
					}
					Log.w("PolyglotSandbox", "Isolate in-process indisponible pour " + lang
							+ " (une seule lib isolate par JVM) : bascule en isolate processus externe. "
							+ e.getMessage());
					EXTERNAL_ISOLATES.add(name);
					external = true;
				}
			}
		});
	}

	private static Engine buildEngine(String languageId, boolean externalIsolate, boolean withCounter) {
		Engine.Builder builder = Engine.newBuilder(languageId)
				.sandbox(SandboxPolicy.ISOLATED)
				.option("engine.MaxIsolateMemory", memoryOption(isolateMemory(languageId)))
				.in(InputStream.nullInputStream())
				.out(OutputStream.nullOutputStream())
				.err(OutputStream.nullOutputStream());
		if (externalIsolate) {
			builder.allowExperimentalOptions(true).option("engine.IsolateMode", "external");
		}
		if (withCounter) {
			builder.option(StatementCounter.ID, "true");
		}
		return builder.build();
	}

	/** Racine de la stdlib GraalPy (decouverte une fois, mise en cache). */
	private static volatile Path pythonStdlibRoot;
	/** Echeance (nanoTime) avant laquelle une sonde qui a echoue n'est pas retentee ; null avant tout echec. */
	private static Long pythonStdlibRetryAt;
	/** Delai entre deux sondes apres un echec : un echec passager ne coupe pas le multi-fichiers jusqu'au redemarrage. */
	private static final long PYTHON_STDLIB_RETRY_NANOS = 60_000_000_000L;

	/**
	 * Racine du python-home GraalPy (sa stdlib .py extraite dans ~/.cache), a deleguer en lecture
	 * seule pour que le multi-fichiers Python n'ecrase pas la stdlib. Decouverte par un contexte
	 * Python jetable. null si Python indisponible -&gt; multi-fichiers Python off ;
	 * la sonde est retentee au plus une fois par minute.
	 */
	public static Path pythonStdlibRoot() {
		Path root = pythonStdlibRoot;
		if (root != null) {
			return root;
		}
		synchronized (PolyglotSandbox.class) {
			if (pythonStdlibRoot == null && (pythonStdlibRetryAt == null || System.nanoTime() - pythonStdlibRetryAt >= 0)) {
				try (Context boot = buildPastCollectedContextCleanup(Context.newBuilder("python").allowHostAccess(HostAccess.NONE).allowIO(IOAccess.ALL)::build, "python")) {
					pythonStdlibRoot = Path.of(boot.eval("python", "import sys; sys.prefix").asString()).toAbsolutePath().normalize();
				} catch (Exception e) {
					Log.w("PolyglotSandbox", "Racine de la stdlib Python introuvable, multi-fichiers Python coupe pour l'instant : " + e);
					pythonStdlibRetryAt = System.nanoTime() + PYTHON_STDLIB_RETRY_NANOS;
				}
			}
			return pythonStdlibRoot;
		}
	}

	/** Contexte isole et verrouille, sans systeme de fichiers (IA mono-fichier). */
	public Context createContext(String languageId) {
		return createContext(languageId, null, DEFAULT_MAX_HEAP_MEMORY);
	}

	/**
	 * Construit un contexte ISOLE (mode isolate GraalVM) et verrouille pour le langage donne.
	 *
	 * <p>La RAM RETENUE du guest est bornee PAR CONTEXTE (= par poireau) via
	 * {@code sandbox.MaxHeapMemory} : un poireau qui explose sa RAM est annule sans affecter les autres
	 * du meme combat (l'isolate partage n'est pas empoisonne). Le cap est le RETENU (pas l'alloue), donc
	 * les temporaires ne penalisent pas -> honnete, comme le {@code mRAM} LeekScript. {@code maxHeapBytes}
	 * = budget RAM de l'entite (cf {@link PolyglotEntityAI#ensureContext}).
	 *
	 * <p>Note (determinisme) : l'image isolate custom (JS et Python) embarque l'instrument StatementCounter
	 * (ops deterministes, lues via {@link #statementCounterBinding}, limitees au budget du tour). Sous
	 * ISOLATED, les {@code sandbox.Max*} exiges par la policy sont poses genereusement (le vrai backstop
	 * reste le watchdog wall-clock de PolyglotEntityAI + le cap RAM), et {@code sandbox.MaxStatements}
	 * seulement si ce sandbox a un plafond (la console ; pas les combats, cf {@link #NO_STATEMENT_LIMIT}).
	 *
	 * <p>Si {@code fileSystem} != null, il est monte (multi-fichiers) : les import/require resolvent a
	 * travers lui, en lecture seule et uniquement sur les fichiers du joueur (aucun acces hote).
	 */
	public Context createContext(String languageId, PolyglotFileSystem fileSystem, long maxHeapBytes) {
		String isolate = attachIsolate(languageId);
		Context.Builder builder = contextBuilder(isolate, maxHeapBytes, statementLimitOption);
		if (fileSystem != null) {
			// NB : PAS d'option python.PythonPath ici — elle est TRUSTED-only, la policy ISOLATED
			// la rejette. Le montage /ai est ajoute a sys.path COTE GUEST par le garde de
			// determinisme (PolyglotEntityAI.PY_DETERMINISM_GUARD), en FIN de path pour que la
			// stdlib garde la priorite sur les fichiers du joueur.
			builder.allowIO(IOAccess.newBuilder().fileSystem(fileSystem).build());
			// NB : PAS d'option js.esm-bare-specifier-relative-lookup non plus (TRUSTED-only,
			// rejetee par ISOLATED). Les specificateurs bare ('include.js' sans ./) sont ancres a
			// la racine /ai par le loader ; le repli vers le dossier de l'ENTREE est fait par
			// PolyglotFileSystem.probe (cas reel : ia-ts/test.js important son voisin).
		} else {
			builder.allowIO(IOAccess.NONE);
		}

		Context context = buildPastCollectedContextCleanup(builder::build, languageId);
		LIVE_CONTEXTS.merge(isolate, 1, Integer::sum);
		contexts.put(context, isolate);
		return context;
	}

	/** Contexte verrouille sur l'engine partage de cet isolate, sans IO ni systeme de fichiers (cf {@link #createContext}). */
	private static Context.Builder contextBuilder(String isolate, long maxHeapBytes, String statementLimitOption) {
		String languageId = languageOf(isolate);
		Context.Builder builder = Context.newBuilder(languageId)
				.engine(engineFor(isolate))
				.sandbox(SandboxPolicy.ISOLATED)
				.allowCreateThread(false)
				.allowNativeAccess(false)
				.allowCreateProcess(false)
				.allowHostClassLoading(false)
				// La sortie guest (console.log / print) est jetee : sinon une IA pourrait spammer
				// le stdout/les logs du serveur. (Le logging joueur passera par l'API de combat.)
				// Entree vide : input() ou sys.stdin.read() finissent aussitot (EOF), quel que soit le stdin
				// du processus hote, qui pourrait bloquer.
				.in(InputStream.nullInputStream())
				.out(OutputStream.nullOutputStream())
				.err(OutputStream.nullOutputStream())
				// Fuseau fixe : une date formatee ne depend pas de la machine qui joue le combat
				.timeZone(ZoneOffset.UTC)
				// Cap RAM RETENUE par poireau : le vrai anti-DoS, isole par contexte.
				.option("sandbox.MaxHeapMemory", memoryOption(maxHeapBytes))
				// Limites exigees par la policy ISOLATED (constantes ci-dessus).
				.option("sandbox.MaxCPUTime", MAX_CPU_TIME)
				.option("sandbox.MaxCPUTimeCheckInterval", MAX_CPU_TIME_CHECK_INTERVAL)
				.option("sandbox.MaxStackFrames", MAX_STACK_FRAMES)
				.option("sandbox.MaxThreads", MAX_THREADS)
				.option("sandbox.MaxASTDepth", MAX_AST_DEPTH)
				.option("sandbox.MaxOutputStreamSize", MAX_STREAM_SIZE)
				.option("sandbox.MaxErrorStreamSize", MAX_STREAM_SIZE);
		// Statements guest (non deterministe sous isolate) : limite de la console, ou d'un engine sans compteur
		String statements = statementLimitOption != null || !WITHOUT_COUNTER.contains(isolate) ? statementLimitOption : String.valueOf(DEFAULT_STATEMENT_LIMIT);
		if (statements != null) {
			builder.option("sandbox.MaxStatements", statements);
		}

		// Horloges JS (Date, performance, Intl) arrondies a l'epoque : le moteur les fige toutes
		if ("js".equals(languageId)) builder.option("js.timer-resolution", JS_FROZEN_TIMER_RESOLUTION);
		return builder;
	}

	/**
	 * Temps passe par cet isolate en GC depuis son demarrage, en ns (cf IsolateGcClock), ou -1 s'il
	 * n'est pas connu (image anterieure a combined-16, isolate externe, premiere lecture en cours). Ne leve pas.
	 */
	public static long isolateGcNanos(String isolate) {
		return EXTERNAL_ISOLATES.contains(isolate) ? -1L : IsolateGcClock.gcNanos(isolate);
	}

	/** Contexte sur cet isolate precis, hors de tout combat : horloge du GC (cf IsolateGcClock), sonde de saturation. */
	static Context isolateContext(String isolate, long maxHeapBytes) {
		return buildPastCollectedContextCleanup(contextBuilder(isolate, maxHeapBytes, null).allowIO(IOAccess.NONE)::build, isolate);
	}

	/**
	 * Construit le contexte par {@code build}, en reconstruisant tant que l'echec est le nettoyage GraalVM des
	 * contextes deja collectes par le GC. {@code Context.Builder.build()} vide cette file APRES avoir construit le
	 * contexte (fin de ForeignEngineDispatch.createContext) ; sous isolate, le nettoyage de l'un d'eux echoue
	 * parfois (ForeignContextDispatch.resolveForeignDelegate : le handle du contexte invite est deja libere), sans
	 * rapport avec le contexte demande. Celui-ci est alors perdu, et GraalVM le fermera quand le GC le collectera ;
	 * la reference fautive, elle, est deja sortie de la file. La file est donc videe AVANT chaque construction,
	 * sans rien construire (drainCollectedContexts), pour que l'echec, et le contexte perdu, restent l'exception.
	 *
	 * <p>CONTOURNEMENT d'un bug de GraalVM 25.1.3 (inchange sur leur master en novembre 2026, sans issue connue) :
	 * sa cause n'est pas reproduite. Le NPE, leve dans l'isolate, arrive en MarshalledException (cf isKnownCleanupFailure).
	 */
	public static <T> T buildPastCollectedContextCleanup(Supplier<T> build, String languageId) {
		return buildPastCollectedContextCleanup(build, PolyglotSandbox::drainCollectedContexts, languageId);
	}

	/** Idem, {@code drain} vidant la file et rendant le nombre de references fautives sautees. */
	public static <T> T buildPastCollectedContextCleanup(Supplier<T> build, IntSupplier drain, String languageId) {
		int failures = 0;
		int drained = 0;
		while (true) {
			drained += drain.getAsInt();
			try {
				T built = build.get();
				if (failures + drained > 0) {
					Log.w("PolyglotSandbox", "Nettoyage GraalVM de contextes collectes en echec avant de construire le contexte " + languageId
							+ " : " + drained + " en vidant la file, " + failures + " dans build()");
				}
				return built;
			} catch (RuntimeException e) {
				// Seul le NPE connu est retente : chaque essai abandonne un contexte deja construit.
				if (!isKnownCleanupFailure(e) || ++failures >= CONTEXT_BUILD_ATTEMPTS) throw e;
			}
		}
	}

	/** Faux si la methode interne de GraalVM n'est plus accessible (cf PROCESS_REFERENCE_QUEUE). */
	public static boolean canDrainCollectedContexts() {
		return PROCESS_REFERENCE_QUEUE != null;
	}

	/**
	 * Vide la file des contextes collectes comme le fait {@code build()}, en sautant les references dont le
	 * nettoyage echoue : chacune sort de la file avant d'etre nettoyee, et cet appel ne construit rien, donc un
	 * tel echec ne concerne jamais le contexte du joueur. Le NPE connu est saute en silence, un autre echec du
	 * nettoyage aussi mais signale (table error) ; une exception d'ailleurs remonte. Rend le nombre de
	 * references sautees ; 0 sans rien faire si la vidange directe est indisponible.
	 */
	public static int drainCollectedContexts() {
		if (PROCESS_REFERENCE_QUEUE == null) return 0;
		return drainCollectedContexts(() -> {
			try {
				PROCESS_REFERENCE_QUEUE.invokeExact();
			} catch (RuntimeException | Error e) {
				throw e;
			} catch (Throwable e) {
				throw new IllegalStateException(e);
			}
		});
	}

	/** Idem, {@code processQueue} vidant la file (et levant au premier nettoyage en echec). */
	public static int drainCollectedContexts(Runnable processQueue) {
		int failures = 0;
		boolean unexpectedReported = false; // un signalement par vidange : la file peut en contenir des milliers
		while (failures < DRAIN_FAILURES_LIMIT) {
			try {
				processQueue.run();
				return failures;
			} catch (RuntimeException e) {
				if (!isCollectedContextCleanupFailure(e)) throw e;
				failures++;
				if (!unexpectedReported && !isKnownCleanupFailure(e)) {
					unexpectedReported = true;
					Generator.reportException(e);
				}
			}
		}
		return failures;
	}

	/** L'exception vient du nettoyage des contextes collectes que GraalVM fait en fin de {@code build()}. */
	public static boolean isCollectedContextCleanupFailure(RuntimeException e) {
		for (StackTraceElement frame : e.getStackTrace()) {
			if (frame.getMethodName().equals("processReferenceQueue") && frame.getClassName().startsWith("org.graalvm.polyglot.Engine")) {
				return true;
			}
		}
		return false;
	}

	/** Le NPE connu du nettoyage, local ou leve dans l'isolate (il arrive alors en MarshalledException). */
	private static boolean isKnownCleanupFailure(RuntimeException e) {
		boolean nullPointer = e instanceof NullPointerException
				|| e instanceof MarshalledException m && NullPointerException.class.getName().equals(m.getForeignExceptionClassName());
		return nullPointer && isCollectedContextCleanupFailure(e);
	}

	/**
	 * Ferme un contexte et l'oublie, pour qu'il ne soit pas retenu jusqu'a {@link #close()} : sans ca, une
	 * IA reconstruite a chaque tour (timeout / limite) accumulerait ses contextes morts dans la liste pour
	 * tout le combat. Sa cellule des operations hote revient au pool si la fermeture a abouti (sinon
	 * l'isolate la lit peut-etre encore).
	 */
	public void closeAndForget(Context context, boolean cancelIfExecuting) {
		closeAndRelease(context, contexts.get(context), cancelIfExecuting);
		contexts.remove(context); // apres : une Error de close le laisse a fermer par close()
	}

	private void closeAndRelease(Context context, String isolate, boolean cancelIfExecuting) {
		boolean closed = false;
		try {
			context.close(cancelIfExecuting);
			closed = true;
		} catch (Exception ignore) {
			// best effort
		}
		// Un contexte qui n'a pas pu etre ferme reste compte ouvert : sa memoire l'est encore
		if (closed && isolate != null) LIVE_CONTEXTS.merge(isolate, -1, Integer::sum);
		releaseHostCell(context, closed);
	}

	/** Cellule des operations hote pour ce contexte (cf HostOperationsCell), suivie jusqu'a sa fermeture. */
	HostOperationsCell acquireHostCell(Context context) {
		HostOperationsCell cell = HostOperationsCell.acquire();
		hostCells.put(context, cell);
		return cell;
	}

	/** Oublie la cellule du contexte ; la rend au pool si l'isolate ne la lit plus (contexte ferme, ou branchement refuse). */
	void releaseHostCell(Context context, boolean reusable) {
		HostOperationsCell cell = hostCells.remove(context);
		if (cell != null && reusable) {
			cell.release();
		}
	}

	@Override
	public void close() {
		// On ferme UNIQUEMENT les contextes du combat : leur memoire native (heap guest par poireau)
		// est bien rendue a la fermeture. Les ENGINES (isolates) sont STATIQUES et partages par tous
		// les combats -> jamais fermes ici (les fermer par combat fuitait la memoire native de
		// l'isolate, cf #OOM worker et le champ ENGINES). Ils vivent le temps de la JVM.
		try {
			contexts.forEach((context, isolate) -> closeAndRelease(context, isolate, true)); // cancelIfExecuting : ne relance pas si epuise
			contexts.clear();
		} finally {
			detachIsolates(); // meme si une fermeture leve une Error : la place serait perdue jusqu'au redemarrage
		}
	}

	// ---------- Sonde de saturation de l'isolate ----------
	// Un isolate partage qui n'a plus de memoire fait echouer TOUTES les IA de son langage, au setup,
	// jusqu'au redemarrage du processus. Depuis c2a8a0c ce naufrage est traduit en erreur JOUEUR
	// (OUT_OF_MEMORY, code 103) et ne remonte donc plus au worker, dont le recyclage ne reconnaissait
	// que l'exception brute « Garbage-collected heap size exceeded ». La sonde tranche entre un joueur qui a vraiment
	// sature son cap et un isolate a bout : un contexte NEUF qui ne peut plus allouer 32 Mo, c'est
	// l'isolate. Le worker lit le drapeau dans son timer et se recycle (drain gracieux).

	/** Taille de l'allocation temoin de la sonde, en octets : petite pour ne jamais gener un isolate sain. */
	private static final int PROBE_BYTES = 32 << 20;
	/** Une sonde au plus par cet intervalle (par isolate) : un combat de 8 poireaux annules n'en fait qu'une. */
	private static final long PROBE_INTERVAL_MS = 30_000;
	private static final Map<String, Long> LAST_PROBE = new ConcurrentHashMap<>();
	private static final Set<String> SATURATED = ConcurrentHashMap.newKeySet();
	/** Fermiers DISTINCTS dont une IA a vu le heap de l'isolate plein, a partir desquels c'est constate. */
	private static final int ISOLATE_HEAP_FARMERS = 2;
	/** Fermiers DISTINCTS dont une IA a ete coupee par le chien de garde, a partir desquels c'est constate. */
	private static final int WALL_CLOCK_FARMERS = 5;
	/**
	 * Age de l'engine en dessous duquel les coupures ne valent pas constat : l'isolate met plus longtemps
	 * a se remplir (38 min au plus vite en prod), et des tours coupes expres depuis plusieurs comptes ne
	 * recyclent ainsi le worker qu'une fois par periode au plus.
	 */
	private static final long WALL_CLOCK_MIN_ENGINE_AGE_MS = 20 * 60_000;
	/** Par isolate : date de construction de son engine (cf {@link #engineFor}). */
	private static final Map<String, Long> ENGINE_BUILT_AT = new ConcurrentHashMap<>();
	/** Fenetre des constats par fermiers. */
	private static final long SIGHTING_WINDOW_MS = 10 * 60_000;
	/** Par isolate : fermier -&gt; dernier « heap de l'isolate plein » vu pour une de ses IA. */
	private static final Map<String, Map<Integer, Long>> ISOLATE_HEAP_FARMER_SIGHTINGS = new ConcurrentHashMap<>();
	/** Par isolate : fermier -&gt; derniere coupure d'une de ses IA par le chien de garde. */
	private static final Map<String, Map<Integer, Long>> WALL_CLOCK_FARMER_SIGHTINGS = new ConcurrentHashMap<>();

	/** Vrai si une sonde a constate qu'un isolate ne peut plus servir de contexte neuf. Jamais remis a faux : seul le redemarrage repare. */
	public static boolean isIsolateSaturated() {
		return !SATURATED.isEmpty();
	}

	/** Les isolates constates satures (pour le journal du worker). */
	public static Set<String> saturatedLanguages() {
		return Set.copyOf(SATURATED);
	}

	/**
	 * A appeler quand une IA de cet isolate vient d'etre annulee pour saturation memoire : sonde l'isolate
	 * (au plus une fois par {@value #PROBE_INTERVAL_MS} ms) et memorise le verdict. Renvoie vrai si
	 * l'isolate est sature. Ne leve jamais.
	 *
	 * <p>La sonde seule ne suffit pas : sous pression, un contexte neuf obtient encore ses 32 Mo
	 * alors que les IA plus gourmandes levent des MemoryError, et elle a conclu « sain » pendant une
	 * heure de panne. Le heap de l'isolate plein ({@code cause}) pour les IA de
	 * {@value #ISOLATE_HEAP_FARMERS} fermiers differents en {@value #SIGHTING_WINDOW_MS} ms vaut
	 * donc constat. Un seul fermier ne suffit pas : son IA trop gourmande perd son contexte et c'est la
	 * sonde qui juge. Il peut encore, en saturant l'isolate partage, faire echouer l'IA d'un autre
	 * fermier et declencher le constat : le rapport nomme donc les fermiers.
	 *
	 * @param farmer fermier proprietaire de l'IA, &lt;= 0 si inconnu (pas compte)
	 */
	public static boolean probeIsolateAfterOutOfMemory(String isolate, Throwable cause, int farmer) {
		if (SATURATED.contains(isolate)) {
			return true;
		}
		String isolateHeap = farmer > 0 ? causeMessageContaining(cause, ISOLATE_HEAP_MARKER) : null;
		if (isolateHeap != null) {
			Set<Integer> farmers = recordSighting(ISOLATE_HEAP_FARMER_SIGHTINGS, isolate, farmer);
			if (farmers.size() >= ISOLATE_HEAP_FARMERS) {
				markSaturated(isolate, "heap de l'isolate plein pour les fermiers " + farmers + " en "
						+ SIGHTING_WINDOW_MS / 60_000 + " min (" + isolateHeap + ")");
				return true;
			}
		}
		long now = System.currentTimeMillis();
		Long last = LAST_PROBE.get(isolate);
		if (last != null && now - last < PROBE_INTERVAL_MS) {
			return false;
		}
		LAST_PROBE.put(isolate, now);
		if (isIsolateHeapExhausted(cause)) RetainedSources.release(languageOf(isolate));
		boolean saturated = !probeIsolate(isolate);
		if (saturated) {
			markSaturated(isolate, "un contexte neuf ne peut plus allouer " + (PROBE_BYTES >> 20) + " Mo");
		} else {
			Log.w("PolyglotSandbox", "Sonde isolate " + isolate + " : sain (le depassement etait bien celui du joueur)");
		}
		return saturated;
	}

	/**
	 * A appeler quand le chien de garde wall-clock vient de couper un tour d'une IA de cet isolate : les
	 * IA de {@value #WALL_CLOCK_FARMERS} fermiers differents coupees en {@value #SIGHTING_WINDOW_MS} ms
	 * valent constat de saturation. Renvoie vrai si l'isolate est sature. Ne leve jamais.
	 *
	 * <p>Avant ses MemoryError, un isolate qui se remplit passe par une longue phase ou chaque allocation
	 * declenche un GC complet : le chien de garde coupe les tours de tous les joueurs du langage a la
	 * fois. Et une IA qui attrape ses MemoryError ne produit que ces coupures. En prod, au plus 3
	 * fermiers Python coupes en 10 min hors panne, 5 a 8 a chaque panne.
	 *
	 * @param farmer fermier proprietaire de l'IA, &lt;= 0 si inconnu (pas compte)
	 */
	public static boolean recordWallClockTimeout(String isolate, int farmer) {
		if (SATURATED.contains(isolate)) {
			return true;
		}
		if (farmer <= 0) {
			return false;
		}
		Set<Integer> farmers = recordSighting(WALL_CLOCK_FARMER_SIGHTINGS, isolate, farmer);
		if (farmers.size() < WALL_CLOCK_FARMERS) {
			return false;
		}
		if (System.currentTimeMillis() - ENGINE_BUILT_AT.getOrDefault(isolate, 0L) < WALL_CLOCK_MIN_ENGINE_AGE_MS) {
			return false;
		}
		markSaturated(isolate, "tours coupes par le chien de garde pour les fermiers " + farmers + " en "
				+ SIGHTING_WINDOW_MS / 60_000 + " min");
		return true;
	}

	/** Note ce fermier dans ces constats et renvoie les fermiers distincts vus dans la fenetre. */
	private static Set<Integer> recordSighting(Map<String, Map<Integer, Long>> sightingsByIsolate, String isolate, int farmer) {
		long now = System.currentTimeMillis();
		Map<Integer, Long> sightings = sightingsByIsolate.computeIfAbsent(isolate, l -> new ConcurrentHashMap<>());
		sightings.put(farmer, now);
		sightings.values().removeIf(seen -> now - seen > SIGHTING_WINDOW_MS);
		return sightings.keySet();
	}

	private static void markSaturated(String isolate, String evidence) {
		if (SATURATED.add(isolate)) {
			String message = "Isolate " + isolate + " SATURE : " + evidence + ". Toutes les IA de cet isolate"
					+ " echoueront jusqu'au redemarrage du processus.";
			Log.e("PolyglotSandbox", message);
			// Etat du processus, pas une erreur joueur : signale une fois en erreur serveur, sinon
			// la panne ne se voit que dans les journaux (les joueurs n'ont qu'un OUT_OF_MEMORY).
			// reportException ne leve pas : la sonde non plus.
			Generator.reportException(new IllegalStateException(message));
		}
	}

	/** Vrai si un contexte NEUF de cet isolate peut allouer {@link #PROBE_BYTES} : l'isolate est sain. */
	static boolean probeIsolate(String isolate) {
		String languageId = languageOf(isolate);
		String allocation = "python".equals(languageId)
				? "_lw_probe = bytearray(" + PROBE_BYTES + ")\nlen(_lw_probe)"
				: "var _lw_probe = new Uint8Array(" + PROBE_BYTES + "); _lw_probe.length;";
		Context context = null;
		try {
			context = isolateContext(isolate, 4L * PROBE_BYTES);
			return context.eval(languageId, allocation).asLong() == PROBE_BYTES;
		} catch (Throwable t) {
			// Toute forme d'epuisement (MemoryError guest, cap, isolate mort) = sature. Une erreur
			// d'une autre nature est journalisee mais ne declenche pas de recyclage.
			if (isOutOfMemory(t)) {
				return false;
			}
			Log.w("PolyglotSandbox", "Sonde isolate " + isolate + " en erreur inattendue : " + t);
			return true;
		} finally {
			if (context != null) {
				try {
					context.close(true);
				} catch (Exception ignore) {
					// best effort : ne change pas le verdict
				}
			}
		}
	}

	// ---------- Watchdog wall-clock (anti-DoS) ----------
	// Les operations bornent les boucles pures guest, mais PAS le travail natif fait en un seul
	// statement (ex: 'x'*10**9, un gros bignum) : ce backstop wall-clock annule un tour qui depasse
	// une echeance. Infra statique partagee par tous les combats de la JVM : un timer (1 thread daemon)
	// arme/desarme les echeances ; quand une echeance expire, l'interruption (potentiellement bloquante)
	// est faite sur un pool separe pour ne jamais saturer le timer.

	/** Delai laisse a une interruption douce avant d'escalader vers une annulation dure (close). */
	static final long INTERRUPT_GRACE_MS = 2_000;

	private static volatile ScheduledThreadPoolExecutor watchdogTimer;
	private static volatile ExecutorService watchdogWorkers;

	private static ScheduledThreadPoolExecutor watchdogTimer() {
		if (watchdogTimer == null) {
			synchronized (PolyglotSandbox.class) {
				if (watchdogTimer == null) {
					ThreadFactory tf = daemonFactory("polyglot-watchdog");
					ScheduledThreadPoolExecutor exec = new ScheduledThreadPoolExecutor(1, tf);
					// Cas normal (tour fini a temps) : la tache est annulee -> on la retire aussitot de
					// la file pour ne pas l'accumuler jusqu'a son echeance.
					exec.setRemoveOnCancelPolicy(true);
					watchdogTimer = exec;
				}
			}
		}
		return watchdogTimer;
	}

	private static ExecutorService watchdogWorkers() {
		if (watchdogWorkers == null) {
			synchronized (PolyglotSandbox.class) {
				if (watchdogWorkers == null) {
					watchdogWorkers = Executors.newCachedThreadPool(daemonFactory("polyglot-watchdog-worker"));
				}
			}
		}
		return watchdogWorkers;
	}

	static ThreadFactory daemonFactory(String name) {
		return r -> {
			Thread t = new Thread(r, name);
			t.setDaemon(true);
			return t;
		};
	}

	/**
	 * Arme une echeance : apres {@code deadlineMs}, {@code onExpire} est execute sur le thread du timer.
	 * Retourne le handle a {@link ScheduledFuture#cancel(boolean) cancel} en fin de tour.
	 */
	public static ScheduledFuture<?> scheduleDeadline(Runnable onExpire, long deadlineMs) {
		return watchdogTimer().schedule(onExpire, deadlineMs, TimeUnit.MILLISECONDS);
	}

	/**
	 * Demande l'arret d'un tour qui depasse son echeance, sur un thread separe (l'operation peut bloquer
	 * si le guest ne cede pas). On tente d'abord une interruption douce, puis on escalade vers une
	 * annulation dure (close).
	 *
	 * RESIDU CONNU : interrupt ET close dependent tous deux d'un safepoint Truffle. Un travail natif
	 * en UN statement qui n'atteint aucun safepoint (gros bignum, allocation massive) reste donc
	 * inarretable : le thread de combat (et ce thread-ci) restent bloques jusqu'a la fin de l'operation.
	 * Pas de remede en GraalVM community (ni limite de heap, ni preemption forcee) : il faudrait
	 * l'edition EE (sandbox policy) ou une isolation par process.
	 */
	public static void interruptAsync(Context context) {
		watchdogWorkers().execute(() -> {
			try {
				context.interrupt(Duration.ofMillis(INTERRUPT_GRACE_MS));
			} catch (TimeoutException te) {
				try {
					context.close(true); // derniere cartouche : annulation dure
				} catch (Exception ignore) {
					// best effort
				}
			} catch (Exception ignore) {
				// contexte deja ferme / etat invalide : best effort
			}
		});
	}
}
