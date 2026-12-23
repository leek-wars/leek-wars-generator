package test;

import java.util.ArrayList;
import java.util.List;

import org.graalvm.polyglot.Context;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.leekwars.generator.polyglot.PolyglotSandbox;

/** Répartition des combats entre plusieurs isolates JS (POLYGLOT_JS_ISOLATES). */
public class TestPolyglotIsolates {

	private int js, js2;
	private final List<PolyglotSandbox> fillers = new ArrayList<>();

	@Before
	public void twoIsolates() {
		PolyglotSandbox.setJsIsolates(2);
		balance();
		js = live("js");
		js2 = live("js#2");
	}

	/**
	 * D'autres tests de la même JVM peuvent avoir laissé des sandboxes ouverts : on en ouvre jusqu'à ce qu'un js#2 suive
	 * un js, ce qui met les deux isolates à égalité, puis on compte les contextes en écarts.
	 */
	private void balance() {
		boolean afterFirst = false;
		while (true) {
			int before = live("js#2");
			PolyglotSandbox filler = new PolyglotSandbox("js");
			fillers.add(filler);
			filler.createContext("js");
			boolean second = live("js#2") > before;
			if (second && afterFirst) return;
			afterFirst = !second;
		}
	}

	@After
	public void oneIsolate() {
		fillers.forEach(PolyglotSandbox::close);
		PolyglotSandbox.setJsIsolates(1);
	}

	private static int live(String isolate) {
		return PolyglotSandbox.liveContexts().getOrDefault(isolate, 0);
	}

	private void assertLive(int first, int second) {
		Assert.assertEquals("contextes de js", js + first, live("js"));
		Assert.assertEquals("contextes de js#2", js2 + second, live("js#2"));
	}

	@Test
	public void fightsGoToTheLeastBusyIsolate() {
		try (PolyglotSandbox first = new PolyglotSandbox("js"); PolyglotSandbox third = new PolyglotSandbox("js")) {
			try (PolyglotSandbox second = new PolyglotSandbox("js")) {
				first.createContext("js");
				assertLive(1, 0);
				// Tous les contextes d'un combat restent dans son isolate, même le moins libre des deux
				first.createContext("js");
				assertLive(2, 0);
				Context other = second.createContext("js");
				assertLive(2, 1);
				Assert.assertEquals(3, other.eval("js", "1 + 2").asInt());
			}
			assertLive(2, 0);
			// La place rendue par le combat fini est reprise
			third.createContext("js");
			assertLive(2, 1);
		}
		assertLive(0, 0);
	}

	@Test
	public void secondIsolateIsUsable() {
		try (PolyglotSandbox first = new PolyglotSandbox("js"); PolyglotSandbox second = new PolyglotSandbox("js")) {
			first.createContext("js");
			second.createContext("js");
			Assert.assertNotNull("compteur d'opérations du second isolate",
				PolyglotSandbox.statementCounterBinding(second.createContext("js")));
			Assert.assertFalse("sonde du second isolate", PolyglotSandbox.probeIsolateAfterOutOfMemory("js#2", new RuntimeException("test"), 0));
		}
		assertLive(0, 0);
	}

	@Test
	public void ramOfAnAIDoesNotDependOnTheNumberOfIsolates() {
		long before = PolyglotSandbox.maxContextHeap("js");
		PolyglotSandbox.setJsIsolates(4);
		Assert.assertEquals(before, PolyglotSandbox.maxContextHeap("js"));
	}
}
