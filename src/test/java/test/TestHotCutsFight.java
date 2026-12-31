package test;

import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.FightConstants;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.leek.Leek;

import leekscript.compiler.AIFile;
import leekscript.compiler.HotCuts;
import leekscript.compiler.bytecode.BytecodeBackend;
import leekscript.runner.AI;

/** Une IA découpée parce qu'elle coûte cher (cf HotCuts) joue les mêmes combats, et ne change pas de version en plein combat. */
public class TestHotCutsFight extends FightTestBase {

	/** Une fonction de plus de 8 000 octets, jouée par le poireau et par son bulbe. */
	private static final AIFile FILE = newAIFile("function f(v) { var r = []\n"
		+ IntStream.range(0, 900).mapToObj(i -> "if (v & " + (1L << i % 30) + ") push(r, " + i + ")\n").collect(Collectors.joining())
		+ "return count(r) }\n"
		+ summonBulbAtTurn(2, "for (var n = 0; n < 20; n++) f(n) say('bulbe ' + f(getTurn()))")
		+ "for (var i = 0; i < 40; i++) f(i)\n"
		+ "say(f(getTurn() + getLife()))\nmoveToward(getNearestEnemy())\nif (getTurn() == 5) { var x = null; x.y = f(3) }", 1);

	private Leek leek1, leek2;

	@Override
	protected void createLeeks() {
		leek1 = summonerLeek(1, "A");
		leek2 = summonerLeek(2, "B");
		for (var leek : new Leek[] { leek1, leek2 }) leek.addChip(Chips.getChip(FightConstants.CHIP_PUNY_BULB.getIntValue()));
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
	}

	@After
	public void disable() {
		HotCuts.set(null);
	}

	/** Les actions, les journaux et les opérations d'un combat neuf. */
	private String play() throws Exception {
		setUp();
		fight.getState().seed(42);
		attachAI(leek1, FILE);
		attachAI(leek2, FILE);
		runFight();
		Assert.assertSame("une seule version par combat", leek1.getAI().getClass(), leek2.getAI().getClass());
		return fight.getState().getActions().toJSON().get("actions") + "\n" + farmerLog.toJSON() + "\n" + leek1.getTotalOperations() + " " + leek2.getTotalOperations();
	}

	private boolean isCut() {
		return Arrays.stream(leek1.getAI().getClass().getDeclaredMethods()).anyMatch(method -> method.getName().startsWith(AI.CUT));
	}

	/** (Le délai donne au test son propre fil : le backend et la version des combats n'y restent pas.) */
	@Test(timeout = 120_000)
	public void sameFightOnceCut() throws Exception {
		BytecodeBackend.override.set(true);
		var expected = play();
		Assert.assertTrue(expected, expected.contains("bulbe"));
		HotCuts.set(new HotCuts.Settings(1, 100_000_000, 20, 20));
		long before = HotCuts.count();
		while (HotCuts.count() == before) {
			Assert.assertEquals(expected, play());
			// (le découpage a pu finir juste avant le début de ce combat)
			if (HotCuts.count() == before) Assert.assertFalse(isCut());
		}
		Assert.assertEquals(expected, play());
		Assert.assertTrue(isCut());
	}
}
