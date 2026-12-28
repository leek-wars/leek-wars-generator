package com.leekwars;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.leekwars.generator.Generator;
import com.leekwars.generator.Log;
import com.leekwars.generator.leek.RegisterManager;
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
		  java -jar generator.jar --batch [options] <scenario>...  run fights in a single JVM, write each report next to its scenario (x.json -> x.out)
		  java -jar generator.jar --analyze [options] <ai>...      check AIs (.leek, .js, .mjs, .ts, .py), print the problems (JSON)
		  java -jar generator.jar --test [--root=<dir>] <module>... run LeekScript test modules (*.test.leek), print the report (JSON)

		Options:
		  --nocache     do not read or write the compiled AI cache
		  --noram       do not count the RAM of LeekScript AIs nor apply its limit (faster, less memory; System.usedRAM only has the size of the code)
		  --verbose     log progress on stderr
		  --jobs=<n>    fights run at the same time (--batch, default: 1)
		  --root=<dir>  folder that includes can read (default: the folder of the AIs); root of the test modules (--test)
		  --help        show this help

		With --batch, @<file> reads the scenarios from a file, one path per line (@- : standard input).
		Exit code: 0 = ok, 1 = errors in an AI or fight failed, 2 = bad command line.
		Compiled LeekScript AIs are cached in the user cache folder (~/.cache/leekwars-generator on Linux).
		""";

	enum Mode { FIGHT, BATCH, ANALYZE, TEST, HELP }

	/** Ce que la ligne de commande demande. */
	record Command(Mode mode, int jobs, boolean nocache, boolean noram, boolean verbose, String root, List<String> files) {}

	/** Ligne de commande invalide : message à afficher avant l'aide. */
	static final class UsageException extends Exception {
		UsageException(String message) {
			super(message);
		}
	}

	static Command parse(String[] args) throws UsageException {
		boolean nocache = false, noram = false, verbose = false, help = false;
		var mode = Mode.FIGHT;
		Integer jobs = null;
		String root = null;
		var files = new ArrayList<String>();
		for (String arg : args) {
			if (arg.equals("-h") || arg.equals("--help")) {
				help = true;
			} else if (arg.startsWith("--root=")) {
				root = arg.substring("--root=".length());
			} else if (arg.startsWith("--jobs=")) {
				if (!arg.matches("--jobs=[1-9][0-9]{0,3}")) throw new UsageException("Invalid number of jobs: " + arg);
				jobs = Integer.valueOf(arg.substring("--jobs=".length()));
			} else if (arg.startsWith("--farmer=") || arg.startsWith("--folder=")) {
				// Anciennes options sans effet, acceptées pour ne pas casser les scripts existants
				System.err.println("Ignored option: " + arg);
			} else if (arg.startsWith("--")) {
				switch (arg) {
					case "--test", "--batch", "--analyze" -> {
						var asked = Mode.valueOf(arg.substring(2).toUpperCase(java.util.Locale.ROOT));
						if (mode != Mode.FIGHT && mode != asked) throw new UsageException("--analyze, --test and --batch cannot be combined");
						mode = asked;
					}
					case "--nocache" -> nocache = true;
					case "--noram" -> noram = true;
					case "--verbose" -> verbose = true;
					case "--dbresolver" -> throw new UsageException("--dbresolver is no longer supported");
					default -> throw new UsageException("Unknown option: " + arg);
				}
			} else {
				files.add(arg);
			}
		}
		if (help) return new Command(Mode.HELP, 1, nocache, noram, verbose, root, files);
		if (jobs != null && mode != Mode.BATCH) throw new UsageException("--jobs only applies to --batch");
		if (files.isEmpty() && mode != Mode.TEST) throw new UsageException("No scenario or AI file given");
		if (mode == Mode.FIGHT && files.size() > 1) throw new UsageException("Only one scenario per run (use --batch for several)");
		return new Command(mode, jobs != null ? jobs : 1, nocache, noram, verbose, root, files);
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
		if (command.mode() == Mode.HELP) {
			System.out.print(USAGE);
			return;
		}
		Log.enable(command.verbose());
		// Lancé sans le manifeste (-cp) : le runtime LeekScript n'a pas jdk.internal.vm, autant le dire tout de suite
		if (command.mode() != Mode.ANALYZE && !Object.class.getModule().isExported("jdk.internal.vm", Main.class.getModule())) {
			System.err.println("Warning: jdk.internal.vm is not exported, some LeekScript features will fail. Run with java -jar generator.jar or add --add-exports java.base/jdk.internal.vm=ALL-UNNAMED");
		}
		if (command.mode() != Mode.ANALYZE && !leekscript.runner.RamWalk.AVAILABLE) {
			System.err.println("Warning: the RAM of LeekScript AIs will depend on the garbage collector. Run with java -jar generator.jar or add --add-exports java.base/jdk.internal.misc=ALL-UNNAMED --add-opens java.base/java.lang=ALL-UNNAMED");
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
		generator.track_ram = !command.noram();
		if (command.mode() == Mode.TEST) {
			return runTests(generator, command.root(), command.files()) ? 0 : 1;
		}
		if (command.mode() == Mode.ANALYZE) {
			return analyze(generator, command.files(), command.root());
		}
		// Un combat ne relit de l'analyse de ses IA que les lignes de leurs messages, et elles sont dans le cache.
		// Gardée, elle pèse plus lourd que le combat lui-même. Sans cache, elle est leur seule source
		if (cache) JavaCompiler.setReleaseAnalysis(true);
		if (command.mode() == Mode.BATCH) {
			return runBatch(generator, command.files(), command.root(), command.jobs());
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

	/** Un scénario lu, et la racine de ses IA : leurs chemins y sont relatifs, leurs includes n'en sortent pas. */
	private record LoadedScenario(String file, Scenario scenario, Path root) {}

	/** Lit un scénario ; null (et un message) s'il est absent, mal formé, ou si une de ses IA est hors de `--root`. */
	private static LoadedScenario loadScenario(String file, String explicitRoot) {
		var scenarioPath = Path.of(file).toAbsolutePath().normalize();
		if (!Files.isRegularFile(scenarioPath)) {
			System.err.println("Scenario not found: " + file);
			return null;
		}
		Scenario scenario;
		try {
			scenario = Scenario.fromFile(scenarioPath.toFile());
		} catch (RuntimeException e) {
			System.err.println("Invalid scenario " + file + ": " + e.getMessage());
			return null;
		}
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
			System.err.println("The AIs of " + file + " must be inside --root=" + explicitRoot);
			return null;
		}
		for (int i = 0; i < entities.size(); i++) {
			var entity = entities.get(i);
			var path = NativeFileSystem.relativePath(root, paths.get(i));
			if (entity.ai_path != null) entity.ai_path = path;
			else entity.ai = path;
		}
		return new LoadedScenario(file, scenario, root);
	}

	/**
	 * Les fichiers des IA d'un lancement, listés une seule fois (le compilateur en redemande la liste à chaque IA
	 * d'un combat), et sans les rapports de combat, que le graphe des includes lirait comme du LeekScript : un
	 * banc en laisse des centaines de Mo sous la racine de ses IA.
	 */
	private static final class FightFiles extends NativeFileSystem {
		private static final java.util.Set<String> REPORTS = java.util.Set.of("out", "err", "part");
		private Map<String, Long> timestamps;

		FightFiles(Path root) {
			super(root.toString(), 0);
		}

		@Override
		public synchronized Map<String, Long> listAllTimestamps(int owner) {
			if (timestamps == null) {
				timestamps = super.listAllTimestamps(owner);
				timestamps.keySet().removeIf(path -> REPORTS.contains(path.substring(path.lastIndexOf('.') + 1)));
			}
			return timestamps;
		}
	}

	/**
	 * Joue un scénario, et rend son rapport ; null (et un message) si le combat n'a pas pu se jouer. Le
	 * système de fichiers des IA est déjà ouvert sur la racine du scénario.
	 */
	private static String play(Generator generator, LoadedScenario loaded) {
		var scenario = loaded.scenario();
		if (!scenario.hasSeed()) {
			System.err.println("random_seed: " + scenario.seed + " (set it in " + loaded.file() + " to replay the same fight)");
		}
		var outcome = generator.runScenario(scenario, null, new MemoryRegisterManager(), new LocalTrophyManager());
		if (outcome.exception != null) {
			System.err.println("Fight failed: " + loaded.file() + ": " + outcome.exception);
			return null;
		}
		return outcome.toJson().toString();
	}

	private static int runScenario(Generator generator, String file, String explicitRoot) {
		var loaded = loadScenario(file, explicitRoot);
		if (loaded == null) return 1;
		LeekScript.setFileSystem(new FightFiles(loaded.root()));
		var report = play(generator, loaded);
		if (report == null) return 1;
		System.out.println(report);
		return 0;
	}

	/** Le rapport d'un scénario de `--batch` : `x.json` donne `x.out`. */
	private static Path reportPath(String file) {
		return Path.of((file.endsWith(".json") ? file.substring(0, file.length() - ".json".length()) : file) + ".out").toAbsolutePath().normalize();
	}

	/** Les scénarios de `--batch`, `@<fichier>` et `@-` remplacés par leurs lignes ; un seul par rapport. */
	private static List<String> batchFiles(List<String> arguments) throws IOException {
		var files = new java.util.LinkedHashMap<Path, String>();
		for (var argument : arguments) {
			if (!argument.startsWith("@")) {
				files.putIfAbsent(reportPath(argument), argument);
				continue;
			}
			var list = argument.equals("@-")
				? new String(System.in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
				: Files.readString(Path.of(argument.substring(1)));
			list.lines().filter(line -> !line.isBlank()).forEach(line -> files.putIfAbsent(reportPath(line), line));
		}
		return new ArrayList<>(files.values());
	}

	/**
	 * `--batch [--jobs=<n>] <scénario>…` : joue les combats dans la même JVM, `jobs` à la fois. Les
	 * classes des IA, leur code compilé à la volée et les données du jeu ne sont chargés qu'une fois.
	 * Un rapport s'écrit d'un coup : un lot arrêté n'en laisse pas de tronqué.
	 */
	private static int runBatch(Generator generator, List<String> arguments, String explicitRoot, int jobs) {
		List<String> files;
		try {
			files = batchFiles(arguments);
		} catch (IOException e) {
			System.err.println("Cannot read the list of scenarios: " + e);
			return 1;
		}
		// Le système de fichiers des IA est commun à la JVM : les scénarios d'une même racine se jouent ensemble,
		// une racine après l'autre, pour que chaque combat lise les mêmes fichiers que joué seul
		var byRoot = new java.util.LinkedHashMap<Path, java.util.Queue<LoadedScenario>>();
		for (var file : files) {
			var loaded = loadScenario(file, explicitRoot);
			if (loaded != null) byRoot.computeIfAbsent(loaded.root(), k -> new java.util.concurrent.ConcurrentLinkedQueue<>()).add(loaded);
		}
		// Les combats réussis, pas les échecs : un fil mort (mémoire épuisée) ne peut plus rien compter
		var played = new java.util.concurrent.atomic.AtomicInteger();
		for (var group : byRoot.entrySet()) {
			LeekScript.setFileSystem(new FightFiles(group.getKey()));
			var queue = group.getValue();
			// close() attend la fin des combats
			try (var pool = java.util.concurrent.Executors.newFixedThreadPool(jobs)) {
				for (int i = queue.size(); i > 0; i--) {
					pool.execute(() -> {
						var loaded = queue.poll();
						try {
							if (runBatchScenario(generator, loaded)) played.incrementAndGet();
						} catch (Throwable e) {
							System.err.println("Fight failed: " + loaded.file() + ": " + e);
						}
					});
				}
			}
		}
		if (played.get() == files.size()) return 0;
		System.err.println(played.get() + " / " + files.size() + " fights played");
		return 1;
	}

	private static boolean runBatchScenario(Generator generator, LoadedScenario loaded) throws IOException {
		// (le rapport d'un lancement d'avant ne doit pas passer pour celui d'un combat qui échoue)
		var report = reportPath(loaded.file());
		Files.deleteIfExists(report);
		var json = play(generator, loaded);
		if (json == null) return false;
		var partial = report.resolveSibling(report.getFileName() + ".part");
		Files.writeString(partial, json + "\n");
		Files.move(partial, report, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		return true;
	}

	/** Registres des poireaux le temps d'un lancement : vides au départ, oubliés à la fin. */
	static final class MemoryRegisterManager implements RegisterManager {
		private final Map<Integer, String> registers = new java.util.HashMap<>();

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
