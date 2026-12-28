package test;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.Leek;

/**
 * RAM d'une IA en combat, mesurée en fin de tour par un parcours de ses valeurs (AI.ramSegment) : ce que le moteur garde
 * pour elle compte aussi.
 */
public class TestRamSegments extends FightTestBase {

	/** Assez de déchets pour qu'un parcours ait lieu en fin de tour (plus de 1/8 de la limite). */
	private static final String GARBAGE = "for (var i = 0; i < 40; i++) { var t = []; fill(t, i, 1000) }\n";
	private static final int LIMIT = 200_000;

	private Leek leek1, leek2;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "A");
		leek2 = defaultLeek(2, "B");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
	}

	/** RAM des valeurs de l'IA, sans son code. */
	private static long values(EntityAI ai) {
		return ai.getUsedRAM() - ai.getCodeRAM();
	}

	private EntityAI ai(Leek leek) {
		var ai = EntityAI.build(generator, (leekscript.compiler.AIFile) leek.getAIFile(), leek);
		leek.setAI(ai);
		ai.setMaxRAM((int) ai.getCodeRAM() + LIMIT);
		return ai;
	}

	@Test
	public void unreadMessageCountsForItsSender() throws Exception {
		attachAI(leek1, 4, "global sent = false; if (!sent) { sent = true; var big = []; fill(big, 1, 5000); sendTo(getNearestEnemy(), 1, big) }\n" + GARBAGE);
		attachAI(leek2, 4, GARBAGE);
		initFightOnly();
		var sender = ai(leek1);
		var receiver = ai(leek2);

		sender.runTurn(1);
		Assert.assertEquals("dans la boîte du destinataire, payé par l'expéditeur", 5011, values(sender));
		receiver.runTurn(1);
		Assert.assertEquals("un message reçu ne prend pas la RAM du destinataire", 0, values(receiver));
		sender.runTurn(2);
		Assert.assertEquals("boîte vidée", 0, values(sender));
	}

	@Test
	public void hookEndsLikeATurn() throws Exception {
		attachAI(leek1, 4, "global kept = null; function beforeFight() { kept = [1, 2, 3]; " + GARBAGE + " }");
		attachAI(leek2, 4, "");
		initFightOnly();
		var ai = ai(leek1);

		ai.runHook("beforeFight", EntityAI.HookPhase.BEFORE_FIGHT);
		Assert.assertEquals(14, values(ai));
	}
}
