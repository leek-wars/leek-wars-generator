package test;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Assume;

/** Dossiers locaux (IA, client) donnés par variable d'environnement : sans elle, le test est sauté. */
final class LocalDirs {

	private LocalDirs() {}

	/** Dossier donné par la variable, ou null si elle est absente ou ne désigne pas un dossier. */
	static String get(String variable) {
		String value = System.getenv(variable);
		return value == null || value.isBlank() || !Files.isDirectory(Path.of(value)) ? null : value;
	}

	static void assume(String variable, String dir) {
		Assume.assumeTrue(variable + " absent, test sauté", dir != null);
	}
}
