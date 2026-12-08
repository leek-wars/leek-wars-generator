package test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.leek.Leek;

import leekscript.compiler.AIFile;

/**
 * Le compilateur LeekScript est récursif : une expression imbriquée très profondément faisait
 * déborder la pile, et le StackOverflowError tombait jusqu'au worker. Il la refuse maintenant
 * à l'analyse (NESTING_TOO_DEEP), même sur une petite pile : une erreur du joueur, pas une
 * erreur serveur, et seule l'IA fautive est invalide.
 */
public class TestCompileStackOverflow extends FightTestBase {

	private Leek leek1, leek2, leek3;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "A");
		leek2 = defaultLeek(2, "B");
		leek3 = defaultLeek(3, "C");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
		fight.getState().addEntity(0, leek3);
	}

	/**
	 * Pile du thread qui compile. Explicite et petite : 50 000 termes la débordent à coup sûr,
	 * quelle que soit la pile par défaut du thread de test (-Xss, JVM, plateforme).
	 */
	private static final long SMALL_STACK_BYTES = 512 * 1024;

	/** Exécute `action` dans un thread à pile de {@link #SMALL_STACK_BYTES} et relance son échec. */
	private static void runWithSmallStack(ThrowingRunnable action) throws Exception {
		var failure = new AtomicReference<Throwable>();
		Thread thread = new Thread(null, () -> {
			try {
				action.run();
			} catch (Throwable t) {
				failure.set(t);
			}
		}, "small-stack", SMALL_STACK_BYTES);
		thread.start();
		thread.join();
		Throwable t = failure.get();
		if (t instanceof Exception e) throw e;
		if (t instanceof Error e) throw e;
	}

	private static String deepExpression() {
		StringBuilder code = new StringBuilder("setRegister('ran', '1'); var x = 1");
		for (int i = 0; i < 50_000; i++) code.append(" + 1");
		return code.append(";").toString();
	}

	private static long countOverflows(List<Throwable> reported) {
		return reported.stream().filter(e -> e instanceof StackOverflowError).count();
	}

	/** À l'analyse (sauvegarde dans l'éditeur, via le démon) : l'erreur du joueur, aucune erreur serveur. */
	@Test
	public void deepExpressionAnalyzeReturnsNestingError() throws Exception {
		AIFile file = newAIFile(deepExpression(), 1);
		var reported = captureReportedErrors(() -> runWithSmallStack(() -> {
			var result = generator.analyzeAI(file, 0);
			Assert.assertFalse(result.success);
			Assert.assertEquals(leekscript.common.Error.NESTING_TOO_DEEP.ordinal(), result.informations.get(0).get(6).asInt());
		}));
		Assert.assertEquals("aucune erreur serveur : " + reported, 0, countOverflows(reported));
	}

	/** Téléchargement de l'IA fusionnée (includes) : un message, pas d'exception. */
	@Test
	public void deepExpressionDownloadReturnsMessage() throws Exception {
		AIFile file = newAIFile(deepExpression(), 1);
		var merged = new AtomicReference<String>();
		runWithSmallStack(() -> merged.set(generator.downloadAI(file)));
		Assert.assertTrue(merged.get(), merged.get().contains("NESTING_TOO_DEEP"));
	}

	/** Deux entités partagent l'IA fautive : elles seules sont invalides, et le joueur lit pourquoi. */
	@Test
	public void deepExpressionInvalidatesOnlyItsAI() throws Exception {
		AIFile deep = newAIFile(deepExpression(), leek1.getId());
		attachAI(leek1, deep);
		attachAI(leek3, deep);
		attachAI(leek2, "setRegister('ran', '1');");

		var reported = captureReportedErrors(() -> runWithSmallStack(this::runFight));

		Assert.assertNull("l'IA qui ne compile pas n'a pas joué", leek1.getRegister("ran"));
		Assert.assertNull("l'IA qui ne compile pas n'a pas joué (2e entité)", leek3.getRegister("ran"));
		Assert.assertEquals("l'autre IA a joué son combat", "1", leek2.getRegister("ran"));
		Assert.assertEquals("aucune erreur serveur : " + reported, 0, countOverflows(reported));
		Assert.assertTrue("le joueur lit la cause", farmerLog.toJSON().toString().contains("NESTING_TOO_DEEP"));
	}
}
