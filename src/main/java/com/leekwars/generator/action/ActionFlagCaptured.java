package com.leekwars.generator.action;

import tools.jackson.databind.node.ArrayNode;
import com.leekwars.generator.util.Json;
import com.leekwars.generator.state.Entity;

/**
 * Capture du drapeau : `flag` s'est arrêté dans la zone de l'équipe `team` (numérotée comme le
 * champ team des entités du rapport, à partir de 1), envoyé par `capturer` (-1 si inconnu).
 */
public class ActionFlagCaptured implements Action {

	private final int flag;
	private final int team;
	private final int capturer;

	public ActionFlagCaptured(Entity flag, int team, Entity capturer) {
		this.flag = flag.getFId();
		this.team = team + 1;
		this.capturer = capturer != null ? capturer.getFId() : -1;
	}

	@Override
	public ArrayNode getJSON() {
		ArrayNode retour = Json.createArray();
		retour.add(Action.FLAG_CAPTURED);
		retour.add(flag);
		retour.add(team);
		retour.add(capturer);
		return retour;
	}
}
