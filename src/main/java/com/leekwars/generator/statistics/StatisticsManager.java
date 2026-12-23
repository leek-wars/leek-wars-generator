package com.leekwars.generator.statistics;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.attack.DamageType;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.items.Item;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.weapons.Weapon;

/**
 * Les rappels de placement (move, teleportation, slide, summon, resurrect) arrivent une fois la
 * carte à jour : les trophées de placement du serveur (Fan club, Impasse) y lisent les
 * positions d'arrivée. Verrouillé par TestFightPathfinding.statisticsSeeTheArrivalCellOnEveryMove.
 */
public interface StatisticsManager {

	public void init(Entity entity);
	public void say(Entity entity, String message);
	public void teleportation(Entity entity, Entity caster, Cell start, Cell end, int itemId);
	public void lama(Entity entity);
	public void characteristics(Entity entity);
	public void updateStat(Entity entity, int characteristic, int delta, Entity caster);
	public void tooMuchOperations(Entity entity);
	public void stackOverflow(Entity entity);
	public void damage(Entity entity, Entity attacker, int damage, DamageType direct, Effect effect);
	public void summon(Entity entity, Entity summon);
	public void useTP(int tp);
	public default void useMP(int mp) {}
	public default void setLoadout(Entity entity) {}
	public void heal(Entity healer, Entity entity, int pv);
	public void error(Entity entity);
	public void useChip(Entity caster, Chip chip, Cell cell, List<Entity> targets, Entity cellEntity);
	public void useWeapon(Entity caster, Weapon weapon, Cell cell, List<Entity> targets, Entity cellEntity);
	public void kill(Entity killer, Entity entity, Item item, Cell killCell);
	public void critical(Entity launcher);
	public void endFight(Collection<Entity> values);
	public void addTimes(Entity current, long time, long operations);
	/** Un tour d'IA dont {@code startup} ns (inclus dans {@code time}) ont servi à démarrer son environnement d'exécution. */
	public default void addTimes(Entity current, long time, long operations, long startup) {
		addTimes(current, time, operations);
	}
	/** En fin de combat : GC des isolates JS et Python pendant les exécutions de ses IA, en ns. */
	public default void addIsolateGc(long nanos) {}
	public void move(Entity mover, Entity entity, Cell start, List<Cell> path);
	public void resurrect(Entity caster, Entity target);
	public Map<Integer, Long> getOperationsByEntity();
	public int getKills();
	public int getBullets();
	public long getUsedChips();
	public long getSummons();
	public long getDirectDamage();
	public long getHeal();
	public long getDistance();
	public long getStackOverflow();
	public long getErrors();
	public long getResurrects();
	public long getDamagePoison();
	public long getDamageReturn();
	public long getCriticalHits();
	public long getTPUsed();
	public long getMPUsed();
	public long getOperations();
	public long getSays();
	public long getSaysLength();
	public void tooMuchDebug(int farmer);
	public void show(Entity mEntity, int cell_id);
	public void slide(Entity entity, Entity caster, Cell start, Cell cell);
	public void useInvalidPosition(Entity caster, Attack attack, Cell target);
	/**
	 * Un coup à durée vient de toucher `entity`, stats déjà à jour : une fois par coup, qu'il crée
	 * un effet ou s'empile sur un effet existant (même item, même lanceur, même durée). Sur un
	 * empilement, `effect` porte la seule part du coup et n'est pas attaché (absent de
	 * entity.getEffects(), logID 0). Verrouillé par TestTrophyHooks.stackedEffectReportsItsOwnShare.
	 */
	public void effect(Entity entity, Entity caster, Effect effect);
	public void entityTurn(Entity entity);
	public void antidote(Entity entity, Entity caster, int poisonsRemoved);
	public void vitality(Entity entity, Entity caster, int vitality);
	public void registerWrite(Entity entity, String key, String value);
	public void setWeapon(Entity entity, Weapon w);
	public void chest();
	public void chestKilled(Entity killer, Entity entity, Map<Integer, Integer> resources);
	/** Capture du drapeau : `flag` capturé, envoyé dans la zone par `capturer` (peut être null). */
	public default void flagCaptured(Entity flag, Entity capturer) {}
	public Map<Integer, Map<Integer, Integer>> getLeekResources();
	public long getChests();
	public long getChestsKills();
	public Map<Integer, Map<Integer, Integer>> getItemUsageByEntity();
}
