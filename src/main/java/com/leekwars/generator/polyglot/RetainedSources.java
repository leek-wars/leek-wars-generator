package com.leekwars.generator.polyglot;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.polyglot.Source;

/**
 * Sources gardees cote hote pour que l'isolate garde leur code COMPILE d'un combat a l'autre : le cache de code de
 * l'engine est FAIBLE, une entree vit tant que l'objet {@link Source} de l'hote vit (engine.TraceSourceCache le
 * montre). Tenir la reference suffit : GraalVM interne les sources egales, la suivante est le meme objet. Ni ce que
 * l'IA calcule ni ses operations n'en dependent.
 *
 * <p>JS : le script qui importe un module tient ce module, qui tient ses imports ; garder ce script garde toute
 * l'IA. Python : les modules importes ne sont pas couverts, GraalPy cree et lache leur source dans l'isolate.
 */
public final class RetainedSources {

	private RetainedSources() {}

	/** Source d'une IA : son entree (script, ou chargeur de son module), ou ce qu'une IA sans turn() rejoue a chaque tour. */
	public enum Role { ENTRY, REPLAY }

	private static final class Player {
		Source entry;
		Source replay;
		long lastUse;
	}

	/** Preludes, par langage et nom : une source chacun, gardee tant que le processus vit. */
	private static final Map<String, Source> PRELUDES = new ConcurrentHashMap<>();

	/**
	 * Une IA qui ne joue plus est oubliee au bout de ce temps, au passage de la suivante. Part du temps des IA jouee
	 * moins de 2 h apres leur combat precedent (prod, 31/12/2026) : 97 % en JS/TS, 92 % en Python ; moins de 30 min :
	 * 88 et 77 %. Pas de minuterie : sans combat, l'isolate ne fait pas de GC et ne rendrait rien.
	 */
	private static final long MAX_IDLE_NANOS = 120 * 60_000_000_000L;

	/** IA gardees au plus, tous langages confondus (POLYGLOT_RETAINED_AIS ; 0 : aucune). */
	private static int maxPlayers = Math.max(0, Integer.parseInt(System.getenv().getOrDefault("POLYGLOT_RETAINED_AIS", "64")));

	/** Par IA (« langage:... »), la derniere jouee en dernier. Verrou de cette table, de ses valeurs et de maxPlayers. */
	private static final LinkedHashMap<String, Player> PLAYERS = new LinkedHashMap<>(16, 0.75f, true);

	/** Garde ce prelude et le rend. */
	static Source prelude(Source source) {
		PRELUDES.putIfAbsent(source.getLanguage() + ":" + source.getName(), source);
		return source;
	}

	/** Garde cette source de l'IA {@code ai} (null : une IA sans nom, rien a garder) et la rend. */
	public static Source keep(String ai, Role role, Source source) {
		if (ai == null) return source;
		synchronized (PLAYERS) {
			Player player = use(ai);
			if (role == Role.REPLAY) {
				player.replay = source;
			} else if (player.entry != source) {
				player.entry = source;
				player.replay = null; // celui de l'ancienne entree
			}
		}
		return source;
	}

	/** Cette IA, qui devient la derniere jouee ; oublie celles qui sont de trop ou trop anciennes. */
	private static Player use(String ai) {
		long now = System.nanoTime();
		Player player = PLAYERS.computeIfAbsent(ai, k -> new Player());
		player.lastUse = now;
		PLAYERS.values().removeIf(other -> now - other.lastUse > MAX_IDLE_NANOS);
		while (PLAYERS.size() > maxPlayers) PLAYERS.pollFirstEntry();
		return player;
	}

	/**
	 * Oublie les IA de ce langage, dont l'isolate est plein : leur code est la part de sa memoire qui se reconstruit.
	 * Elle n'est rendue qu'apres un GC de l'hote puis un de l'isolate.
	 */
	static void release(String languageId) {
		synchronized (PLAYERS) {
			PLAYERS.keySet().removeIf(ai -> ai.startsWith(languageId + ":"));
		}
	}

	/** Nombre d'IA gardees en ce moment. */
	public static int players() {
		synchronized (PLAYERS) {
			return PLAYERS.size();
		}
	}

	/** Change le nombre d'IA gardees au plus et oublie celles gardees jusque-la (tests, bancs). Rend l'ancien. */
	public static int reset(int max) {
		synchronized (PLAYERS) {
			int before = maxPlayers;
			maxPlayers = Math.max(0, max);
			PLAYERS.clear();
			return before;
		}
	}
}
