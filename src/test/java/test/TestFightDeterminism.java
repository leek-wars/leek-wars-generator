package test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.Censorship;
import com.leekwars.generator.attack.EntityState;
import com.leekwars.generator.leek.Leek;

/** Même graine, même combat : ce qui ne doit dépendre ni du processus ni du texte des messages. */
public class TestFightDeterminism extends FightTestBase {

	private Leek leek1;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "A");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, defaultLeek(2, "B"));
	}

	@Test
	public void statesIterateInOrdinalOrder() throws Exception {
		initFightOnly();
		leek1.addState(EntityState.AMPUTATED);
		leek1.addState(EntityState.ROOTED);
		leek1.addState(EntityState.RESURRECTED);
		List<EntityState> order = new ArrayList<>(leek1.getStates());
		Assert.assertEquals(List.of(EntityState.RESURRECTED, EntityState.ROOTED, EntityState.AMPUTATED), order);
	}

	@Test
	public void censorshipDoesNotDrawFromFightRandom() throws Exception {
		initFightOnly();
		Censorship.setSwearWords(new HashSet<>(Set.of("zut")));
		try {
			fight.getState().seed(42);
			String a = Censorship.checkString(fight, "Oh zut, ZUT alors");
			double next = fight.getState().getRandom().getDouble();

			fight.getState().seed(42);
			Assert.assertEquals("le tirage suivant ne dépend pas du message", fight.getState().getRandom().getDouble(), next, 0.0);

			Assert.assertTrue(a, a.matches("Oh [*&@#!]{3}, [*&@#!]{3} alors"));
			Assert.assertEquals("même graine, même masque", a, Censorship.checkString(fight, "Oh zut, ZUT alors"));
			Assert.assertEquals("rien à masquer", "Oh zéro, alors", Censorship.checkString(fight, "Oh zéro, alors"));
		} finally {
			Censorship.setSwearWords(new HashSet<>());
		}
	}
}
