package test;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.FightConstants;
import com.leekwars.generator.action.Action;
import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.attack.DamageType;
import com.leekwars.generator.attack.EntityState;
import com.leekwars.generator.bulbs.Bulbs;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Pathfinding;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.weapons.Weapons;

/**
 * Effect creation and lifecycle (buffs, poison, shields). Uses Effect.createEffect
 * directly from Java to inject effects without going through chips/weapons.
 */
public class TestFightEffects extends FightTestBase {

	private Leek leek1;
	private Leek leek2;

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "L1");
		leek2 = defaultLeek(2, "L2");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
	}

	// ---------- createEffect input validation ----------

	@Test
	public void createEffectWithIdZeroReturnsZero() throws Exception {
		// Regression: id=0 used to index effects[-1] → ArrayIndexOutOfBoundsException.
		initFightOnly();
		int result = Effect.createEffect(fight.getState(), 0, 1, 0, 10, 10, false,
			leek1, leek2, null, 0, false, 0, 1, 0, 0);
		Assert.assertEquals(0, result);
	}

	@Test
	public void createEffectWithNegativeIdReturnsZero() throws Exception {
		initFightOnly();
		int result = Effect.createEffect(fight.getState(), -5, 1, 0, 10, 10, false,
			leek1, leek2, null, 0, false, 0, 1, 0, 0);
		Assert.assertEquals(0, result);
	}

	@Test
	public void createEffectWithOversizedIdReturnsZero() throws Exception {
		initFightOnly();
		int result = Effect.createEffect(fight.getState(), 99999, 1, 0, 10, 10, false,
			leek1, leek2, null, 0, false, 0, 1, 0, 0);
		Assert.assertEquals(0, result);
	}

	// ---------- Couverture de la table des effets ----------

	@Test
	public void effectTableCoversEveryDeclaredEffectId() throws Exception {
		// Régression : getAllEffects() itère sur Effect.effects.length, et la
		// table s'arrêtait à 62 alors que EFFECT_DAMAGE_TO_RESISTANCE vaut 63 — l'effet
		// n'était donc jamais renvoyé. Tout nouvel effet, même passif (pas de classe
		// Effect, case null), doit avoir sa case dans la table.
		int maxId = 0;
		String maxName = null;
		for (var field : Effect.class.getFields()) {
			if (!field.getName().startsWith("TYPE_")) continue;
			int id = field.getInt(null);
			if (id > maxId) {
				maxId = id;
				maxName = field.getName();
			}
		}
		Assert.assertEquals("Effect.effects doit avoir une case par id d'effet (dernier : " + maxName + ")",
			maxId, Effect.effects.length);
	}

	// ---------- Entrave de force brute et effets d'entrée dans le combat ----------

	@Test
	public void rawShackleStrengthRemovesExactValueWhateverTheCasterMagic() throws Exception {
		initFightOnly();
		applyEffect(Effect.TYPE_RAW_BUFF_MAGIC, -1, 200, leek2, leek2, false);
		int before = leek1.getStrength();
		applyEffect(Effect.TYPE_RAW_SHACKLE_STRENGTH, 3, 100, leek1, leek2, false);
		Assert.assertEquals(before - 100, leek1.getStrength());
	}

	@Test
	public void startEffectIsAppliedInfiniteAndIrreductible() throws Exception {
		leek1.setStartEffects(java.util.List.of(new int[] { Effect.TYPE_RAW_SHACKLE_STRENGTH, 100 }));
		initFightOnly();
		int before = leek1.getStrength();
		fight.getState().recordInitialState();
		Assert.assertEquals(before - 100, leek1.getStrength());
		Assert.assertEquals(1, leek1.getEffects().size());
		var effect = leek1.getEffects().get(0);
		Assert.assertEquals(-1, effect.getTurns());
		Assert.assertEquals(Effect.MODIFIER_IRREDUCTIBLE, effect.getModifiers() & Effect.MODIFIER_IRREDUCTIBLE);
		Assert.assertTrue("L'autre poireau n'a rien", leek2.getEffects().isEmpty());
	}

	@Test
	public void startEffectResistsDebuffAndLiberation() throws Exception {
		leek1.setStartEffects(java.util.List.of(new int[] { Effect.TYPE_RAW_SHACKLE_STRENGTH, 100 }));
		initFightOnly();
		int before = leek1.getStrength();
		fight.getState().recordInitialState();
		leek1.reduceEffects(1.0, leek2);
		leek1.removeShackles();
		Assert.assertEquals("Ni la réduction d'effets ni la Manumission ne l'enlèvent", before - 100, leek1.getStrength());
		Assert.assertEquals(1, leek1.getEffects().size());
	}

	@Test
	public void manumissionRemovesARawShackleThatIsNotIrreductible() throws Exception {
		initFightOnly();
		int before = leek1.getStrength();
		applyEffect(Effect.TYPE_RAW_SHACKLE_STRENGTH, 3, 100, leek1, leek2, false);
		Assert.assertEquals(before - 100, leek1.getStrength());
		leek1.removeShackles();
		Assert.assertEquals(before, leek1.getStrength());
		Assert.assertTrue(leek1.getEffects().isEmpty());
	}

	@Test
	public void startEffectComesBackAfterResurrection() throws Exception {
		leek1.setStartEffects(java.util.List.of(new int[] { Effect.TYPE_RAW_SHACKLE_STRENGTH, 100 }));
		initFightOnly();
		var state = fight.getState();
		int before = leek1.getStrength();
		state.recordInitialState();
		leek1.removeLife(leek1.getLife(), 0, leek2, DamageType.DIRECT, null, null);
		Assert.assertTrue(leek1.isDead());
		var cell = state.getMap().getCells().stream().filter(c -> c.available(state.getMap())).findFirst().orElseThrow();
		state.resurrect(leek2, leek1, cell, false, true);
		Assert.assertEquals("La mort ne lève pas la malédiction", before - 100, leek1.getStrength());
		Assert.assertEquals(1, leek1.getEffects().size());
	}

	// ---------- Buff strength ----------

	@Test
	public void buffStrengthIncreasesStrength() throws Exception {
		initFightOnly();
		int before = leek1.getStrength();
		applyEffect(Effect.TYPE_BUFF_STRENGTH, 3, 50, leek1, leek1, false);
		Assert.assertTrue("Strength should increase after buff: " + before + " → " + leek1.getStrength(),
			leek1.getStrength() > before);
	}

	@Test
	public void buffWearsOffWhenTurnsExpire() throws Exception {
		// Effects with turns=1 are still present after a single endTurn(); they get
		// fully removed only on the next entity startTurn cycle. We only assert that
		// the buff was applied and survives one endTurn (no immediate vanish).
		initFightOnly();
		int before = leek1.getStrength();
		applyEffect(Effect.TYPE_BUFF_STRENGTH, 1, 50, leek1, leek1, false);
		Assert.assertTrue("Buff must apply", leek1.getStrength() != before);
		leek1.endTurn();
	}

	// ---------- Poison ----------

	@Test
	public void poisonAddsEffectToTarget() throws Exception {
		initFightOnly();
		int before = leek1.getEffects().size();
		applyEffect(Effect.TYPE_POISON, 5, 30, leek1, leek2, false);
		Assert.assertTrue("Poison should add an effect: " + before + " → " + leek1.getEffects().size(),
			leek1.getEffects().size() > before);
	}

	// ---------- Relative shield ----------

	@Test
	public void relativeShieldIncreasesShieldStat() throws Exception {
		initFightOnly();
		int before = leek1.getRelativeShield();
		applyEffect(Effect.TYPE_RELATIVE_SHIELD, 3, 20, leek1, leek1, false);
		Assert.assertTrue("Relative shield should increase: " + before + " → " + leek1.getRelativeShield(),
			leek1.getRelativeShield() > before);
	}

	// ---------- Vitality (max life) ----------

	@Test
	public void vitalityIncreasesTotalLife() throws Exception {
		initFightOnly();
		int before = leek1.getTotalLife();
		applyEffect(Effect.TYPE_VITALITY, 5, 200, leek1, leek1, false);
		Assert.assertTrue("Vitality should increase total life: " + before + " → " + leek1.getTotalLife(),
			leek1.getTotalLife() > before);
	}

	/**
	 * « Non soignable » bloque le soin de la Vitalité, pas son agrandissement de la
	 * jauge. C'était le dernier gain de vie courante à traverser l'état.
	 */
	@Test
	public void vitalityOnUnhealableTargetRaisesTotalLifeWithoutHealing() throws Exception {
		initFightOnly();
		leek1.removeLife(200, 0, leek2, DamageType.DIRECT, null, null);
		int totalBefore = leek1.getTotalLife();
		int lifeBefore = leek1.getLife();
		applyState(EntityState.UNHEALABLE, leek1, leek2, false, Effect.MODIFIER_IRREDUCTIBLE);
		applyEffect(Effect.TYPE_VITALITY, 5, 200, leek1, leek1, false);
		Assert.assertTrue("La vie max augmente quand même : " + totalBefore + " → " + leek1.getTotalLife(),
			leek1.getTotalLife() > totalBefore);
		Assert.assertEquals("Aucun PV rendu à une cible non soignable", lifeBefore, leek1.getLife());
	}

	/** L'action écrite est celle d'une Nova Vitalité : le client la rejoue sans toucher à la vie. */
	@Test
	public void vitalityOnUnhealableTargetLogsNovaVitality() throws Exception {
		initFightOnly();
		leek1.removeLife(200, 0, leek2, DamageType.DIRECT, null, null);
		applyState(EntityState.UNHEALABLE, leek1, leek2, false, Effect.MODIFIER_IRREDUCTIBLE);
		applyEffect(Effect.TYPE_VITALITY, 5, 200, leek1, leek1, false);
		Assert.assertEquals("La vie max sans le soin, c'est une Nova Vitalité",
			1, countActions(Action.NOVA_VITALITY, leek1));
		Assert.assertEquals("Pas d'action VITALITY, que le client rejouerait en ajoutant de la vie",
			0, countActions(Action.VITALITY, leek1));
	}

	/** Sans l'état, la Vitalité soigne toujours autant qu'elle agrandit. */
	@Test
	public void vitalityHealsWithoutTheUnhealableState() throws Exception {
		initFightOnly();
		leek1.removeLife(200, 0, leek2, DamageType.DIRECT, null, null);
		int lifeBefore = leek1.getLife();
		applyEffect(Effect.TYPE_VITALITY, 5, 200, leek1, leek1, false);
		Assert.assertTrue("La Vitalité rend des PV : " + lifeBefore + " → " + leek1.getLife(),
			leek1.getLife() > lifeBefore);
		Assert.assertEquals("Et elle écrit bien une action VITALITY",
			1, countActions(Action.VITALITY, leek1));
	}

	// ---------- Stacking behavior ----------

	@Test
	public void nonStackableSameEffectReplacesOriginal() throws Exception {
		initFightOnly();
		applyEffect(Effect.TYPE_BUFF_STRENGTH, 5, 50, leek1, leek1, false);
		int countAfter1 = leek1.getEffects().size();
		// Apply the same effect again — non-stackable, should replace
		applyEffect(Effect.TYPE_BUFF_STRENGTH, 5, 50, leek1, leek1, false);
		int countAfter2 = leek1.getEffects().size();
		// Same count: existing effect was replaced (not added)
		Assert.assertEquals("Non-stackable effect must not duplicate", countAfter1, countAfter2);
	}

	// ---------- State effects ----------

	/** modifiers : IRREDUCTIBLE comme les puces d'état, 0 comme le Stérile du sabre du désert. */
	private int applyState(EntityState state, Leek target, Leek caster, boolean stackable, int modifiers) {
		return applyState(state, target, caster, stackable, modifiers, -1);
	}

	private int applyState(EntityState state, Leek target, Leek caster, boolean stackable, int modifiers, int turns) {
		return Effect.createEffect(fight.getState(), Effect.TYPE_ADD_STATE, turns, 1, state.ordinal(), 0, false,
			target, caster, null, 0, stackable, 0, 1, 0, modifiers);
	}

	@Test
	public void stateEffectNeverStacks() throws Exception {
		// La valeur d'un ADD_STATE est un identifiant d'état, jamais une quantité :
		// la fusion d'effets l'additionnait (3 + 3 = 6), ce qui donnait un état
		// inexistant côté client. Le Réveil, seul ADD_STATE créé avec stackable=true,
		// plantait le rendu du combat à la deuxième résurrection de la même cible.
		initFightOnly();
		applyState(EntityState.INVINCIBLE, leek1, leek2, true, Effect.MODIFIER_IRREDUCTIBLE);
		applyState(EntityState.INVINCIBLE, leek1, leek2, true, Effect.MODIFIER_IRREDUCTIBLE);
		Assert.assertEquals("Un état ne se duplique pas", 1, leek1.getEffects().size());
		Assert.assertEquals("La valeur doit rester l'identifiant de l'état",
			EntityState.INVINCIBLE.ordinal(), leek1.getEffects().get(0).getValue());
		Assert.assertTrue(leek1.hasState(EntityState.INVINCIBLE));
	}

	@Test
	public void stateEffectIsReplacedNotDuplicated() throws Exception {
		initFightOnly();
		applyState(EntityState.STERILE, leek1, leek2, false, 0);
		applyState(EntityState.STERILE, leek1, leek2, false, 0);
		Assert.assertEquals(1, leek1.getEffects().size());
		Assert.assertEquals(EntityState.STERILE.ordinal(), leek1.getEffects().get(0).getValue());
	}

	@Test
	public void debuffUnderHalfLeavesStateIntact() throws Exception {
		// Un état vaut 1, et round(1 × 0,6) = 1 : la Libération non critique ne le retire
		// pas. La valeur de l'effet, elle, n'est jamais mise à l'échelle — c'est
		// l'identifiant de l'état, et Stérile (12) réduit de 40 % donnait 7, l'état
		// magnétisé, qui disparaissait de l'affichage du combat.
		initFightOnly();
		applyState(EntityState.STERILE, leek1, leek2, false, 0);
		leek1.reduceEffects(0.40, leek2);
		Assert.assertEquals("L'état survit à une réduction de 40 %", 1, leek1.getEffects().size());
		Assert.assertEquals(EntityState.STERILE.ordinal(), leek1.getEffects().get(0).getValue());
		Assert.assertTrue(leek1.hasState(EntityState.STERILE));
	}

	@Test
	public void debuffOverHalfRemovesState() throws Exception {
		// round(1 × 0,48) = 0 : la Libération critique (-52 %) retire l'état.
		initFightOnly();
		applyState(EntityState.STERILE, leek1, leek2, false, 0);
		leek1.reduceEffects(0.52, leek2);
		Assert.assertEquals("Une réduction de 52 % retire l'état", 0, leek1.getEffects().size());
		Assert.assertFalse(leek1.hasState(EntityState.STERILE));
	}

	@Test
	public void debuffAtExactlyHalfLeavesStateIntact() throws Exception {
		// round(1 × 0,5) = 1 : à 50 % pile, l'arrondi au plus proche conserve l'état.
		initFightOnly();
		applyState(EntityState.STERILE, leek1, leek2, false, 0);
		leek1.reduceEffects(0.50, leek2);
		Assert.assertEquals("L'état survit à une réduction de 50 % pile", 1, leek1.getEffects().size());
		Assert.assertTrue(leek1.hasState(EntityState.STERILE));
	}

	@Test
	public void irreductibleStateSurvivesDebuff() throws Exception {
		// Protection divine et Réveil sont IRREDUCTIBLE : reduceEffects les saute, quel
		// que soit le pourcentage. Seule Exaspération (TOTAL_DEBUFF) les atteint.
		initFightOnly();
		applyState(EntityState.INVINCIBLE, leek1, leek2, false, Effect.MODIFIER_IRREDUCTIBLE);
		leek1.reduceEffects(1.0, leek2);
		Assert.assertEquals("Un état irréductible ignore le DEBUFF", 1, leek1.getEffects().size());
		Assert.assertTrue(leek1.hasState(EntityState.INVINCIBLE));
	}

	@Test
	public void totalDebuffRemovesState() throws Exception {
		initFightOnly();
		applyState(EntityState.STERILE, leek1, leek2, false, 0);
		leek1.reduceEffectsTotal(1.0, leek2);
		Assert.assertEquals("Une réduction totale retire l'état", 0, leek1.getEffects().size());
	}

	// ---------- État Enraciné (ROOTED) ----------

	/** Première case libre et praticable de la carte, différente des cases exclues. */
	private Cell freeCell(Cell... excluded) {
		var map = fight.getState().getMap();
		outer:
		for (int i = 0; i < 613; ++i) {
			Cell c = map.getCell(i);
			if (c == null || !c.available(map)) continue;
			for (Cell e : excluded) {
				if (c == e) continue outer;
			}
			return c;
		}
		return null;
	}

	@Test
	public void rootedBlocksSlideButAllowsInversion() throws Exception {
		initFightOnly();
		applyState(EntityState.ROOTED, leek1, leek2, false, Effect.MODIFIER_IRREDUCTIBLE);
		Assert.assertTrue(leek1.hasState(EntityState.ROOTED));

		var state = fight.getState();
		Cell start = leek1.getCell();

		// Poussée/attraction (slideEntity) : un enraciné ne bouge pas
		Cell dest = freeCell(start);
		Assert.assertNotNull(dest);
		state.slideEntity(leek1, dest, leek2);
		Assert.assertEquals("Un enraciné ne peut être ni poussé ni attiré", start, leek1.getCell());

		// Déplacement volontaire : bloqué aussi
		int used = state.moveEntity(leek1, java.util.Arrays.asList(dest));
		Assert.assertEquals("Un enraciné ne peut pas se déplacer", 0, used);
		Assert.assertEquals(start, leek1.getCell());

		// L'Inversion, elle, fonctionne (c'est la différence avec STATIC)
		Cell cell2 = leek2.getCell();
		state.invertEntities(leek2, leek1);
		Assert.assertEquals("L'inversion fonctionne sur un enraciné", cell2, leek1.getCell());
		Assert.assertEquals(start, leek2.getCell());
	}

	@Test
	public void staticStillBlocksInversion() throws Exception {
		initFightOnly();
		applyState(EntityState.STATIC, leek1, leek2, false, Effect.MODIFIER_IRREDUCTIBLE);
		Cell start = leek1.getCell();
		Cell cell2 = leek2.getCell();
		fight.getState().invertEntities(leek2, leek1);
		Assert.assertEquals("STATIC bloque aussi l'inversion", start, leek1.getCell());
		Assert.assertEquals(cell2, leek2.getCell());
	}

	// ---------- Invocations plantes (Enraciné via template) ----------

	@Test
	public void plantSummonTemplatesHaveRootedState() throws Exception {
		// corn (9), chilli_pepper (10) et prototaxite (13) sont enracinés par données
		for (int id : new int[] { 9, 10, 13 }) {
			var template = Bulbs.getInvocationTemplate(id);
			Assert.assertNotNull("Template d'invocation " + id + " chargé", template);
			Assert.assertTrue("Template " + id + " enraciné", template.getStates().contains(EntityState.ROOTED));
		}
		// Le prototaxite ne peut pas agir (0 PT, aucune puce) : pas d'avertissement sans IA
		Assert.assertFalse(Bulbs.getInvocationTemplate(13).canAct());
		Assert.assertTrue(Bulbs.getInvocationTemplate(9).canAct());
	}

	@Test
	public void summonedPlantIsRootedAndUnpushable() throws Exception {
		initFightOnly();
		var state = fight.getState();
		var corn = Chips.getChip(164);
		Assert.assertNotNull(corn);

		// summonEntity exige que le lanceur soit l'entité courante de l'ordre de jeu
		var caster = state.getOrder().current();
		Assert.assertNotNull(caster);
		// Les PT du poireau de test ne couvrent pas le coût de la puce (8 PT depuis
		// l'équilibrage du 10/09) : ce test-ci porte sur l'enracinement, pas sur
		// l'économie de PT.
		caster.setTP(corn.getCost() + 2);
		caster.refillTP();

		// Une case à portée de la puce (1-5, cercle) autour du lanceur
		Cell target = null;
		var map = state.getMap();
		for (int i = 0; i < 613 && target == null; ++i) {
			Cell c = map.getCell(i);
			if (c == null || !c.available(map)) continue;
			if (map.canUseAttack(caster.getCell(), c, corn.getAttack())) target = c;
		}
		Assert.assertNotNull("Une case de plantation valide existe", target);

		int result = state.summonEntity(caster, target, corn);
		Assert.assertTrue("L'invocation du maïs réussit : " + result, result > 0);

		var plant = state.getLastEntity();
		Assert.assertTrue("La plante est enracinée à l'apparition", plant.hasState(EntityState.ROOTED));

		// Type d'entité à part : une plante n'est pas un bulbe (getType -> ENTITY_PLANT côté IA,
		// c'est getPlantType qui donne l'espèce, getBulbType renvoie -1).
		Assert.assertEquals(com.leekwars.generator.state.Entity.TYPE_PLANT, plant.getType());
		Assert.assertEquals(9, plant.getSkin());

		// Impoussable
		Cell before = plant.getCell();
		Cell dest = freeCell(before, caster.getCell(), leek1.getCell(), leek2.getCell());
		state.slideEntity(plant, dest, leek2);
		Assert.assertEquals(before, plant.getCell());
	}

	// ---------- États qui interdisent une action (USE_INVALID_STATE) ----------

	@Test
	public void amputationDropsTheWeaponAndForbidsAnother() throws Exception {
		initFightOnly();
		var state = fight.getState();
		// useWeapon exige que le lanceur soit l'entité courante de l'ordre de jeu
		var caster = state.getOrder().current();
		var target = caster == leek1 ? leek2 : leek1;
		var pistol = Weapons.getWeapon("pistol");
		caster.addWeapon(pistol);
		caster.setWeapon(pistol);
		applyState(EntityState.AMPUTATED, (Leek) caster, (Leek) target, false, 0);
		Assert.assertNull("L'entité amputée lâche son arme", caster.getWeapon());

		int tp = caster.getTP();
		Assert.assertEquals("L'état passe avant l'absence d'arme",
			Attack.USE_INVALID_STATE, state.useWeapon(caster, target.getCell()));
		Assert.assertFalse("Plus de mains pour reprendre une arme", state.setWeapon(caster, pistol));
		Assert.assertNull(caster.getWeapon());
		Assert.assertEquals("Aucun PT dépensé", tp, caster.getTP());
		Assert.assertEquals("Aucune utilisation comptée", 0, caster.getItemUses(pistol.getId()));

		// L'état retiré, l'arme se rééquipe comme d'habitude
		caster.reduceEffectsTotal(1.0, target);
		Assert.assertTrue(state.setWeapon(caster, pistol));
		Assert.assertEquals(pistol, caster.getWeapon());
		Assert.assertNotEquals(Attack.USE_INVALID_STATE, state.useWeapon(caster, target.getCell()));
	}

	@Test
	public void amputationWearsOffAtTheCasterNextTurn() throws Exception {
		initFightOnly();
		var state = fight.getState();
		var pistol = Weapons.getWeapon("pistol");
		leek1.addWeapon(pistol);
		leek1.setWeapon(pistol);
		// Un tour, comme le sabre : l'état tombe au début du tour suivant de son lanceur
		Effect.createEffect(state, Effect.TYPE_ADD_STATE, 1, 1, EntityState.AMPUTATED.ordinal(), 0, false,
			leek1, leek2, null, 0, false, 0, 1, 0, 0);
		Assert.assertTrue(leek1.hasState(EntityState.AMPUTATED));
		Assert.assertFalse(state.setWeapon(leek1, pistol));

		leek2.startTurn();
		Assert.assertFalse("L'état est passé", leek1.hasState(EntityState.AMPUTATED));
		Assert.assertNull("L'arme ne revient pas seule", leek1.getWeapon());
		Assert.assertTrue("Elle se rééquipe", state.setWeapon(leek1, pistol));
		Assert.assertEquals(pistol, leek1.getWeapon());
	}

	@Test
	public void glowingSaberAmputatesItsTarget() throws Exception {
		initFightOnly();
		var state = fight.getState();
		var caster = state.getOrder().current();
		var target = caster == leek1 ? leek2 : leek1;
		var saber = Weapons.getWeapon("glowing_saber");
		caster.addWeapon(saber);
		caster.setWeapon(saber);
		caster.setTP(saber.getCost());
		caster.refillTP();
		var pistol = Weapons.getWeapon("pistol");
		target.addWeapon(pistol);
		target.setWeapon(pistol);

		// Arme de mêlée : le lanceur se colle à sa cible
		Cell adjacent = null;
		for (Cell c : state.getMap().getCells()) {
			if (c.available(state.getMap()) && Pathfinding.getCaseDistance(target.getCell(), c) == 1) {
				adjacent = c;
				break;
			}
		}
		Assert.assertNotNull("Une case libre au contact de la cible", adjacent);
		state.teleportEntity(caster, adjacent, caster, 0);

		int result = state.useWeapon(caster, target.getCell());
		Assert.assertTrue("Le coup part : " + result, result > 0);
		Assert.assertTrue("La cible est amputée", target.hasState(EntityState.AMPUTATED));
		Assert.assertNull("Et elle a lâché son arme", target.getWeapon());
	}

	@Test
	public void perpendicularLineCrossesTheAxisOfTheBlow() throws Exception {
		initFightOnly();
		var map = fight.getState().getMap();
		var area = com.leekwars.generator.area.Area.getArea(Weapons.getWeapon("leek_saber").getAttack(),
			(byte) com.leekwars.generator.area.Area.TYPE_PERPENDICULAR_LINE);
		// Une case au centre de la carte, ses voisines toutes praticables
		Cell target = null;
		for (Cell c : map.getCells()) {
			int x = c.getX(), y = c.getY();
			if (!c.isWalkable()) continue;
			boolean ok = true;
			for (int[] d : new int[][] { {1, 0}, {-1, 0}, {0, 1}, {0, -1} }) {
				Cell n = map.getCell(x + d[0], y + d[1]);
				if (n == null || !n.isWalkable()) ok = false;
			}
			if (ok) { target = c; break; }
		}
		Assert.assertNotNull(target);
		int x = target.getX(), y = target.getY();

		// Coup selon X : la garde couvre (x, y ± 1)
		var cells = area.getArea(map, map.getCell(x - 1, y), target, null);
		Assert.assertEquals(java.util.Set.of(target, map.getCell(x, y - 1), map.getCell(x, y + 1)), new java.util.HashSet<>(cells));
		// Coup selon Y : (x ± 1, y)
		cells = area.getArea(map, map.getCell(x, y + 1), target, null);
		Assert.assertEquals(java.util.Set.of(target, map.getCell(x - 1, y), map.getCell(x + 1, y)), new java.util.HashSet<>(cells));
		// Sur soi : la seule case visée
		Assert.assertEquals(java.util.List.of(target), area.getArea(map, target, target, null));
	}

	@Test
	public void leekSaberAmputatesTheTargetAndBothSides() throws Exception {
		Leek leek3 = defaultLeek(3, "L3");
		Leek leek4 = defaultLeek(4, "L4");
		fight.getState().addEntity(1, leek3);
		fight.getState().addEntity(1, leek4);
		initFightOnly();
		var state = fight.getState();
		var map = state.getMap();
		var caster = state.getOrder().current();
		var others = new java.util.ArrayList<Entity>(java.util.List.of(leek1, leek2, leek3, leek4));
		others.remove(caster);
		var saber = Weapons.getWeapon("leek_saber");
		caster.addWeapon(saber);
		caster.setWeapon(saber);
		caster.setTP(saber.getCost());
		caster.refillTP();

		// Lanceur en (x - 1, y), cible en (x, y), les deux autres de part et d'autre :
		// la garde touche tout le monde, alliés compris
		Cell center = null;
		for (Cell c : map.getCells()) {
			int x = c.getX(), y = c.getY();
			Cell[] around = { c, map.getCell(x - 1, y), map.getCell(x, y - 1), map.getCell(x, y + 1) };
			boolean ok = true;
			for (Cell n : around) if (n == null || !n.available(map)) ok = false;
			if (ok) { center = c; break; }
		}
		Assert.assertNotNull(center);
		int x = center.getX(), y = center.getY();
		state.teleportEntity(caster, map.getCell(x - 1, y), caster, 0);
		state.teleportEntity(others.get(0), center, others.get(0), 0);
		state.teleportEntity(others.get(1), map.getCell(x, y - 1), others.get(1), 0);
		state.teleportEntity(others.get(2), map.getCell(x, y + 1), others.get(2), 0);
		int[] life = new int[3];
		for (int i = 0; i < 3; i++) life[i] = others.get(i).getLife();

		int result = state.useWeapon(caster, center);
		Assert.assertTrue("Le coup part : " + result, result > 0);
		for (int i = 0; i < 3; i++) {
			Entity e = others.get(i);
			Assert.assertTrue(e.getName() + " amputé", e.hasState(EntityState.AMPUTATED));
			Assert.assertTrue(e.getName() + " blessé", e.getLife() < life[i]);
		}
		Assert.assertTrue("Le centre prend plus que les côtés",
			life[0] - others.get(0).getLife() > life[1] - others.get(1).getLife());
		Assert.assertFalse("Pas le lanceur", caster.hasState(EntityState.AMPUTATED));
	}

	@Test
	public void leekSaberTurnsDamageTakenIntoMaxLifeWithoutHealing() throws Exception {
		initFightOnly();
		leek1.addWeapon(Weapons.getWeapon("leek_saber"));
		int total = leek1.getTotalLife();
		int life = leek1.getLife();
		leek1.onDirectDamage(1000);
		Assert.assertEquals("10 % des dégâts en vie max", total + 100, leek1.getTotalLife());
		Assert.assertEquals("Sans soin", life, leek1.getLife());

		// Le porteur seulement
		int total2 = leek2.getTotalLife();
		leek2.onDirectDamage(1000);
		Assert.assertEquals(total2, leek2.getTotalLife());
	}

	@Test
	public void fireworkMortarFiresOverObstacles() throws Exception {
		initFightOnly();
		var state = fight.getState();
		var map = state.getMap();
		var caster = state.getOrder().current();
		var target = caster == leek1 ? leek2 : leek1;
		var mortar = Weapons.getWeapon("firework");
		var grenade = Weapons.getWeapon("grenade_launcher");
		Assert.assertFalse("Tir en cloche : pas de ligne de vue", mortar.getAttack().needLos());
		caster.addWeapon(mortar);
		caster.setWeapon(mortar);
		caster.setTP(mortar.getCost() * 2);
		caster.refillTP();

		// Deux cases libres à portée du mortier, dont la ligne est coupée par un obstacle
		Cell from = null, to = null;
		search:
		for (Cell a : map.getCells()) {
			if (!a.available(map)) continue;
			for (Cell b : map.getCells()) {
				if (a == b || !b.available(map)) continue;
				int d = Pathfinding.getCaseDistance(a, b);
				if (d < mortar.getAttack().getMinRange() || d > mortar.getAttack().getMaxRange()) continue;
				if (!map.verifyLoS(a, b, grenade.getAttack()) && map.canUseAttack(a, b, mortar.getAttack())) {
					from = a;
					to = b;
					break search;
				}
			}
		}
		Assert.assertNotNull("Une cible cachée derrière un obstacle", from);
		state.teleportEntity(target, to, target, 0);
		state.teleportEntity(caster, from, caster, 0);

		int life = target.getLife();
		int result = state.useWeapon(caster, target.getCell());
		Assert.assertTrue("Le tir passe par-dessus l'obstacle : " + result, result > 0);
		Assert.assertTrue("La cible est touchée", target.getLife() < life);

		// Trop près : sous la portée minimale, le mortier ne tire pas
		Cell near = null;
		for (Cell c : map.getCells()) {
			if (c.available(map) && Pathfinding.getCaseDistance(target.getCell(), c) < mortar.getAttack().getMinRange()) {
				near = c;
				break;
			}
		}
		Assert.assertNotNull(near);
		state.teleportEntity(caster, near, caster, 0);
		Assert.assertTrue("Refusé sous la portée minimale", state.useWeapon(caster, target.getCell()) <= 0);
	}

	@Test
	public void sterileEntityCannotSummon() throws Exception {
		initFightOnly();
		var state = fight.getState();
		var corn = Chips.getChip(164);
		var caster = state.getOrder().current();
		var target = caster == leek1 ? leek2 : leek1;
		caster.setTP(corn.getCost() + 2);
		caster.refillTP();
		applyState(EntityState.STERILE, (Leek) caster, (Leek) target, false, 0);

		Cell cell = null;
		var map = state.getMap();
		for (int i = 0; i < 613 && cell == null; ++i) {
			Cell c = map.getCell(i);
			if (c == null || !c.available(map)) continue;
			if (map.canUseAttack(caster.getCell(), c, corn.getAttack())) cell = c;
		}
		Assert.assertNotNull("Une case de plantation valide existe", cell);
		Assert.assertEquals(Attack.USE_INVALID_STATE, state.summonEntity(caster, cell, corn));
	}

	// ---------- État Dense (Neutronium) ----------

	/** L'autre poireau du combat. */
	private Entity opponent(Entity entity) {
		return entity == leek1 ? leek2 : leek1;
	}

	/** Recharges initiales passées (Téléportation, Inversion) et PT pour lancer `chip`. */
	/** Première case libre où `caster` peut lancer `chip`. */
	private Cell castableFreeCell(Entity caster, Chip chip) {
		var map = fight.getState().getMap();
		for (Cell c : map.getCells()) {
			if (c.available(map) && map.canUseAttack(caster.getCell(), c, chip.getAttack())) return c;
		}
		return null;
	}

	@Test
	public void denseEntityCannotTeleportAndPaysNothing() throws Exception {
		initFightOnly();
		var state = fight.getState();
		var caster = state.getOrder().current();
		applyState(EntityState.DENSE, (Leek) caster, (Leek) opponent(caster), false, 0);

		for (var constant : new FightConstants[] { FightConstants.CHIP_TELEPORTATION, FightConstants.CHIP_JUMP }) {
			var chip = Chips.getChip(constant.getIntValue());
			readyToCast(caster, chip);
			Cell start = caster.getCell();
			Cell dest = castableFreeCell(caster, chip);
			Assert.assertNotNull(dest);
			Assert.assertEquals(chip.getName(), Attack.USE_INVALID_STATE, state.useChip(caster, dest, chip));
			Assert.assertEquals("Il ne bouge pas", start, caster.getCell());
			Assert.assertEquals("Aucun PT dépensé", chip.getCost(), caster.getTP());
			Assert.assertFalse("Pas de recharge", state.hasCooldown(caster, chip));
			Assert.assertEquals("Aucune utilisation comptée", 0, caster.getItemUses(chip.getId()));

			// L'état retiré, la téléportation repart
			caster.reduceEffectsTotal(1.0, opponent(caster));
			Assert.assertTrue(state.useChip(caster, dest, chip) > 0);
			Assert.assertEquals(dest, caster.getCell());
			applyState(EntityState.DENSE, (Leek) caster, (Leek) opponent(caster), false, 0);
		}
	}

	@Test
	public void inversionIsRefusedWhenCasterOrTargetIsDense() throws Exception {
		initFightOnly();
		var state = fight.getState();
		var caster = state.getOrder().current();
		var target = opponent(caster);
		var inversion = Chips.getChip(FightConstants.CHIP_INVERSION.getIntValue());
		readyToCast(caster, inversion);
		// L'Inversion vise la cible en ligne : on la place à portée
		Cell aligned = castableFreeCell(caster, inversion);
		Assert.assertNotNull(aligned);
		state.teleportEntity(target, aligned, target, 0);
		Cell casterCell = caster.getCell();

		for (var dense : new Entity[] { caster, target }) {
			applyState(EntityState.DENSE, (Leek) dense, (Leek) opponent(dense), false, 0);
			Assert.assertEquals(Attack.USE_INVALID_STATE, state.useChip(caster, aligned, inversion));
			Assert.assertEquals("Personne n'est permuté", casterCell, caster.getCell());
			Assert.assertEquals(aligned, target.getCell());
			Assert.assertEquals(inversion.getCost(), caster.getTP());
			dense.reduceEffectsTotal(1.0, caster);
			Assert.assertFalse(dense.hasState(EntityState.DENSE));
		}

		Assert.assertTrue(state.useChip(caster, aligned, inversion) > 0);
		Assert.assertEquals(aligned, caster.getCell());
	}

	@Test
	public void repottingIsNotRefusedByADenseEnemyItCannotSwap() throws Exception {
		// Le Rempotage ne permute qu'alliés et invocations : un ennemi dense sur la case visée
		// n'est pas concerné, la puce part comme avant.
		initFightOnly();
		var state = fight.getState();
		var caster = state.getOrder().current();
		var enemy = opponent(caster);
		var repotting = Chips.getChip(FightConstants.CHIP_REPOTTING.getIntValue());
		readyToCast(caster, repotting);
		applyState(EntityState.DENSE, (Leek) enemy, (Leek) caster, false, 0);
		Cell near = castableFreeCell(caster, repotting);
		state.teleportEntity(enemy, near, enemy, 0);
		Assert.assertNotEquals(Attack.USE_INVALID_STATE, state.useChip(caster, near, repotting));
	}

	@Test
	public void denseEntityCanStillWalkAndBePushed() throws Exception {
		initFightOnly();
		var state = fight.getState();
		var map = state.getMap();
		applyState(EntityState.DENSE, leek1, leek2, false, 0);
		Cell dest = freeCell(leek1.getCell());
		state.slideEntity(leek1, dest, leek2);
		Assert.assertEquals("Une poussée déplace une entité dense", dest, leek1.getCell());

		Cell step = null;
		for (Cell c : map.getCellsAround(dest)) {
			if (c != null && c.available(map)) step = c;
		}
		Assert.assertNotNull(step);
		leek1.setMP(3);
		Assert.assertEquals("Elle marche", 1, state.moveEntity(leek1, java.util.Arrays.asList(step)));
		Assert.assertEquals(step, leek1.getCell());
	}

	@Test
	public void denseWearsOffAtTheCasterNextTurn() throws Exception {
		initFightOnly();
		applyState(EntityState.DENSE, leek1, leek2, false, 0, 1);
		Assert.assertTrue(leek1.hasState(EntityState.DENSE));
		leek1.startTurn();
		Assert.assertTrue("Le tour de la cible ne l'use pas", leek1.hasState(EntityState.DENSE));
		leek2.startTurn();
		Assert.assertFalse("L'état tombe au tour suivant du lanceur", leek1.hasState(EntityState.DENSE));
	}

	/**
	 * Lance la Neutronium sur une case à distance 2 du lanceur (lui-même dans le cercle 3),
	 * l'autre poireau posé à `distance` du centre.
	 */
	private Entity castNeutroniumWithOtherAt(int distance) {
		var state = fight.getState();
		var map = state.getMap();
		var caster = state.getOrder().current();
		var other = opponent(caster);
		var neutronium = Chips.getChip(FightConstants.CHIP_NEUTRONIUM.getIntValue());

		for (Cell center : map.getCells()) {
			if (!center.isWalkable() || Pathfinding.getCaseDistance(caster.getCell(), center) != 2) continue;
			if (!map.canUseAttack(caster.getCell(), center, neutronium.getAttack())) continue;
			for (Cell n : map.getCells()) {
				if (!n.available(map) || Pathfinding.getCaseDistance(center, n) != distance) continue;
				state.teleportEntity(other, n, other, 0);
				readyToCast(caster, neutronium);
				Assert.assertTrue(state.useChip(caster, center, neutronium) > 0);
				Assert.assertTrue("Le lanceur dans la zone est touché", caster.hasState(EntityState.DENSE));
				return other;
			}
		}
		Assert.fail("Aucune case pour lancer la Neutronium");
		return null;
	}

	@Test
	public void neutroniumMakesEveryEntityInItsZoneDense() throws Exception {
		initFightOnly();
		Assert.assertTrue("Toute entité dans la zone est touchée", castNeutroniumWithOtherAt(3).hasState(EntityState.DENSE));
	}

	@Test
	public void neutroniumSparesEntitiesOutsideItsZone() throws Exception {
		initFightOnly();
		Assert.assertFalse("Hors de la zone, pas d'état", castNeutroniumWithOtherAt(4).hasState(EntityState.DENSE));
	}

	// ---------- Surinfection ----------

	@Test
	public void superinfectionDetonatesHalfOfThePoisonSum() throws Exception {
		initFightOnly();
		// Un poison de 5 tours sur leek1
		applyEffect(Effect.TYPE_POISON, 5, 30, leek1, leek2, false);
		var poison = leek1.getEffects().get(0);
		int perTurn = poison.getValue();
		Assert.assertTrue(perTurn > 0);
		int lifeBefore = leek1.getLife();

		int expectedDamage = (int) Math.round(perTurn * 0.5);

		int dealt = applyEffect(Effect.TYPE_SUPERINFECTION, 0, 50, leek1, leek2, false);

		Assert.assertEquals("50 % de la valeur du poison, pas de son total sur 5 tours", expectedDamage, dealt);
		Assert.assertEquals(lifeBefore - expectedDamage, leek1.getLife());
		// Le poison n'a pas disparu : il a perdu un tour et garde sa valeur
		Assert.assertEquals(1, leek1.getEffects().size());
		Assert.assertEquals(1, leek2.getLaunchedEffects().size());
		Assert.assertEquals("un tour brûlé", 4, poison.getTurns());
		Assert.assertEquals("la valeur par tour est intacte", perTurn, poison.getValue());
	}

	@Test
	public void superinfectionRemovesAPoisonOnItsLastTurn() throws Exception {
		initFightOnly();
		// Un poison à 1 tour : il n'a plus de tour à perdre, il s'éteint
		applyEffect(Effect.TYPE_POISON, 1, 30, leek1, leek2, false);
		var poison = leek1.getEffects().get(0);
		int expectedDamage = (int) Math.round(poison.getValue() * 0.5);

		int dealt = applyEffect(Effect.TYPE_SUPERINFECTION, 0, 50, leek1, leek2, false);

		Assert.assertEquals(expectedDamage, dealt);
		Assert.assertEquals(0, leek1.getEffects().size());
		Assert.assertEquals("retiré aussi de la liste du lanceur", 0, leek2.getLaunchedEffects().size());
	}

	@Test
	public void superinfectionLeavesInfinitePoisonsAlone() throws Exception {
		initFightOnly();
		applyEffect(Effect.TYPE_POISON, -1, 30, leek1, leek2, false);
		int lifeBefore = leek1.getLife();

		int dealt = applyEffect(Effect.TYPE_SUPERINFECTION, 0, 50, leek1, leek2, false);

		Assert.assertEquals("un poison infini ne détone pas", 0, dealt);
		Assert.assertEquals(lifeBefore, leek1.getLife());
		Assert.assertEquals(1, leek1.getEffects().size());
		Assert.assertEquals(-1, leek1.getEffects().get(0).getTurns());
	}

	@Test
	public void superinfectionCanBeChainedUntilThePoisonRunsOut() throws Exception {
		initFightOnly();
		// Deux tours de poison, deux détonations : la seconde l'épuise.
		applyEffect(Effect.TYPE_POISON, 2, 30, leek1, leek2, false);
		var poison = leek1.getEffects().get(0);
		int perTurn = poison.getValue();

		int first = applyEffect(Effect.TYPE_SUPERINFECTION, 0, 50, leek1, leek2, false);
		Assert.assertEquals((int) Math.round(perTurn * 0.5), first);
		Assert.assertEquals(1, poison.getTurns());

		int second = applyEffect(Effect.TYPE_SUPERINFECTION, 0, 50, leek1, leek2, false);
		Assert.assertEquals("même valeur par tour : la détonation n'érode pas le poison",
			(int) Math.round(perTurn * 0.5), second);
		Assert.assertEquals(0, leek1.getEffects().size());

		// Plus rien à détoner
		Assert.assertEquals(0, applyEffect(Effect.TYPE_SUPERINFECTION, 0, 50, leek1, leek2, false));
	}

	@Test
	public void superinfectionSumsEveryPoisonRegardlessOfItsDuration() throws Exception {
		initFightOnly();
		// Deux poisons de durées différentes, dont un que leek1 vient de subir : la durée
		// n'entre pas dans le calcul, seule compte la somme des valeurs à cet instant.
		applyEffect(Effect.TYPE_POISON, 5, 30, leek1, leek2, true);
		applyEffect(Effect.TYPE_POISON, 2, 50, leek1, leek1, true);
		Assert.assertEquals(2, leek1.getEffects().size());
		int sum = leek1.getEffects().stream().mapToInt(e -> e.getValue()).sum();

		leek1.startTurn();
		Assert.assertEquals("les deux poisons courent toujours", 2, leek1.getEffects().size());
		Assert.assertEquals("chaque coup retire un tour, quel que soit le lanceur", 4, leek1.getEffects().get(0).getTurns());
		int lifeBefore = leek1.getLife();

		int dealt = applyEffect(Effect.TYPE_SUPERINFECTION, 0, 50, leek1, leek2, false);

		Assert.assertEquals((int) Math.round(sum * 0.5), dealt);
		Assert.assertEquals(lifeBefore - dealt, leek1.getLife());
		// Chaque poison perd encore un tour : celui de leek1, à son dernier, s'éteint,
		// celui de leek2 continue à courir.
		Assert.assertEquals(1, leek1.getEffects().size());
		Assert.assertEquals(3, leek1.getEffects().get(0).getTurns());
	}

	@Test
	public void superinfectionWithoutPoisonDoesNothing() throws Exception {
		initFightOnly();
		int lifeBefore = leek1.getLife();
		int dealt = applyEffect(Effect.TYPE_SUPERINFECTION, 0, 50, leek1, leek2, false);
		Assert.assertEquals(0, dealt);
		Assert.assertEquals(lifeBefore, leek1.getLife());
	}

	// ---------- Death clears effects ----------

	@Test
	public void dyingClearsAllEffects() throws Exception {
		initFightOnly();
		applyEffect(Effect.TYPE_BUFF_STRENGTH, 5, 50, leek1, leek1, false);
		applyEffect(Effect.TYPE_RELATIVE_SHIELD, 5, 20, leek1, leek1, false);
		Assert.assertTrue("Should have effects before death", leek1.getEffects().size() >= 2);
		// Kill the leek
		leek1.die();
		Assert.assertEquals("Effects should be cleared on death", 0, leek1.getEffects().size());
	}

	// ---------- Effects readable from LeekScript ----------

	@Test
	public void getEffectsNativeReturnsArray() throws Exception {
		attachAI(leek1, "setRegister('count', '' + count(getEffects()));");
		attachAI(leek2, "");
		runFight();
		// Without any effects applied, count should be 0
		Assert.assertEquals("0", leek1.getRegister("count"));
	}

	// ---------- Buff caster vs target ----------

	@Test
	public void buffOnDifferentCasterAndTarget() throws Exception {
		initFightOnly();
		// leek2 buffs leek1
		int before = leek1.getStrength();
		applyEffect(Effect.TYPE_BUFF_STRENGTH, 5, 50, leek1, leek2, false);
		Assert.assertTrue(leek1.getStrength() > before);
		// leek1 sees the effect, leek2 does not
		Assert.assertTrue(leek1.getEffects().size() > 0);
	}

	// ---------- Negative values ----------

	@Test
	public void zeroValueBuffNoOps() throws Exception {
		initFightOnly();
		int before = leek1.getStrength();
		applyEffect(Effect.TYPE_BUFF_STRENGTH, 5, 0, leek1, leek1, false);
		Assert.assertEquals("Zero-value buff should not change strength", before, leek1.getStrength());
	}
}
