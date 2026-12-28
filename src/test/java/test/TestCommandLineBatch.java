package test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.leekwars.generator.util.Json;

import tools.jackson.databind.node.ObjectNode;

/** `--batch` : plusieurs combats dans une JVM, chacun identique au même combat joué seul. */
public class TestCommandLineBatch {

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private record Run(int code, String out, String err) {}

	private Run main(String... args) throws Exception {
		var command = new ArrayList<String>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
			"-Xmx300m", "-XX:+UseSerialGC", "--add-exports", "java.base/jdk.internal.vm=ALL-UNNAMED",
			"--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED", "--add-opens", "java.base/java.lang=ALL-UNNAMED",
			"-cp", System.getProperty("java.class.path"), "com.leekwars.Main", "--nocache"));
		command.addAll(List.of(args));
		var out = folder.newFile();
		var err = folder.newFile();
		int code = new ProcessBuilder(command).redirectOutput(out).redirectError(err).start().waitFor();
		return new Run(code, Files.readString(out.toPath()), Files.readString(err.toPath()));
	}

	private Path scenario(String name, int seed) throws Exception {
		return scenario(name, seed, null);
	}

	/** Le scénario d'exemple, joué par `ai` s'il est donné (chemin absolu). */
	private Path scenario(String name, int seed, Path ai) throws Exception {
		var scenario = Json.parseObject(Files.readString(Path.of("test/scenario/scenario1.json")));
		scenario.put("random_seed", seed);
		if (ai != null) {
			for (var team : scenario.get("entities")) {
				for (var entity : team) ((ObjectNode) entity).put("ai", ai.toString());
			}
		}
		return Files.writeString(folder.getRoot().toPath().resolve(name + ".json"), scenario.toString());
	}

	private Path ai(String folderName, String code) throws Exception {
		var directory = Files.createDirectories(folder.getRoot().toPath().resolve(folderName));
		return Files.writeString(directory.resolve("main.leek"), code);
	}

	private Path report(String name) {
		return folder.getRoot().toPath().resolve(name + ".out");
	}

	/** Les actions du combat et son gagnant : le reste du rapport contient des durées. */
	private static String fight(String report) {
		var json = Json.parseObject(report);
		return json.get("fight").get("actions") + " " + json.get("winner") + " " + json.get("duration");
	}

	@Test
	public void sameFightsAsAlone() throws Exception {
		var names = List.of("a", "b", "c", "d");
		var files = new ArrayList<String>();
		for (int i = 0; i < names.size(); i++) files.add(scenario(names.get(i), 100 + i).toString());
		var list = folder.newFile().toPath();
		Files.write(list, files);

		var batch = main("--batch", "--jobs=2", "@" + list);
		assertEquals(batch.err(), 0, batch.code());
		assertEquals("rien sur la sortie standard", "", batch.out());
		for (int i = 0; i < names.size(); i++) {
			var alone = main(files.get(i));
			assertEquals(alone.err(), 0, alone.code());
			assertEquals(names.get(i), fight(alone.out()), fight(Files.readString(report(names.get(i)))));
		}
	}

	@Test
	public void ramNotCounted() throws Exception {
		var alone = main(scenario("a", 7).toString());
		var batch = main("--batch", "--noram", folder.getRoot().toPath().resolve("a.json").toString());
		assertEquals(batch.err(), 0, batch.code());
		assertEquals(fight(alone.out()), fight(Files.readString(report("a"))));
	}

	/** Deux dossiers d'IA aux mêmes noms de fichiers : chaque combat lit les siens, includes compris, comme joué seul. */
	@Test
	public void eachFightKeepsItsRoot() throws Exception {
		var one = scenario("one", 5, ai("one", "include('part.leek'); say(text());"));
		var two = scenario("two", 5, ai("two", "include('part.leek'); say(text());"));
		Files.writeString(folder.getRoot().toPath().resolve("one/part.leek"), "function text() { return 'un'; }");
		Files.writeString(folder.getRoot().toPath().resolve("two/part.leek"), "function text() { return 'deux'; }");
		var batch = main("--batch", "--jobs=2", one.toString(), two.toString());
		assertEquals(batch.err(), 0, batch.code());
		var reportOne = Files.readString(report("one"));
		var reportTwo = Files.readString(report("two"));
		assertTrue(reportOne, reportOne.contains("\"un\""));
		assertTrue(reportTwo, reportTwo.contains("\"deux\""));
		assertEquals(fight(main(one.toString()).out()), fight(reportOne));
		assertEquals(fight(main(two.toString()).out()), fight(reportTwo));
	}

	/** Sans cache non plus, un message garde la ligne de l'IA qui l'écrit. */
	@Test
	public void messagesKeepTheirLine() throws Exception {
		var file = scenario("a", 1, ai("lines", "var a = 1;\n\ndebug('ici');")).toString();
		assertTrue(main(file).out().contains("\"ici\",-1,\"main.leek\",3]"));
		assertEquals(0, main("--batch", file).code());
		assertTrue(Files.readString(report("a")).contains("\"ici\",-1,\"main.leek\",3]"));
	}

	/** Les rapports laissés sous la racine des IA ne sont pas lus comme du LeekScript. */
	@Test
	public void oldReportsAreNotCompiled() throws Exception {
		var file = scenario("a", 1, ai("reports", "say('ici');")).toString();
		var old = folder.getRoot().toPath().resolve("reports/old.out");
		Files.writeString(old, "include('main.leek')");
		// L'heure de dernière lecture, à zéro : elle ne bouge que si le fichier est lu
		var never = java.nio.file.attribute.FileTime.fromMillis(0);
		Files.setAttribute(old, "lastAccessTime", never);
		var alone = main(file);
		assertEquals(alone.err(), 0, alone.code());
		assertEquals("rapport lu", never, Files.getAttribute(old, "lastAccessTime"));
	}

	/** Le scénario d'exemple se joue sans erreur d'IA (1002). */
	@Test
	public void sampleScenarioPlays() throws Exception {
		var run = main("test/scenario/scenario1.json");
		assertEquals(run.err(), 0, run.code());
		assertFalse(run.out(), run.out().contains("[1002,"));
	}

	/** Un scénario donné deux fois ne se joue qu'une fois (son rapport n'a qu'une place). */
	@Test
	public void sameScenarioTwice() throws Exception {
		var file = scenario("a", 1).toString();
		var run = main("--batch", "--jobs=2", file, file);
		assertEquals(run.err(), 0, run.code());
		assertTrue(Files.exists(report("a")));
	}

	/** Une IA hors de `--root` n'arrête que son combat. */
	@Test
	public void outsideRoot() throws Exception {
		var inside = scenario("inside", 1, ai("in", "say('dedans');"));
		var outside = scenario("outside", 1, ai("out", "say('dehors');"));
		var run = main("--batch", "--root=" + folder.getRoot().toPath().resolve("in"), outside.toString(), inside.toString());
		assertEquals(1, run.code());
		assertTrue(run.err(), run.err().contains("outside.json"));
		assertTrue(Files.exists(report("inside")));
		assertFalse(Files.exists(report("outside")));
	}

	/** Un scénario illisible ne fait pas perdre les autres, et se voit au code de sortie. */
	@Test
	public void badScenarioDoesNotStopTheBatch() throws Exception {
		var good = scenario("good", 1);
		var bad = Files.writeString(folder.getRoot().toPath().resolve("bad.json"), "{");
		var run = main("--batch", bad.toString(), good.toString());
		assertEquals(1, run.code());
		assertTrue(run.err(), run.err().contains("bad.json"));
		assertTrue(Files.exists(report("good")));
		assertFalse(Files.exists(report("bad")));
	}

	@Test
	public void badCommandLine() throws Exception {
		var file = scenario("a", 1).toString();
		assertEquals(2, main("--batch", "--jobs=0", file).code());
		assertEquals(2, main("--jobs=2", file).code());
		assertEquals(2, main("--batch", "--analyze", file).code());
	}
}
