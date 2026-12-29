package com.leekwars.generator.classes;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

import com.leekwars.generator.attack.Attack;
import com.leekwars.generator.bulbs.Bulbs;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Map;
import com.leekwars.generator.maps.Pathfinding;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.FightLoadout;
import tools.jackson.databind.JsonNode;
import com.leekwars.generator.weapons.Weapon;
import com.leekwars.generator.weapons.Weapons;
import com.leekwars.generator.fight.Fight;
import com.leekwars.generator.fight.entity.EntityAI;

import leekscript.AILog;
import leekscript.common.Error;
import leekscript.common.Type;
import leekscript.runner.LeekRunException;
import leekscript.runner.values.ArrayLeekValue;
import leekscript.runner.values.GenericArrayLeekValue;
import leekscript.runner.values.LegacyArrayLeekValue;
import leekscript.runner.values.MapLeekValue;

public class FightClass {

	private static boolean denyDuringHook(EntityAI ai, String funcName) {
		return ai.denyDuringHook(funcName);
	}

	// ---- Fonctions Fight ----
	public static long getNearestEnemy(EntityAI ai) throws LeekRunException {
		if (ai.getEntity().getCell() == null)
			return -1;
		var entities = ai.getState().getEnemiesEntitiesForAI(ai.getEntity().getTeam(), false);

		int dist = -1;
		Entity nearest = null;
		for (var l : entities) {
			if (l.isDead() || l.getCell() == null)
				continue;
			int d = Map.getDistance2(ai.getEntity().getCell(), l.getCell());
			if (d < dist || dist == -1) {
				dist = d;
				nearest = l;
			}
		}
		return nearest == null ? -1 : nearest.getFId();
	}

	/** Ancien nom (v1-3) de getFarthestEnemy. */
	public static long getFarestEnemy(EntityAI ai) throws LeekRunException {
		return getFarthestEnemy(ai);
	}

	public static long getFarthestEnemy(EntityAI ai) throws LeekRunException {
		if (ai.getEntity().getCell() == null)
			return -1;
		var entities = ai.getState().getEnemiesEntitiesForAI(ai.getEntity().getTeam(), false);

		int dist = -1;
		Entity farest = null;
		for (var l : entities) {
			if (l.isDead() || l.getCell() == null)
				continue;
			int d = Map.getDistance2(ai.getEntity().getCell(), l.getCell());
			if (d > dist || dist == -1) {
				dist = d;
				farest = l;
			}
		}
		return farest == null ? -1 : farest.getFId();
	}

	public static long getTurn(EntityAI ai) {
		return ai.getFight().getTurn();
	}

	public static LegacyArrayLeekValue getAllEffects_v1_3(EntityAI ai) throws LeekRunException {
		var retour = new LegacyArrayLeekValue(ai);
		for (long i = 1; i <= Effect.effects.length; ++i) {
			retour.push(ai, i);
		}
		return retour;
	}

	public static ArrayLeekValue getAllEffects(EntityAI ai) throws LeekRunException {
		var retour = new ArrayLeekValue(ai, Effect.effects.length);
		for (long i = 1; i <= Effect.effects.length; ++i) {
			retour.push(ai, i);
		}
		return retour;
	}

	public static LegacyArrayLeekValue getAliveEnemies_v1_3(EntityAI ai) throws LeekRunException {
		var result = new LegacyArrayLeekValue(ai);
		for (var e : ai.getState().getAllEntitiesForAI(false)) {
			if (e.getTeam() != ai.getEntity().getTeam()) {
				result.push(ai, (long) e.getFId());
			}
		}
		return result;
	}

	public static ArrayLeekValue getAliveEnemies(EntityAI ai) throws LeekRunException {
		var result = new ArrayLeekValue(ai);
		for (var e : ai.getState().getAllEntitiesForAI(false)) {
			if (e.getTeam() != ai.getEntity().getTeam()) {
				result.push(ai, (long) e.getFId());
			}
		}
		return result;
	}

	public static long getAliveEnemiesCount(EntityAI ai) throws LeekRunException {
		long count = 0;
		for (var e : ai.getState().getAllEntitiesForAI(false)) {
			if (e.getTeam() != ai.getEntity().getTeam()) {
				count++;
			}
		}
		return count;
	}

	public static LegacyArrayLeekValue getDeadEnemies_v1_3(EntityAI ai) throws LeekRunException {
		var result = new LegacyArrayLeekValue(ai);
		for (var e : ai.getState().getAllEntities(true)) {
			if (e.getTeam() != ai.getEntity().getTeam() && e.isDead()) {
				result.push(ai, (long) e.getFId());
			}
		}
		return result;
	}

	public static ArrayLeekValue getDeadEnemies(EntityAI ai) throws LeekRunException {
		var result = new ArrayLeekValue(ai);
		for (var e : ai.getState().getAllEntities(true)) {
			if (e.getTeam() != ai.getEntity().getTeam() && e.isDead()) {
				result.push(ai, (long) e.getFId());
			}
		}
		return result;
	}

	public static long getDeadEnemiesCount(EntityAI ai) throws LeekRunException {
		long count = 0;
		for (var e : ai.getState().getAllEntities(true)) {
			if (e.getTeam() != ai.getEntity().getTeam() && e.isDead()) {
				count++;
			}
		}
		return count;
	}

	public static LegacyArrayLeekValue getEnemies_v1_3(EntityAI ai) throws LeekRunException {
		var result = new LegacyArrayLeekValue(ai);
		for (var e : ai.getState().getEnemiesEntitiesForAI(ai.getEntity().getTeam(), true)) {
			result.push(ai, (long) e.getFId());
		}
		return result;
	}

	public static ArrayLeekValue getEnemies(EntityAI ai) throws LeekRunException {
		var result = new ArrayLeekValue(ai);
		for (var e : ai.getState().getEnemiesEntitiesForAI(ai.getEntity().getTeam(), true)) {
			result.push(ai, (long) e.getFId());
		}
		return result;
	}

	public static long getEnemiesLife(EntityAI ai) {
		// Masque de beforeFight (EntityClass.resolveStatTarget) : la vie d'autrui n'y est pas lisible
		if (ai.isInBeforeFightHook()) return 0;
		int life = 0;
		for (var e : ai.getState().getEnemiesEntitiesForAI(ai.getEntity().getTeam(), false)) {
			life += e.getLife();
		}
		return life;
	}

	public static long getEnemiesCount(EntityAI ai) throws LeekRunException {
		return ai.getState().getEnemiesEntitiesForAI(ai.getEntity().getTeam(), true).size();
	}

	public static Long getAlliedTurret(EntityAI ai) {
		if (ai.getState().getType() == Fight.TYPE_TEAM) {
			for (var e : ai.getState().getTeamEntities(ai.getEntity().getTeam(), true)) {
				if (e.getType() == Entity.TYPE_TURRET) return (long) e.getFId();
			}
		}
		return null;
	}

	// Capture du drapeau : le drapeau d'une équipe et sa zone, celle où l'équipe doit amener le
	// drapeau adverse. Hors de ce mode : null et tableau vide.

	public static Long getAlliedFlag(EntityAI ai) {
		return flag(ai.getState().getFlag(ai.getEntity().getTeam()));
	}

	public static Long getEnemyFlag(EntityAI ai) {
		return flag(ai.getState().getFlag(1 - ai.getEntity().getTeam()));
	}

	private static Long flag(Entity flag) {
		return flag == null ? null : (long) flag.getFId();
	}

	public static LegacyArrayLeekValue getAlliedFlagZone_v1_3(EntityAI ai) throws LeekRunException {
		return legacyFlagZone(ai, ai.getEntity().getTeam());
	}

	public static LegacyArrayLeekValue getEnemyFlagZone_v1_3(EntityAI ai) throws LeekRunException {
		return legacyFlagZone(ai, 1 - ai.getEntity().getTeam());
	}

	private static LegacyArrayLeekValue legacyFlagZone(EntityAI ai, int team) throws LeekRunException {
		var result = new LegacyArrayLeekValue(ai);
		for (var cell : ai.getState().getFlagZone(team)) {
			result.push(ai, (long) cell.getId());
		}
		return result;
	}

	public static ArrayLeekValue getAlliedFlagZone(EntityAI ai) throws LeekRunException {
		return flagZone(ai, ai.getEntity().getTeam());
	}

	public static ArrayLeekValue getEnemyFlagZone(EntityAI ai) throws LeekRunException {
		return flagZone(ai, 1 - ai.getEntity().getTeam());
	}

	private static ArrayLeekValue flagZone(EntityAI ai, int team) throws LeekRunException {
		var result = new ArrayLeekValue(ai);
		for (var cell : ai.getState().getFlagZone(team)) {
			result.push(ai, (long) cell.getId());
		}
		return result;
	}

	public static Long getEnemyTurret(EntityAI ai) {
		if (ai.getState().getType() == Fight.TYPE_TEAM) {
			for (var e : ai.getState().getEnemiesEntities(ai.getEntity().getTeam(), true)) {
				if (e.getType() == Entity.TYPE_TURRET) return (long) e.getFId();
			}
		}
		return null;
	}

	public static long getNearestAlly(EntityAI ai) throws LeekRunException {
		if (ai.getEntity().getCell() == null)
			return -1;
		var entities = ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false);
		int dist = -1;
		Entity nearest = null;
		for (var l : entities) {
			if (l.isDead() || l == ai.getEntity() || l.getCell() == null)
				continue;
			int d = Map.getDistance2(ai.getEntity().getCell(), l.getCell());
			if (d < dist || dist == -1) {
				dist = d;
				nearest = l;
			}
		}
		return nearest == null ? -1 : nearest.getFId();
	}

	public static long getFarestAlly(EntityAI ai) throws LeekRunException {
		if (ai.getEntity().getCell() == null) return -1;
		var entities = ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false);
		int dist = -1;
		Entity farest = null;
		for (var l : entities) {
			if (l.isDead() || l == ai.getEntity() || l.getCell() == null)
				continue;
			int d = Map.getDistance2(ai.getEntity().getCell(), l.getCell());
			if (d > dist || dist == -1) {
				dist = d;
				farest = l;
			}
		}
		return farest == null ? -1 : farest.getFId();
	}

	public static long getFarthestAlly(EntityAI ai) throws LeekRunException {
		if (ai.getEntity().getCell() == null) return -1;
		var entities = ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false);
		int dist = -1;
		Entity farest = null;
		for (var l : entities) {
			if (l.isDead() || l == ai.getEntity() || l.getCell() == null)
				continue;
			int d = Map.getDistance2(ai.getEntity().getCell(), l.getCell());
			if (d > dist || dist == -1) {
				dist = d;
				farest = l;
			}
		}
		return farest == null ? -1 : farest.getFId();
	}

	public static LegacyArrayLeekValue getAliveAllies_v1_3(EntityAI ai) throws LeekRunException {
		var retour = new LegacyArrayLeekValue(ai);
		for (var l : ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false)) {
			retour.push(ai, (long) l.getFId());
		}
		return retour;
	}

	public static ArrayLeekValue getAliveAllies(EntityAI ai) throws LeekRunException {
		var retour = new ArrayLeekValue(ai);
		for (var l : ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false)) {
			retour.push(ai, (long) l.getFId());
		}
		return retour;
	}

	public static long getAliveAlliesCount(EntityAI ai) throws LeekRunException {
		return ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false).size();
	}

	public static LegacyArrayLeekValue getDeadAllies_v1_3(EntityAI ai) throws LeekRunException {
		var retour = new LegacyArrayLeekValue(ai);
		for (var l : ai.getState().getTeamEntities(ai.getEntity().getTeam(), true)) {
			if (l.isDead()) {
				retour.push(ai, (long) l.getFId());
			}
		}
		return retour;
	}

	public static ArrayLeekValue getDeadAllies(EntityAI ai) throws LeekRunException {
		var retour = new ArrayLeekValue(ai);
		for (var l : ai.getState().getTeamEntities(ai.getEntity().getTeam(), true)) {
			if (l.isDead()) {
				retour.push(ai, (long) l.getFId());
			}
		}
		return retour;
	}

	public static long getDeadAlliesCount(EntityAI ai) throws LeekRunException {
		long nb = 0;
		for (var l : ai.getState().getTeamEntities(ai.getEntity().getTeam(), true)) {
			if (l.isDead())
				nb++;
		}
		return nb;
	}

	public static LegacyArrayLeekValue getAllies_v1_3(EntityAI ai) throws LeekRunException {
		var retour = new LegacyArrayLeekValue(ai);
		for (var l : ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), true)) {
			retour.push(ai, (long) l.getFId());
		}
		return retour;
	}

	public static ArrayLeekValue getAllies(EntityAI ai) throws LeekRunException {
		var retour = new ArrayLeekValue(ai);
		for (var l : ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), true)) {
			retour.push(ai, (long) l.getFId());
		}
		return retour;
	}

	public static long getAlliesCount(EntityAI ai) throws LeekRunException {
		return ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), true).size();
	}

	public static long getAlliesLife(EntityAI ai) {
		if (ai.isInBeforeFightHook()) return ai.getEntity().getLife();
		int life = 0;
		for (var l : ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false)) {
			life += l.getLife();
		}
		return life;
	}

	/** Ordre de jeu vide (avant le premier tour, après la mort de tous) : -1. */
	private static long fidOrMinusOne(Entity entity) {
		return entity == null ? -1 : entity.getFId();
	}

	public static long getNextPlayer(EntityAI ai) {
		return fidOrMinusOne(ai.getFight().getOrder().getNextPlayer());
	}

	public static Long getNextPlayer(EntityAI ai, Object value) {
		if (value == null)
			return getNextPlayer(ai);
		if (value instanceof Number n) {
			var entity = ai.getFight().getEntity(n.longValue());
			if (entity != null) {
				var next = ai.getFight().getOrder().getNextPlayer(entity);
				if (next != null) return (long) next.getFId();
			}
		}
		return null;
	}

	/** Les entités vivantes dans l'ordre de jeu, à partir de la première du tour. */
	public static ArrayLeekValue getTurnOrder(EntityAI ai) throws LeekRunException {
		return new ArrayLeekValue(ai, turnOrder(ai));
	}

	public static LegacyArrayLeekValue getTurnOrder_v1_3(EntityAI ai) throws LeekRunException {
		return new LegacyArrayLeekValue(ai, turnOrder(ai));
	}

	private static Object[] turnOrder(EntityAI ai) {
		return ai.getFight().getOrder().getEntities().stream().map(e -> (Object) (long) e.getFId()).toArray();
	}

	/** Celles qui jouent d'ici au prochain tour de l'entité, dans l'ordre. */
	public static ArrayLeekValue getNextPlayers(EntityAI ai) throws LeekRunException {
		return new ArrayLeekValue(ai, nextPlayers(ai));
	}

	public static LegacyArrayLeekValue getNextPlayers_v1_3(EntityAI ai) throws LeekRunException {
		return new LegacyArrayLeekValue(ai, nextPlayers(ai));
	}

	private static Object[] nextPlayers(EntityAI ai) {
		var order = ai.getFight().getOrder().getEntities();
		int index = order.indexOf(ai.getEntity());
		var ids = new Object[index < 0 ? order.size() : order.size() - 1];
		for (int i = 0; i < ids.length; i++) ids[i] = (long) order.get((index + 1 + i) % order.size()).getFId();
		return ids;
	}

	/** Finit le tour tout de suite, sans erreur : ce qui a été fait reste. */
	public static Object endTurn(EntityAI ai) throws LeekRunException {
		if (denyDuringHook(ai, "endTurn")) return null;
		throw ai.stopTurn();
	}

	/** Combat de test seulement : l'équipe abandonne, le combat finit avec ce tour. */
	public static Object surrender(EntityAI ai) throws LeekRunException {
		if (denyDuringHook(ai, "surrender")) return null;
		if (ai.getState().getContext() != Fight.CONTEXT_TEST) {
			ai.addSystemLog(AILog.WARNING, com.leekwars.generator.leek.FarmerLog.SURRENDER_OUTSIDE_TEST, new String[0]);
			return null;
		}
		ai.getState().surrender(ai.getEntity().getTeam());
		throw ai.stopTurn();
	}

	public static long getPreviousPlayer(EntityAI ai) {
		return fidOrMinusOne(ai.getFight().getOrder().getPreviousPlayer());
	}

	public static Long getPreviousPlayer(EntityAI ai, Object value) {
		if (value == null)
			return getPreviousPlayer(ai);
		if (value instanceof Number n) {
			var entity = ai.getFight().getEntity(n.longValue());
			if (entity != null) {
				var prev = ai.getFight().getOrder().getPreviousPlayer(entity);
				if (prev != null) return (long) prev.getFId();
			}
		}
		return null;
	}

	public static long getCellToUseWeapon(EntityAI ai, long value1) throws LeekRunException {
		return getCellToUseWeapon(ai, value1, null, null);
	}

	public static long getCellToUseWeapon(EntityAI ai, long value1, Object value2) throws LeekRunException {
		return getCellToUseWeapon(ai, value1, value2, null);
	}

	public static long getCellToUseWeapon(EntityAI ai, long value1, Object value2, Object value3) throws LeekRunException {
		Weapon weapon = (ai.getEntity().getWeapon() == null) ? null : ai.getEntity().getWeapon();
		Entity target = null;

		if (value2 == null) {
			target = ai.getFight().getEntity(ai.longint(value1));
		} else {
			weapon = Weapons.getWeapon(ai.integer(value1));
			target = ai.getFight().getEntity(ai.longint(value2));
		}
		int cell = -1;
		if (target != null && target.getCell() != null && weapon != null) {

			var cells_to_ignore = new ArrayList<Cell>();
			if (value3 instanceof GenericArrayLeekValue) {
				ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
			} else {
				cells_to_ignore.add(ai.getEntity().getCell());
			}
			var possible = ai.getState().getMap().getPossibleCastCellsForTarget(weapon.getAttack(), target.getCell(), cells_to_ignore);
			if (possible != null && possible.size() > 0) {
				if (possible.contains(ai.getEntity().getCell())) {
					cell = ai.getEntity().getCell().getId();
				} else {
					List<Cell> path = ai.getState().getMap().getAStarPath(ai.getEntity().getCell(), possible, cells_to_ignore);
					if (path != null) {
						if (path.size() > 0)
							cell = path.get(path.size() - 1).getId();
						else
							cell = -1;
					}
				}
			}
		}
		return cell;
	}

	public static long getCellToUseWeaponOnCell(EntityAI ai, long value1) throws LeekRunException {
		return getCellToUseWeaponOnCell(ai, value1, null, null);
	}

	public static long getCellToUseWeaponOnCell(EntityAI ai, long value1, Object value2) throws LeekRunException {
		return getCellToUseWeaponOnCell(ai, value1, value2, null);
	}

	public static long getCellToUseWeaponOnCell(EntityAI ai, long value1, Object value2, Object value3) throws LeekRunException {

		Cell target = null;
		Weapon weapon = (ai.getEntity().getWeapon() == null) ? null : ai.getEntity().getWeapon();

		if (value2 == null) {
			target = ai.getState().getMap().getCell((int) value1);
		} else {
			weapon = Weapons.getWeapon((int) value1);
			target = ai.getState().getMap().getCell(ai.integer(value2));
		}
		int retour = -1;
		if (target != null && weapon != null) {

			ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
			if (value3 instanceof GenericArrayLeekValue) {
				ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
			} else
				cells_to_ignore.add(ai.getEntity().getCell());

			var possible = ai.getState().getMap().getPossibleCastCellsForTarget(weapon.getAttack(), target, cells_to_ignore);
			if (possible != null && possible.size() > 0) {
				if (possible.contains(ai.getEntity().getCell())) {
					retour = ai.getEntity().getCell().getId();
				} else {
					List<Cell> path = ai.getState().getMap().getAStarPath(ai.getEntity().getCell(), possible, cells_to_ignore);
					if (path != null) {
						if (path.size() > 0)
							retour = path.get(path.size() - 1).getId();
						else
							retour = -1;
					}
				}
			}
		}
		return retour;
	}

	public static long getCellToUseChip(EntityAI ai, Object chip, Object t) throws LeekRunException {
		return getCellToUseChip(ai, chip, t, null);
	}

	public static long getCellToUseChip(EntityAI ai, Object chip, Object t, Object value3) throws LeekRunException {

		var target = ai.getFight().getEntity(ai.longint(t));
		int cell = -1;
		if (target == null)
			return cell;
		Chip template = Chips.getChip(ai.integer(chip));
		if (template == null)
			return cell;
		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else
			cells_to_ignore.add(ai.getEntity().getCell());
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(template.getAttack(), target.getCell(), cells_to_ignore);
		if (possible != null && possible.size() > 0) {
			if (possible.contains(ai.getEntity().getCell())) {
				cell = ai.getEntity().getCell().getId();
			} else {
				List<Cell> path = ai.getState().getMap().getAStarPath(ai.getEntity().getCell(), possible, cells_to_ignore);
				if (path != null) {
					if (path.size() > 0)
						cell = path.get(path.size() - 1).getId();
					else
						cell = ai.getEntity().getCell().getId();
				}
			}
		}
		return cell;
	}

	public static long getCellToUseChipOnCell(EntityAI ai, Object chip, Object cell) throws LeekRunException {
		return getCellToUseChipOnCell(ai, chip, cell, null);
	}

	public static long getCellToUseChipOnCell(EntityAI ai, Object chip, Object cell, Object value3) throws LeekRunException {

		int retour = -1;
		Cell target = ai.getState().getMap().getCell(ai.integer(cell));
		if (target == null)
			return retour;
		Chip template = Chips.getChip(ai.integer(chip));
		if (template == null)
			return retour;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else
			cells_to_ignore.add(ai.getEntity().getCell());

		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(template.getAttack(), target, cells_to_ignore);
		if (possible != null && possible.size() > 0) {
			if (possible.contains(ai.getEntity().getCell())) {
				retour = ai.getEntity().getCell().getId();
			} else {
				var path = ai.getState().getMap().getAStarPath(ai.getEntity().getCell(), possible);
				if (path != null) {
					if (path.size() > 0)
						retour = path.get(path.size() - 1).getId();
					else
						retour = ai.getEntity().getCell().getId();
				}
			}
		}
		return retour;
	}

	/** Couts du registre (FightFunctions) : deplacements, et getCellToUse*, qui couvre une carte entiere. */
	public static final int MOVE_COST = 500;
	public static final int FULL_SEARCH_COST = 38080;

	/**
	 * Recherches de chemin d'un deplacement (A*, une par case candidate pour moveAwayFrom*) : au-dela de
	 * son cout fixe de 500, facturees 20 par case parcourue, le tarif de getPath. Sinon un deplacement
	 * vers une case injoignable, qui ne depense aucun PM, faisait parcourir toute la carte a prix fixe,
	 * et autant de fois que voulu. Plafond : le prix de getCellToUse*, qui couvre deja une carte
	 * entiere ; au-dela, c'est la recherche du moteur qui est couteuse, pas le joueur qui abuse.
	 */
	private static long chargeSearch(EntityAI ai, long searchedBefore, long result) throws LeekRunException {
		long cells = searchMark(ai) - searchedBefore;
		ai.ops(Math.clamp(cells * FieldClass.SEARCHED_CELL_COST - MOVE_COST, 0, FULL_SEARCH_COST - MOVE_COST));
		return result;
	}

	private static long searchMark(EntityAI ai) {
		return ai.getState().getSearchedCells();
	}

	public static long moveToward(EntityAI ai, long leek_id) throws LeekRunException {
		return moveToward(ai, leek_id, -1);
	}

	// Surcharges Object (valeur brute, cf keepNull de FightFunctions, et pont JS/Python) : une cible
	// null (getCell d'un mort, entité absente) ne déplace pas et laisse un warning ; toute autre valeur
	// se convertit en entier. Les surcharges long servent aux appels directs typés integer.
	private static long notMoved(EntityAI ai) throws LeekRunException {
		ai.addSystemLog(AILog.WARNING, Error.WRONG_ARGUMENT_TYPE, new Object[] { "1", null, Type.NULL.toString(), Type.INT.toString() });
		return 0;
	}

	public static long moveToward(EntityAI ai, Object leek_id) throws LeekRunException {
		return leek_id == null ? notMoved(ai) : moveToward(ai, ai.longint(leek_id));
	}

	public static long moveToward(EntityAI ai, Object leek_id, long pm_to_use) throws LeekRunException {
		return leek_id == null ? notMoved(ai) : moveToward(ai, ai.longint(leek_id), pm_to_use);
	}

	public static long moveToward(EntityAI ai, long leek_id, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveToward")) return 0;
		long searched = searchMark(ai);

		ai.ops(2000);

		return chargeSearch(ai, searched, ai.getState().moveToward(ai.getEntity(), leek_id, pm_to_use));
	}

	public static long moveTowardCell(EntityAI ai, long cell_id) throws LeekRunException {
		return moveTowardCell(ai, cell_id, ai.getEntity().getMP());
	}

	public static long moveTowardCell(EntityAI ai, Object cell_id) throws LeekRunException {
		return cell_id == null ? notMoved(ai) : moveTowardCell(ai, ai.longint(cell_id));
	}

	public static long moveTowardCell(EntityAI ai, Object cell_id, long pm_to_use) throws LeekRunException {
		return cell_id == null ? notMoved(ai) : moveTowardCell(ai, ai.longint(cell_id), pm_to_use);
	}

	public static long moveTowardCell(EntityAI ai, long cell_id, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveTowardCell")) return 0;
		long searched = searchMark(ai);
		return chargeSearch(ai, searched, ai.getState().moveTowardCell(ai.getEntity(), cell_id, pm_to_use));
	}

	public static long moveTowardEntities(EntityAI ai, GenericArrayLeekValue leeks) throws LeekRunException {
		return moveTowardLeeks(ai, leeks, -1);
	}

	public static long moveTowardEntities(EntityAI ai, GenericArrayLeekValue leeks, long pm_to_use) throws LeekRunException {
		return moveTowardLeeks(ai, leeks, pm_to_use);
	}

	public static long moveTowardLeeks(EntityAI ai, GenericArrayLeekValue leeks) throws LeekRunException {
		return moveTowardLeeks(ai, leeks, -1);
	}

	public static long moveTowardLeeks(EntityAI ai, GenericArrayLeekValue leeks, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveTowardLeeks")) return 0;
		long searched = searchMark(ai);
		int pm = pm_to_use == -1 ? ai.getEntity().getMP() : (int) pm_to_use;
		if (pm > ai.getEntity().getMP())
			pm = ai.getEntity().getMP();
		int used_pm = 0;
		if (pm > 0) {
			List<Cell> targets = targetCells(ai, leeks, true);
			if (targets.size() != 0) {
				List<Cell> path = ai.getState().getMap().getAStarPath(ai.getEntity().getCell(), targets);
				if (path != null) {
					used_pm = ai.getState().moveEntity(ai.getEntity(), path.subList(0, Math.min(pm, path.size())));
				}
			}
		}
		return chargeSearch(ai, searched, used_pm);
	}

	/**
	 * Les cases d'un tableau d'entités (vivantes) ou de cases, sans doublon, facturé à sa taille :
	 * la recherche parcourt la liste à chaque case explorée.
	 */
	private static List<Cell> targetCells(EntityAI ai, GenericArrayLeekValue values, boolean entities) throws LeekRunException {
		ai.ops(values.size());
		List<Cell> targets = new ArrayList<Cell>();
		var seen = new BitSet();
		for (int i = 0; i < values.size(); i++) {
			var value = values.get(i);
			Cell cell;
			if (entities) {
				var l = ai.getFight().getEntity(ai.longint(value));
				cell = l != null && !l.isDead() ? l.getCell() : null;
			} else {
				cell = ai.getState().getMap().getCell(ai.integer(value));
			}
			EntityAI.addCellOnce(targets, seen, cell);
		}
		return targets;
	}

	public static long moveTowardCells(EntityAI ai, GenericArrayLeekValue cells) throws LeekRunException {
		return moveTowardCells(ai, cells, -1);
	}

	public static long moveTowardCells(EntityAI ai, GenericArrayLeekValue cells, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveTowardCells")) return 0;
		long searched = searchMark(ai);
		int pm = pm_to_use == -1 ? ai.getEntity().getMP() : (int) pm_to_use;
		if (pm > ai.getEntity().getMP())
			pm = ai.getEntity().getMP();
		int used_pm = 0;
		if (pm > 0) {
			List<Cell> targets = targetCells(ai, cells, false);
			if (targets.size() != 0) {
				List<Cell> path = ai.getState().getMap().getAStarPath(ai.getEntity().getCell(), targets);
				if (path != null) {
					used_pm = ai.getState().moveEntity(ai.getEntity(), path.subList(0, Math.min(pm, path.size())));
				}
			}
		}
		return chargeSearch(ai, searched, used_pm);
	}

	public static long moveAwayFrom(EntityAI ai, long leek_id) throws LeekRunException {
		return moveAwayFrom(ai, leek_id, -1);
	}

	public static long moveAwayFrom(EntityAI ai, Object leek_id) throws LeekRunException {
		return leek_id == null ? notMoved(ai) : moveAwayFrom(ai, ai.longint(leek_id));
	}

	public static long moveAwayFrom(EntityAI ai, Object leek_id, long pm_to_use) throws LeekRunException {
		return leek_id == null ? notMoved(ai) : moveAwayFrom(ai, ai.longint(leek_id), pm_to_use);
	}

	public static long moveAwayFrom(EntityAI ai, long leek_id, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveAwayFrom")) return 0;
		long searched = searchMark(ai);
		int pm = pm_to_use == -1 ? ai.getEntity().getMP() : (int) pm_to_use;
		if (pm > ai.getEntity().getMP())
			pm = ai.getEntity().getMP();
		long used_pm = 0;
		if (pm > 0) {
			var target = ai.getFight().getEntity(leek_id);
			if (target != null && target.getCell() != null) {
				List<Cell> cells = new ArrayList<Cell>();
				cells.add(target.getCell());
				List<Cell> path = ai.getState().getMap().getPathAway(ai.getEntity().getCell(), cells, pm);
				if (path != null) {
					used_pm = ai.getState().moveEntity(ai.getEntity(), path);
				}
			}
		}
		return chargeSearch(ai, searched, used_pm);
	}

	public static long moveAwayFromCell(EntityAI ai, long cell_id) throws LeekRunException {
		return moveAwayFromCell(ai, cell_id, -1);
	}

	public static long moveAwayFromCell(EntityAI ai, Object cell_id) throws LeekRunException {
		return cell_id == null ? notMoved(ai) : moveAwayFromCell(ai, ai.longint(cell_id));
	}

	public static long moveAwayFromCell(EntityAI ai, Object cell_id, long pm_to_use) throws LeekRunException {
		return cell_id == null ? notMoved(ai) : moveAwayFromCell(ai, ai.longint(cell_id), pm_to_use);
	}

	public static long moveAwayFromCell(EntityAI ai, long cell_id, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveAwayFromCell")) return 0;
		long searched = searchMark(ai);
		int pm = pm_to_use == -1 ? ai.getEntity().getMP() : (int) pm_to_use;
		if (pm > ai.getEntity().getMP())
			pm = ai.getEntity().getMP();
		int used_pm = 0;
		if (pm > 0) {
			Cell target = ai.getState().getMap().getCell((int) cell_id);
			if (target != null) {
				List<Cell> cells = new ArrayList<Cell>();
				cells.add(target);
				List<Cell> path = ai.getState().getMap().getPathAway(ai.getEntity().getCell(), cells, pm);
				if (path != null) {
					used_pm = ai.getState().moveEntity(ai.getEntity(), path);
				}
			}
		}
		return chargeSearch(ai, searched, used_pm);
	}

	public static long moveAwayFromLeeks(EntityAI ai, GenericArrayLeekValue leeks) throws LeekRunException {
		return moveAwayFromEntities(ai, leeks, -1);
	}

	public static long moveAwayFromEntities(EntityAI ai, GenericArrayLeekValue leeks) throws LeekRunException {
		return moveAwayFromEntities(ai, leeks, -1);
	}

	public static long moveAwayFromLeeks(EntityAI ai, GenericArrayLeekValue leeks, long pm_to_use) throws LeekRunException {
		return moveAwayFromEntities(ai, leeks, pm_to_use);
	}

	public static long moveAwayFromEntities(EntityAI ai, GenericArrayLeekValue leeks, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveAwayFromEntities")) return 0;
		long searched = searchMark(ai);
		int pm = pm_to_use == -1 ? ai.getEntity().getMP() : (int) pm_to_use;
		if (pm > ai.getEntity().getMP())
			pm = ai.getEntity().getMP();
		int used_pm = 0;
		if (pm > 0) {
			List<Cell> targets = targetCells(ai, leeks, true);
			if (targets.size() != 0) {
				List<Cell> path = ai.getState().getMap().getPathAway(ai.getEntity().getCell(), targets, pm);
				if (path != null) {
					used_pm = ai.getState().moveEntity(ai.getEntity(), path);
				}
			}
		}
		return chargeSearch(ai, searched, used_pm);
	}

	public static long moveAwayFromCells(EntityAI ai, GenericArrayLeekValue leeks) throws LeekRunException {
		return moveAwayFromCells(ai, leeks, -1);
	}

	public static long moveAwayFromCells(EntityAI ai, GenericArrayLeekValue leeks, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveAwayFromCells")) return 0;
		long searched = searchMark(ai);
		int pm = pm_to_use == -1 ? ai.getEntity().getMP() : (int) pm_to_use;
		if (pm > ai.getEntity().getMP())
			pm = ai.getEntity().getMP();
		int used_pm = 0;
		if (pm > 0) {
			List<Cell> targets = targetCells(ai, leeks, false);
			if (targets.size() != 0) {
				List<Cell> path = ai.getState().getMap().getPathAway(ai.getEntity().getCell(), targets, pm);
				if (path != null) {
					used_pm = ai.getState().moveEntity(ai.getEntity(), path);
				}
			}
		}
		return chargeSearch(ai, searched, used_pm);
	}

	public static long moveAwayFromLine(EntityAI ai, long cell1, long cell2) throws LeekRunException {
		return moveAwayFromLine(ai, cell1, cell2, -1);
	}

	public static long moveAwayFromLine(EntityAI ai, long cell1, long cell2, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveAwayFromLine")) return 0;
		long searched = searchMark(ai);
		// Nombre de PM à utiliser au max pour fuir comme un lache
		int pm = pm_to_use == -1 ? ai.getEntity().getMP() : (int) pm_to_use;
		if (pm > ai.getEntity().getMP())
			pm = ai.getEntity().getMP();
		// On met le nombre de PM utilisés au final (pour renvoyer à
		// l'utilisateur)
		int used_pm = 0;
		// On regarde si le nombre de PM qu'on veut utiliser est valide
		if (pm > 0) {
			// On récupère les cellules
			Cell target = ai.getState().getMap().getCell((int) cell1);
			Cell target2 = ai.getState().getMap().getCell((int) cell2);
			// Si il est trouvé on calcule le path
			if (target != null && target2 != null) {
				List<Cell> path = ai.getState().getMap().getPathAwayFromLine(ai.getEntity().getCell(), target, target2, pm);
				// Si un path a été trouvé on se barre !
				if (path != null) {
					int[] cells = new int[path.size()];
					for (int i = 0; i < path.size(); i++)
						cells[i] = path.get(i).getId();
					// log.addCell(ai.getEntity(), cells, 255, 1);
					used_pm = ai.getState().moveEntity(ai.getEntity(), path);
				}
			}
		}
		return chargeSearch(ai, searched, used_pm);
	}

	public static long moveTowardLine(EntityAI ai, long cell1, long cell2) throws LeekRunException {
		return moveTowardLine(ai, cell1, cell2, -1);
	}

	public static long moveTowardLine(EntityAI ai, long cell1, long cell2, long pm_to_use) throws LeekRunException {
		if (denyDuringHook(ai, "moveTowardLine")) return 0;
		long searched = searchMark(ai);
		// Nombre de PM à utiliser au max
		int pm = pm_to_use == -1 ? ai.getEntity().getMP() : (int) pm_to_use;
		if (pm > ai.getEntity().getMP())
			pm = ai.getEntity().getMP();
		// On met le nombre de PM utilisés au final (pour renvoyer à
		// l'utilisateur)
		int used_pm = 0;
		// On regarde si le nombre de PM qu'on veut utiliser est valide
		if (pm > 0) {
			// On récupère les cellules
			Cell target = ai.getState().getMap().getCell((int) cell1);
			Cell target2 = ai.getState().getMap().getCell((int) cell2);
			// Si il est trouvé on calcule le path
			if (target != null && target2 != null && ai.getEntity().getCell() != null) {
				List<Cell> path = ai.getState().getMap().getPathTowardLine(ai.getEntity().getCell(), target, target2);
				// Si un path a été trouvé on y va
				if (path != null) {
					used_pm = ai.getState().moveEntity(ai.getEntity(), path.size() > pm ? path.subList(0, pm) : path);
				}
			}
		}
		return chargeSearch(ai, searched, used_pm);
	}

	public static LegacyArrayLeekValue getBulbChips_v1_3(EntityAI ai, long id) throws LeekRunException {
		if (id > 0) {
			Chip chip = Chips.getChip((int) id);
			if (chip != null && chip.getAttack().getEffects().get(0).getId() == Effect.TYPE_SUMMON) {
				var template = Bulbs.getInvocationTemplate((int) chip.getAttack().getEffects().get(0).getValue1());
				if (template != null) {
					List<Chip> chips = template.getChips();
					var retour = new LegacyArrayLeekValue(ai);
					for (int i = 0; i < chips.size(); i++) {
						retour.push(ai, (long) chips.get(i).getId());
					}
					return retour;
				}
			}
		}
		return null;
	}


	public static ArrayLeekValue getBulbChips(EntityAI ai, long id) throws LeekRunException {
		if (id > 0) {
			Chip chip = Chips.getChip((int) id);
			if (chip != null && chip.getAttack().getEffects().get(0).getId() == Effect.TYPE_SUMMON) {
				var template = Bulbs.getInvocationTemplate((int) chip.getAttack().getEffects().get(0).getValue1());
				if (template != null) {
					List<Chip> chips = template.getChips();
					var retour = new ArrayLeekValue(ai, chips.size());
					for (int i = 0; i < chips.size(); i++) {
						retour.push(ai, (long) chips.get(i).getId());
					}
					return retour;
				}
			}
		}
		return null;
	}

	public static MapLeekValue getBulbCharacteristics(EntityAI ai, long id) throws LeekRunException {
		return getBulbStats(ai, id);
	}

	public static MapLeekValue getBulbStats(EntityAI ai, long id) throws LeekRunException {
		if (id > 0) {
			Chip chip = Chips.getChip((int) id);
			if (chip != null && chip.getAttack().getEffects().get(0).getId() == Effect.TYPE_SUMMON) {
				var template = Bulbs.getInvocationTemplate((int) chip.getAttack().getEffects().get(0).getValue1());
				if (template != null) {
					var map = new MapLeekValue(ai);
					map.set(ai, (long) Entity.STAT_LIFE, makeRange(ai, template.getMinLife(), template.getMaxLife()));
					map.set(ai, (long) Entity.STAT_STRENGTH, makeRange(ai, template.getMinStrength(), template.getMaxStrength()));
					map.set(ai, (long) Entity.STAT_WISDOM, makeRange(ai, template.getMinWisdom(), template.getMaxWisdom()));
					map.set(ai, (long) Entity.STAT_AGILITY, makeRange(ai, template.getMinAgility(), template.getMaxAgility()));
					map.set(ai, (long) Entity.STAT_RESISTANCE, makeRange(ai, template.getMinResistance(), template.getMaxResistance()));
					map.set(ai, (long) Entity.STAT_SCIENCE, makeRange(ai, template.getMinScience(), template.getMaxScience()));
					map.set(ai, (long) Entity.STAT_MAGIC, makeRange(ai, template.getMinMagic(), template.getMaxMagic()));
					map.set(ai, (long) Entity.STAT_TP, makeRange(ai, template.getMinTp(), template.getMaxTp()));
					map.set(ai, (long) Entity.STAT_MP, makeRange(ai, template.getMinMp(), template.getMaxMp()));
					return map;
				}
			}
		}
		return null;
	}

	private static ArrayLeekValue makeRange(EntityAI ai, int min, int max) throws LeekRunException {
		var arr = new ArrayLeekValue(ai, 2);
		arr.push(ai, (long) min);
		arr.push(ai, (long) max);
		return arr;
	}

	public static Long getEntityTurnOrder(EntityAI ai, Object value) {
		if (value == null)
			return (long) ai.getFight().getOrder().getEntityTurnOrder(ai.getEntity());
		if (value instanceof Number) {
			var l = ai.getFight().getEntity(((Number) value).longValue());
			if (l != null && !l.isDead())
				return (long) ai.getFight().getOrder().getEntityTurnOrder(l);
		}
		return null;
	}

	public static LegacyArrayLeekValue getCellsToUseWeapon_v1_3(EntityAI ai, long value1) throws LeekRunException {
		return getCellsToUseWeapon_v1_3(ai, value1, null, null);
	}

	public static ArrayLeekValue getCellsToUseWeapon(EntityAI ai, long value1) throws LeekRunException {
		return getCellsToUseWeapon(ai, value1, null, null);
	}

	public static LegacyArrayLeekValue getCellsToUseWeapon_v1_3(EntityAI ai, long value1, Object value2) throws LeekRunException {
		return getCellsToUseWeapon_v1_3(ai, value1, value2, null);
	}

	public static ArrayLeekValue getCellsToUseWeapon(EntityAI ai, long value1, Object value2) throws LeekRunException {
		return getCellsToUseWeapon(ai, value1, value2, null);
	}

	/**
	 * Renvoie la liste des cellules à partir desquelles ont peut utiliser son
	 * arme sur le poireau cible
	 *
	 * @param target_leek_id
	 *            Poireau cible
	 * @return Liste des cellules
	 * @throws LeekRunException
	 */
	public static LegacyArrayLeekValue getCellsToUseWeapon_v1_3(EntityAI ai, long value1, Object value2, Object value3) throws LeekRunException {
		Weapon weapon = (ai.getEntity().getWeapon() == null) ? null : ai.getEntity().getWeapon();
		Entity target = null;

		if (value2 == null) {
			target = ai.getFight().getEntity(ai.longint(value1));
		} else {
			weapon = Weapons.getWeapon(ai.integer(value1));
			target = ai.getFight().getEntity(ai.longint(value2));
		}
		if (target == null || target.getCell() == null || weapon == null || ai.getEntity().getCell() == null)
			return null;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else
			cells_to_ignore.add(ai.getEntity().getCell());
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(weapon.getAttack(), target.getCell(), cells_to_ignore);

		var retour = new LegacyArrayLeekValue(ai);
		for (Cell cell : possible) {
			retour.push(ai, (long) cell.getId());
		}
		return retour;
	}

	public static ArrayLeekValue getCellsToUseWeapon(EntityAI ai, long value1, Object value2, Object value3) throws LeekRunException {
		Weapon weapon = (ai.getEntity().getWeapon() == null) ? null : ai.getEntity().getWeapon();
		Entity target = null;

		if (value2 == null) {
			target = ai.getFight().getEntity(ai.longint(value1));
		} else {
			weapon = Weapons.getWeapon(ai.integer(value1));
			target = ai.getFight().getEntity(ai.longint(value2));
		}
		if (target == null || target.getCell() == null || weapon == null || ai.getEntity().getCell() == null)
			return null;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else
			cells_to_ignore.add(ai.getEntity().getCell());
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(weapon.getAttack(), target.getCell(), cells_to_ignore);

		var retour = new ArrayLeekValue(ai, possible.size());
		for (Cell cell : possible) {
			retour.push(ai, (long) cell.getId());
		}
		return retour;
	}

	public static LegacyArrayLeekValue getCellsToUseWeaponOnCell_v1_3(EntityAI ai, long value1) throws LeekRunException {
		return getCellsToUseWeaponOnCell_v1_3(ai, value1, null, null);
	}

	public static ArrayLeekValue getCellsToUseWeaponOnCell(EntityAI ai, long value1) throws LeekRunException {
		return getCellsToUseWeaponOnCell(ai, value1, null, null);
	}

	public static LegacyArrayLeekValue getCellsToUseWeaponOnCell_v1_3(EntityAI ai, long value1, Object value2) throws LeekRunException {
		return getCellsToUseWeaponOnCell_v1_3(ai, value1, value2, null);
	}

	public static ArrayLeekValue getCellsToUseWeaponOnCell(EntityAI ai, long value1, Object value2) throws LeekRunException {
		return getCellsToUseWeaponOnCell(ai, value1, value2, null);
	}
	/**
	 * Renvoie la liste des cellules à partir desquelles on peut utiliser son
	 * arme sur la cellule cible
	 *
	 * @param target_cell_id
	 *            Cellule cible
	 * @return Liste des cellules
	 * @throws LeekRunException
	 */
	public static LegacyArrayLeekValue getCellsToUseWeaponOnCell_v1_3(EntityAI ai, long value1, Object value2, Object value3) throws LeekRunException {
		Cell target = null;
		Weapon weapon = (ai.getEntity().getWeapon() == null) ? null : ai.getEntity().getWeapon();
		if (value2 == null) {
			target = ai.getState().getMap().getCell(ai.integer(value1));
		} else {
			weapon = Weapons.getWeapon(ai.integer(value1));
			target = ai.getState().getMap().getCell(ai.integer(value2));
		}
		if (target == null || weapon == null || ai.getEntity().getCell() == null)
			return null;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else
			cells_to_ignore.add(ai.getEntity().getCell());
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(weapon.getAttack(), target, cells_to_ignore);

		var retour = new LegacyArrayLeekValue(ai);
		if (possible != null) {
			for (Cell cell : possible) {
				retour.push(ai, (long) cell.getId());
			}
		}
		return retour;
	}

	public static ArrayLeekValue getCellsToUseWeaponOnCell(EntityAI ai, long value1, Object value2, Object value3) throws LeekRunException {
		Cell target = null;
		Weapon weapon = (ai.getEntity().getWeapon() == null) ? null : ai.getEntity().getWeapon();
		if (value2 == null) {
			target = ai.getState().getMap().getCell(ai.integer(value1));
		} else {
			weapon = Weapons.getWeapon(ai.integer(value1));
			target = ai.getState().getMap().getCell(ai.integer(value2));
		}
		if (target == null || weapon == null || ai.getEntity().getCell() == null)
			return null;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else
			cells_to_ignore.add(ai.getEntity().getCell());
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(weapon.getAttack(), target, cells_to_ignore);

		var retour = new ArrayLeekValue(ai);
		if (possible != null) {
			for (Cell cell : possible) {
				retour.push(ai, (long) cell.getId());
			}
		}
		return retour;
	}

	public static LegacyArrayLeekValue getCellsToUseChip_v1_3(EntityAI ai, long chip_id, long target_leek_id) throws LeekRunException {
		return getCellsToUseChip_v1_3(ai, chip_id, target_leek_id, null);
	}

	public static ArrayLeekValue getCellsToUseChip(EntityAI ai, long chip_id, long target_leek_id) throws LeekRunException {
		return getCellsToUseChip(ai, chip_id, target_leek_id, null);
	}

	/**
	 * Renvoie la liste des cellules à partir desquelles on peut utiliser la
	 * puce chip_id, sur le poireau cible
	 *
	 * @param chip_id
	 *            Puce à tester
	 * @param target_leek_id
	 *            Poireau cible
	 * @return Liste des cellules
	 * @throws LeekRunException
	 */
	public static LegacyArrayLeekValue getCellsToUseChip_v1_3(EntityAI ai, long chip_id, long target_leek_id, Object value3) throws LeekRunException {

		var target = ai.getFight().getEntity(ai.longint(target_leek_id));
		// On récupère le sort
		Chip template = Chips.getChip(ai.integer(chip_id));
		if (target == null || target.getCell() == null || template == null || ai.getEntity().getCell() == null)
			return null;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else {
			cells_to_ignore.add(ai.getEntity().getCell());
		}
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(template.getAttack(), target.getCell(), cells_to_ignore);

		var retour = new LegacyArrayLeekValue(ai);
		if (possible != null) {
			for (Cell cell : possible) {
				retour.push(ai, (long) cell.getId());
			}
		}
		return retour;
	}

	public static ArrayLeekValue getCellsToUseChip(EntityAI ai, long chip_id, long target_leek_id, Object value3) throws LeekRunException {

		var target = ai.getFight().getEntity(ai.longint(target_leek_id));
		// On récupère le sort
		Chip template = Chips.getChip(ai.integer(chip_id));
		if (target == null || target.getCell() == null || template == null || ai.getEntity().getCell() == null)
			return null;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else {
			cells_to_ignore.add(ai.getEntity().getCell());
		}
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(template.getAttack(), target.getCell(), cells_to_ignore);

		var retour = new ArrayLeekValue(ai, possible.size());
		for (Cell cell : possible) {
			retour.push(ai, (long) cell.getId());
		}
		return retour;
	}

	public static LegacyArrayLeekValue getCellsToUseChipOnCell_v1_3(EntityAI ai, long chip_id, long target_cell_id) throws LeekRunException {
		return getCellsToUseChipOnCell_v1_3(ai, chip_id, target_cell_id, null);
	}

	public static ArrayLeekValue getCellsToUseChipOnCell(EntityAI ai, long chip_id, long target_cell_id) throws LeekRunException {
		return getCellsToUseChipOnCell(ai, chip_id, target_cell_id, null);
	}

	/**
	 * Renvoie la liste des cellules à partir desquelles on peut utiliser la
	 * puce chip_id, sur la cellule cible
	 *
	 * @param chip_id
	 *            Puce à tester
	 * @param target_cell_id
	 *            Cellule cible
	 * @return Liste des cellules
	 * @throws LeekRunException
	 */
	public static LegacyArrayLeekValue getCellsToUseChipOnCell_v1_3(EntityAI ai, long chip_id, long target_cell_id, Object value3) throws LeekRunException {

		Cell target = ai.getState().getMap().getCell(ai.integer(target_cell_id));
		// On récupère le sort
		Chip template = Chips.getChip(ai.integer(chip_id));
		if (target == null || template == null || ai.getEntity().getCell() == null)
			return null;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else
			cells_to_ignore.add(ai.getEntity().getCell());
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(template.getAttack(), target, cells_to_ignore);

		var retour = new LegacyArrayLeekValue(ai);
		if (possible != null) {
			for (Cell cell : possible) {
				retour.push(ai, (long) cell.getId());
			}
		}
		return retour;
	}

	public static ArrayLeekValue getCellsToUseChipOnCell(EntityAI ai, long chip_id, long target_cell_id, Object value3) throws LeekRunException {

		Cell target = ai.getState().getMap().getCell(ai.integer(target_cell_id));
		// On récupère le sort
		Chip template = Chips.getChip(ai.integer(chip_id));
		if (target == null || template == null || ai.getEntity().getCell() == null)
			return null;

		ArrayList<Cell> cells_to_ignore = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue) {
			ai.putCells(cells_to_ignore, (GenericArrayLeekValue) value3);
		} else
			cells_to_ignore.add(ai.getEntity().getCell());
		List<Cell> possible = ai.getState().getMap().getPossibleCastCellsForTarget(template.getAttack(), target, cells_to_ignore);

		var retour = new ArrayLeekValue(ai, possible.size());
		if (possible != null) {
			for (Cell cell : possible) {
				retour.push(ai, (long) cell.getId());
			}
		}
		return retour;
	}

	/**
	 * Retourne l'ennemi le plus proche du leek fournis en paramètre
	 *
	 * @param leek_id
	 *            Leek cible
	 * @return Ennemi le plus proche
	 */
	public static Long getNearestEnemyTo(EntityAI ai, long leek_id) {

		var entities = ai.getState().getEnemiesEntitiesForAI(ai.getEntity().getTeam(), false);

		var entity = ai.getFight().getEntity(leek_id);
		if (entity == null || entity.getCell() == null)
			return null;
		int dist = -1;
		Entity nearest = null;
		for (var l : entities) {
			if (l.isDead())
				continue;
			if (entity == l)
				continue;
			if (l.getCell() == null)
				continue;
			int d = Map.getDistance2(entity.getCell(), l.getCell());
			if (d < dist || dist == -1) {
				dist = d;
				nearest = l;
			}
		}
		return nearest == null ? null : (long) nearest.getFId();
	}

	/**
	 * Retourne l'ennemi le plus proche de la cellule fourni en paramètre
	 *
	 * @param cell_id
	 *            Cellule cible
	 * @return Ennemi le plus proche
	 */
	public static Long getNearestEnemyToCell(EntityAI ai, long cell_id) {

		var entities = ai.getState().getEnemiesEntitiesForAI(ai.getEntity().getTeam(), false);

		Cell cell = ai.getState().getMap().getCell((int) cell_id);
		if (cell == null)
			return null;
		int dist = -1;
		Entity nearest = null;
		for (var l : entities) {
			if (l.isDead() || l.getCell() == null)
				continue;
			int d = Map.getDistance2(cell, l.getCell());
			if (d < dist || dist == -1) {
				dist = d;
				nearest = l;
			}
		}
		return nearest == null ? null : (long) nearest.getFId();
	}

	/**
	 * Retourne l'allié le plus proche du leek fournis en paramètre
	 *
	 * @param leek_id
	 *            Leek cible
	 * @return Allié le plus proche
	 */
	public static Long getNearestAllyTo(EntityAI ai, long leek_id) {
		var entities = ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false);
		var entity = ai.getFight().getEntity(leek_id);
		if (entity == null || entity.getCell() == null)
			return null;
		int dist = -1;
		Entity nearest = null;
		for (var l : entities) {
			if (l.isDead())
				continue;
			if (entity == l || l == ai.getEntity())
				continue;
			int d = Map.getDistance2(entity.getCell(), l.getCell());
			if (d < dist || dist == -1) {
				dist = d;
				nearest = l;
			}
		}
		return nearest == null ? null : (long) nearest.getFId();
	}

	/**
	 * Retourne l'allié le plus proche de la cellule fournie en paramètre
	 *
	 * @param cell_id
	 *            Cellule cible
	 * @return C le plus proche
	 */
	public static Long getNearestAllyToCell(EntityAI ai, long cell_id) {
		var entities = ai.getState().getTeamEntitiesForAI(ai.getEntity().getTeam(), false);
		Cell cell = ai.getState().getMap().getCell((int) cell_id);
		if (cell == null)
			return null;
		int dist = -1;
		Entity nearest = null;
		for (var l : entities) {
			if (l.isDead())
				continue;
			if (l == ai.getEntity())
				continue;
			int d = Map.getDistance2(cell, l.getCell());
			if (d < dist || dist == -1) {
				dist = d;
				nearest = l;
			}
		}

		return nearest == null ? null : (long) nearest.getFId();
	}

	public static long getFightType(EntityAI ai) {
		return ai.getState().getType();
	}

	public static long getFightContext(EntityAI ai) {
		return ai.getState().getContext();
	}

	/**
	 * Le combat fait-il partie d'un LOT ?
	 *
	 * Un lot sert à mesurer une IA sur plusieurs combats d'affilée : l'IA peut vouloir s'y
	 * taire (les logs coûtent des opérations) ou y désactiver ce qu'elle réserve aux vrais
	 * combats. Rien d'autre ne permettait de distinguer les deux cas, un combat de lot ayant
	 * le même type et le même contexte qu'un combat lancé seul.
	 */
	public static boolean isBatchFight(EntityAI ai) {
		return ai.getState().isBatch();
	}

	public static long getFightID(EntityAI ai) {
		return ai.getFight().getId();
	}

	public static long getFightBoss(EntityAI ai) {
		return ai.getFight().getBoss();
	}

	// Hooks beforeFight() / afterFight()

	public static long getWinner(EntityAI ai) {
		return ai.getFight().getWinner();
	}

	public static boolean setLoadout(EntityAI ai, Object loadoutObject) throws LeekRunException {
		return setLoadout(ai, loadoutObject, true);
	}

	public static boolean setLoadout(EntityAI ai, Object loadoutObject, Object changeStatsObject) throws LeekRunException {
		if (!ai.isInBeforeFightHook()) {
			ai.addSystemLog(leekscript.AILog.WARNING, com.leekwars.generator.leek.FarmerLog.SET_LOADOUT_OUT_OF_HOOK, new String[0]);
			return false;
		}
		// Poireaux imposés (tournoi d'IA) : ni ensemble ni équipement en code, rien ne change.
		if (!ai.getState().allowsLoadouts()) {
			ai.getLogs().addLog(leekscript.AILog.WARNING, "setLoadout : un équipement n'est pas disponible dans ce combat");
			return false;
		}
		boolean changeStats = ai.bool(changeStatsObject);
		var entity = ai.getEntity();
		FightLoadout loadout;
		String name;
		// Un tableau, une map ou un objet : un équipement construit en code. Sinon, le nom d'un ensemble.
		Object json = loadoutObject instanceof String ? null : ai.toJSON(loadoutObject);
		// Objets que portent les autres entités de l'éleveur dans l'équipe : un exemplaire par poireau.
		var worn = ai.getFight().getState().wornByOthers(entity);
		if (json instanceof JsonNode node && node.isContainer()) {
			var built = LoadoutClass.loadoutFromObject(ai, node, worn);
			if (built == null) return false;
			loadout = built.loadout();
			name = loadout.getName();
			// Sans répartition de capital, seul l'équipement change : pas de potion, capital gardé.
			if (!built.withStats()) changeStats = false;
		} else {
			name = ai.string(loadoutObject);
			loadout = entity.getLoadout(name);
			if (loadout == null) {
				ai.addSystemLog(leekscript.AILog.WARNING, com.leekwars.generator.leek.FarmerLog.LOADOUT_NOT_FOUND, new String[] { name });
				return false;
			}
			loadout = LoadoutClass.keepAvailable(ai, loadout, worn);
		}
		// Forgotten weapons are unique per farmer: those already equipped on other entities
		// of the same farmer are reserved. applyLoadout will pick the first non-reserved
		// candidate (with stickiness on the currently-equipped one).
		var reservedForgotten = new java.util.HashSet<Integer>();
		for (int id : worn.keySet()) {
			Weapon w = Weapons.getWeapon(id);
			if (w != null && w.isForgotten()) reservedForgotten.add(id);
		}
		// Pré-check statsDiffer pour ne pas gaspiller une potion sur un loadout identique, puis
		// requiresRestat : seule une *baisse* du capital investi coûte une potion. Ajouter des
		// composants ou investir du capital libre est gratuit, comme côté UI.
		boolean applyStats = changeStats && entity.loadoutStatsDiffer(loadout);
		if (applyStats && loadout.isOverCapital()) {
			applyStats = false;
			ai.addSystemLog(leekscript.AILog.WARNING, com.leekwars.generator.leek.FarmerLog.LOADOUT_NOT_ENOUGH_CAPITAL,
				new String[] { name });
		} else if (applyStats && entity.loadoutRequiresRestat(loadout)) {
			// Une potion est due : le poireau ne joue pas la même répartition qu'à son
			// dernier combat. Sans stock, l'équipement s'applique quand même mais les
			// caractéristiques restent celles du poireau.
			if (ai.getFight().getState().consumeRestatPotion(entity.getFarmer())) {
				entity.setRestatCharged(true);
			} else {
				applyStats = false;
				ai.addSystemLog(leekscript.AILog.WARNING, com.leekwars.generator.leek.FarmerLog.SET_LOADOUT_NO_RESTAT_POTION,
					new String[] { name });
			}
		}
		var result = entity.applyLoadout(loadout, reservedForgotten, applyStats);
		if (result.noForgottenAvailable) {
			ai.addSystemLog(leekscript.AILog.WARNING, com.leekwars.generator.leek.FarmerLog.LOADOUT_FORGOTTEN_ALREADY_EQUIPPED,
				new String[] { name });
		}
		ai.getFight().getState().statistics.setLoadout(entity);
		return true;
	}

	// ---- LeekScript 5 : null au lieu de -1 pour « aucun » ----

	public static Long getNearestEnemy_v5(EntityAI ai) throws LeekRunException {
		return V5.orNull(getNearestEnemy(ai));
	}

	public static Long getFarthestEnemy_v5(EntityAI ai) throws LeekRunException {
		return V5.orNull(getFarthestEnemy(ai));
	}

	public static Long getNearestAlly_v5(EntityAI ai) throws LeekRunException {
		return V5.orNull(getNearestAlly(ai));
	}

	public static Long getFarthestAlly_v5(EntityAI ai) throws LeekRunException {
		return V5.orNull(getFarthestAlly(ai));
	}

	// Une cible null est « aucune » : les versions précédentes la convertissaient en 0, une
	// vraie entité ou case, ou, en 2e argument, prenaient l'arme pour la cible avec l'arme tenue.
	// En v5 la cible est déclarée integer? à toutes les arités, et seul l'appel sans l'arme
	// désigne l'arme tenue.
	public static Long getCellToUseWeapon_v5(EntityAI ai, Object target) throws LeekRunException {
		return cellToUse(ai, heldAttack(ai), entityCell(ai, target), null);
	}

	public static Long getCellToUseWeapon_v5(EntityAI ai, long weapon, Object target) throws LeekRunException {
		return getCellToUseWeapon_v5(ai, weapon, target, null);
	}

	public static Long getCellToUseWeapon_v5(EntityAI ai, long weapon, Object target, Object ignored) throws LeekRunException {
		return cellToUse(ai, weaponAttack(ai, weapon), entityCell(ai, target), ignored);
	}

	public static Long getCellToUseWeaponOnCell_v5(EntityAI ai, Object cell) throws LeekRunException {
		return cellToUse(ai, heldAttack(ai), cellOf(ai, cell), null);
	}

	public static Long getCellToUseWeaponOnCell_v5(EntityAI ai, long weapon, Object cell) throws LeekRunException {
		return getCellToUseWeaponOnCell_v5(ai, weapon, cell, null);
	}

	public static Long getCellToUseWeaponOnCell_v5(EntityAI ai, long weapon, Object cell, Object ignored) throws LeekRunException {
		return cellToUse(ai, weaponAttack(ai, weapon), cellOf(ai, cell), ignored);
	}

	public static Long getCellToUseChip_v5(EntityAI ai, Object chip, Object target) throws LeekRunException {
		return getCellToUseChip_v5(ai, chip, target, null);
	}

	public static Long getCellToUseChip_v5(EntityAI ai, Object chip, Object target, Object ignored) throws LeekRunException {
		return cellToUse(ai, chipAttack(ai, chip), entityCell(ai, target), ignored);
	}

	public static Long getCellToUseChipOnCell_v5(EntityAI ai, Object chip, Object cell) throws LeekRunException {
		return getCellToUseChipOnCell_v5(ai, chip, cell, null);
	}

	public static Long getCellToUseChipOnCell_v5(EntityAI ai, Object chip, Object cell, Object ignored) throws LeekRunException {
		return cellToUse(ai, chipAttack(ai, chip), cellOf(ai, cell), ignored);
	}

	public static ArrayLeekValue getCellsToUseWeapon_v5(EntityAI ai, Object target) throws LeekRunException {
		return cellsToUse(ai, heldAttack(ai), entityCell(ai, target), null);
	}

	public static ArrayLeekValue getCellsToUseWeapon_v5(EntityAI ai, long weapon, Object target) throws LeekRunException {
		return getCellsToUseWeapon_v5(ai, weapon, target, null);
	}

	public static ArrayLeekValue getCellsToUseWeapon_v5(EntityAI ai, long weapon, Object target, Object ignored) throws LeekRunException {
		return cellsToUse(ai, weaponAttack(ai, weapon), entityCell(ai, target), ignored);
	}

	public static ArrayLeekValue getCellsToUseWeaponOnCell_v5(EntityAI ai, Object cell) throws LeekRunException {
		return cellsToUse(ai, heldAttack(ai), cellOf(ai, cell), null);
	}

	public static ArrayLeekValue getCellsToUseWeaponOnCell_v5(EntityAI ai, long weapon, Object cell) throws LeekRunException {
		return getCellsToUseWeaponOnCell_v5(ai, weapon, cell, null);
	}

	public static ArrayLeekValue getCellsToUseWeaponOnCell_v5(EntityAI ai, long weapon, Object cell, Object ignored) throws LeekRunException {
		return cellsToUse(ai, weaponAttack(ai, weapon), cellOf(ai, cell), ignored);
	}

	public static ArrayLeekValue getCellsToUseChip_v5(EntityAI ai, long chip, Object target) throws LeekRunException {
		return getCellsToUseChip_v5(ai, chip, target, null);
	}

	public static ArrayLeekValue getCellsToUseChip_v5(EntityAI ai, long chip, Object target, Object ignored) throws LeekRunException {
		return cellsToUse(ai, chipAttack(ai, chip), entityCell(ai, target), ignored);
	}

	public static ArrayLeekValue getCellsToUseChipOnCell_v5(EntityAI ai, long chip, Object cell) throws LeekRunException {
		return getCellsToUseChipOnCell_v5(ai, chip, cell, null);
	}

	public static ArrayLeekValue getCellsToUseChipOnCell_v5(EntityAI ai, long chip, Object cell, Object ignored) throws LeekRunException {
		return cellsToUse(ai, chipAttack(ai, chip), cellOf(ai, cell), ignored);
	}

	// getCellToUse* va vers la case de lancement la plus proche par un chemin, sans limite de
	// PM ; getCellsToUse* ne garde que les cases qu'un tel chemin atteint (mêmes règles que
	// l'A*, cf Map.getReachableCells). Le singulier rend donc toujours une case du pluriel, et
	// null exactement quand le pluriel est vide ou null.

	private static Attack heldAttack(EntityAI ai) {
		var weapon = V5.heldWeapon(ai);
		return weapon == null ? null : weapon.getAttack();
	}

	private static Attack weaponAttack(EntityAI ai, long weapon) {
		var template = Weapons.getWeapon((int) weapon);
		return template == null ? null : template.getAttack();
	}

	private static Attack chipAttack(EntityAI ai, Object chip) throws LeekRunException {
		var template = Chips.getChip(ai.integer(chip));
		return template == null ? null : template.getAttack();
	}

	/** Case de l'entité `entity`, null si elle est null, inconnue ou hors de la carte. */
	private static Cell entityCell(EntityAI ai, Object entity) throws LeekRunException {
		if (entity == null) return null;
		var target = ai.getFight().getEntity(ai.longint(entity));
		return target == null ? null : target.getCell();
	}

	/** Case `cell`, null si elle est null ou inconnue. */
	private static Cell cellOf(EntityAI ai, Object cell) throws LeekRunException {
		return cell == null ? null : ai.getState().getMap().getCell(ai.integer(cell));
	}

	private static List<Cell> ignoredCells(EntityAI ai, Object value3) throws LeekRunException {
		var cells = new ArrayList<Cell>();
		if (value3 instanceof GenericArrayLeekValue array) {
			ai.putCells(cells, array);
		} else {
			cells.add(ai.getEntity().getCell());
		}
		return cells;
	}

	/** Cases d'où lancer `attack` sur `target` ; null s'il manque l'attaque, la cible ou la case de l'entité. */
	private static List<Cell> castCells(EntityAI ai, Attack attack, Cell target, List<Cell> ignored) {
		if (attack == null || target == null || ai.getEntity().getCell() == null) return null;
		return ai.getState().getMap().getPossibleCastCellsForTarget(attack, target, ignored);
	}

	private static Long cellToUse(EntityAI ai, Attack attack, Cell target, Object value3) throws LeekRunException {
		var ignored = ignoredCells(ai, value3);
		var possible = castCells(ai, attack, target, ignored);
		if (possible == null || possible.isEmpty()) return null;
		var from = ai.getEntity().getCell();
		if (possible.contains(from)) return (long) from.getId();
		var path = ai.getState().getMap().getAStarPath(from, possible, ignored);
		return path == null || path.isEmpty() ? null : (long) path.get(path.size() - 1).getId();
	}

	private static ArrayLeekValue cellsToUse(EntityAI ai, Attack attack, Cell target, Object value3) throws LeekRunException {
		var ignored = ignoredCells(ai, value3);
		var possible = castCells(ai, attack, target, ignored);
		if (possible == null) return null;
		var reachable = ai.getState().getMap().getReachableCells(ai.getEntity().getCell(), possible, ignored);
		var result = new ArrayLeekValue(ai, reachable.size());
		for (var cell : reachable) result.push(ai, (long) cell.getId());
		return result;
	}

	// ---- LeekScript 5 : une entité ou une case null est « aucune » ----
	// Déclarées integer? en v5 : null arrive tel quel au lieu de valoir 0, une vraie entité ou
	// case. L'appel sans argument de getNextPlayer et getPreviousPlayer désigne toujours soi.

	public static long getNextPlayer_v5(EntityAI ai) {
		return getNextPlayer(ai);
	}

	public static Long getNextPlayer_v5(EntityAI ai, Object value) {
		return value == null ? null : getNextPlayer(ai, value);
	}

	public static long getPreviousPlayer_v5(EntityAI ai) {
		return getPreviousPlayer(ai);
	}

	public static Long getPreviousPlayer_v5(EntityAI ai, Object value) {
		return value == null ? null : getPreviousPlayer(ai, value);
	}

	public static Long getNearestEnemyTo_v5(EntityAI ai, Object entity) throws LeekRunException {
		return entity == null ? null : getNearestEnemyTo(ai, ai.longint(entity));
	}

	public static Long getNearestEnemyToCell_v5(EntityAI ai, Object cell) throws LeekRunException {
		return cell == null ? null : getNearestEnemyToCell(ai, ai.longint(cell));
	}

	public static Long getNearestAllyTo_v5(EntityAI ai, Object entity) throws LeekRunException {
		return entity == null ? null : getNearestAllyTo(ai, ai.longint(entity));
	}

	public static Long getNearestAllyToCell_v5(EntityAI ai, Object cell) throws LeekRunException {
		return cell == null ? null : getNearestAllyToCell(ai, ai.longint(cell));
	}
}
