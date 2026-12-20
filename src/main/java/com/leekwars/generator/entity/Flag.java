package com.leekwars.generator.entity;

import com.leekwars.generator.attack.DamageType;
import com.leekwars.generator.attack.EntityState;
import com.leekwars.generator.effect.Effect;
import com.leekwars.generator.items.Item;
import com.leekwars.generator.state.Entity;

/**
 * Drapeau d'une équipe, en Capture du drapeau. Le moteur ne le range dans aucune équipe (pas
 * d'IA, pas de tour) : son équipe, getTeam(), est celle qui le possède, et les IA le voient parmi
 * ses entités comme une tourelle (getAllies(), getEnemies() et cie, cf.
 * State.getTeamEntitiesForAI). Invincible, il ignore tout effet sauf la permutation et l'état Dense
 * (acceptsEffect) ; poussées, attractions et repoussées ne passent pas par un effet, elles le
 * déplacent directement.
 */
public class Flag extends Entity {

	public Flag(int team) {
		// Id négatif propre à chaque drapeau : celui d'un poireau est positif, et deux entités
		// à l'id 0 se marchent dessus dans les tables indexées par id
		setId(-1000 - team);
		setName("flag");
		setLevel(1);
		setTotalLife(1);
		setLife(1);
		setFarmer(-1);
		setTeam(team);
	}

	/** État Invincible affiché, comme l'état Statique d'une tourelle ; il garde son unique point de vie. */
	@Override
	public void applyPermanentStates() {
		addPermanentState(EntityState.INVINCIBLE);
	}

	/** Glissade ou permutation : la capture se décide là où le drapeau s'arrête. */
	@Override
	public void onMoved(Entity by) {
		state.flagMoved(this, by);
	}

	@Override
	public int getType() {
		return Entity.TYPE_FLAG;
	}

	@Override
	public void removeLife(int pv, int erosion, Entity attacker, DamageType type, Effect effect, Item item) {
		// Invincible
	}

	/**
	 * Les seuls effets qu'un drapeau subit d'un autre : la permutation, et l'état Dense
	 * (Neutronium), qui l'empêche d'être échangé. Tout autre effet, dont un autre état, est sans
	 * prise sur lui ; poussées, attractions et repoussées ne passent pas par un effet.
	 */
	@Override
	public boolean acceptsEffect(int effect, double value) {
		return effect == Effect.TYPE_PERMUTATION
			|| (effect == Effect.TYPE_ADD_STATE && (int) value == EntityState.DENSE.ordinal());
	}
}
