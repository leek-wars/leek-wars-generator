package test;

import java.lang.reflect.Method;
import java.util.Map;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.polyglot.PolyglotAPIBridge;
import com.leekwars.generator.polyglot.PolyglotEntityAI;
import com.leekwars.generator.polyglot.PolyglotSandbox;
import com.leekwars.generator.polyglot.TypeMarshaller;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.State;

import leekscript.compiler.AIFile;
import leekscript.compiler.LeekScript;
import leekscript.runner.values.FunctionLeekValue;

/**
 * API de combat ORIENTÉE OBJET (tranche 1 : me / Entity / Cell / Fight) pour les IA polyglot.
 * Couche guest au-dessus de l'API plate. On vérifie les lectures de propriétés (me.life, me.cell.x),
 * l'accès aux entités (Fight.getNearestEnemy() -> Entity), et un vrai combat où deux IA en API objet
 * se rapprochent (me.moveToward(enemy), me.cell.distance(enemy)).
 */
public class TestPolyglotObjectApi extends FightTestBase {

	private Leek leek1;
	private Leek leek2;

	// Stats de combat (PV modérés pour finir dans la limite de tours) + équipement complet :
	// permet de tester une vraie attaque écrite 100 % en API objet (me.useWeapon...).
	private static Leek combatLeek(int id, String name) {
		return new Leek(id, name, 0, 150, 1200, 18, 6, 450, 200, 300, 100, 100, 0, 0, 8, 64,
			0, false, 0, 0, "", 0, "", "", "", 0);
	}

	private void equipEverything(Leek leek) {
		for (com.leekwars.generator.FightConstants c : com.leekwars.generator.FightConstants.values()) {
			String n = c.name();
			try {
				if (n.startsWith("CHIP_")) {
					var chip = com.leekwars.generator.chips.Chips.getChip(c.getIntValue());
					if (chip != null) leek.addChip(chip);
				} else if (n.startsWith("WEAPON_")) {
					var w = com.leekwars.generator.weapons.Weapons.getWeapon(c.getIntValue());
					if (w != null) leek.addWeapon(w);
				}
			} catch (Exception ignore) {}
		}
	}

	@Override
	protected void createLeeks() {
		leek1 = combatLeek(1, "Obj1");
		leek2 = combatLeek(2, "Obj2");
		equipEverything(leek1);
		equipEverything(leek2);
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
	}

	/** IA polyglot câblée comme en combat (entité, logs, combat), prête à jouer un tour. */
	private PolyglotEntityAI newAI(PolyglotSandbox sb, String language, String source) {
		PolyglotEntityAI ai = new PolyglotEntityAI(language, source, sb);
		ai.setEntity(leek1);
		ai.setLogs(new LeekLog(farmerLog, leek1));
		ai.setFight(fight);
		return ai;
	}

	private Object eval(PolyglotSandbox sb, String src) throws Exception {
		// `me` n'est plus un global : on le lie depuis Fight.me (usage documenté) avant le snippet.
		return newAI(sb, "js", "var me = Fight.me; " + src).runIA();
	}

	@Test
	public void entityPropertiesReadState() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			Assert.assertEquals((long) leek1.getLife(), ((Number) eval(sb, "me.life;")).longValue());
			Assert.assertEquals((long) leek1.getStat(Entity.STAT_STRENGTH), ((Number) eval(sb, "me.strength;")).longValue());
			// me.cell.x == getCellX(getCell()) ; me est l'IA courante.
			Object cx = eval(sb, "me.cell.x;");
			Assert.assertNotNull(cx);
			// Fight.getNearestEnemy() renvoie une Entity dont l'id est le fid de leek2.
			Assert.assertEquals((long) leek2.getFId(), ((Number) eval(sb, "Fight.getNearestEnemy().id;")).longValue());
			// distance de me a l'ennemi : cohérente entre les deux chemins objet (cell.distance / Field).
			Object dObj = eval(sb, "me.cell.distance(Fight.getNearestEnemy());");
			Object dField = eval(sb, "Field.cellDistance(me.cell, Fight.getNearestEnemy().cell);");
			Assert.assertEquals(((Number) dField).longValue(), ((Number) dObj).longValue());
			// le genre d'entité est lisible sur l'instance et comparable aux constantes.
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.getNearestEnemy().entityType === Entity.Type.LEEK;"));
		}
	}

	@Test
	public void fieldDistanceIsCellDistance() throws Exception {
		// Field.distance renvoyait le vol d'oiseau (réel) alors que Cell.distance et
		// Entity.distance comptent des cases. Field.distance == cellDistance dans les deux langages,
		// le vol d'oiseau vit désormais dans Field.euclideanDistance (et reste <= la distance en cases).
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, eval(sb,
				"var e = Fight.getNearestEnemy();"
				+ " Field.distance(me.cell, e.cell) === Field.cellDistance(me.cell, e.cell)"
				+ " && Field.distance(me.cell, e.cell) === me.cell.distance(e);"));
			Assert.assertEquals(Boolean.TRUE, eval(sb,
				"var e = Fight.getNearestEnemy();"
				+ " Field.euclideanDistance(me.cell, e.cell) <= Field.distance(me.cell, e.cell);"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb,
				"Field.distance(me.cell, Fight.getNearestEnemy().cell)"
				+ " == Field.cellDistance(me.cell, Fight.getNearestEnemy().cell)"
				+ " == me.cell.distance(Fight.getNearestEnemy())"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb,
				"Field.euclideanDistance(me.cell, Fight.getNearestEnemy().cell)"
				+ " <= Field.distance(me.cell, Fight.getNearestEnemy().cell)"));
		}
	}

	@Test
	public void moveOverloadsTakeNullFromPolyglot() throws Exception {
		// Le pont choisit la surcharge Object (null ne déplace pas), pas la surcharge long : coerce
		// y changerait null en 0. Sans contexte GraalVM.
		var resolve = PolyglotAPIBridge.class.getDeclaredMethod("resolveOverloads", String.class, String.class, String.class);
		resolve.setAccessible(true);
		for (String name : new String[] { "moveToward", "moveTowardCell", "moveAwayFrom", "moveAwayFromCell" }) {
			var byArity = (Map<?, ?>) resolve.invoke(null, "com.leekwars.generator.classes.", "Fight", name);
			Assert.assertEquals(name, 2, byArity.size());
			for (var m : byArity.values()) {
				Assert.assertEquals(name, Object.class, ((Method) m).getParameterTypes()[1]);
			}
		}
	}

	@Test
	public void moveTowardNullDoesNotMove() throws Exception {
		// Topic forum 450 : une cible nulle ne déplace pas, comme en LeekScript. moveAwayFrom seulement :
		// me est l'entité 0, et aller vers soi ne bouge pas, null valant 0 ou non.
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(0L, ((Number) eval(sb, "me.moveAwayFrom(null, 2);")).longValue());
			Assert.assertEquals(0L, ((Number) evalPy(sb, "me.moveAwayFrom(None, 2)")).longValue());
		}
	}

	@Test
	public void awakeningZoneReadableInBothLanguages() throws Exception {
		// La zone d'Éveil se lit sur n'importe quelle entité, et pas seulement sur une plante :
		// 0 pour un poireau, qui joue son tour. Le rayon d'une plante à zone est vérifié en
		// LeekScript par TestPlantAwakeningFight.
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(0L, ((Number) eval(sb, "me.awakeningZone;")).longValue());
			Assert.assertEquals(0L, ((Number) eval(sb, "Fight.getNearestEnemy().awakeningZone;")).longValue());
			Assert.assertEquals(0L, ((Number) evalPy(sb, "me.awakeningZone")).longValue());
			Assert.assertEquals(0L, ((Number) evalPy(sb, "Fight.getNearestEnemy().awakeningZone")).longValue());
		}
	}

	/** entity.aiPath, seulement pour un fichier d'IA du même éleveur, dans les deux langages. */
	@Test
	public void aiPathOnlyForTheFarmersOwnAIsInBothLanguages() throws Exception {
		initFightOnly();
		leek1.setAIFile(new AIFile("dossier/ia", "", 1, 4, 7, false));
		leek2.setAIFile(new AIFile("secret/ia", "", 1, 4, 8, false));
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(true, eval(sb, "me.aiPath === '/dossier/ia' && Fight.getNearestEnemy().aiPath === null;"));
			Assert.assertEquals(true, evalPy(sb, "me.aiPath == '/dossier/ia' and Fight.getNearestEnemy().aiPath is None"));
		}
	}

	/**
	 * Composants équipés et entités qui ont déjà réveillé une plante, dans les deux langages.
	 * Les composants restent des ids : ce sont eux que setLoadout et getInventory manient.
	 */
	@Test
	public void componentsAndPlantTriggersReadableInBothLanguages() throws Exception {
		initFightOnly();
		long nephelium = com.leekwars.generator.FightConstants.COMPONENT_NEPHELIUM.getIntValue();
		leek1.setComponentTemplates(java.util.List.of((int) nephelium));
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(nephelium, ((Number) eval(sb, "Entity.Component.NEPHELIUM;")).longValue());
			Assert.assertEquals(true, eval(sb, "me.components.length === 1 && me.components[0] === Entity.Component.NEPHELIUM"
				+ " && me.components.includes(Entity.Component.NEPHELIUM);"));
			Assert.assertEquals(0L, ((Number) eval(sb, "Fight.getNearestEnemy().components.length;")).longValue());
			Assert.assertEquals(true, eval(sb, "Array.isArray(me.plantTriggers) && me.plantTriggers.length === 0;"));
			Assert.assertEquals(nephelium, ((Number) evalPy(sb, "Entity.Component.NEPHELIUM")).longValue());
			Assert.assertEquals(true, evalPy(sb, "len(me.components) == 1 and Entity.Component.NEPHELIUM in me.components"));
			Assert.assertEquals(0L, ((Number) evalPy(sb, "len(me.plantTriggers)")).longValue());

			// Avec les morts : leek2, qui a réveillé leek1, puis est morte
			leek1.markAwakenedBy(leek2);
			leek2.setDead(true);
			Assert.assertEquals(true, eval(sb, "me.plantTriggers.length === 0 && me.plantTriggersWithDead.length === 1"
				+ " && me.plantTriggersWithDead[0].id === " + leek2.getFId() + " && me.plantTriggersWithDead[0].dead;"));
			Assert.assertEquals(true, evalPy(sb, "len(me.plantTriggers) == 0 and len(me.plantTriggersWithDead) == 1"
				+ " and me.plantTriggersWithDead[0].id == " + leek2.getFId() + " and me.plantTriggersWithDead[0].dead"));
		}
	}

	@Test
	public void deadAlliesCountReadableInBothLanguages() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(0L, ((Number) eval(sb, "Fight.getDeadAlliesCount();")).longValue());
			Assert.assertEquals(0L, ((Number) evalPy(sb, "Fight.getDeadAlliesCount()")).longValue());
		}
	}

	@Test
	public void apiArraysAreNativeSequencesInBothLanguages() throws Exception {
		// Un tableau rendu par l'API arrive en tableau JS / liste Python, imbrique compris (features)
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Array.isArray(Fight.getEnemies()) && Fight.getEnemies().length === 1;"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "var f = Weapon.pistol.features; Array.isArray(f) && f.length > 0 && Array.isArray(f[0].raw) && f[0].raw.length > 3;"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "isinstance(Fight.getEnemies(), list) and len(Fight.getEnemies()) == 1"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "len(Weapon.pistol.features) > 0 and isinstance(Weapon.pistol.features[0].raw, list) and len(Weapon.pistol.features[0].raw) > 3"));
		}
	}

	@Test
	public void fightBatchedReadableInBothLanguages() throws Exception {
		// le drapeau de lot se lit sur Fight.batched, dans les deux langages. Faux par
		// defaut ; on le pose ensuite pour verifier que la propriete lit bien l'etat du combat
		// et ne renvoie pas une constante.
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.FALSE, eval(sb, "Fight.batched;"));
			Assert.assertEquals(Boolean.FALSE, evalPy(sb, "Fight.batched"));
			fight.getState().setBatch(true);
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.batched;"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Fight.batched"));
		}
	}

	@Test
	public void entityTypeReadableOnInstances() throws Exception {
		// `enemy.Type` (namespace de constantes) n'est pas le genre de l'entité ;
		// c'est `enemy.entityType` qui le porte, dans les deux langages.
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, eval(sb, "me.entityType === Entity.Type.LEEK;"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Fight.getNearestEnemy().entityType == Entity.Type.LEEK"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "me.entityType == Entity.Type.LEEK"));
		}
	}

	/**
	 * Capture du drapeau : les 4 fonctions du mode (réservées à LS5 en LeekScript) et ses constantes
	 * sont exposées en JS et en Python ; hors du mode, pas de drapeau et des zones vides.
	 */
	@Test
	public void captureFlagApiInJsAndPython() throws Exception {
		var state = fight.getState();
		state.setType(State.TYPE_CAPTURE_FLAG);
		initFightOnly();
		Entity alliedFlag = state.getFlag(leek1.getTeam()), enemyFlag = state.getFlag(1 - leek1.getTeam());
		Assert.assertNotNull(enemyFlag);
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals((long) enemyFlag.getFId(), ((Number) eval(sb, "Fight.getEnemyFlag().id;")).longValue());
			Assert.assertEquals((long) alliedFlag.getFId(), ((Number) eval(sb, "Fight.getAlliedFlag().id;")).longValue());
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.getEnemyFlag().entityType === Entity.Type.FLAG && Entity.Type.FLAG === 7;"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.Type.CAPTURE_FLAG === 8;"));
			Assert.assertEquals(13L, ((Number) eval(sb, "Fight.getAlliedFlagZone().length;")).longValue());
			// La zone alliée contient le drapeau allié (au centre), pas l'ennemi
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.getAlliedFlagZone().some(c => c.id === Fight.getAlliedFlag().cell.id)"
				+ " && !Fight.getAlliedFlagZone().some(c => c.id === Fight.getEnemyFlag().cell.id);"));
			// Le drapeau adverse est parmi les ennemis, le sien parmi les alliés, comme une tourelle
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.getEnemies().some(e => e.id === Fight.getEnemyFlag().id)"
				+ " && Fight.getAllies().some(e => e.id === Fight.getAlliedFlag().id);"));

			Assert.assertEquals((long) enemyFlag.getFId(), ((Number) evalPy(sb, "Fight.getEnemyFlag().id")).longValue());
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Fight.getEnemyFlag().entityType == Entity.Type.FLAG and Fight.Type.CAPTURE_FLAG == 8"));
			Assert.assertEquals(13L, ((Number) evalPy(sb, "len(Fight.getEnemyFlagZone())")).longValue());
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Fight.getEnemyFlag().cell.id in [c.id for c in Fight.getEnemyFlagZone()]"));
		}
	}

	/** Hors Capture du drapeau : getEnemyFlag() vaut null / None, les zones sont vides. */
	@Test
	public void captureFlagApiOutsideTheMode() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.getEnemyFlag() === null && Fight.getAlliedFlagZone().length === 0;"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Fight.getEnemyFlag() is None and len(Fight.getAlliedFlagZone()) == 0"));
		}
	}

	/** Comme evalPy, mais le corps de turn() est fourni tel quel (indenté) : permet un try/except, qui
	 *  n'existe pas sous forme d'expression en Python. */
	private Object evalPyBody(PolyglotSandbox sb, String body) throws Exception {
		return newAI(sb, "python", "me = Fight.me\ndef turn():\n" + body).runIA();
	}

	private Object evalPy(PolyglotSandbox sb, String expr) throws Exception {
		// `me` n'est plus un global : on le lie depuis Fight.me (usage documenté) avant le snippet.
		return evalPyBody(sb, "    return " + expr + "\n");
	}

	@Test
	public void colorConstantsInJsAndPython() throws Exception {
		// Toutes les COLOR_* du LeekScript, v5 comprises, rangées dans Color sans globale à plat.
		initFightOnly();
		String checks = "Color.RED == 16711680 and Color.GREEN == 65280 and Color.BLUE == 255"
			+ " and Color.BLACK == 0 and Color.WHITE == 16777215 and Color.GRAY == 8421504"
			+ " and Color.YELLOW == 16776960 and Color.CYAN == 65535 and Color.MAGENTA == 16711935"
			+ " and Color.ORANGE == 16753920 and Color.PURPLE == 8388736 and Color.PINK == 16761035"
			+ " and Color.BROWN == 10824234";
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, eval(sb, checks.replace(" and ", " && ").replace("==", "===") + " && typeof COLOR_BLACK === 'undefined';"));
			// Les noms publics du prélude Python vivent dans builtins : seul un NameError prouve l'absence.
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb, "    try:\n        COLOR_BLACK\n        return False\n    except NameError:\n        return " + checks + "\n"));
		}
	}

	/**
	 * Debug.mark(Cell) plantait au combat avec « isinstance() arg 2 must be a type or tuple of
	 * types ». Cause : le prelude de facturation (PY_CHARGE_GUARD) remplacait builtins.list par une
	 * FONCTION -> `isinstance(x, list)` (dans objects.py _cidlist/_unwrap ET dans le code joueur) cassait.
	 * Les types ne sont plus remplaces depuis l'image combined-10 : le parcours natif de leur argument
	 * est compte par l'image. On verifie les DEUX : semantique de type correcte + facturation.
	 */
	@Test
	public void debugMarkIsinstanceAndBillingOnBuiltinTypes() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// Code exact du rapport (une Cell + Color) : ne doit plus lever.
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Debug.mark(Field.cellFromXY(17, 0), Color.BLUE, 1)"));
			// Variante liste, mentionnee par l'auteur.
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Debug.mark([Field.cellFromXY(17, 0), Field.cellFromXY(18, 0)], Color.RED, 1)"));
			// isinstance / issubclass / fromkeys sur ces types (usage joueur courant) doivent marcher.
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "isinstance([], list)"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "isinstance({}, dict)"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "isinstance(set(), set)"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "isinstance((1,), tuple)"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "isinstance(frozenset(), frozenset)"));
			Assert.assertEquals(Boolean.FALSE, evalPy(sb, "isinstance([], dict)"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "dict.fromkeys([1, 2]) == {1: None, 2: None}"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "list(range(3)) == [0, 1, 2] and set([1, 1, 2]) == {1, 2}"));
			// FACTURATION : construire une collection depuis un iterateur natif coute ~N ops (compte par
			// l'image). Un simple no-op coute une poignee d'ops -> le delta prouve le comptage.
			long ops = ((Number) evalPy(sb, "(list(map(abs, range(50000))), System.operations)[1]")).longValue();
			Assert.assertTrue("list(map(...)) doit etre facture, ops=" + ops, ops > 20000);
		}
	}

	@Test
	public void pythonObjectPropertiesReadState() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals((long) leek1.getLife(), ((Number) evalPy(sb, "me.life")).longValue());
			Assert.assertEquals((long) leek1.getStat(Entity.STAT_STRENGTH), ((Number) evalPy(sb, "me.strength")).longValue());
			Assert.assertEquals((long) leek2.getFId(), ((Number) evalPy(sb, "Fight.getNearestEnemy().id")).longValue());
			Object dObj = evalPy(sb, "me.cell.distance(Fight.getNearestEnemy())");
			Object dField = evalPy(sb, "Field.cellDistance(me.cell, Fight.getNearestEnemy().cell)");
			Assert.assertEquals(((Number) dField).longValue(), ((Number) dObj).longValue());
			// Objet Weapon en Python : stat cohérente avec le template hôte.
			int pistol = com.leekwars.generator.FightConstants.WEAPON_PISTOL.getIntValue();
			Assert.assertEquals((long) com.leekwars.generator.weapons.Weapons.getWeapon(pistol).getCost(),
				((Number) evalPy(sb, "Weapon.pistol.cost")).longValue());
		}
	}

	/**
	 * Math : les utilitaires de standardClass="Number" que le langage hôte n'a pas. Sans le
	 * complément du prélude ils sont dans le sac __lw mais enveloppés par AUCUN conteneur,
	 * donc inaccessibles à une IA polyglot. Le nom est celui de la forme namespace v5, pour
	 * que le même code s'écrive à l'identique dans les quatre langages.
	 */
	@Test
	public void mathExtrasReachableInBothLanguages() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// JS : greffés sur le Math natif, sans masquer ce qui existe déjà.
			Assert.assertEquals(4L, ((Number) eval(sb, "Math.bitCount(15)")).longValue());
			Assert.assertEquals(4L, ((Number) eval(sb, "Math.bitLength(15)")).longValue());
			Assert.assertEquals(true, eval(sb, "Math.testBit(4, 2)"));
			Assert.assertEquals(180L, ((Number) eval(sb, "Math.toDegrees(Math.PI)")).longValue());
			// Le natif n'est PAS remplacé : Math.abs reste la fonction du langage.
			Assert.assertEquals(5L, ((Number) eval(sb, "Math.abs(-5)")).longValue());
			// randInt tire dans [a, b), borne haute exclue.
			Assert.assertEquals(true, eval(sb, "(() => { for (let i = 0; i < 50; i++) { const r = Math.randInt(0, 3); if (r < 0 || r > 2) return false } return true })()"));

			// Python : Math ne contient QUE ce que le langage n'a pas. Pas de doublon de la
			// stdlib — `Math` et `math` à une majuscule près auraient été une chausse-trappe.
			Assert.assertEquals(true, evalPy(sb, "Math.testBit(4, 2)"));
			Assert.assertEquals(true, evalPy(sb, "Math.isPermutation(123, 321)"));
			Assert.assertEquals(-1L, ((Number) evalPy(sb, "Math.signum(-42)")).longValue());
			// sqrt, round, abs... restent ceux de Python : Math ne les redéfinit pas.
			Assert.assertEquals(false, evalPy(sb, "hasattr(Math, 'sqrt')"));
			Assert.assertEquals(3L, ((Number) evalPy(sb, "__import__('math').floor(3.7)")).longValue());
			// Une IA Python se comporte comme du Python : round(2.5) y vaut 2 (arrondi bancaire),
			// là où LeekScript et JS donnent 3. L'écart est ASSUMÉ et documenté, pas masqué.
			Assert.assertEquals(2L, ((Number) evalPy(sb, "round(2.5)")).longValue());
			// random est seedé par PY_DETERMINISM_GUARD : randrange est déterministe, donc
			// utilisable directement, sans passer par un Math.randInt maison.
			Assert.assertEquals(true, evalPy(sb, "0 <= __import__('random').randrange(0, 3) < 3"));
		}
	}

	@Test
	public void weaponChipFieldObjects() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			// Weapon : stats statiques (pas besoin d'equiper l'arme), coherentes avec le template hote.
			int pistol = com.leekwars.generator.FightConstants.WEAPON_PISTOL.getIntValue();
			Assert.assertEquals((long) com.leekwars.generator.weapons.Weapons.getWeapon(pistol).getCost(),
				((Number) eval(sb, "new Weapon(" + pistol + ").cost;")).longValue());
			Assert.assertEquals(true, eval(sb, "Weapon.pistol.maxRange >= Weapon.pistol.minRange;"));
			Assert.assertEquals(true, eval(sb, "typeof Weapon.pistol.name === 'string' && Weapon.pistol.name.length > 0;"));
			// Chip : stats statiques.
			Assert.assertEquals(true, eval(sb, "typeof Chip.lightning.cost === 'number' && Chip.lightning.cost > 0;"));
			// Field : cellFromXY renvoie une Cell coherente (round-trip x/y -> id).
			Assert.assertEquals(true, eval(sb,
				"var c = Field.cellFromXY(5, 5); c === null || Field.cellFromXY(c.x, c.y).id === c.id;"));
			Assert.assertEquals(true, eval(sb, "typeof Field.type === 'number';"));
			// me.weapon / me.weapons / me.chips : ne doivent pas lever (tableaux d'objets ou null).
			Assert.assertEquals(true, eval(sb, "Array.isArray(me.weapons) && Array.isArray(me.chips);"));
		}
	}

	/**
	 * Constantes objet Weapon.pistol / Chip.fireball : membres statiques = instances poolees.
	 * Weapon.pistol.id === WEAPON_PISTOL, .cost/.name coherents avec l'API plate, et l'identite
	 * de pool (Weapon.pistol === weap(meme id)) rend la comparaison par reference fiable.
	 */
	@Test
	public void weaponChipObjectConstants() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			// Weapon.pistol est une instance dont l'id vaut la constante hote WEAPON_PISTOL.
			Assert.assertEquals((long) com.leekwars.generator.FightConstants.WEAPON_PISTOL.getIntValue(),
				((Number) eval(sb, "Weapon.pistol.id;")).longValue());
			// Membres riches accessibles directement (coherents avec le template hote).
			int pistol = com.leekwars.generator.FightConstants.WEAPON_PISTOL.getIntValue();
			Assert.assertEquals((long) com.leekwars.generator.weapons.Weapons.getWeapon(pistol).getCost(),
				((Number) eval(sb, "Weapon.pistol.cost;")).longValue());
			// camelCase depuis SNAKE_CASE : WEAPON_MACHINE_GUN -> Weapon.machineGun.
			Assert.assertEquals((long) com.leekwars.generator.FightConstants.WEAPON_MACHINE_GUN.getIntValue(),
				((Number) eval(sb, "Weapon.machineGun.id;")).longValue());
			// Chip pareil.
			Assert.assertEquals((long) com.leekwars.generator.FightConstants.CHIP_LIGHTNING.getIntValue(),
				((Number) eval(sb, "Chip.lightning.id;")).longValue());
			// IDENTITE DE POOL : deux acces a la meme constante = MEME objet (comparable par ===).
			Assert.assertEquals(true, eval(sb, "Weapon.pistol === Weapon.pistol;"));
			// ... et l'arme equipee (via weap()) est le meme singleton que la constante objet.
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.pistol); me.weapon === Weapon.pistol;"));
			// Ergonomie : passer la constante objet a une action l'unwrap (wid) comme un id plat.
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.pistol); me.weapon.name === Weapon.pistol.name;"));
		}
	}

	/** Constantes objet Weapon.pistol aussi en PYTHON : instance poolee, identite avec l'arme equipee. */
	@Test
	public void weaponChipObjectConstantsPython() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals((long) com.leekwars.generator.FightConstants.WEAPON_PISTOL.getIntValue(),
				((Number) evalPy(sb, "Weapon.pistol.id")).longValue());
			int pistol = com.leekwars.generator.FightConstants.WEAPON_PISTOL.getIntValue();
			Assert.assertEquals((long) com.leekwars.generator.weapons.Weapons.getWeapon(pistol).getCost(),
				((Number) evalPy(sb, "Weapon.pistol.cost")).longValue());
			// camelCase identique au runtime JS (WEAPON_MACHINE_GUN -> machineGun, CHIP_FIRE_BALL -> fireBall).
			Assert.assertEquals((long) com.leekwars.generator.FightConstants.WEAPON_MACHINE_GUN.getIntValue(),
				((Number) evalPy(sb, "Weapon.machineGun.id")).longValue());
			Assert.assertEquals((long) com.leekwars.generator.FightConstants.CHIP_FIRE_BALL.getIntValue(),
				((Number) evalPy(sb, "Chip.fireBall.id")).longValue());
			// Identite de pool : l'arme equipee est le MEME objet que la constante (Python `is`).
			// Tuple pour sequencer l'effet (setWeapon) puis l'assertion, sans court-circuit d'un `or`.
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "(me.setWeapon(Weapon.pistol), me.weapon is Weapon.pistol)[1]"));
		}
	}

	@Test
	public void effectsStatesSummonsRegisters() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			// Registers : round-trip via le namespace objet (au-dessus de set/getRegister).
			Assert.assertEquals("hello", eval(sb, "Registers.set('k', 'hello'); Registers.get('k');"));
			// effects / states / summons : tableaux (ne lèvent pas).
			Assert.assertEquals(true, eval(sb,
				"Array.isArray(me.effects) && Array.isArray(me.states) && Array.isArray(me.summons);"));
			// summoned : un poireau de depart n'est pas une invocation.
			Assert.assertEquals(false, eval(sb, "me.summoned;"));
		}
	}

	/**
	 * Les helpers qui rendaient des ids bruts renvoient désormais des OBJETS : ciblage
	 * (me.weaponCells -> Cell[]), chemin (Field.path / cell.path -> Cell[]), cibles touchées
	 * (me.weaponTargets -> Entity[]), proximité par cellule (Fight.getNearestEnemyToCell -> Entity),
	 * contenu de case (cell.content -> number). Vérifie le TYPE des éléments.
	 */
	@Test
	public void objectReturningHelpers() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			// weaponCells : tableau (éventuellement vide) dont les éléments sont des Cell.
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.pistol);"
				+ "var cs = me.weaponCells(Fight.getNearestEnemy());"
				+ "Array.isArray(cs) && (cs.length === 0 || cs[0] instanceof Cell);"));
			// weaponCell : Cell ou null.
			Assert.assertEquals(true, eval(sb,
				"var c = me.weaponCell(Fight.getNearestEnemy()); c === null || c instanceof Cell;"));
			// Field.path et cell.path : Cell[].
			Assert.assertEquals(true, eval(sb,
				"var p = Field.path(me.cell, Fight.getNearestEnemy().cell);"
				+ "Array.isArray(p) && (p.length === 0 || p[0] instanceof Cell);"));
			Assert.assertEquals(true, eval(sb,
				"var p = me.cell.path(Fight.getNearestEnemy()); Array.isArray(p) && (p.length === 0 || p[0] instanceof Cell);"));
			// getNearestEnemyToCell : Entity.
			Assert.assertEquals(true, eval(sb,
				"var e = Fight.getNearestEnemyToCell(me.cell); e === null || e instanceof Entity;"));
			// weaponTargets : Entity[].
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.pistol);"
				+ "var t = me.weaponTargets(Fight.getNearestEnemy().cell);"
				+ "Array.isArray(t) && (t.length === 0 || t[0] instanceof Entity);"));
			// cell.content : ma propre case contient un joueur (Cell.Type.PLAYER).
			Assert.assertEquals(true, eval(sb, "me.cell.content === Cell.Type.PLAYER;"));
		}
	}

	/** Idem en PYTHON : helpers de ciblage/chemin/cibles renvoient des objets. */
	@Test
	public void objectReturningHelpersPython() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, evalPy(sb,
				"(me.setWeapon(Weapon.pistol), all(isinstance(c, Cell) for c in me.weaponCells(Fight.getNearestEnemy())))[1]"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb,
				"all(isinstance(c, Cell) for c in Field.path(me.cell, Fight.getNearestEnemy().cell))"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb,
				"all(isinstance(c, Cell) for c in me.cell.path(Fight.getNearestEnemy()))"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb,
				"(lambda e: e is None or isinstance(e, Entity))(Fight.getNearestEnemyToCell(me.cell))"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb,
				"(me.setWeapon(Weapon.pistol), all(isinstance(t, Entity) for t in me.weaponTargets(Fight.getNearestEnemy().cell)))[1]"));
		}
	}

	/** Puce avant ou après la cible : même réponse, comme pour l'arme. */
	@Test
	public void chipHelpersAcceptBothOrders() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(true, eval(sb,
				"var e = Fight.getNearestEnemy(), p = Chip.lightning;"
				+ "var same = function(a, b) { return a.length === b.length && a.every(function(x, i) { return x === b[i]; }); };"
				+ "me.chipCells(p, e).length > 0"
				+ " && same(me.chipCells(p, e), me.chipCells(e, p)) && same(me.chipCells(p, e.cell), me.chipCells(e.cell, p))"
				+ " && me.chipCell(p, e) === me.chipCell(e, p) && me.chipCell(p, e, [me.cell]) === me.chipCell(e, p, [me.cell])"
				+ " && me.chipTargets(p, e.cell).length > 0 && same(me.chipTargets(p, e.cell), me.chipTargets(e.cell, p))"
				+ " && me.canUseChip(p, e) === me.canUseChip(e, p) && me.canUseChipOnCell(p, e.cell) === me.canUseChipOnCell(e.cell, p);"));
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    e = Fight.getNearestEnemy()\n"
				+ "    p = Chip.lightning\n"
				+ "    return (len(me.chipCells(p, e)) > 0\n"
				+ "        and me.chipCells(p, e) == me.chipCells(e, p) and me.chipCells(p, e.cell) == me.chipCells(e.cell, p)\n"
				+ "        and me.chipCell(p, e) is me.chipCell(e, p) and me.chipCell(p, e, [me.cell]) is me.chipCell(e, p, [me.cell])\n"
				+ "        and len(me.chipTargets(p, e.cell)) > 0 and me.chipTargets(p, e.cell) == me.chipTargets(e.cell, p) == me.chipTargets(chip=p, cell=e.cell)\n"
				+ "        and me.canUseChip(p, e) == me.canUseChip(e, p) and me.canUseChipOnCell(p, e.cell) == me.canUseChipOnCell(e.cell, p))\n"));
		}
	}

	/**
	 * les helpers d'arme acceptent une arme EXPLICITE en 2e argument (l'arme équipée par
	 * défaut), comme les typages le documentent — `weaponCells(target, weapon?, ignoredCells?)`,
	 * `weaponTargets(cell, weapon?)`. Les fonctions plates sous-jacentes, elles, prennent l'arme en
	 * PREMIER : le prélude doit réordonner. Référence : équiper l'arme puis appeler sans la préciser.
	 */
	@Test
	public void weaponHelpersAcceptExplicitWeapon() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// JS : arme explicite == arme équipée, et le résultat n'est pas vide.
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.pistol);"
				+ "var e = Fight.getNearestEnemy();"
				+ "var explicit = me.weaponCells(e, Weapon.magnum);"
				+ "me.setWeapon(Weapon.magnum);"
				+ "var equipped = me.weaponCells(e);"
				+ "explicit.length > 0 && explicit.length === equipped.length"
				+ " && explicit.every(function(c, i) { return c === equipped[i]; });"));
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.pistol);"
				+ "var c = Fight.getNearestEnemy().cell;"
				+ "var explicit = me.weaponTargets(c, Weapon.magnum);"
				+ "me.setWeapon(Weapon.magnum);"
				+ "var equipped = me.weaponTargets(c);"
				+ "explicit.length === equipped.length"
				+ " && explicit.every(function(t, i) { return t === equipped[i]; });"));
			// Cellules ignorées SANS arme explicite : l'arme équipée doit être injectée en 1er argument.
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.magnum);"
				+ "var e = Fight.getNearestEnemy();"
				+ "var ign = me.weaponCells(e, undefined, [me.cell]);"
				+ "var plain = me.weaponCells(e);"
				+ "ign.length === plain.length && ign.every(function(c, i) { return c === plain[i]; });"));
			// PYTHON : même chose, en positionnel puis en mot-clé (le bug du topic).
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    me.setWeapon(Weapon.pistol)\n"
				+ "    e = Fight.getNearestEnemy()\n"
				+ "    explicit = me.weaponCells(e, Weapon.magnum)\n"
				+ "    kw = me.weaponCells(target=e, weapon=Weapon.magnum)\n"
				+ "    me.setWeapon(Weapon.magnum)\n"
				+ "    return len(explicit) > 0 and explicit == kw == me.weaponCells(e)\n"));
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    me.setWeapon(Weapon.pistol)\n"
				+ "    e = Fight.getNearestEnemy()\n"
				+ "    explicit = me.weaponCell(e, Weapon.magnum)\n"
				+ "    me.setWeapon(Weapon.magnum)\n"
				+ "    return explicit is not None and explicit is me.weaponCell(e)\n"));
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    me.setWeapon(Weapon.pistol)\n"
				+ "    c = Fight.getNearestEnemy().cell\n"
				+ "    explicit = me.weaponTargets(c, Weapon.magnum)\n"
				+ "    me.setWeapon(Weapon.magnum)\n"
				+ "    return explicit == me.weaponTargets(c)\n"));
			// Cellules ignorées seules (sans arme explicite) : l'arme équipée est injectée, et
			// ignorer sa propre case (le défaut) ne change rien.
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    me.setWeapon(Weapon.magnum)\n"
				+ "    e = Fight.getNearestEnemy()\n"
				+ "    return me.weaponCells(e, ignoredCells=[me.cell]) == me.weaponCells(e)\n"));
			// weaponTargets/chipTargets ciblent une CASE : une entité y désigne LA SIENNE (et non son id,
			// qui tomberait sur une case sans rapport).
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    me.setWeapon(Weapon.magnum)\n"
				+ "    e = Fight.getNearestEnemy()\n"
				+ "    return me.weaponTargets(e) == me.weaponTargets(e.cell)\n"));
			// canUseWeapon/canUseWeaponOnCell suivent la même forme (cible, arme?), et l'ordre historique
			// arme-en-premier -- celui des fonctions plates -- continue de fonctionner.
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    me.setWeapon(Weapon.pistol)\n"
				+ "    e = Fight.getNearestEnemy()\n"
				+ "    ref = me.canUseWeapon(Weapon.magnum, e)\n"
				+ "    return (ref == me.canUseWeapon(e, Weapon.magnum) == me.canUseWeapon(e, weapon=Weapon.magnum)\n"
				+ "        and me.canUseWeaponOnCell(Weapon.magnum, e.cell) == me.canUseWeaponOnCell(e.cell, Weapon.magnum)\n"
				+ "        and (me.setWeapon(Weapon.magnum), ref == me.canUseWeapon(e))[1])\n"));
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.pistol);"
				+ "var e = Fight.getNearestEnemy();"
				+ "var ref = me.canUseWeapon(Weapon.magnum, e);"
				+ "ref === me.canUseWeapon(e, Weapon.magnum)"
				+ " && me.canUseWeaponOnCell(Weapon.magnum, e.cell) === me.canUseWeaponOnCell(e.cell, Weapon.magnum)"
				+ " && (me.setWeapon(Weapon.magnum), ref === me.canUseWeapon(e));"));
		}
	}

	/**
	 * les six helpers de ciblage ne CALCULENT rien qui dépende de
	 * l'entité courante — l'arme équipée n'y est qu'un défaut — donc ils vivent aussi sur `Fight`,
	 * là où on peut cartographier ce qu'un ENNEMI atteint avec sa propre arme. `me` les garde en
	 * alias : ce sont LES MÊMES fonctions, aucune IA existante ne casse.
	 */
	@Test
	public void targetingHelpersLiveOnFight() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// JS : Fight.* == me.* (cellules poolées -> comparables par identité).
			Assert.assertEquals(true, eval(sb,
				"me.setWeapon(Weapon.magnum);"
				+ "var e = Fight.getNearestEnemy();"
				+ "function same(a, b) { return a.length === b.length && a.every(function(x, i) { return x === b[i]; }); }"
				+ "same(Fight.weaponCells(e), me.weaponCells(e))"
				+ " && Fight.weaponCells(e, Weapon.pistol).length > 0"
				+ " && same(Fight.weaponCells(e, Weapon.pistol), me.weaponCells(e, Weapon.pistol))"
				+ " && Fight.weaponCell(e) === me.weaponCell(e)"
				+ " && same(Fight.chipCells(Chip.lightning, e), me.chipCells(Chip.lightning, e))"
				+ " && Fight.chipCell(Chip.lightning, e) === me.chipCell(Chip.lightning, e)"
				+ " && same(Fight.weaponTargets(e.cell, Weapon.magnum), me.weaponTargets(e.cell))"
				+ " && same(Fight.chipTargets(Chip.lightning, e.cell), me.chipTargets(Chip.lightning, e.cell));"));
			// Le cas du rapport : cartographier l'ennemi avec SON arme, sans passer par `me`.
			Assert.assertEquals(true, eval(sb,
				"var e = Fight.getNearestEnemy();"
				+ "var reach = Fight.weaponCells(me.cell, Weapon.pistol);"
				+ "reach.length > 0 && reach.every(function(c) { return c instanceof Cell; });"));
			// PYTHON : mêmes fonctions, mots-clés publiés compris (c'est l'appel qui levait un TypeError).
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    me.setWeapon(Weapon.magnum)\n"
				+ "    e = Fight.getNearestEnemy()\n"
				+ "    return (Fight.weaponCells(e) == me.weaponCells(e)\n"
				+ "        and len(Fight.weaponCells(target=e, weapon=Weapon.pistol)) > 0\n"
				+ "        and Fight.weaponCells(target=e, weapon=Weapon.pistol) == me.weaponCells(e, Weapon.pistol)\n"
				+ "        and Fight.weaponCell(e) is me.weaponCell(e)\n"
				+ "        and Fight.chipCells(Chip.lightning, e) == me.chipCells(Chip.lightning, e)\n"
				+ "        and Fight.chipCell(Chip.lightning, e) is me.chipCell(Chip.lightning, e)\n"
				+ "        and Fight.weaponTargets(e.cell, Weapon.magnum) == me.weaponTargets(e.cell)\n"
				+ "        and Fight.chipTargets(Chip.lightning, e.cell) == me.chipTargets(Chip.lightning, e.cell))\n"));
		}
	}

	/**
	 * en Python, les arguments optionnels doivent porter le nom PUBLIÉ par les typages
	 * (leekwars-pyi.ts), sinon l'appel par mot-clé lève un TypeError. Un audit prélude <-> .pyi avait
	 * laissé passer `ignored` pour `ignoredCells`, `c` pour `cell` et `e` pour `entity`.
	 */
	@Test
	public void pythonKeywordArgumentsMatchPublishedNames() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    e = Fight.getNearestEnemy()\n"
				+ "    return (me.cell.path(e, ignoredCells=[]) == me.cell.path(e, [])\n"
				+ "        and me.cell.pathLength(e, ignoredCells=[]) == me.cell.pathLength(e, [])\n"
				+ "        and Field.path(me.cell, e.cell, ignoredCells=[]) == Field.path(me.cell, e.cell, [])\n"
				+ "        and Field.pathLength(me.cell, e.cell, ignoredCells=[]) == Field.pathLength(me.cell, e.cell, []))\n"));
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    return (Fight.getNearestEnemyToCell(cell=me.cell) is Fight.getNearestEnemyToCell(me.cell)\n"
				+ "        and Fight.getNearestAllyToCell(cell=me.cell) is Fight.getNearestAllyToCell(me.cell)\n"
				+ "        and Fight.getNextPlayer(entity=me) is Fight.getNextPlayer(me)\n"
				+ "        and Fight.getPreviousPlayer(entity=me) is Fight.getPreviousPlayer(me))\n"));
		}
	}

	/** Valeur hôte d'une constante de combat (source de vérité, les globales plates n'existant plus). */
	private static long fc(String name) {
		return com.leekwars.generator.FightConstants.valueOf(name).getIntValue();
	}

	/**
	 * Full POO : hiérarchie Item (Weapon/Chip extends Item), conteneurs de constantes par famille
	 * (Effect.SHIELD, State.PACIFIST, Entity.Stat.STRENGTH, Fight.Type.SOLO, Item.LaunchType.LINE,
	 * Field.NEXUS, Chest.Type.WOOD...) et dispatch d'instances typées (getNearestEnemy -> Leek). Les
	 * valeurs objet doivent coïncider avec les constantes HÔTE (les globales plates n'existent plus).
	 */
	@Test
	public void objectConstantContainersAndHierarchy() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			// Hiérarchie Item : une arme/puce EST un Item.
			Assert.assertEquals(true, eval(sb, "(Weapon.pistol instanceof Item) && (Chip.lightning instanceof Item);"));
			// Conteneurs de catégories == constantes hôte (MAJUSCULES, valeur identique).
			Assert.assertEquals(fc("EFFECT_ABSOLUTE_SHIELD"), ((Number) eval(sb, "Effect.ABSOLUTE_SHIELD;")).longValue());
			Assert.assertEquals(fc("EFFECT_DAMAGE"), ((Number) eval(sb, "Effect.DAMAGE;")).longValue());
			Assert.assertEquals(fc("STATE_UNHEALABLE"), ((Number) eval(sb, "State.UNHEALABLE;")).longValue());
			Assert.assertEquals(fc("STAT_STRENGTH"), ((Number) eval(sb, "Entity.Stat.STRENGTH;")).longValue());
			Assert.assertEquals(fc("ENTITY_LEEK"), ((Number) eval(sb, "Entity.Type.LEEK;")).longValue());
			// Anti-pollution : Bulb.Type (propre) ne doit PAS hériter Entity.Type -> pas de LEEK dessus.
			Assert.assertEquals(fc("BULB_PUNY"), ((Number) eval(sb, "Bulb.Type.PUNY;")).longValue());
			Assert.assertEquals(true, eval(sb, "Bulb.Type.LEEK === undefined;"));
			Assert.assertEquals((long) leekscript.runner.LeekConstants.CELL_EMPTY.getIntValue(),
				((Number) eval(sb, "Cell.Type.EMPTY;")).longValue());
			Assert.assertEquals(fc("LAUNCH_TYPE_LINE"), ((Number) eval(sb, "Item.LaunchType.LINE;")).longValue());
			Assert.assertEquals(fc("AREA_CIRCLE_1"), ((Number) eval(sb, "Item.Area.CIRCLE_1;")).longValue());
			Assert.assertEquals(fc("MAP_NEXUS"), ((Number) eval(sb, "Field.NEXUS;")).longValue());
			// Sous-conteneurs de Fight.
			Assert.assertEquals(fc("FIGHT_TYPE_SOLO"), ((Number) eval(sb, "Fight.Type.SOLO;")).longValue());
			Assert.assertEquals(fc("FIGHT_CONTEXT_GARDEN"), ((Number) eval(sb, "Fight.Context.GARDEN;")).longValue());
			Assert.assertEquals(4L, ((Number) eval(sb, "Fight.Context.AI_TOURNAMENT;")).longValue());
			Assert.assertEquals(fc("BOSS_FENNEL_KING"), ((Number) eval(sb, "Fight.Boss.FENNEL_KING;")).longValue());
			Assert.assertEquals(fc("EROSION_DAMAGE"), ((Number) eval(sb, "Fight.Erosion.DAMAGE;")).longValue());
			Assert.assertEquals(fc("USE_SUCCESS"), ((Number) eval(sb, "Fight.Use.SUCCESS;")).longValue());
			// Les MESSAGE_* vivent sur la classe Message (cf Network.getMessages).
			Assert.assertEquals(fc("MESSAGE_HEAL"), ((Number) eval(sb, "Message.Type.HEAL;")).longValue());
			// Types des sous-classes d'entité.
			Assert.assertEquals(fc("CHEST_WOOD"), ((Number) eval(sb, "Chest.Type.WOOD;")).longValue());
			Assert.assertEquals(fc("MOB_GRAAL"), ((Number) eval(sb, "Mob.Type.GRAAL;")).longValue());
			// Plantes 2.50 : famille propre (Plant.Type), pas rangée sous Bulb.
			Assert.assertEquals(fc("PLANT_CORN"), ((Number) eval(sb, "Plant.Type.CORN;")).longValue());
			Assert.assertEquals(true, eval(sb, "Plant.Type.PUNY === undefined && Bulb.Type.CORN === undefined;"));
			// Feature.type est une catégorie Effect (le "croisement" assumé).
			Assert.assertEquals(true, eval(sb, "var f = Weapon.pistol.features; f.length === 0 || typeof f[0].type === 'number';"));
			// Dispatch : dans un combat leek vs leek, l'ennemi est une instance Leek (donc Entity).
			Assert.assertEquals(true, eval(sb, "var e = Fight.getNearestEnemy(); (e instanceof Leek) && (e instanceof Entity);"));
		}
	}

	/** Full POO côté PYTHON : hiérarchie Item, conteneurs de constantes, dispatch d'instances typées. */
	@Test
	public void objectConstantContainersPython() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "isinstance(Weapon.pistol, Item) and isinstance(Chip.lightning, Item)"));
			Assert.assertEquals(fc("EFFECT_DAMAGE"), ((Number) evalPy(sb, "Effect.DAMAGE")).longValue());
			Assert.assertEquals(fc("STATE_UNHEALABLE"), ((Number) evalPy(sb, "State.UNHEALABLE")).longValue());
			Assert.assertEquals(fc("STAT_STRENGTH"), ((Number) evalPy(sb, "Entity.Stat.STRENGTH")).longValue());
			Assert.assertEquals(fc("ENTITY_LEEK"), ((Number) evalPy(sb, "Entity.Type.LEEK")).longValue());
			// Anti-pollution : Bulb.Type propre, ne contient pas LEEK (héritée d'Entity.Type).
			Assert.assertEquals(fc("BULB_PUNY"), ((Number) evalPy(sb, "Bulb.Type.PUNY")).longValue());
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "not hasattr(Bulb.Type, 'LEEK')"));
			Assert.assertEquals(fc("FIGHT_TYPE_SOLO"), ((Number) evalPy(sb, "Fight.Type.SOLO")).longValue());
			Assert.assertEquals(fc("LAUNCH_TYPE_LINE"), ((Number) evalPy(sb, "Item.LaunchType.LINE")).longValue());
			Assert.assertEquals(fc("MAP_NEXUS"), ((Number) evalPy(sb, "Field.NEXUS")).longValue());
			Assert.assertEquals(fc("CHEST_WOOD"), ((Number) evalPy(sb, "Chest.Type.WOOD")).longValue());
			Assert.assertEquals(fc("MOB_GRAAL"), ((Number) evalPy(sb, "Mob.Type.GRAAL")).longValue());
			// Plantes 2.50 : famille propre (Plant.Type), pas rangée sous Bulb.
			Assert.assertEquals(fc("PLANT_CORN"), ((Number) evalPy(sb, "Plant.Type.CORN")).longValue());
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "not hasattr(Plant.Type, 'PUNY') and not hasattr(Bulb.Type, 'CORN')"));
			Assert.assertEquals(fc("MESSAGE_HEAL"), ((Number) evalPy(sb, "Message.Type.HEAL")).longValue());
			// Dispatch : l'ennemi (leek) est une instance Leek (donc Entity).
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "isinstance(Fight.getNearestEnemy(), Leek) and isinstance(Fight.getNearestEnemy(), Entity)"));
		}
	}

	/**
	 * Caractéristiques DÉCLARÉES d'une arme/puce -> objets Feature ([type, minValue, maxValue, turns,
	 * targets, modifiers]) via la PROPERTY `features` (ex-méthode effects()). Statique (pas de combat),
	 * cohérent avec l'API plate getWeaponEffects/getChipEffects. JS + Python.
	 */
	@Test
	public void featuresWrapWeaponAndChip() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// JS : Weapon.features[i] est une Feature dont type/minValue/maxValue == son tableau brut (.raw).
			Object js = eval(sb,
				"(function(){"
				+ "  var o = Weapon.pistol.features;"  // property, pas d'appel
				+ "  if (o.length === 0) return 'empty';"
				+ "  if (!(o[0] instanceof Feature)) return 'class';"
				+ "  if (o[0].type !== o[0].raw[0]) return 'type';"
				+ "  if (o[0].minValue !== o[0].raw[1]) return 'min';"
				+ "  if (o[0].maxValue !== o[0].raw[2]) return 'max';"
				+ "  return 'ok:' + o.length;"
				+ "})();");
			Assert.assertTrue("Feature JS incohérent: " + js, String.valueOf(js).startsWith("ok:"));
			// Chip : même structure, property features (un sort de dégâts déclare au moins une Feature).
			Assert.assertEquals(true, eval(sb, "Chip.lightning.features.length > 0;"));
			// Python : même vue nommée du tableau brut.
			Assert.assertEquals(Boolean.TRUE,
				evalPy(sb, "Weapon.pistol.features[0].type == Weapon.pistol.features[0].raw[0]"));
		}
	}

	/**
	 * Effets ACTIFS sur une entité -> objets Effect ([type, value, caster, turns, critical, item,
	 * target, modifiers]). Dans un vrai combat, l'IA s'auto-buffe (CHIP_PROTEIN sur elle-même) puis lit
	 * me.effects : le 1er effet doit être un Effect dont le caster est l'entité elle-même.
	 */
	@Test
	public void activeEffectsWrapAfterSelfBuff() throws Exception {
		String ai =
			"function turn() {"
			+ "  if (!Registers.get('done')) {"
			+ "    me.useChip(Chip.protein, me);"
			+ "    var es = me.effects;"
			+ "    Registers.set('count', '' + es.length);"
			+ "    if (es.length > 0) {"
			+ "      Registers.set('isEffect', es[0] instanceof Effect ? '1' : '0');"
			+ "      Registers.set('etype', '' + es[0].type);"
			+ "      Registers.set('ecaster', '' + (es[0].caster == null ? -1 : es[0].caster.id));"
			+ "    }"
			+ "    Registers.set('done', '1');"
			+ "  }"
			+ "  var e = Fight.getNearestEnemy();"
			+ "  if (e == null) return;"
			+ "  var ws = me.weapons; if (ws.length > 0) me.setWeapon(ws[0]);"
			+ "  me.moveToward(e);"
			+ "  while (me.canUseWeapon(e)) { if (me.useWeapon(e) <= 0) break; }"
			+ "}";
		attachJsAI(leek1, ai);
		attachJsAI(leek2, ai);
		runFight();

		Assert.assertTrue(leek1.getAI() instanceof PolyglotEntityAI);
		int count = Integer.parseInt(leek1.getRegister("count"));
		System.out.println("[objet-effet] leek1 me.effects.length apres auto-buff = " + count
			+ " type=" + leek1.getRegister("etype") + " caster=" + leek1.getRegister("ecaster"));
		Assert.assertTrue("l'auto-buff doit produire au moins un effet actif (count=" + count + ")", count >= 1);
		Assert.assertEquals("le 1er effet doit etre un objet Effect", "1", leek1.getRegister("isEffect"));
		Assert.assertEquals("le caster de l'effet d'auto-buff doit etre l'entite elle-meme",
			String.valueOf(leek1.getFId()), leek1.getRegister("ecaster"));
	}

	@Test
	public void debugMarkingDoesNotThrow() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			// Debug.mark accepte une Cell, un id, ou un tableau de Cells ; renvoie un bool.
			Assert.assertEquals(true, eval(sb,
				"Debug.mark(me.cell); Debug.mark([me.cell, Fight.getNearestEnemy().cell], 0xff0000, 2);"
				+ "Debug.markText(me.cell, 'ici'); Debug.clearMarks(); true;"));
		}
	}

	private void attachJsAI(Leek leek, String code) {
		// `me` n'est plus un global : on le lie depuis Fight.me (usage documenté), comme eval().
		AIFile file = new AIFile("obj_" + System.nanoTime() + ".js", "var me = Fight.me; " + code,
			System.currentTimeMillis(), LeekScript.LATEST_VERSION, leek.getId(), false);
		leek.setAIFile(file);
		leek.setLogs(new LeekLog(farmerLog, leek));
		leek.setFight(fight);
		leek.setBirthTurn(1);
	}

	@Test
	public void objectApiMoverClosesDistanceInRealFight() throws Exception {
		String ai =
			"function turn() {"
			+ "  var enemy = Fight.getNearestEnemy();"
			+ "  if (enemy == null) return;"
			+ "  if (Registers.get('start') == null) Registers.set('start', '' + me.cell.distance(enemy));"
			+ "  me.moveToward(enemy);"
			+ "  Registers.set('end', '' + me.cell.distance(enemy));"
			+ "}";
		attachJsAI(leek1, ai);
		attachJsAI(leek2, ai);
		runFight();

		Assert.assertTrue(leek1.getAI() instanceof PolyglotEntityAI);
		int s1 = Integer.parseInt(leek1.getRegister("start"));
		int e1 = Integer.parseInt(leek1.getRegister("end"));
		int s2 = Integer.parseInt(leek2.getRegister("start"));
		int e2 = Integer.parseInt(leek2.getRegister("end"));
		System.out.println("[objet] leek1 distance " + s1 + " -> " + e1 + " | leek2 " + s2 + " -> " + e2);
		Assert.assertTrue("leek1 (API objet) doit s'etre rapproche : " + s1 + " -> " + e1, e1 < s1);
		Assert.assertTrue("leek2 (API objet) doit s'etre rapproche : " + s2 + " -> " + e2, e2 < s2);
	}

	/** useChip et useChipOnCell dans les deux ordres : les deux puces partent. */
	@Test
	public void useChipAcceptsBothOrders() throws Exception {
		attachJsAI(leek1, "if (Fight.turn == 1) Registers.set('codes', '' + [me.useChip(me, Chip.shield), me.useChipOnCell(me.cell, Chip.helmet)]);");
		attachPyAI(leek2, "if Fight.turn == 1: Registers.set('codes', str([me.useChip(me, Chip.shield), me.useChipOnCell(me.cell, Chip.helmet)]))");
		runFight();
		for (var leek : new Leek[] { leek1, leek2 }) {
			Assert.assertTrue(leek.getName() + " : " + leek.getRegister("codes"), leek.getRegister("codes").matches("\\[?[12], ?[12]\\]?")); // SUCCESS ou CRITICAL
		}
	}

	/**
	 * Validation de bout en bout : une IA écrite ENTIÈREMENT en API objet (aucune fonction plate)
	 * équipe une arme, se rapproche et tire — l'ennemi doit perdre des PV. Prouve que l'API objet
	 * suffit à écrire une vraie IA de combat (Fight.getNearestEnemy / me.weapons / me.setWeapon /
	 * me.moveToward / me.canUseWeapon / me.useWeapon).
	 */
	@Test
	public void fullObjectApiAttackerDealsDamage() throws Exception {
		String ai =
			"function turn() {"
			+ "  var e = Fight.getNearestEnemy();"
			+ "  if (e == null) return;"
			+ "  var ws = me.weapons;"
			+ "  if (ws.length > 0) me.setWeapon(ws[0]);"
			+ "  me.moveToward(e);"
			+ "  while (me.canUseWeapon(e)) { if (me.useWeapon(e) <= 0) break; }"
			+ "}";
		attachJsAI(leek1, ai);
		attachJsAI(leek2, ai);
		runFight();

		Assert.assertTrue(leek1.getAI() instanceof PolyglotEntityAI);
		int l1 = leek1.getLife();
		int l2 = leek2.getLife();
		System.out.println("[objet-attaque] leek1 vie=" + l1 + "/1200 | leek2 vie=" + l2 + "/1200");
		// Deux attaquants identiques en API objet : au moins un a infligé des dégâts.
		Assert.assertTrue("une attaque 100% API objet doit infliger des degats (l1=" + l1 + " l2=" + l2 + ")",
			l1 < 1200 || l2 < 1200);
	}

	private void attachPyAI(Leek leek, String code) {
		// `me` n'est plus un global : on le lie depuis Fight.me (usage documenté), comme evalPy().
		AIFile file = new AIFile("obj_" + System.nanoTime() + ".py", "me = Fight.me\n" + code,
			System.currentTimeMillis(), LeekScript.LATEST_VERSION, leek.getId(), false);
		leek.setAIFile(file);
		leek.setLogs(new LeekLog(farmerLog, leek));
		leek.setFight(fight);
		leek.setBirthTurn(1);
	}

	// ---- me.summon : le callback guest est rejoué par BulbAI à chaque tour du bulbe (mEntity de l'IA
	// invocatrice rebasculé sur le bulbe). Pendant ce tour, me / getEntity() doivent désigner le BULBE.
	// Verrou 1 = TypeMarshaller wrappe la fonction guest en FunctionLeekValue ; verrou 2 = me.id dynamique.
	// Les registres d'un summon sont redirigés vers son invocateur, donc leek1.getRegister voit le callback.

	@Test
	public void summonedBulbIsMeDuringItsTurn() throws Exception {
		String ai =
			"function turn() {"
			+ "  if (!Registers.get('summoned')) {"
			+ "    Registers.set('ownerId', '' + me.id);"
			+ "    var cb = function() {"
			+ "      Registers.set('bulbMeId', '' + me.id);"
			+ "      Registers.set('bulbGetEntity', '' + Fight.me.id);"
			+ "      Registers.set('bulbIsSummon', me.summoned ? '1' : '0');"
			+ "    };"
			+ "    var c = me.cell;"
			+ "    var cands = [Field.cellFromXY(c.x + 1, c.y), Field.cellFromXY(c.x - 1, c.y),"
			+ "                 Field.cellFromXY(c.x, c.y + 1), Field.cellFromXY(c.x, c.y - 1)];"
			+ "    var r = -99;"
			+ "    for (var i = 0; i < cands.length; i++) {"
			+ "      if (cands[i] != null && cands[i].empty) { r = me.summon(Chip.punyBulb, cands[i], cb); if (r > 0) break; }"
			+ "    }"
			+ "    Registers.set('summonResult', '' + r);"
			+ "    Registers.set('summoned', '1');"
			+ "  }"
			+ "}";
		attachJsAI(leek1, ai);
		attachJsAI(leek2, "function turn() {}");
		runFight();

		Assert.assertTrue(leek1.getAI() instanceof PolyglotEntityAI);
		String summonResult = leek1.getRegister("summonResult");
		String ownerId = leek1.getRegister("ownerId");
		String bulbMeId = leek1.getRegister("bulbMeId");
		System.out.println("[summon-js] result=" + summonResult + " ownerId=" + ownerId + " bulbMeId=" + bulbMeId
			+ " bulbGetEntity=" + leek1.getRegister("bulbGetEntity") + " isSummon=" + leek1.getRegister("bulbIsSummon"));
		Assert.assertNotNull("me.summon doit reussir (verrou 1) et le callback du bulbe s'executer (resultat="
			+ summonResult + ")", bulbMeId);
		Assert.assertEquals("me.id pendant le tour du bulbe doit egaler getEntity()",
			leek1.getRegister("bulbGetEntity"), bulbMeId);
		Assert.assertNotEquals("me pendant le tour du bulbe doit etre le bulbe, pas l'invocateur (verrou 2)",
			ownerId, bulbMeId);
		Assert.assertEquals("me.summoned doit etre vrai pendant le tour du bulbe", "1", leek1.getRegister("bulbIsSummon"));
	}

	@Test
	public void summonedBulbIsMeDuringItsTurnPython() throws Exception {
		String ai =
			"def turn():\n"
			+ "    if not Registers.get('summoned'):\n"
			+ "        Registers.set('ownerId', str(me.id))\n"
			+ "        def cb():\n"
			+ "            Registers.set('bulbMeId', str(me.id))\n"
			+ "            Registers.set('bulbGetEntity', str(Fight.me.id))\n"
			+ "            Registers.set('bulbIsSummon', '1' if me.summoned else '0')\n"
			+ "        c = me.cell\n"
			+ "        cands = [Field.cellFromXY(c.x + 1, c.y), Field.cellFromXY(c.x - 1, c.y), Field.cellFromXY(c.x, c.y + 1), Field.cellFromXY(c.x, c.y - 1)]\n"
			+ "        r = -99\n"
			+ "        for cand in cands:\n"
			+ "            if cand is not None and cand.empty:\n"
			+ "                r = me.summon(Chip.punyBulb, cand, cb)\n"
			+ "                if r > 0:\n"
			+ "                    break\n"
			+ "        Registers.set('summonResult', str(r))\n"
			+ "        Registers.set('summoned', '1')\n";
		attachPyAI(leek1, ai);
		attachPyAI(leek2, "def turn():\n    pass\n");
		runFight();

		Assert.assertTrue(leek1.getAI() instanceof PolyglotEntityAI);
		String ownerId = leek1.getRegister("ownerId");
		String bulbMeId = leek1.getRegister("bulbMeId");
		System.out.println("[summon-py] result=" + leek1.getRegister("summonResult") + " ownerId=" + ownerId
			+ " bulbMeId=" + bulbMeId + " isSummon=" + leek1.getRegister("bulbIsSummon"));
		Assert.assertNotNull("me.summon Python doit reussir et le callback du bulbe s'executer", bulbMeId);
		Assert.assertEquals("me.id (Python) pendant le tour du bulbe doit egaler getEntity()",
			leek1.getRegister("bulbGetEntity"), bulbMeId);
		Assert.assertNotEquals("me (Python) pendant le tour du bulbe doit etre le bulbe, pas l'invocateur",
			ownerId, bulbMeId);
		Assert.assertEquals("me.summoned (Python) doit etre vrai pendant le tour du bulbe", "1",
			leek1.getRegister("bulbIsSummon"));
	}

	/**
	 * Une erreur dans le callback du bulbe est mappee en erreur d'IA (AI_INTERRUPTED via mapException),
	 * PAS en exception serveur, et n'empoisonne pas le contexte de l'invocateur : l'invocateur continue
	 * d'agir tour apres tour. Couvre le routage des exceptions guest par runGuestCallback.
	 */
	@Test
	public void summonCallbackErrorIsGracefulForOwner() throws Exception {
		String ai =
			"function turn() {"
			+ "  if (!Registers.get('summoned')) {"
			+ "    var cb = function() { throw new Error('boum du bulbe'); };"
			+ "    var c = me.cell;"
			+ "    var cands = [Field.cellFromXY(c.x + 1, c.y), Field.cellFromXY(c.x - 1, c.y),"
			+ "                 Field.cellFromXY(c.x, c.y + 1), Field.cellFromXY(c.x, c.y - 1)];"
			+ "    for (var i = 0; i < cands.length; i++) {"
			+ "      if (cands[i] != null && cands[i].empty && me.summon(Chip.punyBulb, cands[i], cb) > 0) break;"
			+ "    }"
			+ "    Registers.set('summoned', '1');"
			+ "  }"
			+ "  Registers.set('ownerTurns', '' + (parseInt(Registers.get('ownerTurns') || '0', 10) + 1));"
			+ "}";
		attachJsAI(leek1, ai);
		attachJsAI(leek2, "function turn() {}");
		runFight();

		Assert.assertTrue(leek1.getAI() instanceof PolyglotEntityAI);
		int ownerTurns = Integer.parseInt(leek1.getRegister("ownerTurns"));
		System.out.println("[summon-erreur] ownerTurns=" + ownerTurns);
		Assert.assertTrue("l'invocateur doit survivre a un callback de bulbe qui leve (ownerTurns=" + ownerTurns + ")",
			ownerTurns >= 2);
	}

	/** Invocateur polyglot avec un contexte vivant, celui de son premier tour joué. */
	private PolyglotEntityAI polyglotOwner(PolyglotSandbox sb) throws Exception {
		PolyglotEntityAI owner = newAI(sb, "js", "1;");
		owner.runIA();
		return owner;
	}

	/**
	 * le callback d'un bulbe est une Value liée AU CONTEXTE de l'invocateur. Quand ce contexte est
	 * fermé en cours de combat (limite d'ops atteinte, wall-clock, RAM saturée), l'invocateur en
	 * reconstruit un neuf au tour suivant — mais le bulbe rejoue TOUJOURS l'ancienne Value, désormais
	 * périmée. La simple interrogation `canExecute()` levait alors « Context execution was cancelled »,
	 * qui traversait BulbAI et ressortait en erreur INCONNUE : rapport d'erreur serveur (19 en prod) pour
	 * une situation normale. Attendu : le callback périmé est inerte.
	 */
	@Test(timeout = 60_000)
	public void staleSummonCallbackIsInertAfterContextRebuild() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			PolyglotEntityAI owner = polyglotOwner(sb);
			// Callback capturé pendant que le contexte de l'invocateur est vivant. Il reste exécutable
			// (contexte porteur intact) : seule sa PÉRIMATION doit le rendre inerte.
			Value callback = sb.createContext("js").eval("js", "(function() { return 1; })");
			FunctionLeekValue<Object> bulbCallback = TypeMarshaller.wrapGuestFunction(callback, owner);

			owner.dispose(); // fermeture du contexte, comme après une limite atteinte
			owner.runIA();   // tour suivant : contexte reconstruit, l'invocateur rejoue normalement

			Assert.assertNull("un callback capture sur le contexte d'avant doit etre inerte",
				bulbCallback.run(owner, null));
		}
	}

	/**
	 * Même régression, second détecteur : sur une Value dont le contexte a été ANNULÉ (limite de
	 * ressource) puis FERMÉ, la moindre interrogation lève — ce doit rester « plus exécutable ».
	 */
	@Test(timeout = 60_000)
	public void stalePolyglotValueNeverThrowsOutOfTheCallback() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js")) {
			PolyglotEntityAI owner = polyglotOwner(sb);

			// 1. Contexte ANNULÉ par sa limite de statements, comme un tour qui dépasse son budget.
			try (PolyglotSandbox dying = new PolyglotSandbox(100_000L, "js")) {
				Context cancelled = dying.createContext("js");
				Value callback = cancelled.eval("js", "(function() { return 1; })");
				try {
					// Corps non vide : une boucle vide n'émet aucun statement comptable, donc ne serait
					// jamais interrompue (cf TestPolyglotSpike.statementLimitStopsInfiniteLoop).
					cancelled.eval("js", "var i = 0; while (true) { i++; }");
					Assert.fail("le contexte doit etre annule par sa limite de statements");
				} catch (PolyglotException limitReached) {
					// Attendu : à partir d'ici toute utilisation de `callback` lève.
				}
				Assert.assertNull("un callback sur contexte annule doit etre inerte, pas lever",
					TypeMarshaller.wrapGuestFunction(callback, owner).run(owner, null));
			}

			// 2. Contexte simplement FERMÉ, ce que fait closeContext() (close(true)).
			Context closed = sb.createContext("js");
			Value callback = closed.eval("js", "(function() { return 1; })");
			closed.close(true);
			Assert.assertNull("un callback sur contexte ferme doit etre inerte, pas lever",
				TypeMarshaller.wrapGuestFunction(callback, owner).run(owner, null));
		}
	}

	/**
	 * Enveloppes POOLÉES (une instance par id) et objets en LECTURE SEULE.
	 *
	 * <p>Le pool étend aux Cell/Entity ce que Weapon/Chip faisaient déjà : sans lui, deux emballages du
	 * même id donnaient deux objets distincts, donc `me.cell === me.cell` valait false et toute
	 * comparaison par référence était perdue. Il évite en plus un getType() (15 opérations) par entité
	 * emballée, à chaque appel de getEnemies() & co.
	 *
	 * <p>Le partage impose le gel : sans lui un `c.id = 42` du joueur empoisonnerait la cellule partagée
	 * pour tout le reste du combat. En JS mono-fichier (sloppy mode) l'écriture est silencieusement
	 * ignorée, en Python elle lève.
	 */
	@Test
	public void wrappersArePooledAndReadOnly() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// IDENTITÉ : deux chemins vers le même id donnent LE MÊME objet.
			Assert.assertEquals(Boolean.TRUE, eval(sb, "me.cell === me.cell;"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Cell.get(me.cell.id) === me.cell;"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.getNearestEnemy() === Fight.getNearestEnemy();"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Fight.getNearestEnemy().cell.entity === Fight.getNearestEnemy();"));
			// Le pool ne fausse PAS la lecture : les getters restent live (l'id porte, pas la valeur).
			Assert.assertEquals((long) leek2.getFId(), ((Number) eval(sb, "Fight.getNearestEnemy().id;")).longValue());
			// Idem en Python (identité par `is`).
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "me.cell is me.cell"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Cell.get(me.cell.id) is me.cell"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Fight.getNearestEnemy() is Fight.getNearestEnemy()"));

			// LECTURE SEULE : l'écriture ne doit JAMAIS aboutir, donc jamais corrompre l'objet partagé.
			Assert.assertEquals(Boolean.TRUE, eval(sb,
				"var c = me.cell; var before = c.id; try { c.id = 999; } catch (e) {} c.id === before && me.cell.id === before;"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Object.isFrozen(me.cell) && Object.isFrozen(Fight.getNearestEnemy());"));
			// Python lève (pas d'équivalent du no-op silencieux d'un objet gelé en sloppy mode JS), et
			// surtout la cellule partagée sort intacte.
			Assert.assertEquals(Boolean.TRUE, evalPyBody(sb,
				"    try:\n"
				+ "        me.cell.id = 999\n"
				+ "        return False\n"
				+ "    except AttributeError:\n"
				+ "        return me.cell.id != 999\n"));

			// `me` reste inscriptible : singleton non poolé, où le joueur range déjà son état entre tours.
			Assert.assertEquals(Boolean.TRUE, eval(sb, "me.monEtat = 7; me.monEtat === 7;"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "(setattr(me, 'mon_etat', 7), me.mon_etat == 7)[1]"));
		}
	}

	/**
	 * Effect.item rend l'ARME ou la PUCE (comme caster/target rendent des Entity), au lieu d'un id nu.
	 * Résolu par une table id -> instance bâtie au boot, donc sans appel hôte : un isWeapon()+isChip()
	 * à chaque accès coûterait 25 opérations, dans une boucle sur les effets.
	 */
	/**
	 * Effect.item rend l'ARME ou la PUCE (comme caster/target rendent des Entity), au lieu d'un id nu.
	 * Résolu par une table id -> instance bâtie au boot, donc sans appel hôte : un isWeapon()+isChip()
	 * à chaque accès coûterait 25 opérations, dans une boucle sur les effets.
	 *
	 * <p>Vrai combat (et pas un eval isolé) : les effets actifs n'existent qu'une fois le tour engagé,
	 * avec des PT à dépenser. Résultats remontés par registres, comme activeEffectsWrapAfterSelfBuff.
	 */
	@Test
	public void effectItemIsAnInstance() throws Exception {
		String ai =
			"function turn() {"
			+ "  if (!Registers.get('done')) {"
			+ "    me.useChip(Chip.protein, me);"
			+ "    var withItem = me.effects.filter(function (x) { return x.item !== null; });"
			+ "    Registers.set('n', '' + withItem.length);"
			+ "    if (withItem.length > 0) {"
			+ "      var e = withItem[0];"
			+ "      Registers.set('isChip', e.item instanceof Chip ? '1' : '0');"
			+ "      Registers.set('same', e.item === Chip.protein ? '1' : '0');"
			+ "      Registers.set('rawId', '' + e.raw[5]);"
			+ "      Registers.set('itemId', '' + e.item.id);"
			+ "    }"
			+ "    Registers.set('done', '1');"
			+ "  }"
			+ "}";
		attachJsAI(leek1, ai);
		attachJsAI(leek2, ai);
		runFight();

		int n = Integer.parseInt(leek1.getRegister("n"));
		Assert.assertTrue("l'auto-buff doit produire un effet portant un item (n=" + n + ")", n >= 1);
		// L'effet porte l'INSTANCE de la puce, la meme que la constante objet (pool partage).
		Assert.assertEquals("Effect.item doit etre une instance de Chip", "1", leek1.getRegister("isChip"));
		Assert.assertEquals("Effect.item doit etre LA constante Chip.protein", "1", leek1.getRegister("same"));
		// L'id brut reste accessible via raw[5], et coincide avec celui de l'instance.
		Assert.assertEquals(leek1.getRegister("rawId"), leek1.getRegister("itemId"));
	}

	/**
	 * Accès par id : l'API ACCEPTE des ids partout (moveToward(210)) mais ne permettait pas le chemin
	 * inverse, ce qui bloquait dès qu'on rangeait un id dans un registre (les registres ne stockent
	 * que du texte, donc on en ressort un nombre, jamais un objet).
	 */
	@Test
	public void gettersByIdRoundTrip() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Entity.get(Fight.getNearestEnemy().id) === Fight.getNearestEnemy();"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Weapon.get(Weapon.pistol.id) === Weapon.pistol;"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Chip.get(Chip.protein.id) === Chip.protein;"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Item.get(Weapon.pistol.id) === Weapon.pistol && Item.get(Chip.protein.id) === Chip.protein;"));
			// Restriction de type : une puce n'est pas une arme, et un id inconnu ne rend rien.
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Weapon.get(Chip.protein.id) === null && Chip.get(Weapon.pistol.id) === null;"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Weapon.get(987654) === null && Cell.get(-1) === null;"));
			// Le vrai cas d'usage : un id passé par un registre (texte) redevient une entité.
			Assert.assertEquals(Boolean.TRUE, eval(sb,
				"Registers.set('cible', Fight.getNearestEnemy().id);"
				+ " Entity.get(parseInt(Registers.get('cible'))) === Fight.getNearestEnemy();"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Entity.get(Fight.getNearestEnemy().id) is Fight.getNearestEnemy()"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "Weapon.get(Weapon.pistol.id) is Weapon.pistol and Chip.get(Weapon.pistol.id) is None"));
		}
	}

	/**
	 * EFFECT_* mélangeait trois familles à plat : les TYPES d'effet, les MODIFICATEURS (bitmask de
	 * effect.modifiers) et les CIBLES (bitmask de feature.targets). Les deux dernières passent en
	 * sous-conteneurs, et ne doivent PLUS être accessibles à plat.
	 */
	@Test
	public void effectModifierAndTargetAreGrouped() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, eval(sb, "typeof Effect.Modifier.STACKABLE === 'number';"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "typeof Effect.Target.ALLIES === 'number';"));
			// Les types d'effet restent au niveau du conteneur.
			Assert.assertEquals(Boolean.TRUE, eval(sb, "typeof Effect.DAMAGE === 'number';"));
			// Plus de forme à plat pour les deux familles déplacées.
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Effect.MODIFIER_STACKABLE === undefined && Effect.TARGET_ALLIES === undefined;"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb,
				"isinstance(Effect.Modifier.STACKABLE, int) and isinstance(Effect.Target.ALLIES, int) and isinstance(Effect.DAMAGE, int)"));
			Assert.assertEquals(Boolean.TRUE, evalPy(sb, "not hasattr(Effect, 'MODIFIER_STACKABLE') and not hasattr(Effect, 'TARGET_ALLIES')"));
		}
	}

	/**
	 * GraalPy s'annonce Python 3.12 mais son module `math` n'a ni cbrt ni exp2 (CPython 3.11+),
	 * une IA Python plantait en AttributeError sur math.cbrt. Le prélude les comble dans `math` même,
	 * en Python pur, avec les erreurs de CPython sur une entrée non numérique.
	 */
	@Test
	public void mathCbrtAndExp2AreFilledIn() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			// 64 : la puissance 1/3 nue donne 3.9999999999999996, le pas de Newton rend 4.0.
			Assert.assertEquals("(4.0, -2.0, 10.0, 0.0, -0.0, inf, True, 1024.0, 0.5)", evalPyBody(sb,
				"    import math\n" +
				"    return repr((math.cbrt(64), math.cbrt(-8), math.cbrt(1000), math.cbrt(0), math.cbrt(-0.0),\n" +
				"        math.cbrt(math.inf), abs(math.cbrt(2.0) ** 3 - 2.0) < 1e-12, math.exp2(10), math.exp2(-1)))\n"));
			Assert.assertEquals("TypeError", evalPyBody(sb,
				"    import math\n    try:\n        math.cbrt(None)\n    except Exception as e:\n        return type(e).__name__\n"));
		}
	}

	/**
	 * Relecture de la doc Python, catégories Numbers et Strings : ce que la doc
	 * annonce désormais pour Python doit être ce que le moteur fait. `str()` natif (True/None avec
	 * la majuscule), objets de l'API lisibles (`Cell(42)` et non `<... object at 0x…>`), `min`/`max`
	 * variadiques ou sur itérable et sur tout type comparable, tranche à trois nombres, `math`
	 * qui lève hors domaine là où LeekScript renvoie NaN.
	 */
	@Test
	public void pythonStdlibBehavesAsDocumented() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals("True|None|[1, 2, 3]|{'a': 1}|lowr|a|1|1|Cell|str", evalPyBody(sb,
				"    try:\n" +
				"        cell = Field.cellFromXY(1, 2)\n" +
				"        class P:\n            def __str__(self): return 'P!'\n" +
				"        parts = [str(True), str(None), str([1, 2, 3]), str({'a': 1}), 'Hello world!'[2:10:2],\n" +
				"            min('b', 'a', 'c'), str(min([3, 1, 2])), str(max(1, 0, -5)), type(cell).__name__, type(str(P())).__name__]\n" +
				"        return '|'.join(parts)\n" +
				"    except Exception as e:\n        return type(e).__name__ + ': ' + str(e)\n"));
			// Représentation des enveloppes : le type et l'id, le contenu pour un tableau brut.
			Assert.assertEquals("True", evalPyBody(sb,
				"    cell = Field.cellFromXY(1, 2)\n" +
				"    w = me.weapons[0] if me.weapons else None\n" +
				"    ok = str(cell) == 'Cell(' + str(cell.id) + ')' and repr(me).startswith('Me(')\n" +
				"    ok = ok and (w is None or str(w) == 'Weapon(' + str(w.id) + ')')\n" +
				"    ok = ok and str(Fight.getNearestEnemy()).startswith('Leek(')\n" +
				"    ok = ok and str(me.effects) == '[]' and 'object at 0x' not in str(cell)\n" +
				"    return str(ok)\n"));
			// Miroir JS : String(cell) / `${cell}` donnent la même forme, plus de `[object Object]`.
			Assert.assertEquals(Boolean.TRUE, eval(sb,
				"String(me.cell) === 'Cell(' + me.cell.id + ')' && `${me}`.startsWith('Me(') && String(Fight.getNearestEnemy()).startsWith('Leek(');"));
			Assert.assertEquals("ValueError,ValueError,ValueError,ValueError,ValueError", evalPyBody(sb,
				"    import math\n" +
				"    names = []\n" +
				"    for f, x in ((math.log10, 0), (math.log2, -1), (math.log, 0), (math.sqrt, -1), (math.log10, -3)):\n" +
				"        try:\n            f(x)\n            names.append('none')\n" +
				"        except Exception as e:\n            names.append(type(e).__name__)\n" +
				"    return ','.join(names)\n"));
		}
	}

	/**
	 * `import json` / `import re` dans une IA Python : enum (importe par re) sous-classe dict
	 * (`class _EnumDict(dict)`). Le proxy de facturation de dict/list/set/tuple renvoyait un dict NU
	 * pour toute sous-classe -> AttributeError _member_names au premier import. Le proxy herite
	 * maintenant du vrai type et laisse les sous-classes se construire normalement.
	 */
	@Test
	public void playerCanSubclassBuiltinsAndImportJsonRe() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals("8|3|True|True|[1, 2]|Sub", evalPyBody(sb,
				"    import json, re\n" +
				"    class Sub(dict):\n        def hello(self): return 'Sub'\n" +
				"    s = Sub(); s['a'] = 1\n" +
				"    parts = [str(len(json.dumps({'a': 1}))), str(len(re.findall('a', 'banana'))),\n" +
				"        str(isinstance(s, dict)), str(isinstance([], list)), str(list((1, 2))), s.hello()]\n" +
				"    return '|'.join(parts)\n"));
		}
	}

	/**
	 * Les maps rendues par l'API (bulbStats, bulbCharacteristics, Registers.all()) arrivaient en Python en
	 * objet étranger à attributs : ni indexable (`stats[Entity.Stat.LIFE]` -> TypeError), ni itérable, alors
	 * que le .pyi les annonce en dict. Elles se lisent maintenant comme un dict, clés entières comprises.
	 */
	@Test
	public void pythonApiMapsReadLikeDicts() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals("True|2|True|False|True|True|True|True|314323|314323|7", evalPyBody(sb,
				"    s = Chip.punyBulb.bulbStats\n"
				+ "    Registers.set('reg1', '314323')\n"
				+ "    r = Registers.all()\n"
				+ "    return '|'.join(str(x) for x in (\n"
				+ "        list(s[Entity.Stat.LIFE]) == list(s[0]), len(s[Entity.Stat.LIFE]),\n"
				+ "        Entity.Stat.LIFE in s, 'absent' in s, len(s) > 1,\n"
				+ "        sorted(s.keys()) == sorted(k for k in s) and len(list(s.items())) == len(s),\n"
				+ "        sorted(dict(Chip.punyBulb.bulbCharacteristics)) == sorted(s),\n"
				+ "        Chip.spark.bulbStats is None,\n"
				+ "        r['reg1'], dict(r)['reg1'], r.get('absent', 7)))\n"));
		}
	}

	/** Le correctif Python ne change rien côté JS : la map reste un objet à clés chaînes, indexable par nombre. */
	@Test
	public void jsApiMapsStayPlainObjects() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			Assert.assertEquals(Boolean.TRUE, eval(sb,
				"var s = Chip.punyBulb.bulbStats;"
				+ " Object.keys(s).includes('0') && s[Entity.Stat.LIFE][1] === s['0'][1] && !(s instanceof Map);"));
			Assert.assertEquals(Boolean.TRUE, eval(sb, "Registers.set('reg2', 'x'); Registers.all().reg2 === 'x';"));
		}
	}

	/**
	 * Debug.log d'un objet de l'API en Python (Cell, Chip, Fight.me…) énumérait ses @property, qui mènent de
	 * proche en proche à toute l'API : STACKOVERFLOW, l'IA plantait. Un objet Python est maintenant converti
	 * par son __getstate__ (son __dict__, l'état d'une classe à __slots__, ou pour Fight.me son id, une
	 * @property), comme un objet JS par ses propriétés propres. Passé tel quel à Debug.log, un objet de l'API
	 * s'affiche comme avec print() / String(), dans les deux langages.
	 */
	@Test
	public void debugLogOfApiObjectsNeverOverflows() throws Exception {
		initFightOnly();
		try (PolyglotSandbox sb = new PolyglotSandbox("js", "python")) {
			PolyglotEntityAI ai = newAI(sb, "python", "def turn():\n"
				+ "    class Noeud:\n"
				+ "        def __init__(self): self.case = Fight.me.cell; self.n = 2\n"
				+ "        @property\n"
				+ "        def suivant(self): return Noeud()\n"
				+ "    class Point:\n"
				+ "        __slots__ = ('case',)\n"
				+ "        def __init__(self): self.case = Fight.me.cell\n"
				+ "    Debug.log(Fight.me.cell)\n"
				+ "    Debug.log(Fight.me)\n"
				+ "    Debug.log([Weapon.pistol, Chip.spark])\n"
				+ "    Debug.log({'arme': Weapon.pistol})\n"
				+ "    Debug.log(Noeud())\n"
				+ "    Debug.log([Fight.me])\n"
				+ "    Debug.log(Point())\n"
				+ "    return Fight.me.cell.id\n");
			leek1.setAI(ai); // Debug.log ecrit le journal via l'IA du poireau
			long cell = ((Number) ai.runIA()).longValue();
			long me = leek1.getFId();
			String logs = logs();
			for (String expected : new String[] { "Cell(" + cell + ")", "Me(" + me + ")", "[['id' : 37], ['id' : 18]]",
					"['arme' : ['id' : 37]]", "['case' : ['id' : " + cell + "], 'n' : 2]", "[['id' : " + me + "]]",
					"['case' : ['id' : " + cell + "]]" }) {
				Assert.assertTrue(expected + " absent du journal : " + logs, logs.contains(expected));
			}

			PolyglotEntityAI js = newAI(sb, "js", "Debug.log(Fight.me.cell); Debug.log([Fight.me.cell, Fight.me]); Fight.me.cell.id;");
			leek1.setAI(js);
			js.runIA();
			logs = logs();
			Assert.assertEquals("Cell(...) en Python puis en JS : " + logs, 2, logs.split(java.util.regex.Pattern.quote("Cell(" + cell + ")"), -1).length - 1);
			Assert.assertTrue(logs, logs.contains("[['id' : " + cell + "], ['id' : " + me + "]]"));
		}
	}

	/** Journal du combat, guillemets des messages normalises en ' pour des attentes lisibles. */
	private String logs() {
		return farmerLog.toJSON().toString().replace("\\\"", "'");
	}

}
