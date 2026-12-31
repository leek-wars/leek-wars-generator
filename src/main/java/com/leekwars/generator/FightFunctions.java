package com.leekwars.generator;

import com.leekwars.generator.classes.FightClass;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import leekscript.common.Type;
import leekscript.runner.CallableVersion;
import leekscript.runner.LeekFunctions;

public class FightFunctions {

	private static HashMap<String, LeekFunctions> functions = new HashMap<>();

	// Fight functions that produce an observable side effect on the fight (they move
	// or act, write to persistent registers, emit network messages, or draw on the
	// map / log). Calling one of these from a @pure LeekScript function makes that
	// function impure and is reported (Error.ANNOTATION_NOT_PURE). Every other fight
	// function only reads or computes from the fight state and is treated as pure by
	// default — so a new read-only getter needs no change here, while a new action
	// must be added below.
	private static final Set<String> IMPURE_FUNCTIONS = Set.of(
		// Movement
		"moveToward", "moveTowardCell", "moveTowardCells", "moveTowardEntities",
		"moveTowardLeeks", "moveTowardLine",
		"moveAwayFrom", "moveAwayFromCell", "moveAwayFromCells", "moveAwayFromEntities",
		"moveAwayFromLeeks", "moveAwayFromLine",
		// Combat / loadout actions
		"useChip", "useChipOnCell", "useWeapon", "useWeaponOnCell",
		"summon", "resurrect", "setWeapon", "setLoadout", "endTurn", "surrender",
		// Communication
		"say", "lama", "sendAll", "sendTo", "sendNotification",
		// Map drawing / debugging
		"mark", "markText", "clearMarks", "show", "pause",
		// Persistent registers
		"setRegister", "deleteRegister"
	);

	static {

		// `.since(5, …)` : la fonction a d'autres signatures ou un autre comportement pour les
		// IA en LeekScript 5, implémentés par les méthodes Java `<nom>_v5` (cf LeekFunctions.since).
		// Les versions 1 à 4 gardent la déclaration et la méthode d'origine.

		method("getLife", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getForce", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getStrength", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getAgility", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getScience", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getWisdom", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getResistance", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getMagic", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getStat", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
		}).since(5);
		method("getStats", "Entity", 40, true, new CallableVersion[] {
			new CallableVersion(Type.compound(Type.map(Type.INT, Type.INT), Type.NULL), new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.map(Type.INT, Type.INT)),
		}).since(5);
		method("getCell", "Entity", 5, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT_OR_NULL),
		}).since(5);
		method("getWeapon", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT_OR_NULL),
		}).since(5);
		method("getName", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.STRING_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.STRING),
		}).since(5);
		method("getTP", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getMP", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getTotalTP", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getTotalMP", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getTotalLife", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getPower", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getAbsoluteShield", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getRelativeShield", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getDamageReturn", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("setWeapon", "Entity", 15, true, Type.BOOL, new Type[] { Type.INT });
		method("say", "Entity", 30, true, Type.BOOL, new Type[] { Type.ANY });
		method("lama", "Entity", 30, true, Type.VOID, new Type[0]);
		method("listen", "Entity", 78, true, Type.array(Type.ARRAY), new Type[0]);
		method("getWeapons", "Entity", 50, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT),
		}).since(5);
		method("isEnemy", "Entity", 15, true, Type.BOOL, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL }));
		method("isAlly", "Entity", 15, true, Type.BOOL, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL }));
		method("isAlive", "Entity", 15, true, Type.BOOL, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL }));
		method("isDead", "Entity", 15, true, Type.BOOL, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL }));
		method("getLeek", "Entity", 5, true, Type.INT, new Type[0]).setMaxVersion(3);
		method("getEntity", "Entity", 5, true, Type.INT, new Type[0]);
		method("getChips", "Entity", 40, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT),
		}).since(5);
		// Composants équipés, désignés par leur id d'objet (COMPONENT_*), comme dans getInventory().
		method("getComponents", "Entity", 40, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT),
		}).since(5);
		method("getEffects", "Entity", 25, true, new CallableVersion[] {
			new CallableVersion(Type.compound(Type.array(Type.array(Type.INT_OR_BOOL)), Type.NULL), new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.array(Type.array(Type.INT_OR_BOOL))),
		}).since(5);
		method("getLaunchedEffects", "Entity", 25, true, new CallableVersion[] {
			new CallableVersion(Type.compound(Type.array(Type.array(Type.INT_OR_BOOL)), Type.NULL), new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.array(Type.array(Type.INT_OR_BOOL))),
		}).since(5);
		method("getPassiveEffects", "Entity", 125, true, new CallableVersion[] {
			new CallableVersion(Type.compound(Type.array(Type.array(Type.INT_OR_REAL)), Type.NULL), new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.array(Type.array(Type.INT_OR_REAL))),
		}).since(5);
		method("getStates", "Entity", 25, true, new CallableVersion[] {
			new CallableVersion(Type.compound(Type.set(Type.INT), Type.NULL), new Type[] { Type.INT }),
			new CallableVersion(Type.set(Type.INT)),
		}).since(5,
			new CallableVersion(Type.compound(Type.set(Type.INT), Type.NULL), new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.set(Type.INT)));
		method("getLevel", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getFrequency", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getCores", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getRAM", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getTeamName", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.STRING_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.STRING),
		}).since(5);
		method("getCompositionName", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.STRING_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.STRING),
		}).since(5);
		method("getFarmerName", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.STRING_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.STRING),
		}).since(5);
		method("hasTrophy", "Entity", 15, true, Type.BOOL, new Type[] { Type.STRING });
		method("getFarmerCountry", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.STRING_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.STRING),
		}).since(5);
		method("getTeamID", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getFarmerID", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getAIName", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.STRING_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.STRING),
		}).since(5);
		method("getAIPath", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.STRING_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.STRING_OR_NULL),
		}).since(5);
		method("getAIID", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getSummons", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT),
		}).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT));
		method("getType", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("isSummon", "Entity", 10, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.BOOL),
		}).since(5);
		method("getSummoner", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);
		method("isStatic", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.BOOL),
		}).since(5);
		method("getBirthTurn", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getEntityTurnOrder", "Entity", 30, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getLeekID", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getSide", "Entity", 5, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getItemUses", "Entity", 15, true, Type.INT, new Type[] { Type.INT });

		/**
		 * Weapon
		 */
		method("useWeapon", "Weapon", 3000, true, Type.INT, new Type[] { Type.INT });
		method("useWeaponOnCell", "Weapon", 3000, true, Type.INT, new Type[] { Type.INT });
		method("getWeaponMinScope", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
			new CallableVersion(Type.INT),
		}).setMaxVersion(3);
		method("getWeaponMaxScope", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
			new CallableVersion(Type.INT),
		}).setMaxVersion(3);
		method("getWeaponMinRange", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);
		method("getWeaponMaxRange", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);
		method("getWeaponLaunchType", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT }),
			new CallableVersion(Type.INT_OR_NULL),
		}).since(5);
		method("getWeaponCost", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);
		method("getWeaponEffects", "Weapon", 125, true, new CallableVersion[] {
			new CallableVersion(Type.compound(Type.array(Type.array(Type.INT_OR_REAL)), Type.NULL), new Type[] { Type.INT }),
			new CallableVersion(Type.compound(Type.array(Type.array(Type.INT_OR_REAL)), Type.NULL)),
		}).since(5);
		method("getWeaponPassiveEffects", "Weapon", 125, true, new CallableVersion[] {
			new CallableVersion(Type.array(Type.array(Type.INT_OR_REAL)), new Type[] { Type.INT }),
			new CallableVersion(Type.array(Type.array(Type.INT_OR_REAL))),
		}).since(5);
		method("getWeaponName", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.STRING, new Type[] { Type.INT }),
			new CallableVersion(Type.STRING),
		}).since(5);
		method("isInlineWeapon", "Weapon", 10, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.INT }),
			new CallableVersion(Type.BOOL),
		}).since(5);
		method("weaponNeedLos", "Weapon", 10, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.INT }),
			new CallableVersion(Type.BOOL),
		}).since(5);
		method("canUseWeapon", "Weapon", 45, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL, Type.INT_OR_NULL }),
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL }),
		}).since(5);
		method("canUseWeaponOnCell", "Weapon", 45, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL, Type.INT_OR_NULL }),
			new CallableVersion(Type.BOOL, new Type[] { Type.INT_OR_NULL }),
		}).since(5);
		method("verifyWeaponRange", "Weapon", 30, true, Type.BOOL, new Type[] { Type.INT, Type.INT, Type.INT });
		method("getWeaponTargets", "Weapon", 40, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT }),
		}).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getWeaponFailure", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
			new CallableVersion(Type.INT, new Type[] { }),
		});
		method("isWeapon", "Weapon", 15, true, Type.BOOL, new Type[] { Type.INT });
		method("getWeaponArea", "Weapon", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getWeaponEffectiveArea", "Weapon", 78, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT }),
		}).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getAllWeapons", "Weapon", 200, true, Type.ARRAY_INT, new Type[0]);
		method("getWeaponMaxUses", "Weapon", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);

		/**
		 * Chip
		 */
		method("getCurrentCooldown", "Chip", 30, true, new CallableVersion[] {
			new CallableVersion(Type.NULL, new Type[] { Type.INT, Type.INT }),
			new CallableVersion(Type.NULL, new Type[] { Type.INT }),
		}).setMaxVersion(3);
		method("getCooldown", "Chip", 30, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
		}).since(5);
		method("useChip", "Chip", 3000, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
		});
		method("useChipOnCell", "Chip", 3000, true, Type.INT, new Type[] { Type.INT, Type.INT });
		method("getChipName", "Chip", 15, true, Type.STRING, new Type[] { Type.INT });
		method("getChipMinScope", "Chip", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getChipMaxScope", "Chip", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getChipMinRange", "Chip", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getChipMaxRange", "Chip", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getChipCost", "Chip", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getChipEffects", "Chip", 125, true, Type.compound(Type.array(Type.array(Type.INT_OR_REAL)), Type.NULL), new Type[] { Type.INT });
		method("isInlineChip", "Chip", 10, true, Type.BOOL, new Type[] { Type.INT });
		method("chipNeedLos", "Chip", 10, true, Type.BOOL, new Type[] { Type.INT });
		method("getChipCooldown", "Chip", 15, true, Type.INT, new Type[] { Type.INT });
		method("canUseChip", "Chip", 45, true, Type.BOOL, new Type[] { Type.INT, Type.INT }).since(5,
			new CallableVersion(Type.BOOL, new Type[] { Type.INT, Type.INT_OR_NULL }));
		method("canUseChipOnCell", "Chip", 45, true, Type.BOOL, new Type[] { Type.INT, Type.INT }).since(5,
			new CallableVersion(Type.BOOL, new Type[] { Type.INT, Type.INT_OR_NULL }));
		method("verifyChipRange", "Chip", 30, true, Type.BOOL, new Type[] { Type.INT, Type.INT, Type.INT });
		method("getChipTargets", "Chip", 40, true, Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT }).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }));
		method("getChipFailure", "Chip", 15, true, Type.INT, new Type[] { Type.INT });
		method("isChip", "Chip", 10, true, Type.BOOL, new Type[] { Type.INT });
		method("getChipLaunchType", "Chip", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getChipArea", "Chip", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("resurrect", "Chip", 500, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT }),
		});
		method("summon", "Chip", 1750, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT, Type.FUNCTION, Type.STRING }),
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT, Type.FUNCTION }),
		});
		method("getChipEffectiveArea", "Chip", 78, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT }),
		}).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }));
		method("getAllChips", "Chip", 200, true, Type.ARRAY_INT, new Type[0]);
		method("getChipMaxUses", "Chip", 15, true, Type.INT_OR_NULL, new Type[] { Type.INT });

		/**
		 * Field
		 */
		method("getDistance", "Field", 15, true, Type.REAL, new Type[] { Type.INT, Type.INT });
		method("getCellDistance", "Field", 15, true, Type.INT, new Type[] { Type.INT, Type.INT });
		method("getPathLength", "Field", true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT, Type.INT, Type.ARRAY_OR_NULL }),
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT, Type.INT }),
		});
		method("getPath", "Field", true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT, Type.ARRAY_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT }),
		});
		method("getLeekOnCell", "Field", 15, true, Type.INT, new Type[] { Type.INT }).setMaxVersion(3);
		method("getEntityOnCell", "Field", 15, true, Type.INT, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getCellContent", "Field", 6, true, Type.INT, new Type[] { Type.INT });
		method("isEmptyCell", "Field", 10, true, Type.BOOL, new Type[] { Type.INT });
		method("isObstacle", "Field", 10, true, Type.BOOL, new Type[] { Type.INT });
		method("isOnSameLine", "Field", 15, true, Type.BOOL, new Type[] { Type.INT, Type.INT });
		method("isLeek", "Field", 10, true, Type.BOOL, new Type[] { Type.INT }).setMaxVersion(3);
		method("isEntity", "Field", 10, true, Type.BOOL, new Type[] { Type.INT });
		method("getCellX", "Field", 5, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getCellY", "Field", 5, true, Type.INT_OR_NULL, new Type[] { Type.INT });
		method("getCellFromXY", "Field", 5, true, Type.INT_OR_NULL, new Type[] { Type.INT, Type.INT });
		method("lineOfSight", "Field", 31, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL_OR_NULL, new Type[] { Type.INT, Type.INT, Type.compound(Type.ARRAY_INT, Type.INT, Type.NULL) }),
			new CallableVersion(Type.BOOL_OR_NULL, new Type[] { Type.INT, Type.INT }),
		});
		method("getObstacles", "Field", 85, true, Type.ARRAY_INT, new Type[0]);
		method("getMapType", "Field", 5, true, Type.INT, new Type[0]);

		/**
		 * Fight / Combat
		 */
		method("getBulbChips", "Fight", 40, true, Type.ARRAY_OR_NULL, new Type[] { Type.INT });
		method("getBulbCharacteristics", "Fight", 40, true, Type.MAP, new Type[] { Type.INT });
		method("getBulbStats", "Fight", 40, true, Type.MAP, new Type[] { Type.INT });
		method("getBulbType", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);
		method("getPlantType", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);
		// Éveil des plantes : entité qui vient d'entrer dans la zone et qui fait jouer la
		// plante. Même valeur que le premier argument de la fonction confiée au summon(),
		// pour les IA qui préfèrent la lire que la déclarer. -1 hors d'un réveil (null en v5).
		method("getPlantTrigger", "Entity", 15, true, Type.INT, new Type[0]).since(5, Type.INT_OR_NULL);
		// Rayon de la zone d'Éveil, en cases. 0 = l'entité joue son tour comme tout le
		// monde. C'est un cercle au sens LW (distance de cases), donc l'IA refait le test
		// du moteur avec getCellDistance(case, getCell(plante)) <= getAwakeningZone(plante).
		method("getAwakeningZone", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		// Entités qui ont déjà réveillé la plante depuis le début de leur dernier tour : y
		// entrer de nouveau ne la réveillera pas avant leur prochain tour. includeDead : aussi
		// celles qui sont mortes depuis (une ressuscitée avant son tour ne la réveillera pas).
		method("getPlantTriggers", "Entity", 25, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL, Type.BOOL }),
			new CallableVersion(Type.ARRAY_INT),
		}).since(5);
		method("getMobType", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);
		method("getChestType", "Entity", 15, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5, Type.INT_OR_NULL);
		method("getNearestEnemy", "Fight", 25, true, Type.INT, new Type[0]).since(5, Type.INT_OR_NULL);
		method("getFarestEnemy", "Fight", 31, true, Type.INT, new Type[0]).setMaxVersion(3);
		method("getFarthestEnemy", "Fight", 31, true, Type.INT, new Type[0]).since(5, Type.INT_OR_NULL);
		method("getTurn", "Fight", 15, true, Type.INT, new Type[0]);
		method("getAliveEnemies", "Fight", 100, true, Type.ARRAY_INT, new Type[0]);
		method("getAliveEnemiesCount", "Fight", 25, true, Type.INT, new Type[0]);
		method("getAlliedTurret", "Fight", 15, true, Type.INT_OR_NULL, new Type[0]);
		method("getAllEffects", "Fight", 200, true, Type.ARRAY_INT, new Type[0]);
		method("getEnemyTurret", "Fight", 15, true, Type.INT_OR_NULL, new Type[0]);
		// Capture du drapeau (toutes les versions)
		method("getAlliedFlag", "Fight", 15, true, Type.INT_OR_NULL, new Type[0]);
		method("getEnemyFlag", "Fight", 15, true, Type.INT_OR_NULL, new Type[0]);
		method("getAlliedFlagZone", "Fight", 30, true, Type.ARRAY_INT, new Type[0]);
		method("getEnemyFlagZone", "Fight", 30, true, Type.ARRAY_INT, new Type[0]);
		method("getDeadEnemies", "Fight", 100, true, Type.ARRAY_INT, new Type[0]);
		method("getDeadEnemiesCount", "Fight", 25, true, Type.INT, new Type[0]);
		method("getEnemies", "Fight", 100, true, Type.ARRAY_INT, new Type[0]);
		method("getAllies", "Fight", 100, true, Type.ARRAY_INT, new Type[0]);
		method("getEnemiesCount", "Fight", 25, true, Type.INT, new Type[0]);
		method("getNearestAlly", "Fight", 25, true, Type.INT, new Type[0]).since(5, Type.INT_OR_NULL);
		method("getFarestAlly", "Fight", 31, true, Type.INT, new Type[0]).setMaxVersion(3);
		method("getFarthestAlly", "Fight", 31, true, Type.INT, new Type[0]).since(5, Type.INT_OR_NULL);
		method("getAliveAllies", "Fight", 100, true, Type.ARRAY_INT, new Type[0]);
		method("getAliveAlliesCount", "Fight", 100, true, Type.INT, new Type[0]);
		method("getDeadAllies", "Fight", 100, true, Type.ARRAY_INT, new Type[0]);
		method("getDeadAlliesCount", "Fight", 25, true, Type.INT, new Type[0]);
		method("getAlliesCount", "Fight", 25, true, Type.INT, new Type[0]);
		method("getNextPlayer", "Fight", 20, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getPreviousPlayer", "Fight", 20, true, new CallableVersion[] {
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }),
			new CallableVersion(Type.INT),
		}).since(5);
		method("getTurnOrder", "Fight", 100, true, Type.ARRAY_INT, new Type[0]);
		method("getNextPlayers", "Fight", 100, true, Type.ARRAY_INT, new Type[0]);
		// Rend la main dans beforeFight() et afterFight(), refusé avec un avertissement : pour l'analyse, c'est tout de même la fin de la branche
		method("endTurn", "Fight", 1, true, Type.VOID, new Type[0]).setNeverReturns();
		method("surrender", "Fight", 1, true, Type.VOID, new Type[0]);
		method("getCellToUseWeapon", "Fight", FightClass.FULL_SEARCH_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
		}).since(5,
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getCellToUseWeaponOnCell", "Fight", FightClass.FULL_SEARCH_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.INT, new Type[] { Type.INT }),
		}).since(5,
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getCellToUseChip", "Fight", FightClass.FULL_SEARCH_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT_OR_NULL }),
		}).since(5, Type.INT_OR_NULL);
		method("getCellToUseChipOnCell", "Fight", FightClass.FULL_SEARCH_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT_OR_NULL }),
		}).since(5, Type.INT_OR_NULL);
		method("getEnemiesLife", "Fight", 50, true, Type.INT, new Type[0]);
		method("getAlliesLife", "Fight", 50, true, Type.INT, new Type[0]);
		// keepNull : la cible arrive brute à la surcharge Object de FightClass, null ne vaut pas 0
		method("moveToward", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT }).keepNull(0),
			new CallableVersion(Type.INT, new Type[] { Type.INT }).keepNull(0),
		});
		method("moveTowardCell", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT }).keepNull(0),
			new CallableVersion(Type.INT, new Type[] { Type.INT }).keepNull(0),
		});
		method("moveTowardLeeks", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT }),
		});
		method("moveTowardEntities", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT }),
		});
		method("moveTowardCells", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT }),
		});
		method("moveAwayFrom", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT }).keepNull(0),
			new CallableVersion(Type.INT, new Type[] { Type.INT }).keepNull(0),
		});
		method("moveAwayFromCell", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT }).keepNull(0),
			new CallableVersion(Type.INT, new Type[] { Type.INT }).keepNull(0),
		});
		method("moveAwayFromCells", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT }),
		});
		method("moveAwayFromLeeks", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT }),
		});
		method("moveAwayFromEntities", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.ARRAY_INT }),
		});
		method("moveAwayFromLine", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT }),
		});
		method("moveTowardLine", "Fight", FightClass.MOVE_COST, true, new CallableVersion[] {
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT, Type.INT }),
			new CallableVersion(Type.INT, new Type[] { Type.INT, Type.INT }),
		});
		method("getFightID", "Fight", 5, true, Type.INT, new Type[0]);
		method("getFightType", "Fight", 10, true, Type.INT, new Type[0]);
		method("getFightContext", "Fight", 10, true, Type.INT, new Type[0]);
		method("isBatchFight", "Fight", 10, true, Type.BOOL, new Type[0]);
		method("getFightBoss", "Fight", 10, true, Type.INT, new Type[0]);
		method("getCellsToUseWeapon", "Fight", 25834, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT }),
		}).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getCellsToUseWeaponOnCell", "Fight", 25834, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT }),
		}).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getCellsToUseChip", "Fight", 25834, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT }),
		}).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }));
		method("getCellsToUseChipOnCell", "Fight", 25834, true, new CallableVersion[] {
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT }),
		}).since(5,
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL, Type.ARRAY_INT_OR_NULL }),
			new CallableVersion(Type.ARRAY_INT_OR_NULL, new Type[] { Type.INT, Type.INT_OR_NULL }));
		method("getNearestEnemyTo", "Fight", 35, true, Type.INT_OR_NULL, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getNearestEnemyToCell", "Fight", 35, true, Type.INT_OR_NULL, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getNearestAllyToCell", "Fight", 35, true, Type.INT_OR_NULL, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));
		method("getNearestAllyTo", "Fight", 35, true, Type.INT_OR_NULL, new Type[] { Type.INT }).since(5,
			new CallableVersion(Type.INT_OR_NULL, new Type[] { Type.INT_OR_NULL }));

		// Hooks beforeFight() / afterFight()
		// Nom d'un ensemble enregistré, ou équipement construit en code (format de getLoadout).
		method("setLoadout", "Fight", 100, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.ANY }),
			new CallableVersion(Type.BOOL, new Type[] { Type.ANY, Type.BOOL }),
		});
		method("getWinner", "Fight", 5, true, Type.INT, new Type[0]);

		/**
		 * Network / Réseau
		 */
		method("sendTo", "Network", 15, true, Type.BOOL, new Type[] { Type.INT, Type.INT, Type.ANY });
		method("sendAll", "Network", 40, true, Type.VOID, new Type[] { Type.INT, Type.ANY });
		method("getMessages", "Network", true, new CallableVersion[] {
			new CallableVersion(Type.array(Type.ARRAY), new Type[] { Type.INT }),
			new CallableVersion(Type.array(Type.ARRAY), new Type[0]),
		});
		method("getMessageAuthor", "Network", 5, true, Type.INT, new Type[] { Type.ARRAY });
		method("getMessageType", "Network", 5, true, Type.INT, new Type[] { Type.ARRAY });
		method("getMessageParams", "Network", 5, true, Type.ANY, new Type[] { Type.ARRAY });

		/**
		 * Util
		 */
		method("mark", "Util", 164, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.compound(Type.ARRAY_INT, Type.SET_INT, Type.INT), Type.INT, Type.INT }),
			new CallableVersion(Type.BOOL, new Type[] { Type.compound(Type.ARRAY_INT, Type.SET_INT, Type.INT), Type.INT }),
			new CallableVersion(Type.BOOL, new Type[] { Type.compound(Type.ARRAY_INT, Type.SET_INT, Type.INT) }),
		});
		method("markText", "Util", 164, true,  new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.compound(Type.ARRAY_INT, Type.SET_INT, Type.INT), Type.ANY, Type.INT, Type.INT }),
			new CallableVersion(Type.BOOL, new Type[] { Type.compound(Type.ARRAY_INT, Type.SET_INT, Type.INT), Type.ANY, Type.INT }),
			new CallableVersion(Type.BOOL, new Type[] { Type.compound(Type.ARRAY_INT, Type.SET_INT, Type.INT), Type.ANY }),
			new CallableVersion(Type.BOOL, new Type[] { Type.compound(Type.ARRAY_INT, Type.SET_INT, Type.INT) }),
			// new CallableVersion(Type.BOOL, new Type[] { Type.MAP_INT_STRING, Type.INT, Type.INT }),
			// new CallableVersion(Type.BOOL, new Type[] { Type.MAP_INT_STRING, Type.INT }),
			// new CallableVersion(Type.BOOL, new Type[] { Type.MAP_INT_STRING }),
		});
		method("clearMarks", "Util", 15, true, Type.VOID, new Type[0]);
		method("show", "Util", true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.INT, Type.INT }),
			new CallableVersion(Type.BOOL, new Type[] { Type.INT }),
		});
		method("pause", "Util", 30, true, Type.VOID, new Type[0]);
		method("getRegisters", "Util", 25, true, Type.MAP_STRING_STRING, new Type[0]);
		method("getRegister", "Util", 15, true, Type.STRING_OR_NULL, new Type[] { Type.STRING });
		method("setRegister", "Util", 50, true, Type.BOOL, new Type[] { Type.STRING, Type.ANY });
		method("deleteRegister", "Util", 16, true, Type.VOID, new Type[] { Type.STRING });
		method("sendNotification", "Util", 50, true, new CallableVersion[] {
			new CallableVersion(Type.BOOL, new Type[] { Type.ANY, Type.ANY }),
			new CallableVersion(Type.BOOL, new Type[] { Type.ANY }),
		});

		// Loadout : le chemin, littéral, est remplacé à la compilation par le contenu du fichier.
		method("getLoadout", "Loadout", 0, true, Type.ANY, new Type[] { Type.STRING }).setFileArgument();
		method("getInventory", "Loadout", 0, true, Type.ANY, new Type[0]);
		method("getCurrentLoadout", "Loadout", 0, true, Type.ANY, new Type[0]);
	}

	private static LeekFunctions method(String name, String clazz, int operations, boolean isStatic, Type return_type, Type[] arguments) {
		return method(name, clazz, operations, isStatic, new CallableVersion[] { new CallableVersion(return_type, arguments) });
	}

	private static LeekFunctions method(String name, String clazz, boolean isStatic, CallableVersion[] versions) {
		return method(name, clazz, 0, isStatic, versions);
	}

	private static LeekFunctions method(String name, String clazz, int operations, boolean isStatic, CallableVersion[] versions) {
		var function = new LeekFunctions(clazz, name, operations, isStatic, versions);
		if (IMPURE_FUNCTIONS.contains(name)) {
			function.setImpure();
		}
		functions.put(name, function);
		return function;
	}

	public String getNamespace() {
		return "com.leekwars.generator.FightFunctions";
	}

	public static Map<String, LeekFunctions> getFunctions() {
		return functions;
	}
}
