package com.leekwars.generator.state;

import java.util.List;
import java.util.Map;
import java.util.Set;

import tools.jackson.databind.JsonNode;

/**
 * Règles d'un équipement construit en code (setLoadout(objet)) : niveau des objets, nombre
 * d'armes, barème du capital. Le serveur les tient (il connaît le niveau des composants) et les
 * fournit au générateur ; sans elles, setLoadout(objet) n'est pas disponible.
 */
public interface LoadoutRules {

	/**
	 * Équipement normalisé (LoadoutClass.readLoadouts : name, weapons, forgotten_weapons, chips,
	 * components [{slot, item, stats}], stats {carac: capital}) résolu au niveau d'un poireau :
	 * objets trop hauts retirés, stats finales, capital, dépassement. null s'il est inutilisable.
	 */
	FightLoadout resolve(JsonNode loadout, int level);

	/** Capital total d'un poireau à ce niveau. */
	int totalCapital(int level);

	/**
	 * Exemplaires possédés par chacun de ces éleveurs, par modèle d'arme, de puce et de composant,
	 * portés ou libres. Demandés une fois, au premier setLoadout ou getInventory du combat (cf
	 * State#availableCopies) ; un éleveur absent du résultat a un inventaire inconnu.
	 */
	default Map<Integer, Map<Integer, Integer>> farmerItems(Set<Integer> farmers) {
		return Map.of();
	}

	/**
	 * Pièces AMÉLIORÉES de ces éleveurs, toutes : libres, ou portées par un de leurs poireaux
	 * (ComponentInstance#getLeek). Demandées avec farmerItems, celles des poireaux absents du
	 * combat complètent le pot de setLoadout et nourrissent les altérations de getInventory.
	 */
	default Map<Integer, List<ComponentInstance>> freeComponents(Set<Integer> farmers) {
		return Map.of();
	}

	/**
	 * Capital à investir dans cette caractéristique (nom de setLoadout : "strength"…) pour en
	 * tirer ce bonus, l'inverse de la résolution d'un ensemble ; -1 si le barème est inconnu.
	 * Sert à getCurrentLoadout, dont les stats sont du capital comme celles de setLoadout.
	 */
	default int capitalFor(String stat, int bonus) {
		return -1;
	}
}
