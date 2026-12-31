package com.leekwars.generator.polyglot;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;

import com.leekwars.generator.FightConstants;
import com.leekwars.generator.FightFunctions;
import com.leekwars.generator.classes.LoadoutClass;
import com.leekwars.generator.fight.entity.EntityAI;

import leekscript.common.Type;
import leekscript.compiler.LeekScript;
import leekscript.runner.LeekFunctions;
import leekscript.runner.LeekRunException;

/**
 * Expose l'API de combat (fonctions + constantes) au prelude objet d'un contexte GraalVM, jamais en globales :
 * l'API guest est 100% ORIENTEE OBJET. En JS, un SAC CACHE {@code __lw} (+ la liste de ses noms
 * {@code __lw_names}) que objects.js consomme puis RETIRE du scope global ({@link #installJs}) ; en Python, les
 * arguments d'un appel a objects.py ({@link #pythonMembers}). Aucune fonction/constante plate n'est visible par
 * le code joueur.
 *
 * Resolution nom -&gt; methode Java (validee sur le code genere v4) :
 *   nom logique "Entity"/"Fight"/"Util"... -&gt; classe {@code com.leekwars.generator.classes.<Nom>Class}
 *   methode statique du meme nom, avec l'{@link EntityAI} injecte en 1er argument, puis les
 *   arguments utilisateur. On cible la derniere version du langage : pas de variantes _v1_3.
 *
 * La resolution reflective (independante de l'entite) est calculee UNE fois au chargement
 * de la classe et reutilisee pour chaque contexte ; seul le binding du ProxyExecutable
 * (qui capture l'EntityAI) est refait par contexte.
 */
public class PolyglotAPIBridge {

	private static final String CLASSES_PACKAGE = "com.leekwars.generator.classes.";
	/** Package des classes implementant la bibliotheque standard LeekScript (getColor, round, min...). */
	private static final String STD_CLASSES_PACKAGE = "leekscript.runner.classes.";

	/**
	 * nom de fonction -&gt; cout declare dans le registre (LeekFunctions.getOperations()). LeekScript
	 * facture ce cout a chaque appel par codegen ({@code ops(expr, N)}) ; le pont doit faire pareil,
	 * sinon une IA JS/Python appelle getCellToUseWeapon (38 080 ops en LeekScript) pour le seul prix
	 * de ses expressions. Le travail proportionnel (chemins, messages) reste facture par la fonction
	 * elle-meme via ai.ops(), comme en LeekScript. Declare AVANT FUNCTIONS : rempli par addFunctions.
	 */
	private static final Map<String, Integer> COSTS = new HashMap<>();
	/** nom de fonction -&gt; (arite utilisateur -&gt; methode statique). Resolu une seule fois. */
	private static final Map<String, Map<Integer, Method>> FUNCTIONS = resolveFunctions();
	/** nom de constante -&gt; valeur (long pour les INT, double sinon), tries, sans ceux d'une fonction. Resolu une seule fois. */
	private static final Map<String, Object> CONSTANTS = resolveConstants();

	/**
	 * Installe le sac d'API {@code __lw} (fonctions + constantes) et {@code __lw_names} (liste triee
	 * des noms, pour iterer sans dependre de l'enumeration interop des membres). Le prelude objet
	 * (objects.js) capture le contenu dans des closures puis SUPPRIME ces deux
	 * bindings du scope global -> le code joueur ne voit que l'API objet.
	 */
	public static void installJs(Context context, EntityAI ai) {
		Value bindings = context.getBindings("js");
		Map<String, Object> bag = functions(ai, false);
		bag.putAll(CONSTANTS);
		bindings.putMember("__lw", ProxyObject.fromMap(bag));
		bindings.putMember("__lw_names", ProxyArray.fromList(new ArrayList<Object>(bag.keySet())));
	}

	/**
	 * Le meme contenu pour le prelude Python (objects.py), en arguments d'UN appel : nombre de fonctions, puis nom,
	 * valeur, nom, valeur... (les fonctions d'abord). Lus dans un sac, ces quelque 900 membres traversaient l'isolate
	 * un par un : un tiers du demarrage d'une IA.
	 */
	public static Object[] pythonMembers(EntityAI ai) {
		Map<String, Object> functions = functions(ai, true);
		List<Object> members = new ArrayList<>(1 + 2 * (functions.size() + CONSTANTS.size()));
		members.add(functions.size());
		functions.forEach((name, function) -> { members.add(name); members.add(function); });
		CONSTANTS.forEach((name, value) -> { members.add(name); members.add(value); });
		return members.toArray();
	}

	/** Une fonction de l'API, pour un prelude Python qui n'a besoin que d'elle. */
	public static ProxyExecutable pythonFunction(EntityAI ai, String name) {
		return makeProxy(ai, name, FUNCTIONS.get(name), true);
	}

	/** Les fonctions de l'API liees a cette IA, triees par nom. */
	private static Map<String, Object> functions(EntityAI ai, boolean python) {
		Map<String, Object> bag = new TreeMap<>();
		for (Map.Entry<String, Map<Integer, Method>> entry : FUNCTIONS.entrySet()) {
			bag.put(entry.getKey(), makeProxy(ai, entry.getKey(), entry.getValue(), python));
		}
		if (ai instanceof PolyglotEntityAI pai) installFileFunctions(bag, pai);
		return bag;
	}

	private static Map<String, Map<Integer, Method>> resolveFunctions() {
		Map<String, Map<Integer, Method>> resolved = new HashMap<>();
		// 1) Fonctions de COMBAT (com.leekwars.generator.classes.*). Prioritaires.
		// Fonctions de combat : jusqu'à la plus haute version connue. Une fonction réservée à LS5
		// (ex. getEnemyFlag) ne l'est que pour ne pas entrer en collision avec un nom défini par une
		// IA LeekScript v1-4 ; JS et Python n'ont pas d'IA de ce genre à protéger.
		addFunctions(resolved, FightFunctions.getFunctions(), CLASSES_PACKAGE, LeekScript.MAX_VERSION);
		// 2) Bibliotheque STANDARD LeekScript (leekscript.runner.classes.*) : getColor, round, min,
		//    max, abs... que les IA portees depuis LeekScript appellent comme des globales. On
		//    n'ecrase pas une fonction de combat deja resolue (le combat a la priorite).
		addFunctions(resolved, LeekFunctions.getStandardFunctions(), STD_CLASSES_PACKAGE, LeekScript.LATEST_VERSION);
		return resolved;
	}

	private static void addFunctions(Map<String, Map<Integer, Method>> resolved,
			Map<String, LeekFunctions> functions, String classesPackage, int newestVersion) {
		for (Map.Entry<String, LeekFunctions> entry : functions.entrySet()) {
			if (resolved.containsKey(entry.getKey())) {
				continue; // deja fourni par une source prioritaire (combat)
			}
			LeekFunctions fn = entry.getValue();
			// Argument fichier : chemin lu à la compilation LeekScript, rien d'équivalent en JS/Python.
			if (fn.hasFileArgument()) continue;
			COSTS.put(entry.getKey(), fn.getOperations());
			// On cible la derniere version : on ignore les fonctions retirees ou pas encore disponibles
			// (jusqu'à `newestVersion`).
			if (newestVersion < fn.getMinVersion() || LeekScript.LATEST_VERSION > fn.getMaxVersion()) {
				continue;
			}
			Map<Integer, Method> byArity = resolveOverloads(classesPackage, fn.getStandardClass(), entry.getKey());
			if (!byArity.isEmpty()) {
				resolved.put(entry.getKey(), byArity);
			}
		}
	}

	private static Map<String, Object> resolveConstants() {
		Map<String, Object> resolved = new TreeMap<>();
		// Constantes de COMBAT (prioritaires).
		for (FightConstants c : FightConstants.values()) {
			resolved.put(c.name(), constValue(c.getType(), c.getIntValue(), c.getValue()));
		}
		// Constantes STANDARD LeekScript (COLOR_*, PI, etc.) que les IA portees utilisent. Infinity/NaN en font partie
		// sans risque : ces membres vont au prelude objet, jamais en globales.
		for (leekscript.runner.LeekConstants c : leekscript.runner.LeekConstants.values()) {
			resolved.putIfAbsent(c.name(), constValue(c.getType(), c.getIntValue(), c.getValue()));
		}
		resolved.keySet().removeAll(FUNCTIONS.keySet()); // a nom egal, la fonction gagne
		return resolved;
	}

	/** Valeur d'une constante exposee au guest : long pour les INT, double sinon. */
	private static Object constValue(Type type, int intValue, double value) {
		return type == Type.INT ? (Object) (long) intValue : (Object) value;
	}

	/** Resout les surcharges (par arite utilisateur) de la methode statique implementant {@code name}. */
	private static Map<Integer, Method> resolveOverloads(String classesPackage, String standardClass, String name) {
		Map<Integer, Method> byArity = new HashMap<>();
		try {
			Class<?> clazz = Class.forName(classesPackage + standardClass + "Class");
			for (Method m : clazz.getMethods()) {
				if (!m.getName().equals(name)) {
					continue;
				}
				Class<?>[] params = m.getParameterTypes();
				// 1er parametre = l'EntityAI injecte ; on accepte EntityAI ou un supertype (AI).
				if (params.length == 0 || !params[0].isAssignableFrom(EntityAI.class)) {
					continue;
				}
				int arity = params.length - 1; // arite cote utilisateur = sans l'EntityAI
				// Plusieurs surcharges meme arite (ex NumberClass.abs(long)/(double)/(BigInteger)) :
				// JS ne connait que le double, donc on prefere la surcharge la plus "large" (double)
				// et on evite BigIntegerValue. preferOverload departage.
				Method current = byArity.get(arity);
				if (current == null || overloadScore(m) > overloadScore(current)) {
					byArity.put(arity, m);
				}
			}
		} catch (ClassNotFoundException e) {
			// Pas de classe d'implementation pour ce nom logique : ignore (cas residuels en etape 2).
		}
		return byArity;
	}

	/**
	 * Score de preference d'une surcharge pour l'appel depuis JS/Python. Le guest ne fournit que
	 * des doubles pour les nombres : on prefere la surcharge a parametres {@code double} (lossless)
	 * et on penalise fortement le variant bignum (rarement ce que veut le guest). On detecte ce
	 * dernier par nom de classe (le type valeur LeekScript peut ne pas etre present a la compilation).
	 */
	private static int overloadScore(Method m) {
		int score = 0;
		Class<?>[] params = m.getParameterTypes();
		for (int i = 1; i < params.length; i++) { // saute l'EntityAI
			Class<?> p = params[i];
			if (p == double.class || p == Double.class) {
				score += 2;
			} else if (p.getSimpleName().contains("BigInteger")) {
				score -= 10;
			} else if (p == Object.class) {
				// moveToward(Object) / moveToward(long) : la surcharge Object reçoit null tel quel,
				// coerce le changerait en 0 (entité ou case 0)
				score += 1;
			}
		}
		return score;
	}

	/**
	 * fileRead et getLoadout, que LeekScript lit à la compilation : ici à l'appel, relatif au module
	 * que le prélude passe en 1er argument (PolyglotEntityAI.readPlayerFile). getLoadout,
	 * getInventory et getCurrentLoadout rendent du JSON, décodé en objet natif par le prélude.
	 */
	private static void installFileFunctions(Map<String, Object> bag, PolyglotEntityAI ai) {
		bag.put("__fileRead", (ProxyExecutable) args -> charged(ai, () -> ai.readPlayerFile(stringArg(args, 0), stringArg(args, 1))));
		bag.put("__getInventory", (ProxyExecutable) args -> charged(ai, () -> {
			var inventory = LoadoutClass.readInventory(ai);
			return inventory == null ? null : inventory.toString();
		}));
		bag.put("__getCurrentLoadout", (ProxyExecutable) args -> charged(ai, () -> LoadoutClass.readCurrentLoadout(ai).toString()));
		bag.put("__getLoadout", (ProxyExecutable) args -> charged(ai, () -> {
			String content = ai.readPlayerFile(stringArg(args, 0), stringArg(args, 1));
			var loadouts = content == null ? null : LoadoutClass.readLoadouts(ai, content);
			return loadouts == null ? null : loadouts.toString();
		}));
	}

	private interface HostCall {
		Object call() throws LeekRunException;
	}

	/** Un appel hôte facturé : 1 opération (plus ce que l'appel facture lui-même), puis ses ops transmises au compteur, même s'il lève. */
	private static Object charged(PolyglotEntityAI ai, HostCall call) {
		ai.refuseAfterTurn();
		boolean done = false;
		try {
			ai.ops(1);
			Object result = call.call();
			done = true;
			return result;
		} catch (LeekRunException e) {
			throw new RuntimeException(e); // TOO_MUCH_OPERATIONS : runIA la déballe
		} finally {
			ai.afterHostCall(done);
		}
	}

	private static String stringArg(Value[] args, int i) {
		return args.length > i && args[i] != null && args[i].isString() ? args[i].asString() : null;
	}

	private static ProxyExecutable makeProxy(EntityAI ai, String name, Map<Integer, Method> byArity, boolean python) {
		return (Value... args) -> {
			if (ai instanceof PolyglotEntityAI p) p.refuseAfterTurn();
			Method m = byArity.get(args.length);
			if (m == null) {
				// Arite exacte absente : on prend la plus grande surcharge <= args.length.
				int best = -1;
				for (int arity : byArity.keySet()) {
					if (arity <= args.length && arity > best) {
						best = arity;
					}
				}
				m = best >= 0 ? byArity.get(best) : null;
				if (m == null) {
					throw new IllegalArgumentException("Fonction " + name + " : nombre d'arguments invalide (" + args.length + ")");
				}
			}
			Class<?>[] params = m.getParameterTypes();
			Object[] callArgs = new Object[params.length];
			callArgs[0] = ai;
			boolean done = false;
			try {
				for (int i = 1; i < params.length; i++) {
					Value a = (i - 1) < args.length ? args[i - 1] : null;
					callArgs[i] = TypeMarshaller.coerce(a, params[i], ai);
				}
				// Cout declare de la fonction, comme le ops(N) que LeekScript compile autour de l'appel.
				// LeekRunException (TOO_MUCH_OPERATIONS) est checked : emballee, runIA la deballe.
				int cost = COSTS.getOrDefault(name, 0);
				if (cost > 0) {
					ai.ops(cost);
				}
				Object raw = m.invoke(null, callArgs);
				Object result = ai instanceof PolyglotEntityAI p ? p.toGuestResult(raw) : TypeMarshaller.toGuest(raw, python);
				done = true;
				return result;
			} catch (LeekRunException e) {
				throw new RuntimeException(e);
			} catch (InvocationTargetException ite) {
				Throwable cause = ite.getCause();
				// LeekRunException (checked) et autres erreurs remontent comme exception hote ;
				// PolyglotEntityAI.runIA les deballe via isHostException() + getCause().
				if (cause instanceof RuntimeException) {
					throw (RuntimeException) cause;
				}
				throw new RuntimeException(cause == null ? ite : cause);
			} catch (IllegalAccessException e) {
				throw new RuntimeException(e);
			} finally {
				// Le marshalling et la fonction de combat ont pu facturer (ai.ops), meme si elle a leve et que
				// le guest rattrape l'erreur : les transmettre au compteur (total lu par le guest, limite).
				if (ai instanceof PolyglotEntityAI p) p.afterHostCall(done);
			}
		};
	}
}
