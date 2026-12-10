package test;

import java.util.Map;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.leek.Leek;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;

/**
 * Journal de debug des IA JS/TS et Python : System.usedDebug et System.maxDebug valent getUsedDebug()
 * et getMaxDebug() de LeekScript (un message compte 20 en plus de son texte).
 */
public class TestPolyglotDebugBudget extends FightTestBase {

	private static final Map<String, String> CODE = Map.of(
		"", "debug('abc') return [getUsedDebug(), getMaxDebug()]",
		".ts", "function turn(): number[] { Debug.log('abc'); return [System.usedDebug, System.maxDebug]; }",
		".js", "function turn() { Debug.log('abc'); return [System.usedDebug, System.maxDebug]; }",
		".py", "def turn():\n    Debug.log('abc')\n    return [System.usedDebug, System.maxDebug]\n");

	private Leek leek;

	@Override
	protected void createLeeks() {
		leek = defaultLeek(1, "Debug");
		fight.getState().addEntity(0, leek);
		fight.getState().addEntity(1, defaultLeek(2, "Dummy"));
	}

	@After
	public void closeContexts() {
		fight.closePolyglotSandbox();
	}

	private String run(String extension) throws Exception {
		AIFile file = new AIFile("debug_" + System.nanoTime() + extension, CODE.get(extension), System.currentTimeMillis(), LeekScript.LATEST_VERSION, leek.getId(), false);
		attachAI(leek, file);
		var ai = EntityAI.build(generator, file, leek);
		leek.setAI(ai);
		// Un journal neuf par langue : le budget est celui de l'éleveur, il s'accumulerait
		ai.setLogs(new LeekLog(new FarmerLog(fight, 0), leek));
		return ai.string(ai.runIA());
	}

	@Test
	public void debugBudgetIsTheSameInEveryLanguage() throws Exception {
		initFightOnly();
		String expected = "[23, " + FarmerLog.MAX_LENGTH + "]";
		Assert.assertEquals(expected, run(""));
		Assert.assertEquals(expected, run(".ts"));
		Assert.assertEquals(expected, run(".js"));
		Assert.assertEquals(expected, run(".py"));
	}
}
