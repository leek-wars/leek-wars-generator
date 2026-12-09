package com.leekwars.generator.test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.BooleanSupplier;

import com.leekwars.generator.Generator;
import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.leek.RegisterManager;
import com.leekwars.generator.util.Json;

import leekscript.compiler.AIFile;
import leekscript.testing.TestCase;
import leekscript.testing.TestRecorder;
import leekscript.testing.TestResult;
import leekscript.testing.TestRun;
import leekscript.testing.TestRunner;
import tools.jackson.databind.node.ObjectNode;

/**
 * Lance les tests d'un module de test (`*.test.leek`) dans des combats. Chaque test a son combat
 * bac à sable et son IA neufs : les fonctions du combat y répondent pour de vrai, et rien ne passe
 * d'un test au suivant.
 *
 * Le plateau est le bac à sable, ou le fichier de scénario du test (cf. {@link TestScenario}). Le
 * test tourne au tour 1 du testeur, à la place de son code ; son plafond d'opérations est celui du
 * test.
 */
public class FightTestRunner {

	/** Lignes de journal gardées par test, et longueur d'une ligne : un `debug` en boucle ne remplit pas le rapport. */
	private static final int MAX_LOG_LINES = 500;
	private static final int MAX_LOG_LINE_LENGTH = 2000;

	/**
	 * Bornes d'un lancement, tous tests confondus.
	 *
	 * @param timeMs au-delà, les modules et tests restants sont rendus en erreur `time_limit` sans être lancés
	 * @param maxTests tests lancés au plus ; les suivants sont rendus en erreur `too_many_tests`
	 * @param maxLogChars caractères de journal gardés au plus ; au-delà, les journaux s'arrêtent
	 * @param maxRamPoints mémoire de l'IA de chaque test, en points de RAM (0 : celle du testeur)
	 */
	public record Limits(long timeMs, int maxTests, int maxLogChars, int maxRamPoints) {
		public static final Limits NONE = new Limits(Long.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, 0);
	}

	/** Caractères de journal qu'un lancement peut encore garder. */
	private static final class LogBudget {
		int remaining;

		LogBudget(int remaining) {
			this.remaining = remaining;
		}
	}

	/** Journal de l'entité recopié dans une liste bornée, pour le joindre au résultat du test. */
	private static class CapturingLog extends LeekLog {
		private final List<String> sink;
		private final LogBudget budget;

		CapturingLog(FarmerLog farmerLog, com.leekwars.generator.state.Entity entity, List<String> sink, LogBudget budget) {
			super(farmerLog, entity);
			this.sink = sink;
			this.budget = budget;
		}

		/** Encore de la place : sinon la ligne n'est même pas construite. */
		private boolean capturing() {
			return sink.size() < MAX_LOG_LINES && budget.remaining > 0;
		}

		private void capture(String line) {
			line = TestRecorder.clip(line, MAX_LOG_LINE_LENGTH);
			// Une ligne qui ne tient plus clôt le journal du lancement : pas de trou au milieu
			if (line.length() > budget.remaining) {
				budget.remaining = 0;
				return;
			}
			budget.remaining -= line.length();
			sink.add(line);
		}

		@Override
		public void addLog(int type, String message) {
			if (capturing()) capture(message);
			super.addLog(type, message);
		}

		@Override
		public void addLog(int type, String message, int color) {
			if (capturing()) capture(message);
			super.addLog(type, message, color);
		}

		// Les erreurs système aussi : c'est là qu'une IA qui ne compile pas dit pourquoi
		@Override
		public void addSystemLog(int type, String trace, int key, String[] parameters) {
			if (capturing()) capture("#" + key + (parameters == null ? "" : " " + String.join(" ", parameters)) + (trace == null || trace.isEmpty() ? "" : "\n" + trace.strip()));
			super.addSystemLog(type, trace, key, parameters);
		}
	}

	/** Les tests d'un module de test, ou l'un d'eux (`test` : son nom, `Classe.méthode` pour une méthode statique). */
	public record Selection(String module, String test) {}

	/** Trouve un module par son chemin ; null ou une exception s'il n'existe pas. */
	public interface Resolver {
		AIFile resolve(String path) throws Exception;
	}

	/**
	 * Lance les tests choisis, chacun dans un combat bac à sable neuf, dans l'ordre demandé.
	 *
	 * @param lock tenu pendant la lecture et la compilation d'un module, puis pendant chaque test
	 *        (son combat peut recompiler un module modifié entre-temps) et rendu entre deux : un
	 *        appelant qui partage le système de fichiers n'attend jamais plus d'un test
	 * @param keepGoing faux : arrêt entre deux tests, résultats partiels
	 */
	public static List<TestResult> run(Generator generator, List<Selection> selections, Resolver resolver, Object lock, BooleanSupplier keepGoing, Limits limits) {
		long start = System.currentTimeMillis();
		BooleanSupplier expired = () -> System.currentTimeMillis() - start > limits.timeMs();
		var results = new ArrayList<TestResult>();
		var logBudget = new LogBudget(limits.maxLogChars());
		int launched = 0;
		for (var selection : selections) {
			var path = selection.module();
			// Plus de temps : le module n'est pas compilé
			if (expired.getAsBoolean()) {
				results.add(TestResult.error(path, selection.test() != null ? selection.test() : "<module>", 0, "time_limit", null));
				continue;
			}
			try {
				AIFile module;
				List<TestCase> table;
				synchronized (lock) {
					module = resolver.resolve(path);
					table = module == null ? null : compile(generator, module);
				}
				if (module == null) {
					results.add(TestResult.error(path, "<module>", 0, "file_not_found", null));
					continue;
				}
				// La préparation et la clôture du module accompagnent chaque test
				var hooks = table.stream().filter(row -> !row.isTest()).toList();
				var tests = table.stream().filter(row -> row.isTest() && (selection.test() == null || row.name().equals(selection.test()))).toList();
				// Pas un module de test, ou aucun `@test` (de ce nom) : le dire, plutôt qu'un succès sans rien lancer
				if (tests.isEmpty()) results.add(TestResult.error(path, selection.test() != null ? selection.test() : "<module>", 0, "no_test", null));
				for (var test : tests) {
					if (!keepGoing.getAsBoolean()) return results;
					if (expired.getAsBoolean()) {
						results.add(TestResult.error(path, test.name(), test.line(), "time_limit", null));
						continue;
					}
					if (test.skip() == null && launched++ >= limits.maxTests()) {
						results.add(TestResult.error(path, test.name(), test.line(), "too_many_tests", null));
						continue;
					}
					var single = new ArrayList<>(hooks);
					single.add(test);
					synchronized (lock) {
						results.add(runTest(generator, module, new TestRun(path, single, test, new ArrayList<>()), limits.maxRamPoints(), logBudget));
					}
				}
			} catch (Throwable e) {
				// Module introuvable ou qui ne compile pas : une erreur à son nom, les autres continuent
				var reason = e instanceof java.io.FileNotFoundException ? "file_not_found" : e.getMessage() != null ? e.getMessage() : String.valueOf(e);
				results.add(TestResult.error(path, "<module>", 0, reason, null));
			}
		}
		return results;
	}

	/**
	 * Compile le module de test et rend sa table (vide s'il n'est pas un module de test). En mode
	 * test (Options#tests), comme l'entité testée du combat de chaque test (Fight#startFight).
	 */
	private static List<TestCase> compile(Generator generator, AIFile module) throws Exception {
		synchronized (module) {
			module.setRootClass("com.leekwars.generator.fight.entity.EntityAI");
			return TestCase.table(module.compile(EntityAI.options(generator, module, true)));
		}
	}

	private static TestResult runTest(Generator generator, AIFile module, TestRun run, int maxRamPoints, LogBudget logBudget) {
		var test = run.test();
		if (test.skip() != null) return run.skipped();
		var fight = new Fight(generator);
		Leek tester = null;
		try {
			var scenario = test.options().get("scenario") instanceof String path ? TestScenario.read(module, path) : TestScenario.standard();
			tester = scenario.tester();
			prepare(fight, scenario, module, run, maxRamPoints, logBudget);
			fight.startFight(false);

			var result = result(tester);
			// Le tour du testeur n'est pas venu : son IA n'a pas compilé, ou le combat s'est arrêté avant
			return result != null ? result : run.error("test_not_run");
		} catch (TestScenario.ScenarioException e) {
			// Un plateau que le lanceur ne sait pas monter : le test n'a pas tourné
			return run.error(e.getMessage());
		} catch (Throwable e) {
			// Le combat a planté après le tour du testeur : le résultat du test est déjà là
			var result = result(tester);
			return result != null ? result : run.error("sandbox_error " + e.getClass().getSimpleName());
		} finally {
			fight.closePolyglotSandbox();
		}
	}

	/**
	 * Monte le combat du test `run` sur le plateau de `scenario`, prêt à lancer : `module` est l'IA
	 * du testeur, la seule équipée.
	 */
	public static void prepare(Fight fight, TestScenario scenario, AIFile module, TestRun run) {
		prepare(fight, scenario, module, run, Limits.NONE.maxRamPoints(), new LogBudget(Limits.NONE.maxLogChars()));
	}

	private static void prepare(Fight fight, TestScenario scenario, AIFile module, TestRun run, int maxRamPoints, LogBudget logBudget) {
		final var registers = new HashMap<Integer, String>();
		fight.getState().setRegisterManager(new RegisterManager() {
			@Override public String getRegisters(int leek) { return registers.get(leek); }
			@Override public void saveRegisters(int leek, String value, boolean is_new) { registers.put(leek, value); }
		});
		fight.setStatisticsManager(new LocalTrophyManager());
		fight.setMaxTurns(1);
		var farmerLog = new FarmerLog(fight, 0);
		var tester = scenario.tester();
		for (int t = 0; t < scenario.teams().size(); t++) {
			for (var leek : scenario.teams().get(t)) {
				fight.getState().addEntity(t, leek);
				leek.setFight(fight);
				leek.setBirthTurn(1);
				// Le journal du testeur est recopié dans le résultat ; les autres n'ont pas d'IA
				leek.setLogs(leek == tester ? new CapturingLog(farmerLog, leek, run.logs(), logBudget) : new LeekLog(farmerLog, leek));
				leek.setAIEquipped(leek == tester);
			}
		}
		// Un cœur = un million d'opérations par tour : assez de cœurs pour le plafond du test, que
		// l'IA applique ensuite à l'unité près
		tester.setCores(Math.max(1, (run.test().maxOperations() + 999_999) / 1_000_000));
		tester.setAIFile(module);
		fight.getState().setCustomMap(scenario.map());
		fight.getState().seed(scenario.seed());
		fight.setTest(tester, run, maxRamPoints);
	}

	private static TestResult result(Leek tester) {
		return tester != null && tester.getAI() instanceof EntityAI ai ? ai.getTestResult() : null;
	}

	/** Résultats et décompte, en JSON : ce que lit l'appelant. */
	public static ObjectNode report(List<TestResult> results) {
		var json = Json.createObject();
		var array = json.putArray("results");
		var counts = new java.util.EnumMap<TestResult.Status, Integer>(TestResult.Status.class);
		long operations = 0;
		boolean ok = true;
		for (var result : results) {
			array.add(result.toJson());
			counts.merge(result.status(), 1, Integer::sum);
			operations += result.operations();
			ok &= result.status().ok;
		}
		var summary = json.putObject("summary");
		summary.put("tests", results.size());
		for (var status : TestResult.Status.values()) summary.put(status.name().toLowerCase(), counts.getOrDefault(status, 0));
		summary.put("operations", operations);
		// Un lancement qui n'a lancé aucun test n'a rien prouvé
		summary.put("ok", ok && !results.isEmpty());
		return json;
	}
}
