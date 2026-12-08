package com.leekwars.generator.polyglot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * Cache LRU partage par la JVM, indexe par l'empreinte SHA-256 d'un source (et d'un discriminant :
 * langage, nom de fichier). Borne en nombre d'entrees ET en poids (caracteres retenus), pour qu'une
 * suite de gros sources ne fasse pas grossir le tas sans fin. Seuls des resultats deterministes du
 * source y entrent (jamais un echec transitoire : delai depasse, isolate sature).
 */
final class SourceCache<V> {

	private final int maxEntries;
	private final long maxWeight;
	private final ToLongFunction<V> weigher;
	private final LinkedHashMap<String, V> map = new LinkedHashMap<>(16, 0.75f, true);
	private long weight;

	SourceCache(int maxEntries, long maxWeight, ToLongFunction<V> weigher) {
		this.maxEntries = maxEntries;
		this.maxWeight = maxWeight;
		this.weigher = weigher;
	}

	/** Cle : discriminant + SHA-256 du source (le source lui-meme n'est pas retenu). */
	static String key(String discriminant, String source) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			md.update(discriminant.getBytes(StandardCharsets.UTF_8));
			md.update((byte) 0);
			md.update(source.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(md.digest());
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	synchronized V get(String key) {
		return map.get(key);
	}

	synchronized void put(String key, V value) {
		long w = weigher.applyAsLong(value);
		if (w > maxWeight) {
			return; // plus gros que le cache entier : on ne vide pas tout pour lui
		}
		V previous = map.put(key, value);
		if (previous != null) {
			weight -= weigher.applyAsLong(previous);
		}
		weight += w;
		Iterator<Map.Entry<String, V>> it = map.entrySet().iterator();
		while ((map.size() > maxEntries || weight > maxWeight) && it.hasNext()) {
			Map.Entry<String, V> eldest = it.next();
			if (eldest.getKey().equals(key)) continue;
			weight -= weigher.applyAsLong(eldest.getValue());
			it.remove();
		}
	}
}
