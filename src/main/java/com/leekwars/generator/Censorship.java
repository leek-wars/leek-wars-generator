package com.leekwars.generator;


import java.util.HashSet;
import java.util.SplittableRandom;
import java.util.regex.Pattern;

import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.util.Util;

public class Censorship {

	private static final Pattern WORD = Pattern.compile("\\p{L}+");
	private static HashSet<String> sSwearWords = new HashSet<>();
	private static final char[] replacements = new char[] { '*', '&', '@', '#', '!' };

	public static void setSwearWords(HashSet<String> swearWords) {
		sSwearWords = swearWords;
	}

	/**
	 * Le masque est tiré d'un générateur dérivé de la graine du combat, du message et de la
	 * position du mot : ne pas consommer le RNG du combat, sinon le texte d'un message
	 * changerait tous les tirages suivants.
	 */
	public static String getReplacement(long seed, String source, int position, int l) {
		var random = new SplittableRandom(Util.mix64(seed ^ Util.mix64(((long) source.hashCode() << 32) | position)));
		StringBuilder sb = new StringBuilder(l);
		for (int i = 0; i < l; i++)
			sb.append(replacements[random.nextInt(replacements.length)]);
		return sb.toString();
	}

	public static String checkString(Fight fight, String source) {
		if (sSwearWords.isEmpty()) return source;
		long seed = fight.getState().getSeed();
		return WORD.matcher(source).replaceAll(mr -> {
			if (sSwearWords.contains(mr.group().toLowerCase())) {
				return getReplacement(seed, source, mr.start(), mr.group().length());
			} else {
				return mr.group();
			}
		});
	}
}
