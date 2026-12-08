package test;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.leekwars.generator.FightConstants;
import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.attack.DamageType;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.classes.ChipClass;
import com.leekwars.generator.classes.WeaponClass;
import com.leekwars.generator.fight.entity.EntityAI;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.leek.LeekLog;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.state.State;
import com.leekwars.generator.util.Json;
import com.leekwars.generator.weapons.Weapons;

/**
 * Règles communes aux lancers : max_uses compté pour les puces d'invocation et de
 * résurrection comme pour les autres puces, et pas d'arme ni de puce sur une case obstacle.
 */
public class TestUseRules extends FightTestBase {

	private Leek caster, ally;
	private State state;

	@Override
	protected void createLeeks() {
		caster = summonerLeek(1, "A");
		ally = defaultLeek(2, "C");
		fight.getState().addEntity(0, caster);
		fight.getState().addEntity(0, ally);
		fight.getState().addEntity(1, defaultLeek(3, "B"));
	}

	@Before
	public void init() throws Exception {
		initFightOnly();
		state = fight.getState();
		while (state.getOrder().current() != caster) {
			state.getOrder().next();
		}
	}

	/** Copie de la puce sans temps de recharge, limitée à une utilisation par tour. */
	private static Chip oncePerTurn(int chipId, int newId) {
		Chip base = Chips.getChip(chipId);
		Attack a = base.getAttack();
		var effects = Json.createArray();
		for (var p : a.getEffects()) {
			var e = Json.createObject();
			e.put("id", p.getId());
			e.put("value1", p.getValue1());
			e.put("value2", p.getValue2());
			e.put("turns", p.getTurns());
			e.put("targets", p.getTargets());
			e.put("modifiers", p.getModifiers());
			effects.add(e);
		}
		return new Chip(newId, base.getCost(), a.getMinRange(), a.getMaxRange(), effects, (byte) a.getLaunchType(),
			(byte) a.getArea(), a.needLos(), 0, false, 0, base.getLevel(), base.getTemplate(), base.getName(), base.getChipType(), 1);
	}

	private Cell freeCellInRange(Attack attack) {
		for (Cell cell : state.getMap().getCells()) {
			if (cell.available(state.getMap()) && state.getMap().canUseAttack(caster.getCell(), cell, attack)) return cell;
		}
		throw new IllegalStateException("no cell in range");
	}

	@Test
	public void summonCountsMaxUses() {
		Chip bulb = oncePerTurn(FightConstants.CHIP_PUNY_BULB.getIntValue(), 88701);
		caster.setTP(bulb.getCost() * 3);
		caster.refillTP();
		Assert.assertTrue(state.summonEntity(caster, freeCellInRange(bulb.getAttack()), bulb) > 0);
		Assert.assertEquals(1, caster.getItemUses(bulb.getId()));
		Assert.assertEquals(Attack.USE_MAX_USES, state.summonEntity(caster, freeCellInRange(bulb.getAttack()), bulb));
	}

	@Test
	public void resurrectCountsMaxUses() {
		Chip resurrection = oncePerTurn(FightConstants.CHIP_RESURRECTION.getIntValue(), 88702);
		caster.setTP(resurrection.getCost() * 3);
		caster.refillTP();
		ally.removeLife(ally.getLife(), 0, caster, DamageType.DIRECT, null, null);
		Assert.assertTrue(state.resurrectEntity(caster, freeCellInRange(resurrection.getAttack()), resurrection, ally) > 0);
		ally.removeLife(ally.getLife(), 0, caster, DamageType.DIRECT, null, null);
		Assert.assertEquals(Attack.USE_MAX_USES, state.resurrectEntity(caster, freeCellInRange(resurrection.getAttack()), resurrection, ally));
		Assert.assertTrue(ally.isDead());
	}

	/** Le feu d'artifice (sans ligne de vue) ne vise pas un obstacle, et canUseWeaponOnCell le dit. */
	@Test
	public void weaponWithoutLineOfSightCannotTargetAnObstacle() throws Exception {
		var firework = Weapons.getWeapon(FightConstants.WEAPON_FIREWORK.getIntValue());
		Assert.assertFalse(firework.getAttack().needLos());
		caster.addWeapon(firework);
		caster.setWeapon(firework);
		caster.setTP(firework.getCost() * 2);
		caster.refillTP();
		caster.setLogs(new LeekLog(farmerLog, caster));
		var ai = EntityAI.build(generator, null, caster);
		ai.setFight(fight);

		Cell cell = freeCellInRange(firework.getAttack());
		Assert.assertTrue(WeaponClass.canUseWeaponOnCell(ai, (long) cell.getId()));
		cell.setWalkable(false);
		Assert.assertFalse(WeaponClass.canUseWeaponOnCell(ai, (long) cell.getId()));
		Assert.assertFalse(WeaponClass.canUseWeaponOnCell(ai, (long) firework.getId(), (long) cell.getId()));
		Assert.assertEquals(Attack.USE_INVALID_POSITION, state.useWeapon(caster, cell));
		Assert.assertEquals(firework.getCost() * 2, caster.getTP());
	}

	/** Une puce sans ligne de vue ne vise pas un obstacle, et canUseChipOnCell le dit comme useChip. */
	@Test
	public void chipWithoutLineOfSightCannotTargetAnObstacle() throws Exception {
		Chip chip = null;
		for (FightConstants c : FightConstants.values()) {
			if (!c.name().startsWith("CHIP_")) continue;
			Chip candidate = Chips.getChip(c.getIntValue());
			if (candidate != null && !candidate.getAttack().needLos() && candidate.getAttack().getMaxRange() > 1) {
				chip = candidate;
				break;
			}
		}
		Assert.assertNotNull("aucune puce sans ligne de vue", chip);
		caster.addChip(chip);
		caster.setTP(chip.getCost() * 2);
		caster.refillTP();
		caster.setLogs(new LeekLog(farmerLog, caster));
		var ai = EntityAI.build(generator, null, caster);
		ai.setFight(fight);

		Cell cell = freeCellInRange(chip.getAttack());
		Assert.assertTrue(ChipClass.canUseChipOnCell(ai, (long) chip.getId(), (long) cell.getId()));
		cell.setWalkable(false);
		Assert.assertFalse(ChipClass.canUseChipOnCell(ai, (long) chip.getId(), (long) cell.getId()));
		Assert.assertEquals(Attack.USE_INVALID_POSITION, state.useChip(caster, cell, chip));
		Assert.assertEquals(chip.getCost() * 2, caster.getTP());
	}
}
