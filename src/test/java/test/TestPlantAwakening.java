package test;

import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.leekwars.generator.action.Action;
import com.leekwars.generator.attack.DamageType;
import com.leekwars.generator.chips.Chip;
import com.leekwars.generator.chips.Chips;
import com.leekwars.generator.leek.Leek;
import com.leekwars.generator.maps.Cell;
import com.leekwars.generator.maps.Pathfinding;
import com.leekwars.generator.state.Entity;
import com.leekwars.generator.state.State;

import leekscript.compiler.LeekScript;
import leekscript.compiler.Options;

/**
 * Éveil des plantes (release/300/eveil_plantes_puces.md).
 *
 * Le Maïs et le Piment ne jouent pas de tour : ils se réveillent quand une entité entre
 * dans leur losange de rayon 3 — y entrer suffit, s'y arrêter n'est pas nécessaire. Ces
 * tests portent sur la mécanique elle-même — qui réveille, quand, combien de fois — et sur
 * ce que le réveil rend à la plante (PT pleins, cooldowns d'un cran). L'IA n'est pas lancée : le callback d'exécution est remplacé par
 * un enregistreur, ce qui laisse voir les réveils un par un.
 */
public class TestPlantAwakening extends FightTestBase {

	private static final int CORN = 9;
	private static final int CHILLI_PEPPER = 10;
	private static final int PROTOTAXITE = 13;
	private static final int PUNY_BULB = 1;

	private static final int PIQUANT = 444;
	private static final int CAPSAICIN = 445;
	private static final int SUGAR = 446;
	private static final int POPCORN = 447;

	private Leek leek1, leek2;

	/** Réveils observés, dans l'ordre : « idPlante:idDéclencheur ». */
	private final List<String> awakenings = new ArrayList<>();

	/**
	 * Case du déclencheur au moment où la plante joue. C'est de là qu'elle le vise : un
	 * passant réveille la plante sur sa case d'entrée, pas depuis son point d'arrivée.
	 */
	private final List<Cell> triggerCells = new ArrayList<>();

	@Override
	protected void createLeeks() {
		leek1 = defaultLeek(1, "A");
		leek2 = defaultLeek(2, "B");
		fight.getState().addEntity(0, leek1);
		fight.getState().addEntity(1, leek2);
	}

	private State start() throws Exception {
		initFightOnly();
		State state = fight.getState();
		state.setPlantAwakening((plant, trigger) -> {
			awakenings.add(plant.getFId() + ":" + trigger.getFId());
			triggerCells.add(trigger.getCell());
		});
		return state;
	}

	/** Première case libre à exactement `distance` cases de `from`. */
	private Cell freeCellAt(State state, Cell from, int distance) {
		for (Cell cell : state.getMap().getCells()) {
			if (cell != from && cell.available(state.getMap())
				&& Pathfinding.getCaseDistance(from, cell) == distance) {
				return cell;
			}
		}
		throw new IllegalStateException("aucune case libre à " + distance + " de " + from.getId());
	}

	private Cell freeCell(State state) {
		for (Cell cell : state.getMap().getCells()) {
			if (cell.available(state.getMap())) return cell;
		}
		throw new IllegalStateException("aucune case libre");
	}

	/** Plante posée sur une case libre, loin des poireaux. */
	private Entity plant(State state, int template) {
		return plant(state, template, freeCell(state));
	}

	private Entity plant(State state, int template, Cell cell) {
		Entity plant = state.createSummon(leek1, template, cell, 100, false);
		Assert.assertNotNull(plant);
		return plant;
	}

	/**
	 * Nombre de déplacements déjà écrits dans le rapport pour cette entité. Un chemin coupé
	 * par un réveil en vaut deux : c'est ce que le client rejouera.
	 */
	private int countMoves(State state, Entity entity) {
		int moves = 0;
		for (var action : state.getActions().toJSON().get("actions")) {
			if (action.get(0).asInt() == Action.MOVE_TO && action.get(1).asInt() == entity.getFId()) {
				moves++;
			}
		}
		return moves;
	}

	/**
	 * Une ligne droite de 9 cases libres, avec une plante posée à 3 cases de son milieu :
	 * la ligne entre dans la zone en son milieu seulement, ses deux bouts sont à 7 cases.
	 * C'est le décor d'une poussée qui traverse la zone de part en part.
	 */
	private List<Cell> straightLineAcross(State state, int template, Entity[] plantOut) {
		for (Cell middle : state.getMap().getCells()) {
			Cell plantCell = state.getMap().getCell(middle.getX(), middle.getY() + 3);
			if (plantCell == null || !plantCell.available(state.getMap())) continue;
			List<Cell> line = new ArrayList<>();
			for (int k = -4; k <= 4; ++k) {
				Cell cell = state.getMap().getCell(middle.getX() + k, middle.getY());
				if (cell == null || !cell.available(state.getMap())) { line = null; break; }
				line.add(cell);
			}
			if (line == null) continue;
			plantOut[0] = plant(state, template, plantCell);
			return line;
		}
		throw new IllegalStateException("aucune ligne droite libre de 9 cases sur cette carte");
	}

	/** Pose une entité sur une case sans passer par les déclencheurs (mise en place). */
	private void put(State state, Entity entity, Cell cell) {
		state.getMap().setEntity(entity, cell);
	}

	private boolean hasChip(Entity entity, int chipId) {
		return entity.getChips().stream().anyMatch(c -> c.getId() == chipId);
	}

	// ----------------- Qui réveille, et quand -----------------

	@Test
	public void arriverDansLaZoneReveilleLaPlante() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell outside = freeCellAt(state, plant.getCell(), 5);
		Cell inside = freeCellAt(state, plant.getCell(), 3);

		put(state, leek2, outside);
		state.moveEntity(leek2, inside);

		Assert.assertEquals(List.of(plant.getFId() + ":" + leek2.getFId()), awakenings);
	}

	@Test
	public void arriverJusteHorsDeLaZoneNeReveillePas() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek2, freeCellAt(state, plant.getCell(), 6));
		state.moveEntity(leek2, freeCellAt(state, plant.getCell(), 4));

		Assert.assertEquals(List.of(), awakenings);
	}

	@Test
	public void traverserLaZoneReveilleLaPlante() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell outside = freeCellAt(state, plant.getCell(), 5);
		Cell inside = freeCellAt(state, plant.getCell(), 3);
		Cell away = freeCellAt(state, plant.getCell(), 6);
		put(state, leek2, outside);

		// Marcher dans la zone suffit : le chemin y entre puis en ressort, la plante se
		// réveille quand même.
		state.moveEntity(leek2, List.of(inside, away));

		Assert.assertEquals(List.of(plant.getFId() + ":" + leek2.getFId()), awakenings);
		Assert.assertEquals(away, leek2.getCell());
	}

	@Test
	public void laPlanteJoueDepuisLaCaseDEntreeEtNonDArrivee() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell inside = freeCellAt(state, plant.getCell(), 3);
		Cell away = freeCellAt(state, plant.getCell(), 6);
		put(state, leek2, freeCellAt(state, plant.getCell(), 5));

		state.moveEntity(leek2, List.of(inside, away));

		// Tout l'intérêt du découpage : le passant est encore à portée des puces de la
		// plante (1 à 3) quand elle riposte. Depuis sa case d'arrivée, à 6, elle tirerait
		// dans le vide.
		Assert.assertEquals(List.of(inside), triggerCells);
	}

	@Test
	public void leCheminEstCoupeSurLaCaseDEntree() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell inside = freeCellAt(state, plant.getCell(), 3);
		Cell away = freeCellAt(state, plant.getCell(), 6);
		put(state, leek2, freeCellAt(state, plant.getCell(), 5));

		int before = countMoves(state, leek2);
		Assert.assertEquals(2, state.moveEntity(leek2, List.of(inside, away)));

		// Deux ActionMove dans le rapport : jusqu'à la zone, puis le reste du chemin.
		Assert.assertEquals(2, countMoves(state, leek2) - before);
	}

	@Test
	public void unCheminQuiNentrePasDansLaZoneResteDUnSeulTenant() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell step = freeCellAt(state, plant.getCell(), 5);
		Cell end = freeCellAt(state, plant.getCell(), 4);
		put(state, leek2, freeCellAt(state, plant.getCell(), 6));

		int before = countMoves(state, leek2);
		state.moveEntity(leek2, List.of(step, end));

		Assert.assertEquals(List.of(), awakenings);
		Assert.assertEquals(1, countMoves(state, leek2) - before);
	}

	@Test
	public void laPlanteQuiTueLePassantArreteSonDeplacement() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		state.setPlantAwakening((p, trigger) -> {
			awakenings.add(p.getFId() + ":" + trigger.getFId());
			trigger.removeLife(trigger.getLife(), 0, p, DamageType.DIRECT, null, null);
		});
		Cell inside = freeCellAt(state, plant.getCell(), 3);
		Cell away = freeCellAt(state, plant.getCell(), 6);
		put(state, leek2, freeCellAt(state, plant.getCell(), 5));

		int before = countMoves(state, leek2);

		// Guet-apens : le passant ne finit pas son chemin.
		Assert.assertEquals(1, state.moveEntity(leek2, List.of(inside, away)));
		Assert.assertTrue(leek2.isDead());
		Assert.assertEquals(1, countMoves(state, leek2) - before);
	}

	@Test
	public void uneEntiteDejaDansLaZoneQuiSyPromeneNeReveillePas() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek2, freeCellAt(state, plant.getCell(), 3));

		// Elle n'entre pas : elle y était déjà au début de son tour.
		state.moveEntity(leek2, List.of(freeCellAt(state, plant.getCell(), 2), freeCellAt(state, plant.getCell(), 1)));

		Assert.assertEquals(List.of(), awakenings);
	}

	@Test
	public void resterDansLaZoneNeReveillePasUneSecondeFois() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek2, freeCellAt(state, plant.getCell(), 5));

		state.moveEntity(leek2, freeCellAt(state, plant.getCell(), 3));
		state.moveEntity(leek2, freeCellAt(state, plant.getCell(), 2));

		Assert.assertEquals(1, awakenings.size());
	}

	@Test
	public void sortirEtRentrerDansLeMemeTourNeVautQuUnReveil() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell outside = freeCellAt(state, plant.getCell(), 5);
		Cell inside = freeCellAt(state, plant.getCell(), 3);
		put(state, leek2, outside);

		state.moveEntity(leek2, inside);
		state.moveEntity(leek2, outside);
		state.moveEntity(leek2, inside);

		Assert.assertEquals(1, awakenings.size());
	}

	@Test
	public void auTourSuivantLEntiteReveilleDeNouveau() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell outside = freeCellAt(state, plant.getCell(), 5);
		Cell inside = freeCellAt(state, plant.getCell(), 3);
		put(state, leek2, outside);

		state.moveEntity(leek2, inside);
		state.moveEntity(leek2, outside);
		// Son tour recommence : le compteur est celui de l'entité, pas celui du combat.
		state.clearPlantTriggers(leek2);
		state.moveEntity(leek2, inside);

		Assert.assertEquals(2, awakenings.size());
	}

	@Test
	public void chaqueEntiteApporteSonPropreReveil() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell inside1 = freeCellAt(state, plant.getCell(), 3);
		Cell inside2 = freeCellAt(state, plant.getCell(), 2);
		put(state, leek1, freeCellAt(state, plant.getCell(), 5));
		put(state, leek2, freeCellAt(state, plant.getCell(), 6));

		state.moveEntity(leek1, inside1);
		state.moveEntity(leek2, inside2);

		Assert.assertEquals(2, awakenings.size());
	}

	/**
	 * getPlantTriggers() : les entités qui ont déjà réveillé la plante depuis le début de LEUR
	 * dernier tour, par id croissant — celles qui n'en provoqueront pas d'autre en entrant.
	 */
	@Test
	public void getPlantTriggersListeCeuxQuiNeLaReveillerontPas() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek1, freeCellAt(state, plant.getCell(), 5));
		put(state, leek2, freeCellAt(state, plant.getCell(), 6));
		String code = "return [getPlantTriggers(" + plant.getFId() + "), getPlantTriggers(" + leek2.getFId() + "), getPlantTriggers(), getPlantTriggers(12345)];";
		Assert.assertEquals("[[], [], [], null]", GeneratorCompilation.runSnippet(leek1, fight, code, new Options(true)));

		state.moveEntity(leek2, freeCellAt(state, plant.getCell(), 2));
		state.moveEntity(leek1, freeCellAt(state, plant.getCell(), 3));
		String both = "[" + Math.min(leek1.getFId(), leek2.getFId()) + ", " + Math.max(leek1.getFId(), leek2.getFId()) + "]";
		assertInAllVersions("[" + both + ", [], [], null]", code);
		Assert.assertEquals(both, GeneratorCompilation.runSnippet(plant, fight, "return getPlantTriggers();", new Options(true)));

		// Le tour de leek2 commence : elle pourra de nouveau réveiller la plante.
		state.clearPlantTriggers(leek2);
		Assert.assertEquals("[[" + leek1.getFId() + "], [], [], null]", GeneratorCompilation.runSnippet(leek1, fight, code, new Options(true)));
	}

	/**
	 * getPlantTriggers(plante, true) : aussi celles qui sont mortes depuis. Le moteur s'en souvient,
	 * et une fois ressuscitée avant son tour, elle ne réveille pas la plante en y entrant.
	 */
	@Test
	public void getPlantTriggersAvecLesMorts() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek2, freeCellAt(state, plant.getCell(), 5));
		state.moveEntity(leek2, freeCellAt(state, plant.getCell(), 2));
		String p = String.valueOf(plant.getFId());
		String code = "return [getPlantTriggers(" + p + "), getPlantTriggers(" + p + ", false), getPlantTriggers(" + p + ", true), getPlantTriggers(12345, true)];";
		String alive = "[" + leek2.getFId() + "]";
		assertInAllVersions("[" + alive + ", " + alive + ", " + alive + ", null]", code);

		leek2.removeLife(leek2.getLife(), 0, plant, DamageType.DIRECT, null, null);
		Assert.assertTrue(leek2.isDead());
		assertInAllVersions("[[], [], " + alive + ", null]", code);

		Cell back = freeCellAt(state, plant.getCell(), 3);
		state.resurrect(leek1, leek2, back, false, false);
		assertInAllVersions("[" + alive + ", " + alive + ", " + alive + ", null]", code);
		Assert.assertEquals(List.of(plant.getFId() + ":" + leek2.getFId()), awakenings);
	}

	private void assertInAllVersions(String expected, String code) throws Exception {
		for (int version = 1; version <= LeekScript.LATEST_VERSION; version++) {
			Assert.assertEquals("version " + version, expected,
				GeneratorCompilation.runSnippet(leek1, fight, code, new Options(version, false, false, true, null, true)));
		}
		Assert.assertEquals("strict", expected, GeneratorCompilation.runSnippet(leek1, fight, code, new Options(true)));
	}

	@Test
	public void laPousseeReveille() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek2, freeCellAt(state, plant.getCell(), 5));

		state.slideEntity(leek2, freeCellAt(state, plant.getCell(), 3), leek1);

		Assert.assertEquals(1, awakenings.size());
	}

	@Test
	public void laPousseeATraversLaZoneReveille() throws Exception {
		State state = start();
		Entity[] plantOut = new Entity[1];
		List<Cell> line = straightLineAcross(state, CHILLI_PEPPER, plantOut);
		Entity plant = plantOut[0];
		Cell from = line.get(0);
		Cell to = line.get(line.size() - 1);
		put(state, leek2, from);

		// Les deux bouts de la glissade sont à 7 cases de la plante : seule la case du
		// milieu, franchie au passage, est dans la zone.
		Assert.assertTrue(Pathfinding.getCaseDistance(from, plant.getCell()) > 3);
		Assert.assertTrue(Pathfinding.getCaseDistance(to, plant.getCell()) > 3);

		state.slideEntity(leek2, to, leek1);

		Assert.assertEquals(List.of(plant.getFId() + ":" + leek2.getFId()), awakenings);
		// La glissade, elle, n'est pas découpée : la plante répond l'entité posée.
		Assert.assertEquals(to, leek2.getCell());
	}

	@Test
	public void laTeleportationNeReveilleQueSurLaCaseDArrivee() throws Exception {
		State state = start();
		Entity[] plantOut = new Entity[1];
		List<Cell> line = straightLineAcross(state, CHILLI_PEPPER, plantOut);
		put(state, leek2, line.get(0));

		// Une téléportation ne traverse rien : elle saute par-dessus la zone.
		state.teleportEntity(leek2, line.get(line.size() - 1), leek1, 0);

		Assert.assertEquals(List.of(), awakenings);
	}

	@Test
	public void laTeleportationReveille() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek2, freeCellAt(state, plant.getCell(), 5));

		state.teleportEntity(leek2, freeCellAt(state, plant.getCell(), 3), leek1, 0);

		Assert.assertEquals(1, awakenings.size());
	}

	@Test
	public void linversionReveille() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek1, freeCellAt(state, plant.getCell(), 3));
		put(state, leek2, freeCellAt(state, plant.getCell(), 6));

		// leek2 prend la place de leek1, à l'intérieur de la zone : il entre.
		state.invertEntities(leek2, leek1);

		Assert.assertEquals(1, awakenings.size());
		Assert.assertEquals(plant.getFId() + ":" + leek2.getFId(), awakenings.get(0));
	}

	@Test
	public void uneInvocationQuiSortDeTerreDansLaZoneReveille() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Cell inside = freeCellAt(state, plant.getCell(), 2);

		Entity bulb = state.createSummon(leek2, PUNY_BULB, inside, 100, false);
		state.checkPlantTriggers(bulb, null, bulb.getCell());

		Assert.assertEquals(List.of(plant.getFId() + ":" + bulb.getFId()), awakenings);
	}

	@Test
	public void unePlanteEstReveilleeParCeQuiLEntourALaPlantation() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		put(state, leek2, freeCellAt(state, plant.getCell(), 2));
		put(state, leek1, freeCellAt(state, plant.getCell(), 8));

		state.checkPlantPlanted(plant);

		// Seul leek2 est dans la zone ; leek1 est trop loin.
		Assert.assertEquals(List.of(plant.getFId() + ":" + leek2.getFId()), awakenings);
	}

	@Test
	public void lePrototaxiteNeSeReveilleJamais() throws Exception {
		State state = start();
		Entity proto = plant(state, PROTOTAXITE);
		put(state, leek2, freeCellAt(state, proto.getCell(), 5));

		state.moveEntity(leek2, freeCellAt(state, proto.getCell(), 1));
		state.checkPlantPlanted(proto);

		Assert.assertFalse(proto.hasAwakening());
		Assert.assertEquals(List.of(), awakenings);
	}

	@Test
	public void unBulbeOrdinaireNestPasUnePlanteAZone() throws Exception {
		State state = start();
		Entity bulb = state.createSummon(leek1, PUNY_BULB, freeCell(state), 100, false);
		put(state, leek2, freeCellAt(state, bulb.getCell(), 5));

		state.moveEntity(leek2, freeCellAt(state, bulb.getCell(), 1));

		Assert.assertFalse(bulb.hasAwakening());
		Assert.assertEquals(List.of(), awakenings);
	}

	// ----------------- Ce que le réveil rend à la plante -----------------

	@Test
	public void leReveilRendLesPtEtBaisseLesCooldowns() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Chip capsaicin = Chips.getChip(CAPSAICIN);

		plant.useTP(plant.getTP());
		plant.addCooldown(capsaicin, 3);
		Assert.assertEquals(0, plant.getTP());

		Cell outside = freeCellAt(state, plant.getCell(), 5);
		put(state, leek2, outside);
		state.moveEntity(leek2, freeCellAt(state, plant.getCell(), 3));

		Assert.assertEquals(plant.getTotalTP(), plant.getTP());
		Assert.assertEquals(2, plant.getCooldown(capsaicin.getId()));
	}

	@Test
	public void laGrossePuceRevientUnReveilSurTrois() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Chip capsaicin = Chips.getChip(CAPSAICIN);
		Cell outside = freeCellAt(state, plant.getCell(), 5);
		Cell inside = freeCellAt(state, plant.getCell(), 3);
		put(state, leek2, outside);

		// Réveil 1 : la puce est libre, on la lance (cooldown 3 posé à la main, comme le
		// ferait useChip).
		state.moveEntity(leek2, inside);
		Assert.assertFalse(plant.hasCooldown(capsaicin.getId()));
		plant.addCooldown(capsaicin, capsaicin.getCooldown());

		// Réveils 2 et 3 : encore en recharge.
		for (int reveil = 2; reveil <= 3; reveil++) {
			state.moveEntity(leek2, outside);
			state.clearPlantTriggers(leek2);
			state.moveEntity(leek2, inside);
			Assert.assertTrue("réveil " + reveil, plant.hasCooldown(capsaicin.getId()));
		}

		// Réveil 4 : de nouveau disponible.
		state.moveEntity(leek2, outside);
		state.clearPlantTriggers(leek2);
		state.moveEntity(leek2, inside);
		Assert.assertFalse(plant.hasCooldown(capsaicin.getId()));
	}

	@Test
	public void lesCooldownsDUnePlanteNeBaissentPasAuTour() throws Exception {
		State state = start();
		Entity plant = plant(state, CHILLI_PEPPER);
		Chip capsaicin = Chips.getChip(CAPSAICIN);
		plant.addCooldown(capsaicin, 3);

		// Le tour de la plante ne lui rend rien : son temps se compte en réveils.
		plant.startTurn();

		Assert.assertEquals(3, plant.getCooldown(capsaicin.getId()));
	}

	@Test
	public void lesCooldownsDUnBulbeBaissentToujoursAuTour() throws Exception {
		State state = start();
		Entity bulb = state.createSummon(leek1, PUNY_BULB, freeCell(state), 100, false);
		Chip bandage = Chips.getChip(3);
		bulb.addCooldown(bandage, 3);

		bulb.startTurn();

		Assert.assertEquals(2, bulb.getCooldown(bandage.getId()));
	}

	// ----------------- Les 4 puces -----------------

	@Test
	public void lesQuatrePucesSontChargeesEtDediees() {
		Chip piquant = Chips.getChip(PIQUANT);
		Chip capsaicin = Chips.getChip(CAPSAICIN);
		Chip sugar = Chips.getChip(SUGAR);
		Chip popcorn = Chips.getChip(POPCORN);

		for (Chip chip : new Chip[] { piquant, capsaicin, sugar, popcorn }) {
			Assert.assertNotNull(chip);
			// Une tourelle voit sa zone : pas de ligne de vue à respecter.
			Assert.assertFalse(chip.getName(), chip.getAttack().needLos());
		}

		// Les petites : 3 PT, portée 1 à 3 (la zone), pas de cooldown.
		for (Chip chip : new Chip[] { piquant, sugar }) {
			Assert.assertEquals(chip.getName(), 3, chip.getCost());
			Assert.assertEquals(chip.getName(), 1, chip.getAttack().getMinRange());
			Assert.assertEquals(chip.getName(), 3, chip.getAttack().getMaxRange());
			Assert.assertEquals(chip.getName(), 0, chip.getCooldown());
		}

		// Les grosses : 6 PT, lancées sur soi, zone CIRCLE3, cooldown 3.
		for (Chip chip : new Chip[] { capsaicin, popcorn }) {
			Assert.assertEquals(chip.getName(), 6, chip.getCost());
			Assert.assertEquals(chip.getName(), 0, chip.getAttack().getMaxRange());
			Assert.assertEquals(chip.getName(), 5, chip.getAttack().getArea());
			Assert.assertEquals(chip.getName(), 3, chip.getCooldown());
			// Multipliées par le nombre de cibles, comme le Plasma.
			Assert.assertEquals(chip.getName(), 2, chip.getAttack().getEffects().get(0).getModifiers());
		}
	}

	@Test
	public void lesPlantesPortentLeursPucesEtLeurZone() throws Exception {
		State state = start();
		Entity corn = plant(state, CORN);
		Entity chilli = plant(state, CHILLI_PEPPER);

		Assert.assertTrue(corn.hasAwakening());
		Assert.assertTrue(chilli.hasAwakening());
		Assert.assertEquals(3, corn.getAwakeningZone());
		Assert.assertEquals(3, chilli.getAwakeningZone());

		Assert.assertTrue(hasChip(corn, SUGAR));
		Assert.assertTrue(hasChip(corn, POPCORN));
		Assert.assertTrue(hasChip(chilli, PIQUANT));
		Assert.assertTrue(hasChip(chilli, CAPSAICIN));
		// Les puces de bulbe ordinaire ont laissé la place.
		Assert.assertFalse(hasChip(corn, 3));
		Assert.assertFalse(hasChip(chilli, 5));
	}

	@Test
	public void laCapsaicineNeBruleQueLesEnnemisEtLePopcornNeSoigneQueLesAllies() {
		// Les cibles croisent le CAMP et la NATURE. Sans bit de nature (8 + 16) le moteur
		// rejette tout ; avec le camp en trop, la plante retourne sa puce contre son camp.
		final int ENEMIES = 1, ALLIES = 2, CASTER = 4, NON_SUMMONS = 8, SUMMONS = 16;

		for (var effect : Chips.getChip(CAPSAICIN).getAttack().getEffects()) {
			int targets = effect.getTargets();
			Assert.assertTrue("Capsaïcine touche les ennemis", (targets & ENEMIES) != 0);
			Assert.assertEquals("Capsaïcine épargne les alliés", 0, targets & ALLIES);
			Assert.assertEquals("le Piment ne se brûle pas", 0, targets & CASTER);
			Assert.assertEquals("les deux natures", NON_SUMMONS | SUMMONS, targets & (NON_SUMMONS | SUMMONS));
		}

		for (var effect : Chips.getChip(POPCORN).getAttack().getEffects()) {
			int targets = effect.getTargets();
			Assert.assertTrue("Pop-corn soigne les alliés", (targets & ALLIES) != 0);
			Assert.assertEquals("Pop-corn ne soigne pas l'ennemi", 0, targets & ENEMIES);
			Assert.assertEquals("le Maïs ne se soigne pas", 0, targets & CASTER);
			Assert.assertEquals("les deux natures", NON_SUMMONS | SUMMONS, targets & (NON_SUMMONS | SUMMONS));
		}
	}

	@Test
	public void lePimentAUneMagiePourSaSequelle() throws Exception {
		State state = start();
		Entity chilli = plant(state, CHILLI_PEPPER);
		// La séquelle de Capsaïcine est un poison : sans magie elle ne vaudrait rien.
		Assert.assertTrue(chilli.getMagic() > 0);
	}
}
