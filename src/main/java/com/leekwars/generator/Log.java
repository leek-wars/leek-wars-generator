package com.leekwars.generator;

import java.util.function.Supplier;

public class Log {

	private static boolean enabled = false;

	public static void enable(boolean enable) {
		enabled = enable;
	}

	public static void i(String tag, String s) {
		if (enabled)
			System.err.println("[" + Util.BLUE + tag + Util.END_COLOR + "] " + s);
	}
	/** Pour un message cher à écrire : construit seulement si le journal est allumé. */
	public static void i(String tag, Supplier<String> s) {
		if (enabled) i(tag, s.get());
	}
	public static void s(String tag, String s) {
		if (enabled)
			System.err.println("[" + Util.GREEN + tag + Util.END_COLOR + "] " + s);
	}
	public static void w(String tag, String s) {
		if (enabled)
			System.err.println("[" + Util.YELLOW + tag + Util.END_COLOR + "] " + s);
	}
	public static void e(String tag, String s) {
		if (enabled)
			System.err.println("[" + Util.RED + tag + Util.END_COLOR + "] " + s);
	}
	public static void start(String tag, String s) {
		if (enabled)
			System.err.print("[" + Util.BLUE + tag + Util.END_COLOR + "] " + s);
	}
	public static void end() {
		if (enabled)
			System.err.println();
	}
	public static void end(String s) {
		if (enabled)
			System.err.println(s);
	}
}
