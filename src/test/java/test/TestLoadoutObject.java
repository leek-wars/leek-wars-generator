package test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.Generator;
import com.leekwars.generator.leek.FarmerLog;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.state.ComponentInstance;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.FightLoadout;
import com.leekwars.generator.state.LoadoutRules;

import tools.jackson.databind.JsonNode;

/**
 * setLoadout(objet) et getInventory() : un équipement construit en code, appliqué en beforeFight
 * avec un exemplaire de chaque objet par poireau de l'éleveur. Les vraies règles (niveaux,
 * capital) sont celles du serveur : ici des règles factices, la stat = le capital investi.
 */
public class TestLoadoutObject extends FightTestBase {

	private static final int FARMER = 7;
	private Leek a1, a2, b1;
	// Inventaire que les règles rendent à la demande, et nombre de demandes.
	private Map<Integer, Integer> lazyItems = null;
	private int itemRequests = 0;
	private List<ComponentInstance> lazyPieces = List.of();

	private static Leek farmerLeek(int id, String name, int farmer) {
		return new Leek(id, name, farmer, 10, 500, 6, 7, 100, 100, 10, 50, 10, 0, 0, 8, 30, 0, false, 0, 0, "", 0, "", "", "", 0);
	}

	@Override
	protected void createLeeks() {
		a1 = farmerLeek(1, "A1", FARMER);
		a2 = farmerLeek(2, "A2", FARMER);
		fight.getState().addEntity(0, a1);
		fight.getState().addEntity(0, a2);
		b1 = farmerLeek(3, "B1", 8);
		fight.getState().addEntity(1, b1);
		Generator.setLoadoutRules(new LoadoutRules() {
			@Override public FightLoadout resolve(JsonNode loadout, int level) {
				Map<Integer, Integer> stats = new HashMap<>();
				stats.put(Entity.STAT_STRENGTH, loadout.get("stats").get("strength").asInt());
				// Composants : le modèle et la force que doit ajouter la pièce améliorée voulue.
				var components = new ArrayList<FightLoadout.ComponentChoice>();
				for (var c : loadout.get("components")) {
					var wanted = c.path("stats").has("strength") ? Map.of(Entity.STAT_STRENGTH, c.get("stats").get("strength").asInt()) : null;
					components.add(new FightLoadout.ComponentChoice(c.get("item").asInt(), wanted));
				}
				return new FightLoadout(loadout.get("name").asString(), ids(loadout.get("weapons")), ids(loadout.get("forgotten_weapons")),
					ids(loadout.get("chips")), stats, stats, false, components);
			}
			@Override public int totalCapital(int level) { return level * 5; }
			@Override public int capitalFor(String stat, int bonus) { return bonus; }
			@Override public Map<Integer, Map<Integer, Integer>> farmerItems(java.util.Set<Integer> farmers) {
				itemRequests++;
				var items = new HashMap<Integer, Map<Integer, Integer>>();
				if (lazyItems != null && farmers.contains(FARMER)) items.put(FARMER, lazyItems);
				return items;
			}
			@Override public Map<Integer, List<ComponentInstance>> freeComponents(java.util.Set<Integer> farmers) {
				return farmers.contains(FARMER) ? Map.of(FARMER, lazyPieces) : Map.of();
			}
		});
	}

	@After
	public void resetRules() {
		Generator.setLoadoutRules(null);
	}

	private static List<Integer> ids(JsonNode list) {
		var out = new ArrayList<Integer>();
		for (var id : list) out.add(id.asInt());
		return out;
	}

	private void own(Map<Integer, Integer> items) {
		fight.getState().setFarmerItems(FARMER, items);
		fight.getState().setRestatPotionsAvailable(FARMER, 10);
	}

	/** Combat où seuls les deux poireaux de l'éleveur ont une IA. */
	private void run(String codeA1, String codeA2) throws Exception {
		attachAI(a1, codeA1);
		attachAI(a2, codeA2);
		attachAI(b1, "");
		runFight();
	}

	private static List<Integer> weapons(Leek leek) {
		return leek.getWeapons().stream().map(w -> w.getId()).toList();
	}

	private static final String TANK = "{weapons: [WEAPON_M_LASER, 'pistol'], chips: [CHIP_FLASH], stats: {strength: 50}}";

	@Test
	public void appliesAnObjectBuiltInCode() throws Exception {
		own(Map.of(47, 1, 37, 1, 6, 1));
		run("function beforeFight() { setRegister('ok', '' + setLoadout(" + TANK + ")) }", "");
		Assert.assertEquals("true", a1.getRegister("ok"));
		Assert.assertEquals(List.of(47, 37), weapons(a1));
		Assert.assertEquals(List.of(6), a1.getChips().stream().map(c -> c.getId()).toList());
		Assert.assertEquals(50, a1.getStrength());
	}

	@Test
	public void oneCopyPerLeek() throws Exception {
		// Un seul laser : le second poireau de l'éleveur qui le demande ne l'a pas.
		own(Map.of(47, 1, 37, 2, 6, 2));
		String code = "function beforeFight() { setLoadout(" + TANK + ") }";
		run(code, code);
		long lasers = List.of(a1, a2).stream().filter(l -> l.getWeapons().stream().anyMatch(w -> w.getId() == 47)).count();
		Assert.assertEquals(1, lasers);
		Assert.assertTrue(a1.getWeapons().stream().anyMatch(w -> w.getId() == 37));
		Assert.assertTrue(a2.getWeapons().stream().anyMatch(w -> w.getId() == 37));
	}

	@Test
	public void inventoryCountsWhatTheOtherLeeksDoNotWear() throws Exception {
		own(Map.of(47, 1, 37, 2, 6, 1, 292, 1));
		run("function beforeFight() { setLoadout({weapons: ['pistol'], chips: [CHIP_FLASH], stats: {strength: 1}}) }", "function beforeFight() { var inv = getInventory()\n"
			+ "setRegister('inv', jsonEncode([inv.weapons, inv.chips, inv.components, inv.capital])) }");
		// a1 porte un pistolet et le flash : il reste au second un laser, un pistolet, le core3, pas de flash.
		Assert.assertEquals("[[{\"item\":37,\"quantity\":1},{\"item\":47,\"quantity\":1}],[],[{\"alterations\":[],\"base\":{\"cores\":10,\"frequency\":30,\"tp\":1},\"bonuses\":{},\"item\":292,\"quantity\":1,\"stats\":{\"cores\":10,\"frequency\":30,\"tp\":1}}],50]", a2.getRegister("inv"));
	}

	@Test
	public void jsInventoryAndObjectLoadout() throws Exception {
		own(Map.of(47, 1, 6, 1));
		attachJsAI(a1, "function beforeFight() { var inv = Fight.me.getInventory();"
			+ " var ok = Fight.me.setLoadout({ weapons: inv.weapons.map(function (w) { return w.item; }), chips: [], stats: { strength: 70 } });"
			+ " Registers.set('ok', '' + ok + ' ' + inv.capital); }\nfunction turn() {}");
		attachAI(a2, "");
		attachAI(b1, "");
		runFight();
		Assert.assertEquals("true 50", a1.getRegister("ok"));
		Assert.assertEquals(List.of(47), weapons(a1));
		Assert.assertEquals(70, a1.getStrength());
	}

	private void attachJsAI(Leek leek, String code) {
		attachAI(leek, new leekscript.compiler.AIFile("loadout_object_" + System.nanoTime() + ".js", code,
			System.currentTimeMillis(), leekscript.compiler.LeekScript.LATEST_VERSION, leek.getId(), false));
	}

	@Test
	public void forgottenWeaponsStayCandidatesAndCountOnce() throws Exception {
		// Deux armes oubliées listées comme armes, dont une aussi en candidate : une seule portée.
		own(Map.of(116, 1, 117, 1, 37, 1));
		run("function beforeFight() { setLoadout({weapons: [116, 117, 'pistol'], forgotten_weapons: [116], stats: {strength: 1}}) }", "");
		var ids = weapons(a1);
		Assert.assertEquals(1, ids.stream().filter(id -> id == 116 || id == 117).count());
		Assert.assertTrue(ids.contains(37));
		Assert.assertEquals(ids.size(), ids.stream().distinct().count());
	}

	@Test
	public void aTakenForgottenCandidateWarnsOnlyWhenNoneIsFree() throws Exception {
		// a1 porte le seul 116 : a2, qui le préfère, se rabat sur 117 sans avertissement.
		own(Map.of(116, 1, 117, 1, 37, 2));
		run("function beforeFight() { setLoadout({weapons: ['pistol'], forgotten_weapons: [116], stats: {strength: 1}}) }",
			"function beforeFight() { setLoadout({weapons: ['pistol'], forgotten_weapons: [116, 117], stats: {strength: 1}}) }");
		Assert.assertTrue(weapons(a1).contains(116));
		Assert.assertTrue(weapons(a2).contains(117));
		Assert.assertFalse(systemLogs().contains(FarmerLog.LOADOUT_ITEMS_UNAVAILABLE));
		Assert.assertFalse(systemLogs().contains(FarmerLog.LOADOUT_FORGOTTEN_ALREADY_EQUIPPED));
	}

	@Test
	public void noFreeForgottenCandidateWarns() throws Exception {
		own(Map.of(116, 1, 37, 2));
		String code = "function beforeFight() { setLoadout({weapons: ['pistol'], forgotten_weapons: [116], stats: {strength: 1}}) }";
		run(code, code);
		Assert.assertEquals(List.of(37), weapons(a2));
		Assert.assertTrue(systemLogs().contains(FarmerLog.LOADOUT_ITEMS_UNAVAILABLE));
	}

	/** Codes des messages système du combat ([entité, type, erreur, code, paramètres]). */
	private List<Integer> systemLogs() {
		var keys = new ArrayList<Integer>();
		for (var action : farmerLog.toJSON().values()) {
			for (var log : action) {
				if (log.size() >= 4 && log.get(3).isInt()) keys.add(log.get(3).asInt());
			}
		}
		return keys;
	}

	@Test
	public void anUnownedForgottenWeaponIsRefused() throws Exception {
		own(Map.of(37, 1));
		run("function beforeFight() { setLoadout({weapons: [116, 'pistol'], stats: null}) }", "");
		Assert.assertEquals(List.of(37), weapons(a1));
		Assert.assertEquals(100, a1.getStrength()); // stats: null = pas de répartition
	}

	@Test
	public void withoutStatsOnlyTheGearChanges() throws Exception {
		own(Map.of(37, 1));
		run("function beforeFight() { setLoadout({weapons: ['pistol']}) }", "");
		Assert.assertEquals(List.of(37), weapons(a1));
		Assert.assertEquals(100, a1.getStrength()); // capital gardé, aucune potion
		Assert.assertEquals(10, fight.getState().getRestatPotionsAvailable(FARMER));
	}

	@Test
	public void statsWithoutCapitalKeepTheCapital() throws Exception {
		// Ce que rend getLoadout d'un fichier sans stats : toutes à zéro. Pas une répartition, pas plus
		// qu'une clé inconnue (lue à zéro par la normalisation).
		own(Map.of(37, 2));
		run("function beforeFight() { setLoadout({weapons: ['pistol'], stats: {strength: 0, life: 0}}) }",
			"function beforeFight() { setLoadout({weapons: ['pistol'], stats: {strenght: 100}}) }");
		Assert.assertEquals(List.of(37), weapons(a1));
		Assert.assertEquals(100, a1.getStrength());
		Assert.assertEquals(100, a2.getStrength());
		Assert.assertEquals(10, fight.getState().getRestatPotionsAvailable(FARMER));
	}

	@Test
	public void unknownInventoryRefusesAnObject() throws Exception {
		run("function beforeFight() { setRegister('ok', '' + setLoadout(" + TANK + ")) }", "");
		Assert.assertEquals("false", a1.getRegister("ok"));
	}

	@Test
	public void aNumberIsStillALoadoutName() throws Exception {
		var stats = new HashMap<Integer, Integer>();
		stats.put(Entity.STAT_STRENGTH, 300);
		a1.addLoadout(new FightLoadout("1", List.of(), List.of(), List.of(), stats));
		own(Map.of());
		run("function beforeFight() { var n = 1\nsetRegister('ok', '' + setLoadout(n)) }", "");
		Assert.assertEquals("true", a1.getRegister("ok"));
		Assert.assertEquals(300, a1.getStrength());
	}

	@Test
	public void withoutRulesAnObjectIsRefused() throws Exception {
		Generator.setLoadoutRules(null);
		run("function beforeFight() { setRegister('ok', '' + setLoadout(" + TANK + ")) }", "");
		Assert.assertEquals("false", a1.getRegister("ok"));
	}

	@Test
	public void theInventoryIsAskedOnlyWhenNeeded() throws Exception {
		lazyItems = Map.of(37, 1);
		run("function beforeFight() { setRegister('ok', '' + setLoadout({weapons: ['pistol']})) }", "");
		Assert.assertEquals("true", a1.getRegister("ok"));
		Assert.assertEquals(List.of(37), weapons(a1));
		Assert.assertEquals(1, itemRequests);
	}

	@Test
	public void noInventoryRequestWithoutLoadout() throws Exception {
		run("", "");
		Assert.assertEquals(0, itemRequests);
	}

	@Test
	public void aSavedLoadoutAlsoTakesOneCopyPerLeek() throws Exception {
		// Un laser et une plaque de fer (vie 50, résistance 40) pour deux poireaux qui prennent le même ensemble.
		var stats = new HashMap<Integer, Integer>();
		stats.put(Entity.STAT_STRENGTH, 50);
		stats.put(Entity.STAT_RESISTANCE, 40);
		for (var leek : List.of(a1, a2)) {
			leek.addLoadout(new FightLoadout("tank", List.of(47, 37), List.of(), List.of(), stats, Map.of(Entity.STAT_STRENGTH, 50), false,
				List.of(new FightLoadout.ComponentChoice(294, null))));
		}
		own(Map.of(47, 1, 37, 2, 294, 1));
		run("function beforeFight() { setLoadout('tank') }", "function beforeFight() { setLoadout('tank') }");
		var first = weapons(a1).contains(47) ? a1 : a2;
		var second = first == a1 ? a2 : a1;
		Assert.assertEquals(List.of(47, 37), weapons(first));
		Assert.assertEquals(List.of(37), weapons(second));
		Assert.assertEquals(40, first.getStat(Entity.STAT_RESISTANCE));
		Assert.assertEquals(0, second.getStat(Entity.STAT_RESISTANCE));
		Assert.assertEquals(50, second.getStrength());
	}

	@Test
	public void aSavedLoadoutIsKeptWhenTheInventoryIsUnknown() throws Exception {
		var stats = new HashMap<Integer, Integer>();
		stats.put(Entity.STAT_STRENGTH, 50);
		for (var leek : List.of(a1, a2)) leek.addLoadout(new FightLoadout("tank", List.of(47), List.of(), List.of(), stats));
		run("function beforeFight() { setLoadout('tank') }", "function beforeFight() { setLoadout('tank') }");
		Assert.assertEquals(List.of(47), weapons(a1));
		Assert.assertEquals(List.of(47), weapons(a2));
	}

	@Test
	public void anEnemyLeekOfTheSameFarmerTakesNothing() throws Exception {
		// Combat de test entre deux poireaux du même éleveur : chaque équipe a ses exemplaires.
		b1.setFarmer(FARMER);
		own(Map.of(47, 1));
		attachAI(a1, "function beforeFight() { setLoadout({weapons: [WEAPON_M_LASER]}) }");
		attachAI(a2, "");
		attachAI(b1, "function beforeFight() { setLoadout({weapons: [WEAPON_M_LASER]}) }");
		runFight();
		Assert.assertEquals(List.of(47), weapons(a1));
		Assert.assertEquals(List.of(47), weapons(b1));
	}

	@Test
	public void improvedPiecesShowInTheInventoryAndCanBeTaken() throws Exception {
		// Deux core3 dont un amélioré (+7 force), lu à la demande : le premier poireau le prend.
		lazyItems = Map.of(292, 2);
		lazyPieces = List.of(new ComponentInstance(900, 292, Map.of(Entity.STAT_STRENGTH, 7)));
		fight.getState().setRestatPotionsAvailable(FARMER, 10);
		String take = "setLoadout({components: [{item: 292, stats: {strength: 7}}], stats: {strength: 10}})";
		run("function beforeFight() { setRegister('inv', jsonEncode(getInventory().components))\n" + take + " }",
			"function beforeFight() { " + take + "\nsetRegister('inv', jsonEncode(getInventory().components)) }");
		Assert.assertEquals("[{\"alterations\":[],\"base\":{\"cores\":10,\"frequency\":30,\"tp\":1},\"bonuses\":{\"strength\":7},\"item\":292,\"leek\":null,\"quantity\":1,\"stats\":{\"cores\":10,\"frequency\":30,\"strength\":7,\"tp\":1}},"
			+ "{\"alterations\":[],\"base\":{\"cores\":10,\"frequency\":30,\"tp\":1},\"bonuses\":{},\"item\":292,\"quantity\":1,\"stats\":{\"cores\":10,\"frequency\":30,\"tp\":1}}]", a1.getRegister("inv"));
		Assert.assertEquals(17, a1.getStrength());
		Assert.assertEquals(10, a2.getStrength());
		// Le second a pris la pièce de base : son inventaire ne compte que la sienne, sans amélioration.
		Assert.assertEquals("[{\"alterations\":[],\"base\":{\"cores\":10,\"frequency\":30,\"tp\":1},\"bonuses\":{},\"item\":292,\"quantity\":1,\"stats\":{\"cores\":10,\"frequency\":30,\"tp\":1}}]", a2.getRegister("inv"));
	}

	@Test
	public void theFightRecordsTheEquipmentPlayed() throws Exception {
		// Le rapport montre l'équipement joué, pas celui d'avant combat : armes, puces, composants
		// (la pièce améliorée avec son altération), et le nom de l'ensemble.
		lazyItems = Map.of(292, 2, 47, 1, 6, 1);
		lazyPieces = List.of(new ComponentInstance(900, 292, Map.of(Entity.STAT_STRENGTH, 7)));
		fight.getState().setRestatPotionsAvailable(FARMER, 10);
		run("function beforeFight() { setLoadout({name: 'Tank', weapons: [WEAPON_M_LASER], chips: [CHIP_FLASH], components: [{item: 292, stats: {strength: 7}}], stats: {strength: 10}}) }",
			"function beforeFight() { setLoadout({components: [{item: 292}], stats: {strength: 10}}) }");
		var tank = snapshot(a1);
		var equipment = tank.get("equipment");
		Assert.assertEquals("[47]", equipment.get("weapons").toString());
		Assert.assertEquals("[6]", equipment.get("chips").toString());
		Assert.assertEquals("[{\"template\":292,\"stats\":{\"strength\":7}}]", equipment.get("components").toString());
		Assert.assertEquals("Tank", equipment.get("loadout").asString());
		Assert.assertEquals(17, tank.get("strength").intValue());
		// Équipement construit sans nom : marqué quand même, la pièce de base sans altération.
		var other = snapshot(a2).get("equipment");
		Assert.assertEquals("", other.get("loadout").asString());
		Assert.assertEquals("[{\"template\":292}]", other.get("components").toString());
		// Sans setLoadout(), le poireau joue son équipement d'avant combat : pas de nom d'ensemble.
		var enemy = snapshot(b1).get("equipment");
		Assert.assertFalse(enemy.has("loadout"));
		Assert.assertEquals("[]", enemy.get("weapons").toString());
	}

	@Test
	public void currentLoadoutShowsTheWornPiecesAndTheCapital() throws Exception {
		// Avant tout setLoadout : l'équipement d'avant combat, la pièce améliorée tenue avec son
		// altération, le capital investi du poireau. Rendu à setLoadout, il ne change rien.
		own(Map.of(292, 1, 47, 1));
		a1.setComponentTemplates(List.of(292));
		a1.setHeldComponents(List.of(new ComponentInstance(900, 292, Map.of(Entity.STAT_STRENGTH, 7))));
		a1.setCapitalStats(Map.of(Entity.STAT_STRENGTH, 40));
		a1.addWeapon(com.leekwars.generator.weapons.Weapons.getWeapon(47));
		int strength = a1.getStrength();
		run("function beforeFight() { var l = getCurrentLoadout()\n"
			+ "setRegister('before', jsonEncode([l.name, l.weapons, l.chips, l.components, l.capitals.strength, l.capitals.life, l.stats.strength == getStrength()]))\n"
			+ "setRegister('ok', '' + setLoadout(l))\n"
			+ "setRegister('after', jsonEncode(getCurrentLoadout().components)) }", "");
		Assert.assertEquals("[\"\",[47],[],[{\"base\":{\"cores\":10,\"frequency\":30,\"tp\":1},\"bonuses\":{\"strength\":7},\"item\":292,\"stats\":{\"cores\":10,\"frequency\":30,\"strength\":7,\"tp\":1}}],40,0,true]", a1.getRegister("before"));
		Assert.assertEquals("true", a1.getRegister("ok"));
		Assert.assertEquals("[{\"base\":{\"cores\":10,\"frequency\":30,\"tp\":1},\"bonuses\":{\"strength\":7},\"item\":292,\"stats\":{\"cores\":10,\"frequency\":30,\"strength\":7,\"tp\":1}}]", a1.getRegister("after"));
		Assert.assertEquals(List.of(47), weapons(a1));
	}

	@Test
	public void currentLoadoutFollowsSetLoadout() throws Exception {
		// Après setLoadout : son nom, ses objets, la pièce prise dans le pot, sa répartition.
		lazyItems = Map.of(292, 1, 6, 1);
		lazyPieces = List.of(new ComponentInstance(900, 292, Map.of(Entity.STAT_STRENGTH, 7)));
		fight.getState().setRestatPotionsAvailable(FARMER, 10);
		run("function beforeFight() { setLoadout({name: 'Tank', chips: [CHIP_FLASH], components: [{item: 292, stats: {strength: 7}}], stats: {strength: 10}})\n"
			+ "var l = getCurrentLoadout()\n"
			+ "setRegister('l', jsonEncode([l.name, l.chips, l.components, l.capitals.strength, l.stats.strength])) }", "");
		Assert.assertEquals("[\"Tank\",[6],[{\"base\":{\"cores\":10,\"frequency\":30,\"tp\":1},\"bonuses\":{\"strength\":7},\"item\":292,\"stats\":{\"cores\":10,\"frequency\":30,\"strength\":7,\"tp\":1}}],10,17]", a1.getRegister("l"));
	}

	@Test
	public void jsAndPythonCurrentLoadout() throws Exception {
		own(Map.of(47, 1));
		a1.addWeapon(com.leekwars.generator.weapons.Weapons.getWeapon(47));
		a2.addWeapon(com.leekwars.generator.weapons.Weapons.getWeapon(47));
		attachJsAI(a1, "function beforeFight() { var l = Fight.me.getCurrentLoadout(); Registers.set('w', JSON.stringify(l.weapons) + ' ' + typeof l.capitals.strength); }\nfunction turn() {}");
		attachAI(a2, new leekscript.compiler.AIFile("loadout_current_" + System.nanoTime() + ".py",
			"def beforeFight():\n    l = Fight.me.getCurrentLoadout()\n    Registers.set('w', str(l['weapons']) + ' ' + str(len(l['components'])))\n\ndef turn():\n    pass\n",
			System.currentTimeMillis(), leekscript.compiler.LeekScript.LATEST_VERSION, a2.getId(), false));
		attachAI(b1, "");
		runFight();
		Assert.assertEquals("[47] number", a1.getRegister("w"));
		Assert.assertEquals("[47] 0", a2.getRegister("w"));
	}

	@Test
	public void piecesWornByAbsentLeeksCanBeTaken() throws Exception {
		// Pièces améliorées portées hors combat : celle d'un poireau absent (1549) est listée avec
		// son porteur et se prend en passant l'entrée telle quelle ; celle de a2, présent, non.
		lazyItems = Map.of(292, 2);
		lazyPieces = List.of(new ComponentInstance(901, 292, Map.of(Entity.STAT_STRENGTH, 5), 1549),
			new ComponentInstance(902, 292, Map.of(Entity.STAT_STRENGTH, 9), 2));
		fight.getState().setRestatPotionsAvailable(FARMER, 10);
		run("function beforeFight() { var c = getInventory().components\n"
			+ "setRegister('inv', jsonEncode([count(c), c[0].leek, c[0].bonuses, c[0].quantity, c[1].bonuses, c[1].quantity]))\n"
			+ "setLoadout({components: [c[0]], stats: {strength: 10}}) }", "");
		Assert.assertEquals("[2,1549,{\"strength\":5},1,{},1]", a1.getRegister("inv"));
		Assert.assertEquals(15, a1.getStrength());
	}

	@Test
	public void currentLoadoutKeepsTheOwnCapitalAfterSetLoadoutWithoutStats() throws Exception {
		// Un setLoadout(…, false) après un restat : le poireau rejoue son capital à lui.
		own(Map.of(47, 1));
		a1.setCapitalStats(Map.of(Entity.STAT_STRENGTH, 40));
		run("function beforeFight() { setLoadout({stats: {strength: 10}})\n"
			+ "setRegister('a', '' + getCurrentLoadout().capitals.strength)\n"
			+ "setLoadout({weapons: [WEAPON_M_LASER], stats: {strength: 10}}, false)\n"
			+ "setRegister('b', '' + getCurrentLoadout().capitals.strength) }", "");
		Assert.assertEquals("10", a1.getRegister("a"));
		Assert.assertEquals("40", a1.getRegister("b"));
		Assert.assertEquals(40, a1.getStrength());
	}

	@Test
	public void codeWrittenForTheOldInventoryFormatStillRuns() throws Exception {
		// IA écrites pour une entrée par modèle : elles parcourent alterations et lisent base.
		lazyItems = Map.of(292, 2);
		lazyPieces = List.of(new ComponentInstance(900, 292, Map.of(Entity.STAT_STRENGTH, 7)));
		attachAI(a1, "function beforeFight() { var n = 0\nfor (var c in getInventory().components) {\n"
			+ "var b = c.base\nfor (var a in c.alterations) { n++ } }\nsetRegister('ok', 'ok ' + n) }");
		attachJsAI(a2, "function beforeFight() { var inv = Fight.me.getInventory(); var n = 0;"
			+ " for (const c of inv.components) { for (const a of c.alterations ?? []) n++; for (const a of c.alterations) n++; }"
			+ " Registers.set('ok', 'ok ' + n); }\nfunction turn() {}");
		attachAI(b1, "");
		runFight();
		Assert.assertEquals("ok 0", a1.getRegister("ok"));
		Assert.assertEquals("ok 0", a2.getRegister("ok"));
	}
}
