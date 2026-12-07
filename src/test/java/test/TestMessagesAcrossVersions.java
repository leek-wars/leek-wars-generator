package test;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.leek.Leek;

/**
 * Un message passe d'une IA à l'autre, et les deux peuvent tourner dans des versions
 * différentes de LeekScript : le destinataire reçoit des tableaux de SA version, que ses
 * fonctions acceptent (count() refusait un tableau LS1 dans une IA LS4).
 */
public class TestMessagesAcrossVersions extends FightTestBase {

	private Leek sender;
	private Leek receiver;

	@Override
	protected void createLeeks() {
		sender = defaultLeek(1, "Expediteur");
		receiver = defaultLeek(2, "Destinataire");
		fight.getState().addEntity(0, sender);
		fight.getState().addEntity(1, receiver);
	}

	/** Valeur du registre `r` du destinataire à la fin du combat. */
	private String result() {
		var registers = registerStore.get(receiver.getId());
		Assert.assertNotNull("le destinataire n'a rien reçu", registers);
		return registers;
	}

	@Test
	public void legacyArraysBecomeArraysAndMapsInV4() throws Exception {
		attachAI(sender, 1, "sendTo(getNearestEnemy(), 1, [\"CHANSON\", [19, 0]]);\n"
			+ "sendTo(getNearestEnemy(), 2, [\"a\": 1, \"b\": [5]]);");
		attachAI(receiver, 4, "var r = '';\n"
			+ "for (var m in getMessages()) {\n"
			+ "  var p = m[2];\n"
			+ "  if (m[1] == 1) r += count(p) + ',' + count(p[1]) + ',' + p[0] + ',' + (p instanceof Array) + ';';\n"
			+ "  else r += (p instanceof Map) + ',' + p['a'] + ',' + count(p['b']) + ';';\n"
			+ "}\n"
			+ "if (r != '') setRegister('r', r);");
		runFight();

		Assert.assertTrue(result(), result().contains("2,2,CHANSON,true;true,1,1;"));
	}

	@Test
	public void arraysAndMapsBecomeLegacyArraysInV1() throws Exception {
		attachAI(sender, 4, "sendTo(getNearestEnemy(), 1, ['CHANSON', [19, 0]]);\n"
			+ "sendTo(getNearestEnemy(), 2, ['k': [7, 8]]);\n"
			// Clés qu'un tableau LS1-3 normalise : null → 0, réel → entier
			+ "sendTo(getNearestEnemy(), 3, [null: 1, 1.5: 2, 'x': 3]);");
		attachAI(receiver, 1, "var r = \"\";\n"
			+ "for (var m in getMessages()) {\n"
			+ "  var p = m[2];\n"
			+ "  if (m[1] == 1) { r = r + count(p) + \",\" + count(p[1]) + \";\"; }\n"
			+ "  else if (m[1] == 2) { r = r + count(p[\"k\"]) + \";\"; }\n"
			+ "  else { r = r + count(p) + \",\" + p[0] + \",\" + p[1] + \",\" + p[\"x\"] + \";\"; }\n"
			+ "}\n"
			+ "if (r != \"\") { setRegister(\"r\", r); }");
		runFight();

		Assert.assertTrue(result(), result().contains("2,2;2;3,1,2,3;"));
	}

	@Test
	public void messagesAreDeepCopies() throws Exception {
		// Un message est un instantané pris à l'envoi : l'expéditeur qui modifie ensuite ses
		// structures ne change pas le message, et le lecteur qui modifie le sien ne change rien
		// chez l'expéditeur
		attachAI(sender, 4, "global plan = null;\n"
			+ "if (plan == null) { plan = [[1]]; sendTo(getNearestEnemy(), 1, plan); plan[0][0] = 2; }\n"
			+ "setRegister('s', '' + plan[0][0]);");
		attachAI(receiver, 4, "for (var m in getMessages()) {\n"
			+ "  var p = m[2];\n"
			+ "  if (getRegister('r') == null) setRegister('r', '' + p[0][0]);\n"
			+ "  p[0][0] = 99;\n"
			+ "}");
		runFight();

		Assert.assertEquals("1", receiver.getRegister("r"));
		Assert.assertEquals("2", sender.getRegister("s"));
	}

	@Test
	public void classInstanceReachesAnotherAI() throws Exception {
		// L'instance d'une classe de l'expéditeur arrive chez un lecteur qui n'a pas cette classe
		attachAI(sender, 4, "class Plan { x = 1 }\n"
			+ "sendTo(getNearestEnemy(), 1, [new Plan()]);");
		attachAI(receiver, 4, "for (var m in getMessages()) {\n"
			+ "  var p = m[2][0];\n"
			+ "  if (p != null && getRegister('r') == null) setRegister('r', '' + p.x);\n"
			+ "}");
		runFight();

		Assert.assertEquals("1", receiver.getRegister("r"));
	}
}
