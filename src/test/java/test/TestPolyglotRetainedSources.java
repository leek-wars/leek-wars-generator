package test;

import java.util.HashMap;
import java.util.Map;

import org.graalvm.polyglot.Source;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.RetainedSources;
import com.leekwars.generator.polyglot.RetainedSources.Role;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;

/**
 * Le code des IA JS/TS/Python gardé d'un combat à l'autre (RetainedSources) : il ne doit changer ni ce qu'elles
 * jouent, ni leurs opérations, ni survivre à une modification, et rester borné.
 */
public class TestPolyglotRetainedSources extends FightTestBase {

	private static final int OWNER = 1;

	private final Map<String, String> files = new HashMap<>();
	private int previousMax;
	private Leek leek1;
	private long operations;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "Gardé");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, defaultLeek(2, "Autre"));
	}

	@Before
	public void forgetOtherTests() {
		previousMax = RetainedSources.reset(16);
	}

	@After
	public void restore() {
		LeekScript.resetFileSystem();
		RetainedSources.reset(previousMax);
	}

	/** Deux tours de l'IA dans un combat neuf, construite comme en prod ; rend la valeur lue dans le registre « r ». */
	private String fight(String path, int owner) throws Exception {
		setUp();
		initFightOnly();
		var file = new AIFile(path, files.get(path), 1L, 4, owner, false);
		attachAI(leek1, file);
		LeekScript.setFileSystem(new TestPolyglotMultiFile.MemFileSystem(owner, files));
		try {
			var ai = EntityAI.build(generator, file, leek1);
			operations = 0;
			for (int turn = 1; turn <= 2; turn++) {
				ai.resetCounter();
				ai.runTurn(turn);
				operations += ai.operations();
			}
			return leek1.getRegister("r");
		} finally {
			fight.closePolyglotSandbox();
		}
	}

	private String fight(String path) throws Exception {
		return fight(path, OWNER);
	}

	private static final String LOOP = "var s = 0; for (var i = 0; i < 2000; i++) s += i % 7;";

	@Test
	public void modulesPlayTheSameWithTheSameOperations() throws Exception {
		files.put("lib/calc.mjs", "export function calc() { " + LOOP + " return s; }\n");
		files.put("main.mjs", "import { calc } from './lib/calc.mjs';\nlet n = 0;\nexport function turn() { n += calc(); Registers.set('r', '' + n); }\n");
		String cold = fight("main.mjs");
		long coldOperations = operations;
		Assert.assertEquals("11990", cold);
		Assert.assertEquals("état du module neuf à chaque combat", cold, fight("main.mjs"));
		Assert.assertEquals("mêmes opérations", coldOperations, operations);
		Assert.assertEquals(1, RetainedSources.players());
	}

	@Test
	public void scriptsPlayTheSameWithTheSameOperations() throws Exception {
		files.put("flat.js", LOOP + " Registers.set('r', '' + s);\n");
		files.put("flat.py", "s = 0\nfor i in range(2000):\n    s += i % 7\nRegisters.set('r', str(s))\n");
		for (String path : new String[] { "flat.js", "flat.py" }) {
			Assert.assertEquals("5995", fight(path));
			long coldOperations = operations;
			Assert.assertEquals("5995", fight(path));
			Assert.assertEquals("mêmes opérations : " + path, coldOperations, operations);
		}
		Assert.assertEquals(2, RetainedSources.players());
	}

	@Test
	public void editedFilesAreReloaded() throws Exception {
		files.put("lib.mjs", "export const v = 'avant';\n");
		files.put("main.mjs", "import { v } from './lib.mjs';\nexport function turn() { Registers.set('r', v); }\n");
		files.put("flat.js", "Registers.set('r', 'avant');\n");
		files.put("flat.py", "Registers.set('r', 'avant')\n");
		String[] ais = { "main.mjs", "flat.js", "flat.py" };
		for (var ai : ais) Assert.assertEquals("avant", fight(ai));
		files.replaceAll((path, code) -> code.replace("avant", "apres"));
		for (var ai : ais) Assert.assertEquals(ai, "apres", fight(ai));
	}

	@Test
	public void samePathOfTwoFarmersStaysApart() throws Exception {
		files.put("main.mjs", "export function turn() { Registers.set('r', 'un'); }\n");
		Assert.assertEquals("un", fight("main.mjs", 1));
		files.put("main.mjs", "export function turn() { Registers.set('r', 'deux'); }\n");
		Assert.assertEquals("deux", fight("main.mjs", 2));
		files.put("main.mjs", "export function turn() { Registers.set('r', 'un'); }\n");
		Assert.assertEquals("un", fight("main.mjs", 1));
		Assert.assertEquals(2, RetainedSources.players());
	}

	/** Le gain tient à cela : GraalVM interne les sources égales, donc en tenir une fait resservir le MÊME objet au combat suivant. */
	@Test
	public void equalSourcesAreTheSameObject() {
		Source kept = RetainedSources.keep("js:1:a.js", Role.ENTRY, Source.create("js", "function turn() {}"));
		Assert.assertSame(kept, Source.create("js", new String("function turn() {}")));
		Assert.assertNotSame("fichier modifié", kept, Source.create("js", "function turn() { }"));

		Source prelude = PolyglotEntityAI.preludeSource("js", "test-retained", "1");
		Assert.assertSame(prelude, PolyglotEntityAI.preludeSource("js", "test-retained", new String("1")));
	}

	@Test
	public void theNumberOfRetainedAIsIsBounded() throws Exception {
		RetainedSources.reset(2);
		for (int i = 0; i < 4; i++) {
			files.put("ai" + i + ".js", "function turn() { Registers.set('r', '" + i + "'); }\n");
			Assert.assertEquals("" + i, fight("ai" + i + ".js"));
			Assert.assertEquals(Math.min(i + 1, 2), RetainedSources.players());
		}
		RetainedSources.reset(0);
		Assert.assertEquals("une IA non gardée joue pareil", "3", fight("ai3.js"));
		Assert.assertEquals(0, RetainedSources.players());
	}
}
