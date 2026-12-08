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
		// L'instance d'une classe de l'expéditeur arrive chez un lecteur qui n'a pas cette classe :
		// un objet anonyme de tous ses champs, privés compris
		attachAI(sender, 4, "class Base { x = [1] }\n"
			+ "class Plan extends Base { private y = 2 }\n"
			+ "global plan = null;\n"
			+ "if (plan == null) { plan = new Plan(); sendTo(getNearestEnemy(), 1, [plan]); }\n"
			+ "setRegister('s', '' + count(plan.x));");
		attachAI(receiver, 4, "for (var m in getMessages()) {\n"
			+ "  var p = m[2][0];\n"
			+ "  if (getRegister('r') == null) setRegister('r', p.x + ',' + p.y + ',' + (p.class == Object) + ',' + string(p));\n"
			+ "  push(p.x, 9);\n"
			+ "}");
		runFight();

		Assert.assertEquals("[1],2,true,{x: [1], y: 2}", receiver.getRegister("r"));
		Assert.assertEquals("1", sender.getRegister("s"));
	}

	@Test
	public void mapKeysAreCopied() throws Exception {
		// Une clé tableau est copiée comme les valeurs : le lecteur qui la modifie ne touche pas
		// celle de l'expéditeur
		attachAI(sender, 4, "global key = null;\n"
			+ "if (key == null) { key = [1]; sendTo(getNearestEnemy(), 1, [key: 'v']); }\n"
			+ "setRegister('s', '' + count(key));");
		attachAI(receiver, 4, "for (var m in getMessages()) {\n"
			+ "  for (var k : var v in m[2]) { push(k, 9); setRegister('r', '' + count(k)); }\n"
			+ "}");
		runFight();

		Assert.assertEquals("2", receiver.getRegister("r"));
		Assert.assertEquals("1", sender.getRegister("s"));
	}

	@Test
	public void classInstanceFieldsAreCopied() throws Exception {
		// Même IA des deux côtés : chacune a la classe, l'instance reçue est une copie dont les
		// champs ne sont pas ceux de l'expéditeur
		var file = newAIFile("class Plan { a = [1] }\n"
			+ "global plan = null;\n"
			+ "if (plan == null) { plan = new Plan(); sendTo(getNearestEnemy(), 1, plan); }\n"
			+ "for (var m in getMessages()) { var p = m[2]; if (p instanceof Plan) push(p.a, 9); }\n"
			+ "setRegister('s', '' + count(plan.a));", 1, 4);
		attachAI(sender, file);
		attachAI(receiver, file);
		runFight();

		Assert.assertEquals("1", sender.getRegister("s"));
		Assert.assertEquals("1", receiver.getRegister("s"));
	}

	@Test
	public void idsOutsideIntRangeDesignateNobody() throws Exception {
		// 2^32 + son id ne désigne pas soi-même (ni personne) ; un auteur réel se lit comme un entier
		attachAI(sender, 4, "setRegister('s', '' + sendTo(getEntity() + 4294967296, 1, 1) + ','\n"
			+ "  + sendTo(getNearestEnemy() + 4294967296, 1, 1) + ','\n"
			+ "  + getMessageAuthor([1.5, 2.5, 3]) + ',' + getMessageType([1.5, 2.5, 3]) + ','\n"
			+ "  + getLeekID(getEntity() + 4294967296));");
		attachAI(receiver, 4, "");
		runFight();

		Assert.assertEquals("false,false,1,2,null", sender.getRegister("s"));
	}
}
