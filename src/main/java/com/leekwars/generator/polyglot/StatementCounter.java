package com.leekwars.generator.polyglot;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.instrumentation.ContextsListener;
import com.oracle.truffle.api.instrumentation.ExecutionEventNode;
import com.oracle.truffle.api.instrumentation.InstrumentableNode;
import com.oracle.truffle.api.instrumentation.InstrumentableNode.WrapperNode;
import com.oracle.truffle.api.instrumentation.SourceSectionFilter;
import com.oracle.truffle.api.instrumentation.StandardTags;
import com.oracle.truffle.api.instrumentation.Tag;
import com.oracle.truffle.api.instrumentation.TruffleInstrument;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.TruffleObject;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.library.ExportLibrary;
import com.oracle.truffle.api.library.ExportMessage;
import com.oracle.truffle.api.nodes.LanguageInfo;
import com.oracle.truffle.api.ContextLocal;
import com.oracle.truffle.api.exception.AbstractTruffleException;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.NodeUtil;
import com.oracle.truffle.api.nodes.NodeVisitor;
import com.oracle.truffle.api.Option;
import com.oracle.truffle.api.TruffleContext;

import org.graalvm.options.OptionCategory;
import org.graalvm.options.OptionDescriptors;
import org.graalvm.options.OptionKey;
import org.graalvm.options.OptionStability;
import org.graalvm.polyglot.SandboxPolicy;

/**
 * Instrument Truffle qui compte les unites de travail guest executees : STATEMENTS + EXPRESSIONS
 * pour tous les langages (granularite fine, proche du "1 op par operateur" LeekScript). GraalJS
 * tague nativement ; pour GraalPy c'est patches/graalpython.patch (repo leek-wars-graal-isolate)
 * qui emet les Tag(Expression). Version SPIKE custom isolate.
 *
 * Compile DANS l'image native isolate (via isolate_deps / LW_INSTRUMENT). Un service d'instrument
 * ne traverse PAS la frontiere isolate (son lookup hote renvoie null) ; le compteur est donc expose
 * via les POLYGLOT BINDINGS,
 * seule voie marshallee par le nativebridge : a la creation de chaque contexte, l'instrument
 * publie un objet executable sous {@link #BINDING_NAME} ; l'hote le lit via
 * context.getPolyglotBindings().getMember(...).execute() (0 arg = lire, 1 arg = reset).
 *
 * Un compteur PAR CONTEXTE ({@link ContextLocal}) : l'engine, donc cet instrument, est partage
 * par tous les contextes du processus, qui peuvent tourner en parallele sur plusieurs threads.
 * Un compteur unique additionnait les statements de tous ces contextes (et la remise a zero de
 * l'un effacait ceux des autres). Un contexte ne s'execute que sur un thread a la fois : le
 * compteur reste un simple champ long, PAS de ThreadLocal (blocklist en compilation runtime
 * native-image).
 *
 * <p>Publie aussi {@link #HEAP_BINDING_NAME} : la memoire retenue par le contexte (System.usedRAM
 * des IA polyglot), meme calcul que celui de sandbox.MaxHeapMemory.
 */
@TruffleInstrument.Registration(id = StatementCounter.ID, name = "LeekWars Statement Counter", sandbox = SandboxPolicy.ISOLATED)
public final class StatementCounter extends TruffleInstrument {

	public static final String ID = "lw-statement-counter";
	public static final String BINDING_NAME = "lwStatementCounter";
	public static final String HEAP_BINDING_NAME = "lwHeapSize";
	public static final String READER_BINDING_NAME = "lwOperations";

	/**
	 * Option d'activation : un instrument est lazy et, sous isolate, aucun lookup de service
	 * hote ne peut l'activer ; l'engine doit poser
	 * {@code .option("lw-statement-counter", "true")} pour activer l'instrument.
	 */
	@Option(name = "", help = "Enable the LeekWars statement counter.", category = OptionCategory.EXPERT, stability = OptionStability.STABLE, sandbox = SandboxPolicy.ISOLATED)
	static final OptionKey<Boolean> ENABLED = new OptionKey<>(false);

	@Override
	protected OptionDescriptors getOptionDescriptors() {
		return new StatementCounterOptionDescriptors();
	}

	/** Message de l'erreur levee au-dela de la limite, reconnu par le generateur (PolyglotEntityAI). */
	public static final String LIMIT_MESSAGE = "operation limit reached in Leek Wars";

	/**
	 * Compteur d'operations d'un contexte, publie pour l'HOTE dans ses polyglot bindings ({@link #BINDING_NAME}) :
	 * <ul>
	 * <li>execute() : le compte (statements, expressions, natif) ;</li>
	 * <li>execute("reset") : remet le compte a zero ;</li>
	 * <li>execute("turn", budget, facteur, hote) : debut de tour, compte a zero ;</li>
	 * <li>execute("host", hote) : operations faites par l'hote depuis le debut du tour ;</li>
	 * <li>execute("exceeded") : vrai si le compte a depasse la limite (meme si le guest a attrape l'erreur) ;</li>
	 * <li>execute("gc") : temps de GC de tout l'isolate depuis son demarrage, en ns (cf {@link #gcNanos}) ;</li>
	 * <li>execute("cell", adresse, pid) : branche la cellule native de l'hote, avant le premier tour ; faux si refuse (cf {@link #attach}).</li>
	 * </ul>
	 * Le total du tour est hote + compte x facteur ; au-dela du budget, chaque operation comptee leve
	 * {@link LimitReached} (avec une cellule de l'hote branchee, CHECK_INTERVAL operations comptees en retard
	 * au plus, cf {@link #arm}) : attrapee par le guest, l'erreur revient a l'operation suivante. Le guest ne
	 * voit que {@link ReaderObject} : avec cet objet, il remettrait son compte a zero ou leverait la limite.
	 *
	 * <p>Un langage y ajoute les operations qu'il fait hors de ses noeuds instrumentes (boucles natives
	 * de ses builtins) dans {@link #cell}, qu'il obtient une fois par {@link Supplier#get}, interface du
	 * JDK qu'il connait sans dependre de cet instrument : GraalPy recoit l'objet du generateur (cf
	 * patches/graalpython.patch), puis compte par une addition et une comparaison ; au-dela de cell[1], il
	 * revérifie par {@link BooleanSupplier#getAsBoolean} (cf {@link #checkLimit}) avant de lever.
	 */
	@ExportLibrary(InteropLibrary.class)
	static final class CounterObject implements TruffleObject, Supplier<long[]>, BooleanSupplier {
		/**
		 * {compte, point de controle} : partage avec le langage qui y ajoute ses operations natives. Sans
		 * cellule de l'hote, le point de controle est la limite ; avec, il est au plus CHECK_INTERVAL
		 * operations plus loin (cf {@link #arm}), et le depasser passe par {@link #checkLimit}.
		 */
		final long[] cell = { 0L, Long.MAX_VALUE };
		/** Limite du compte : ce qui reste du budget apres l'hote, en operations comptees. */
		long limit = Long.MAX_VALUE;
		/** Cellule native de l'hote (cf {@link #attach}), 0 sans. */
		long hostCell;
		/** Premier tour commence : plus de branchement. */
		boolean sealed;
		long budget = Long.MAX_VALUE;
		double factor = 1;
		long host;

		@Override
		public long[] get() {
			return cell;
		}

		/** Pour le langage qui a depasse cell[1] dans ses operations natives : cf {@link #checkLimit}. */
		@Override
		public boolean getAsBoolean() {
			return checkLimit();
		}

		/**
		 * Le compte a depasse cell[1] : vrai si la limite est atteinte. Sinon (point de controle d'une cellule
		 * branchee), relit les operations de l'hote et pose le point de controle suivant.
		 */
		@TruffleBoundary
		boolean checkLimit() {
			refreshHost();
			if (cell[0] > limit) {
				return true;
			}
			arm();
			return false;
		}

		/**
		 * Point de controle : la limite, ou avec une cellule branchee, au plus CHECK_INTERVAL operations plus
		 * loin. Les operations de l'hote ne sont relues qu'a ce moment (et pour le total et exceeded) : la
		 * limite est atteinte au plus CHECK_INTERVAL operations comptees en retard, de facon deterministe, sans
		 * rien couter a chaque operation (une lecture en memoire brute par operation, que le compilateur ne sort
		 * pas des boucles, ralentissait de 15 % la plus simple).
		 */
		private void arm() {
			long next = cell[0] > Long.MAX_VALUE - CHECK_INTERVAL ? Long.MAX_VALUE : cell[0] + CHECK_INTERVAL;
			cell[1] = hostCell == 0 ? limit : Math.min(limit, next);
		}

		/** Total du tour, dans l'unite du budget. */
		long total() {
			refreshHost();
			return host + (long) (cell[0] * factor);
		}

		/**
		 * Branche la cellule native ou l'hote tient ses operations du tour ({@link #HOST_OFFSET}) : il l'ecrit
		 * apres chaque appel de l'API de combat, la ou il faisait execute("host"), une ecriture memoire au
		 * lieu d'une traversee de la frontiere de l'isolate (~2 us). L'instrument la relit pour le total
		 * (le lecteur du guest), pour exceeded et aux points de controle (cf {@link #arm}).
		 *
		 * <p>Une adresse choisie par l'appelant fait lire la memoire du processus : accepte une fois, avant le
		 * premier tour (donc avant le code du joueur), et seulement dans le processus de l'hote (pid), qui
		 * partage son espace d'adresses (pas un isolate externe). Le guest n'a jamais cet objet (cf {@link ReaderObject}).
		 */
		private boolean attach(long address, long pid) {
			if (address == 0 || hostCell != 0 || sealed || pid != ProcessHandle.current().pid()) {
				return false;
			}
			hostCell = address;
			arm();
			return true;
		}

		/** Relit les operations de la cellule de l'hote, si elle est branchee, et la limite si elles ont change. */
		@SuppressWarnings("removal") // Unsafe.getLong(adresse) : comme GraalPy dans la meme image
		void refreshHost() {
			if (hostCell != 0) {
				long current = UNSAFE.getLong(hostCell + HOST_OFFSET);
				if (current != host) {
					host = current;
					updateLimit();
				}
			}
		}

		/** Limite du compte : ce qui reste du budget apres l'hote, en operations comptees (0 si l'hote l'a deja epuise). */
		private void updateLimit() {
			limit = budget == Long.MAX_VALUE ? Long.MAX_VALUE : (long) Math.floor(Math.max(0, budget - host) / factor);
			arm();
		}

		@ExportMessage boolean isExecutable() { return true; }
		@ExportMessage @TruffleBoundary Object execute(Object[] args) throws UnsupportedMessageException {
			if (args.length > 0) {
				InteropLibrary interop = InteropLibrary.getUncached();
				// Un argument non textuel : l'ancienne remise a zero execute(x), gardee pour les harnais
				String command = interop.isString(args[0]) ? interop.asString(args[0]) : "reset";
				if (command.equals("gc") && args.length == 1) { // en tete : lue toutes les 20 ms
					return gcNanos();
				} else if (command.equals("turn") && args.length == 4) {
					cell[0] = 0L;
					budget = interop.asLong(args[1]);
					factor = interop.asDouble(args[2]);
					host = interop.asLong(args[3]);
					updateLimit();
					sealed = true;
				} else if (command.equals("host") && args.length == 2 && hostCell == 0) {
					host = interop.asLong(args[1]);
					updateLimit();
				} else if (command.equals("exceeded") && args.length == 1) {
					refreshHost();
					return cell[0] > limit;
				} else if (command.equals("cell") && args.length == 3) {
					return attach(interop.asLong(args[1]), interop.asLong(args[2]));
				} else if (command.equals("reset") && args.length == 1) {
					cell[0] = 0L;
					arm();
				} else {
					// Une commande mal formee ne doit pas rendre un budget neuf en silence
					throw UnsupportedMessageException.create();
				}
			}
			return cell[0];
		}
	}

	/**
	 * Temps passe par l'isolate en GC depuis son demarrage, en ns, a la milliseconde pres (commande "gc" du
	 * compteur, pour l'hote seul). Ce sont les MXBean du processus ou tourne l'instrument : l'isolate pour un engine
	 * qui en lance un (l'hote du generateur), la JVM entiere sinon. Son GC (Serial) arrete tous les threads de l'isolate : celui qui le declenche
	 * le fait, les autres l'attendent, et l'hote ne voit que ces threads immobiles. Le guest n'a pas cette
	 * mesure : elle depend de la charge du processus, pas du combat.
	 */
	@TruffleBoundary
	static long gcNanos() {
		List<GarbageCollectorMXBean> beans = gcBeans;
		if (beans == null) {
			beans = gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
		}
		long millis = 0;
		for (GarbageCollectorMXBean gc : beans) {
			millis += Math.max(0, gc.getCollectionTime());
		}
		return millis * 1_000_000L;
	}

	/**
	 * Collecteurs de l'isolate, lus une fois (la commande "gc" est appelee toutes les 20 ms) ; au premier appel et non
	 * a l'initialisation de la classe, faite a la construction de l'image.
	 */
	private static volatile List<GarbageCollectorMXBean> gcBeans;

	/** Operations de l'hote dans sa cellule native, cf CounterObject.attach. */
	public static final int HOST_OFFSET = 0;
	/** Operations comptees au plus entre deux relectures de la cellule de l'hote, cf CounterObject.arm. */
	public static final long CHECK_INTERVAL = 1024;

	private static final sun.misc.Unsafe UNSAFE = initUnsafe();

	private static sun.misc.Unsafe initUnsafe() {
		try {
			java.lang.reflect.Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
			field.setAccessible(true);
			return (sun.misc.Unsafe) field.get(null);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * Facade du compteur pour le GUEST ({@link #READER_BINDING_NAME}) : execute() = total du tour. Rien a
	 * changer pour le guest : la lecture recale seulement le compteur sur la cellule de l'hote (cf attach).
	 */
	@ExportLibrary(InteropLibrary.class)
	static final class ReaderObject implements TruffleObject {
		private final CounterObject counter;
		ReaderObject(CounterObject counter) { this.counter = counter; }
		@ExportMessage boolean isExecutable() { return true; }
		@ExportMessage Object execute(@SuppressWarnings("unused") Object[] args) {
			return counter.total();
		}
	}

	/** Limite d'operations du contexte depassee : visible du guest, comme une erreur du langage. */
	static final class LimitReached extends AbstractTruffleException {
		private static final long serialVersionUID = 1L;

		LimitReached(Node location) {
			super(LIMIT_MESSAGE, location);
		}
	}

	@TruffleBoundary
	private static LimitReached limitReached(Node location) {
		return new LimitReached(location);
	}

	/**
	 * Facade interop : execute(stopAtBytes) = octets retenus par le contexte qui l'a publiee. Le calcul
	 * parcourt le tas du contexte, son cout croit avec lui : il s'arrete des que stopAtBytes est depasse
	 * (et renvoie alors une valeur superieure a stopAtBytes). Sans argument, pas d'arret.
	 */
	@ExportLibrary(InteropLibrary.class)
	static final class HeapSizeObject implements TruffleObject {
		final Env env;
		final TruffleContext context;
		HeapSizeObject(Env env, TruffleContext context) { this.env = env; this.context = context; }
		@ExportMessage boolean isExecutable() { return true; }
		@ExportMessage @TruffleBoundary Object execute(Object[] args) throws UnsupportedMessageException {
			long stopAtBytes = args.length > 0 ? InteropLibrary.getUncached().asLong(args[0]) : Long.MAX_VALUE;
			return env.calculateContextHeapSize(context, stopAtBytes, new AtomicBoolean());
		}
	}

	private final ContextLocal<CounterObject> counters = locals.createContextLocal(context -> new CounterObject());

	/** Source de prelude de l'hote : ce prefixe de nom ET ce schema d'URI (cf PolyglotEntityAI.preludeSource). */
	public static final String PRELUDE_NAME_PREFIX = "lw:";
	public static final String PRELUDE_URI_SCHEME = "lwprelude";

	static boolean isPrelude(com.oracle.truffle.api.source.Source source) {
		// Le nom d'abord : l'URI d'une source sans URI explicite se calcule sur une empreinte du contenu
		String name = source.getName();
		if (name == null || !name.startsWith(PRELUDE_NAME_PREFIX)) return false;
		java.net.URI uri = source.getURI();
		return uri != null && PRELUDE_URI_SCHEME.equals(uri.getScheme());
	}

	/**
	 * Operations d'une tete de bloc : elle-meme si elle est un statement ou une expression, et les
	 * expressions de son sous-arbre jusqu'aux tetes imbriquees ({@code heads}), qui ont leur propre sonde.
	 */
	static long weight(Node head, Class<?>[] heads) {
		long self = head instanceof InstrumentableNode in && (in.hasTag(StandardTags.StatementTag.class) || in.hasTag(StandardTags.ExpressionTag.class)) ? 1 : 0;
		return self + new WeightVisitor(heads).under(head);
	}

	private static final class WeightVisitor implements NodeVisitor {
		private final Class<?>[] heads;
		private long count;

		WeightVisitor(Class<?>[] heads) {
			this.heads = heads;
		}

		long under(Node parent) {
			NodeUtil.forEachChild(parent, this);
			return count;
		}

		@Override
		@SuppressWarnings("unchecked")
		public boolean visit(Node child) {
			Node node = child instanceof WrapperNode wrapper ? wrapper.getDelegateNode() : child;
			if (node instanceof InstrumentableNode in && in.isInstrumentable()) {
				for (Class<?> head : heads) {
					if (in.hasTag((Class<? extends Tag>) head)) {
						return true; // sa propre sonde
					}
				}
				if (in.hasTag(StandardTags.ExpressionTag.class)) {
					count++;
				}
			}
			NodeUtil.forEachChild(node, this);
			return true;
		}
	}

	/** Sondes de JS posees : au premier contexte JS du moteur (cf countJs). */
	private final AtomicBoolean jsCounting = new AtomicBoolean();

	/**
	 * Sondes du code JS, posees au premier contexte JS initialise et pas a la creation de l'instrument : Truffle
	 * demande a chaque racine, quel que soit son langage, de materialiser toutes les balises des filtres, et GraalPy
	 * refuse ControlFlowBlockTag, une balise de GraalJS (le generateur cree un moteur par langage). Le code Python,
	 * lui, n'est pas instrumente.
	 */
	private void countJs(Env env, LanguageInfo js) {
		// Granularite EXPRESSION pour TOUS les langages : chaque statement et chaque sous-expression
		// executee compte, proche du modele LeekScript "1 op par operateur" -> facteur de calibration
		// cote generator proche de 1. GraalJS tague nativement. Un noeud tague Statement ET Expression
		// compte UNE fois.
		// Mais pas une sonde par expression : elles multipliaient par 8 le code compile (et par 10 le
		// temps de compilation), le JIT ne rattrapait jamais les IA. Une sonde par TETE de bloc :
		// statement, corps et prologue de fonction (parametres), bloc de flot de controle (branches
		// d'un if ou d'un ternaire, corps de boucle, case, operande droit de && || ??, cf
		// patches/graaljs.patch), qui compte d'un coup ses expressions, jusqu'aux tetes imbriquees
		// (cf weight). Ecart avec une sonde par expression : une exception au milieu d'un statement
		// le compte en entier, une reprise de generateur recompte ses blocs englobants en entier.
		// Le code Python n'est PAS instrumente : GraalPy compte lui-meme, avec la meme granularite
		// (statements, expressions, iterations de comprehension), dans le compteur que le generateur
		// lui confie (__graalpython__.lw_set_operations), une operation LwCount par bloc de code
		// (patches/graalpython.patch, RootNodeCompiler.lwRegionBegin).
		// Les sources nommees "lw:..." (preludes du generator : API objet, gardes de determinisme,
		// enveloppes de facturation, override de System.operations) ne sont PAS comptees : leur
		// travail est O(1) par appel ou deja facture par l'hote (fonctions de combat au cout
		// LeekScript, builtins natifs au prorata via __lw_charge). Sans ce filtre, `min(a, b)`
		// coutait ~13 et `me.cell` ~40 rien qu'en expressions du prelude. Le code du joueur et la
		// bibliotheque standard (sources nommees autrement) restent comptes.
		// Le nom seul ne suffit pas : le joueur nomme ses propres sources (load({name: 'lw:x'}) et
		// //# sourceURL=lw:x en JS, compile(src, 'lw:x', 'exec') en Python) et son code n'etait plus
		// compte. L'hote donne en plus a ses preludes une URI lwprelude:, que le joueur ne fixe pas.
		// (Une source interne ne convient pas : GraalPy l'execute hors de __main__.)
		Class<? extends Tag> block = Tag.findProvidedTag(js, "ControlFlowBlockTag");
		Class<?>[] heads = block == null ? new Class<?>[] { StandardTags.StatementTag.class, StandardTags.RootBodyTag.class, StandardTags.RootTag.class }
				: new Class<?>[] { StandardTags.StatementTag.class, StandardTags.RootBodyTag.class, StandardTags.RootTag.class, block };
		SourceSectionFilter filter = SourceSectionFilter.newBuilder()
				.sourceIs(source -> "js".equals(source.getLanguage()) && !isPrelude(source))
				.tagIs(heads)
				.build();
		env.getInstrumenter().attachExecutionEventFactory(filter, context -> {
			Node head = context.getInstrumentedNode();
			long weight = weight(head, heads);
			if (weight == 0) {
				return null; // bloc sans expression propre (ses statements ont leur sonde)
			}
			return new ExecutionEventNode() {
				@Override
				protected void onEnter(VirtualFrame frame) {
					CounterObject counter = counters.get();
					long[] cell = counter.cell;
					if ((cell[0] += weight) > cell[1] && counter.checkLimit()) {
						throw limitReached(head);
					}
				}
			};
		});
	}

	@Override
	protected void onCreate(Env env) {
		// Publie la facade du compteur du contexte dans ses polyglot bindings (il faut etre
		// entre dans le contexte pour y acceder). Tente aux deux hooks (creation + init
		// langage) : le premier qui passe gagne, les erreurs sont loggees (jamais bloquant).
		env.getInstrumenter().attachContextsListener(new ContextsListener() {
			private void publish(TruffleContext context, String where) {
				try {
					Object prev = null;
					boolean entered = false;
					try {
						prev = context.enter(null);
						entered = true;
					} catch (Exception alreadyEnteredOrForbidden) {
						// peut etre deja entre : on tente l'ecriture directe
					}
					try {
						InteropLibrary bindings = InteropLibrary.getUncached();
						CounterObject counter = counters.get(context);
						bindings.writeMember(env.getPolyglotBindings(), BINDING_NAME, counter);
						bindings.writeMember(env.getPolyglotBindings(), READER_BINDING_NAME, new ReaderObject(counter));
						bindings.writeMember(env.getPolyglotBindings(), HEAP_BINDING_NAME, new HeapSizeObject(env, context));
					} finally {
						if (entered) {
							context.leave(null, prev);
						}
					}
				} catch (Exception e) {
					env.getLogger(StatementCounter.class).severe(
							"publish bindings (" + where + ") a echoue: " + e);
				}
			}
			@Override public void onContextCreated(TruffleContext context) { publish(context, "onContextCreated"); }
			@Override public void onLanguageContextCreated(TruffleContext context, LanguageInfo language) {}
			@Override public void onLanguageContextInitialized(TruffleContext context, LanguageInfo language) {
				publish(context, "onLanguageContextInitialized");
				if ("js".equals(language.getId()) && jsCounting.compareAndSet(false, true)) {
					countJs(env, language);
				}
			}
			@Override public void onLanguageContextFinalized(TruffleContext context, LanguageInfo language) {}
			@Override public void onLanguageContextDisposed(TruffleContext context, LanguageInfo language) {}
			@Override public void onContextClosed(TruffleContext context) {}
		}, true);
	}
}
