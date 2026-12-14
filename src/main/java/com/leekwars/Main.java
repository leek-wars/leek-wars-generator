package com.leekwars;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.leekwars.generator.Generator;
import com.leekwars.generator.Log;
import com.leekwars.generator.leek.RegisterManager;
import com.leekwars.generator.outcome.Outcome;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;
import com.leekwars.generator.scenario.EntityInfo;
import com.leekwars.generator.scenario.Scenario;
import com.leekwars.generator.test.FightTestRunner;
import com.leekwars.generator.test.LocalTrophyManager;
import com.leekwars.generator.util.Json;

import leekscript.common.Error;
import leekscript.compiler.AIFile;
import leekscript.compiler.JavaCompiler;
import leekscript.compiler.LeekScript;
import leekscript.compiler.resolver.NativeFileSystem;

/**
 * Ligne de commande du générateur. Sur la sortie standard, seulement le résultat (JSON) ; les
 * messages et les erreurs vont sur la sortie d'erreur. Code de sortie : 0 si tout va bien, 1 si
 * l'IA a des erreurs ou si le combat n'a pas pu se jouer, 2 si la commande est mal formée.
 */
public class Main {

	private static final String USAGE = """
		Usage:
		  java -jar generator.jar [options] <scenario.json>        run a fight, print its report (JSON)
		  java -jar generator.jar --analyze [options] <ai>...      check AIs (.leek, .js, .mjs, .ts, .py), print the problems (JSON)
		  java -jar generator.jar --test [--root=<dir>] <module>... run LeekScript test modules (*.test.leek), print the report (JSON)

		Options:
		  --nocache     do not read or write the compiled AI cache
		  --verbose     log progress on stderr
		  --root=<dir>  folder that includes can read (default: the folder of the AIs); root of the test modules (--test)
		  --help        show this help

		Exit code: 0 = ok, 1 = errors in an AI or fight failed, 2 = bad command line.
		Compiled LeekScript AIs are cached in the user cache folder (~/.cache/leekwars-generator on Linux).
		""";

	/** Ce que la ligne de commande demande. */
	record Command(boolean analyze, boolean test, boolean nocache, boolean verbose, boolean help, String root, List<String> files) {}

	/** Ligne de commande invalide : message à afficher avant l'aide. */
	static final class UsageException extends Exception {
		UsageException(String message) {
			super(message);
		}
	}

	static Command parse(String[] args) throws UsageException {
		boolean analyze = false, test = false, nocache = false, verbose = false, help = false;
		String root = null;
		var files = new ArrayList<String>();
		for (String arg : args) {
			if (arg.equals("-h") || arg.equals("--help")) {
				help = true;
			} else if (arg.startsWith("--root=")) {
				root = arg.substring("--root=".length());
			} else if (arg.startsWith("--farmer=") || arg.startsWith("--folder=")) {
				// Anciennes options sans effet, acceptées pour ne pas casser les scripts existants
				System.err.println("Ignored option: " + arg);
			} else if (arg.startsWith("--")) {
				switch (arg) {
					case "--test" -> test = true;
					case "--nocache" -> nocache = true;
					case "--verbose" -> verbose = true;
					case "--analyze" -> analyze = true;
					case "--dbresolver" -> throw new UsageException("--dbresolver is no longer supported");
					default -> throw new UsageException("Unknown option: " + arg);
				}
			} else {
				files.add(arg);
			}
		}
		if (help) return new Command(false, false, nocache, verbose, true, root, files);
		if (analyze && test) throw new UsageException("--analyze and --test cannot be combined");
		if (files.isEmpty() && !test) throw new UsageException("No scenario or AI file given");
		if (!analyze && !test && files.size() > 1) throw new UsageException("Only one scenario per run");
		return new Command(analyze, test, nocache, verbose, false, root, files);
	}

	public static void main(String[] args) {
		Command command;
		try {
			command = parse(args);
		} catch (UsageException e) {
			System.err.println(e.getMessage());
			System.err.print(USAGE);
			System.exit(2);
			return;
		}
		if (command.help()) {
			System.out.print(USAGE);
			return;
		}
		Log.enable(command.verbose());
		// Lancé sans le manifeste (-cp) : le runtime LeekScript n'a pas jdk.internal.vm, autant le dire tout de suite
		if (!command.analyze() && !Object.class.getModule().isExported("jdk.internal.vm", Main.class.getModule())) {
			System.err.println("Warning: jdk.internal.vm is not exported, some LeekScript features will fail. Run with java -jar generator.jar or add --add-exports java.base/jdk.internal.vm=ALL-UNNAMED");
		}
		System.exit(run(command));
	}

	static int run(Command command) {
		if (!Generator.dataFile("weapons.json").exists()) {
			System.err.println("Game data not found (data/weapons.json): run from the generator folder, or keep data/ next to generator.jar");
			return 1;
		}
		boolean cache = !command.nocache();
		if (cache) {
			// Le cache des classes compilées, chez l'utilisateur : jamais un dossier `ai/` du dossier courant,
			// qu'une archive d'IA téléchargée pourrait fournir toute faite
			try {
				JavaCompiler.setCacheDirectory(JavaCompiler.userCacheDirectory("leekwars-generator"));
			} catch (IOException | RuntimeException e) {
				System.err.println("No cache folder (" + e.getMessage() + "): AIs are compiled at each run");
				cache = false;
			}
		}
		Generator generator = new Generator();
		generator.setCache(cache);
		if (command.test()) {
			return runTests(generator, command.root(), command.files()) ? 0 : 1;
		}
		if (command.analyze()) {
			return analyze(generator, command.files(), command.root());
		}
		return runScenario(generator, command.files().get(0), command.root());
	}

	/**
	 * La racine des fichiers d'IA, rien ne se lit au-dessus (include compris) : `--root` s'il est
	 * donné, sinon le plus proche dossier commun des IA. Null si une IA est hors de `--root`.
	 */
	static Path rootFor(List<Path> files, String explicitRoot) {
		if (explicitRoot != null) {
			var root = Path.of(explicitRoot).toAbsolutePath().normalize();
			return files.stream().allMatch(file -> file.startsWith(root)) ? root : null;
		}
		Path root = files.get(0).getParent();
		for (var file : files) {
			while (root != null && !file.startsWith(root)) root = root.getParent();
		}
		return root != null ? root : Path.of("").toAbsolutePath().normalize();
	}

	private static int analyze(Generator generator, List<String> files, String explicitRoot) {
		var paths = files.stream().map(f -> Path.of(f).toAbsolutePath().normalize()).toList();
		var root = rootFor(paths, explicitRoot);
		if (root == null) {
			System.err.println("The AIs must be inside --root=" + explicitRoot);
			return 1;
		}
		LeekScript.setFileSystem(new NativeFileSystem(root.toString(), 0));
		var problems = Json.createArray();
		boolean ok = true;
		PolyglotSandbox sandbox = null;
		try {
			for (var path : paths) {
				AIFile ai;
				try {
					ai = LeekScript.getFileSystem().getRoot().resolve(NativeFileSystem.relativePath(root, path));
				} catch (IOException e) {
					System.err.println("File not found: " + path);
					ok = false;
					continue;
				}
				if (PolyglotEntityAI.detectLanguage(ai.getPath()) != null) {
					// JavaScript, TypeScript ou Python : la syntaxe seulement, le reste se voit au combat
					if (sandbox == null) sandbox = new PolyglotSandbox("js", "python");
					try {
						var problem = PolyglotEntityAI.validateSyntaxForFile(ai.getPath(), ai.getCode(), sandbox);
						if (problem != null) {
							ok = false;
							var error = Json.createArray();
							error.add(0); error.add(ai.getPath());
							error.add(problem.startLine); error.add(problem.startColumn);
							error.add(problem.endLine); error.add(problem.endColumn);
							error.add(Error.INVALID_AI.ordinal());
							var parameters = Json.createArray();
							parameters.add(problem.message);
							error.add(parameters);
							problems.add(error);
						}
					} catch (PolyglotSandbox.LanguageUnavailableException e) {
						System.err.println(e.getMessage());
						ok = false;
					}
				} else {
					var result = generator.analyzeAI(ai, 0);
					if (!result.success) ok = false;
					problems.addAll(result.informations);
				}
			}
		} finally {
			if (sandbox != null) sandbox.close();
		}
		System.out.println(problems.toString());
		return ok ? 0 : 1;
	}

	/**
	 * Les IA d'un scénario : un chemin relatif se lit depuis le dossier courant (lancement depuis le
	 * dépôt, comme `test/scenario/scenario1.json`), sinon depuis le dossier du scénario.
	 */
	private static Path aiPath(String ai, Path scenarioDirectory) {
		var path = Path.of(ai);
		if (path.isAbsolute()) return path.normalize();
		var fromCurrent = path.toAbsolutePath().normalize();
		if (Files.exists(fromCurrent)) return fromCurrent;
		return scenarioDirectory.resolve(path).normalize();
	}

	private static int runScenario(Generator generator, String file, String explicitRoot) {
		var scenarioPath = Path.of(file).toAbsolutePath().normalize();
		if (!Files.isRegularFile(scenarioPath)) {
			System.err.println("Scenario not found: " + file);
			return 1;
		}
		Scenario scenario;
		try {
			scenario = Scenario.fromFile(scenarioPath.toFile());
		} catch (RuntimeException e) {
			System.err.println("Invalid scenario " + file + ": " + e.getMessage());
			return 1;
		}
		if (!scenario.hasSeed()) {
			System.err.println("random_seed: " + scenario.seed + " (set it in the scenario to replay the same fight)");
		}

		// Les IA, relatives à une racine commune (les includes ne sortent pas de cette racine)
		var entities = new ArrayList<EntityInfo>();
		var paths = new ArrayList<Path>();
		for (var team : scenario.entities) {
			for (var entity : team) {
				var ai = entity.ai_path != null ? entity.ai_path : entity.ai;
				if (ai == null) continue;
				entities.add(entity);
				paths.add(aiPath(ai, scenarioPath.getParent()));
			}
		}
		var root = paths.isEmpty() ? Path.of("").toAbsolutePath() : rootFor(paths, explicitRoot);
		if (root == null) {
			System.err.println("The AIs of the scenario must be inside --root=" + explicitRoot);
			return 1;
		}
		LeekScript.setFileSystem(new NativeFileSystem(root.toString(), 0));
		for (int i = 0; i < entities.size(); i++) {
			var entity = entities.get(i);
			if (entity.ai_path != null) entity.ai_path = NativeFileSystem.relativePath(root, paths.get(i));
			else entity.ai = NativeFileSystem.relativePath(root, paths.get(i));
		}

		Outcome outcome = generator.runScenario(scenario, null, new MemoryRegisterManager(), new LocalTrophyManager());
		System.out.println(outcome.toJson().toString());
		if (outcome.exception != null) {
			System.err.println("Fight failed: " + outcome.exception);
			return 1;
		}
		return 0;
	}

	/** Registres des poireaux le temps d'un lancement : vides au départ, oubliés à la fin. */
	static final class MemoryRegisterManager implements RegisterManager {
		private final java.util.Map<Integer, String> registers = new java.util.HashMap<>();

		@Override
		public String getRegisters(int leek) {
			return registers.get(leek);
		}

		@Override
		public void saveRegisters(int leek, String values, boolean isNew) {
			registers.put(leek, values);
		}
	}

	/**
	 * `--test [--root=<dossier>] <module de test>…` : lance les tests de chaque module (chemin
	 * relatif à la racine, `util/test/tas.test.leek`) dans des combats bac à sable et écrit le
	 * rapport en JSON. Rend vrai si tout est passé.
	 */
	private static boolean runTests(Generator generator, String root, List<String> modules) {
		// Propriétaire 1 : celui à qui les versions pas encore publiques sont ouvertes par défaut
		LeekScript.setFileSystem(new NativeFileSystem(root != null ? root : ".", 1));
		var selections = modules.stream().map(path -> new FightTestRunner.Selection(path, null)).toList();
		var results = FightTestRunner.run(generator, selections, path -> LeekScript.getFileSystem().getRoot().resolve(path), new Object(), () -> true, FightTestRunner.Limits.NONE);
		var report = FightTestRunner.report(results);
		System.out.println(report.toString());
		return report.get("summary").get("ok").booleanValue();
	}
}
