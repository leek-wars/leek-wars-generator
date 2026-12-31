# API de combat ORIENTÉE OBJET pour les IA polyglot Python (style stdlib objet LeekScript v5).
# SEULE API exposée au joueur : les fonctions et constantes plates du bridge (cf
# PolyglotAPIBridge.pythonMembers) arrivent en arguments et restent dans la closure de _lw_build -> aucune
# fonction/constante plate n'est visible. Les noms publics (Fight, Entity, Weapon...) sont posés
# sur BUILTINS : visibles depuis le fichier principal ET les modules importés du joueur.
# Propriétés = lecture d'état, méthodes = actions/calculs.

def _lw_build(members, constants):
    import builtins as B

    # Porte-fonctions LOCAL : F.getLife est un attribut Python (rapide), là où un membre d'un objet hôte
    # serait un aller-retour à CHAQUE appel.
    class _FBox: pass
    F = _FBox()
    for _n, _v in members:
        setattr(F, _n, _v)

    def _cid(x):
        if isinstance(x, Cell):
            return x.id
        if isinstance(x, Entity):
            return F.getCell(x.id)
        return x

    def _eid(x): return x.id if isinstance(x, Entity) else x
    def _wid(x): return x.id if isinstance(x, Weapon) else x
    def _cpid(x): return x.id if isinstance(x, Chip) else x
    # Fabrique l'instance TYPEE d'une entite selon son type (getType). Classes definies plus bas mais
    # _ent n'est appelee qu'au runtime (closure) -> OK.
    # Pools de singletons par id. Historiquement sur Weapon/Chip seulement ; etendus a Cell et Entity,
    # pour que les valeurs de l'API (me.weapon, me.cell, getEnemies()...) et les constantes objet
    # (Weapon.pistol) soient LE MEME objet -> comparables par identite (me.weapon is Weapon.pistol,
    # path[0] is me.cell). Sinon deux Weapon(id) differeraient.
    # Sur Entity le pool economise en plus un getType() (15 operations) par emballage : le type d'une
    # entite ne change jamais du combat, la ou getEnemies() en payait un PAR ennemi et PAR appel.
    _weapon_pool = {}
    _chip_pool = {}
    _cell_pool = {}
    _entity_pool = {}
    # Id d'item (arme OU puce) -> instance, remplie au boot par l'attache des constantes (qui instancie
    # deja les 37 armes et 110 puces). Permet a Effect.item de rendre l'objet SANS appel hote.
    _items_by_id = {}
    def _ent(i):
        if i is None or i < 0: return None
        e = _entity_pool.get(i)
        if e is not None: return e
        t = F.getType(i)
        if t == F.ENTITY_LEEK: e = Leek(i)
        elif t == F.ENTITY_BULB: e = Bulb(i)
        elif t == F.ENTITY_TURRET: e = Turret(i)
        elif t == F.ENTITY_CHEST: e = Chest(i)
        elif t == F.ENTITY_MOB: e = Mob(i)
        elif t == F.ENTITY_PLANT: e = Plant(i)
        else: e = Entity(i)
        _entity_pool[i] = e
        return e
    def _ents(ids): return [e for e in (_ent(i) for i in (ids or [])) if e is not None]
    # Cellule poolee SANS garde de validite : conserve le comportement historique de Cell(i), qui
    # rendait un objet meme pour un id negatif (cf _cells et Entity.cell). _cell ajoute la garde.
    def _pooled_cell(i):
        c = _cell_pool.get(i)
        if c is None: c = Cell(i); _cell_pool[i] = c
        return c
    def _cells(ids): return [_pooled_cell(i) for i in (ids or [])]
    def _weap(i):
        if i is None or i <= 0: return None
        w = _weapon_pool.get(i)
        if w is None: w = Weapon(i); _weapon_pool[i] = w
        return w
    def _chp(i):
        if i is None or i <= 0: return None
        c = _chip_pool.get(i)
        if c is None: c = Chip(i); _chip_pool[i] = c
        return c
    def _weaps(ids): return [_weap(i) for i in (ids or [])]
    def _chps(ids): return [_chp(i) for i in (ids or [])]
    def _cidlist(x): return [_cid(i) for i in x] if isinstance(x, list) else _cid(x)
    def _cell(i): return None if i is None or i < 0 else _pooled_cell(i)
    # Déballe un argument vers son id brut (Entity/Weapon/Chip/Cell -> .id ; liste -> déballée). Sert aux
    # helpers de ciblage pour accepter indifféremment un objet ou son id. Il ne RÉORDONNE rien : les
    # fonctions plates ont leur propre ordre d'arguments, c'est à l'appelant de le respecter (_weaponCall).
    def _unwrap(x):
        if isinstance(x, (Entity, Weapon, Chip, Cell)): return x.id
        if isinstance(x, list): return [_unwrap(i) for i in x]
        return x
    def _unwrapall(args): return [_unwrap(a) for a in args]

    # Les fonctions plates d'arme prennent l'ARME EN PREMIER des qu'elle est precisee
    # (getCellsToUseWeapon(weapon, target) ; l'arme equipee dans la version a un argument), la ou l'API
    # objet met la cible d'abord et l'arme en 2e argument optionnel. Ce helper fait la traduction :
    # reordonnancement, injection de l'arme equipee quand seules des cellules ignorees sont fournies, et
    # tolerance de l'ordre inverse (weapon, target) -- sans ambiguite, Weapon etant une classe.
    # Rend None si l'entite n'a aucune arme : l'appelant rend alors le vide, comme le natif.
    def _weaponCall(onCell, onEntity, target, weapon, ignoredCells):
        if isinstance(target, Weapon): target, weapon = weapon, target
        f = onCell if isinstance(target, Cell) else onEntity
        t = _unwrap(target)
        if weapon is None and ignoredCells is None: return f(t)
        w = F.getWeapon() if weapon is None else _wid(weapon)
        if w is None: return None
        return f(w, t) if ignoredCells is None else f(w, t, _cidlist(ignoredCells))

    # Pendant de _weaponCall pour une puce : elle passe en premier, et l'ordre inverse (target, chip)
    # est tolere de meme.
    def _chipCall(onCell, onEntity, chip, target, ignoredCells):
        if isinstance(target, Chip): chip, target = target, chip
        f = onCell if isinstance(target, Cell) else onEntity
        return f(_cpid(chip), _unwrap(target)) if ignoredCells is None else f(_cpid(chip), _unwrap(target), _cidlist(ignoredCells))

    # (topic 12040) Les six helpers de ciblage n'AGISSENT pas, ils interrogent la carte. La seule
    # trace de l'entite courante y est un defaut : l'arme equipee quand aucune n'est precisee, et sa
    # case, que le moteur ignore d'office. Les ranger sur `me` seul laissait croire qu'ils ne
    # parlaient que de soi, alors que weaponCells(cell, enemy.weapon) repond « d'ou l'ENNEMI peut
    # frapper cette case ». Ils vivent donc sur Fight ; `me` les garde en alias (LES MEMES fonctions,
    # pas une copie a maintenir), donc aucune IA existante ne casse.
    # Cellule (ou toutes les cellules) d'ou utiliser l'arme/puce sur `target` -- une entite OU une
    # case (routage automatique). Retour Cell / list[Cell]. Args deballes (objets ou ids).
    def _weaponCell(target, weapon=None, ignoredCells=None):
        return _cell(_weaponCall(F.getCellToUseWeaponOnCell, F.getCellToUseWeapon, target, weapon, ignoredCells))
    def _weaponCells(target, weapon=None, ignoredCells=None):
        return _cells(_weaponCall(F.getCellsToUseWeaponOnCell, F.getCellsToUseWeapon, target, weapon, ignoredCells))
    def _chipCell(chip, target, ignoredCells=None):
        return _cell(_chipCall(F.getCellToUseChipOnCell, F.getCellToUseChip, chip, target, ignoredCells))
    def _chipCells(chip, target, ignoredCells=None):
        return _cells(_chipCall(F.getCellsToUseChipOnCell, F.getCellsToUseChip, chip, target, ignoredCells))
    # Entites touchees par une arme/puce lancee sur une cellule. Retour list[Entity]. La cible est une
    # CASE : une entite y est convertie en la sienne (_cid), pas en son id.
    def _weaponTargets(cell, weapon=None):
        if isinstance(cell, Weapon): cell, weapon = weapon, cell
        return _ents(F.getWeaponTargets(_cid(cell)) if weapon is None else F.getWeaponTargets(_wid(weapon), _cid(cell)))
    def _chipTargets(chip, cell):
        if isinstance(cell, Chip): chip, cell = cell, chip
        return _ents(F.getChipTargets(_cpid(chip), _cid(cell)))

    # Tout objet rendu au joueur est en LECTURE SEULE. Equivalent Python de l'Object.freeze du cote JS
    # (objects.js), pour la meme raison : les enveloppes sont POOLEES, donc sans garde un `c.id = 42`
    # du joueur empoisonnerait la cellule partagee pour tout le reste du combat, et chaque getPath()
    # retombant sur cet id rendrait un objet corrompu, sans le moindre message. Et ca aligne le runtime
    # sur ce que les declarations annoncent deja (readonly sur chaque membre du .pyi / du .d.ts).
    # Les __init__ passent par object.__setattr__ pour poser leur id/raw malgre le garde.
    # NB : ici on LEVE, la ou un objet gele en JS ignore silencieusement l'ecriture (sauf IA multi-
    # fichiers, chargee en module ES donc en mode strict, qui leve aussi).
    class _ReadOnly:
        def __setattr__(self, name, value):
            raise AttributeError("les objets de l'API Leek Wars sont en lecture seule")
        def __delattr__(self, name):
            raise AttributeError("les objets de l'API Leek Wars sont en lecture seule")
        # `str(cell)` / `Debug.log(cell)` : `Cell(42)` plutôt que le `<_lw_build.<locals>.Cell object
        # at 0x…>` par défaut (forum #12096). Les enveloppes sur tableau brut (Effect, Feature,
        # Message) montrent leur contenu. Le joueur peut toujours définir __str__ dans ses classes.
        def __repr__(self):
            id = getattr(self, 'id', None)
            if id is not None: return f"{type(self).__name__}({id})"
            raw = getattr(self, 'raw', None)
            return f"{type(self).__name__}({list(raw) if raw is not None else ''})"

    class Cell(_ReadOnly):
        def __init__(self, id): object.__setattr__(self, 'id', id)
        # Cellule d'id `id`, ou None s'il est invalide. L'API ACCEPTE des ids partout, il faut donc
        # pouvoir faire le chemin inverse : typiquement relire un id range dans un registre.
        
        def get(id): return _cell(id)
        @property
        def x(self): return F.getCellX(self.id)
        @property
        def y(self): return F.getCellY(self.id)
        @property
        def empty(self): return F.isEmptyCell(self.id)
        @property
        def obstacle(self): return F.isObstacle(self.id)
        @property
        def entity(self): return _ent(F.getEntityOnCell(self.id))
        # Une entité (poireau, bulbe, tourelle...) occupe-t-elle la case.
        @property
        def hasEntity(self): return F.isEntity(self.id)
        # Contenu de la case (Cell.Type.EMPTY/PLAYER/ENTITY/OBSTACLE).
        @property
        def content(self): return F.getCellContent(self.id)
        def distance(self, target): return F.getCellDistance(self.id, _cid(target))
        def pathLength(self, target, ignoredCells=None):
            return F.getPathLength(self.id, _cid(target)) if ignoredCells is None else F.getPathLength(self.id, _cid(target), _cidlist(ignoredCells))
        # Ligne de vue jusqu'à la cible, en ignorant éventuellement des entités (ignoredEntities).
        def lineOfSight(self, target, ignoredEntities=None):
            return F.lineOfSight(self.id, _cid(target)) if ignoredEntities is None else F.lineOfSight(self.id, _cid(target), _unwrap(ignoredEntities))
        # Chemin (liste de cellules) jusqu'à la cible. Retour list[Cell].
        def path(self, target, ignoredCells=None):
            return _cells(F.getPath(self.id, _cid(target)) if ignoredCells is None else F.getPath(self.id, _cid(target), _cidlist(ignoredCells)))
        # La case est-elle alignée (même ligne ou colonne) avec la cible.
        def onSameLine(self, target): return F.isOnSameLine(self.id, _cid(target))

    # Base commune aux armes et puces. Porte les constantes partagees (Item.LaunchType, Item.Area).
    # Les getters restent dans les sous-classes (fonctions plates distinctes getWeapon*/getChip*).
    class Item(_ReadOnly):
        def __init__(self, id): object.__setattr__(self, 'id', id)
        # L'item (arme OU puce) d'id `id`, ou None. Weapon.get/Chip.get restreignent a leur type.
        
        def get(id): return _items_by_id.get(id)

    class Weapon(Item):
        @property
        def cost(self): return F.getWeaponCost(self.id)
        @property
        def minRange(self): return F.getWeaponMinRange(self.id)
        @property
        def maxRange(self): return F.getWeaponMaxRange(self.id)
        @property
        def name(self): return F.getWeaponName(self.id)
        @property
        def area(self): return F.getWeaponArea(self.id)
        @property
        def launchType(self): return F.getWeaponLaunchType(self.id)
        @property
        def maxUses(self): return F.getWeaponMaxUses(self.id)
        @property
        def inline(self): return F.isInlineWeapon(self.id)
        @property
        def needsLos(self): return F.weaponNeedLos(self.id)
        # Pourcentage d'échec de l'arme.
        @property
        def failure(self): return F.getWeaponFailure(self.id)
        # features : caracteristiques declarees de l'arme (list[Feature] : degats, poison, teleport...),
        # distinct de entity.effects (Effect ACTIFS). Property (lecture d'etat).
        @property
        def features(self): return _feats(F.getWeaponEffects(self.id))
        # Caractéristiques passives de l'arme (bonus quand elle est équipée). list[Feature].
        @property
        def passiveFeatures(self): return _feats(F.getWeaponPassiveEffects(self.id))
        # Portée et forme de tir de frm à to, sans la ligne de vue ni les PT.
        def verifyRange(self, frm, to): return F.verifyWeaponRange(self.id, _cid(frm), _cid(to))
        # Zone d'effet réelle de l'arme sur cell, tirée depuis frm (défaut : position courante). list[Cell].
        def effectiveArea(self, cell, frm=None):
            return _cells(F.getWeaponEffectiveArea(self.id, _cid(cell)) if frm is None else F.getWeaponEffectiveArea(self.id, _cid(cell), _cid(frm)))
        # Toutes les armes du jeu. list[Weapon].
        @staticmethod
        def getAll(): return _weaps(F.getAllWeapons())
        # L'arme d'id `id`, ou None si l'id n'est pas celui d'une arme.
        @staticmethod
        def get(id):
            i = _items_by_id.get(id)
            return i if isinstance(i, Weapon) else None
        # La valeur est-elle un id d'arme valide.
        @staticmethod
        def isWeapon(value): return F.isWeapon(_wid(value))

    class Chip(Item):
        @property
        def cost(self): return F.getChipCost(self.id)
        @property
        def cooldown(self): return F.getChipCooldown(self.id)
        @property
        def currentCooldown(self): return F.getCooldown(self.id)
        @property
        def minRange(self): return F.getChipMinRange(self.id)
        @property
        def maxRange(self): return F.getChipMaxRange(self.id)
        @property
        def minScope(self): return F.getChipMinScope(self.id)
        @property
        def maxScope(self): return F.getChipMaxScope(self.id)
        @property
        def name(self): return F.getChipName(self.id)
        @property
        def area(self): return F.getChipArea(self.id)
        @property
        def launchType(self): return F.getChipLaunchType(self.id)
        @property
        def maxUses(self): return F.getChipMaxUses(self.id)
        @property
        def inline(self): return F.isInlineChip(self.id)
        @property
        def needsLos(self): return F.chipNeedLos(self.id)
        # Pourcentage d'échec de la puce.
        @property
        def failure(self): return F.getChipFailure(self.id)
        # features : caracteristiques declarees de la puce (list[Feature]). cf Weapon.features.
        @property
        def features(self): return _feats(F.getChipEffects(self.id))
        # Pour une puce d'INVOCATION : puces du bulbe invoqué (list[Chip]), ses caractéristiques et stats (dicts).
        @property
        def bulbChips(self): return _chps(F.getBulbChips(self.id))
        @property
        def bulbCharacteristics(self): return F.getBulbCharacteristics(self.id)
        @property
        def bulbStats(self): return F.getBulbStats(self.id)
        # Cooldown restant de la puce pour une AUTRE entité que soi.
        def currentCooldownOf(self, entity): return F.getCooldown(self.id, _eid(entity))
        # Portée et forme de tir de frm à to, sans la ligne de vue ni les PT.
        def verifyRange(self, frm, to): return F.verifyChipRange(self.id, _cid(frm), _cid(to))
        # Zone d'effet réelle de la puce sur cell, lancée depuis frm (défaut : position courante). list[Cell].
        def effectiveArea(self, cell, frm=None):
            return _cells(F.getChipEffectiveArea(self.id, _cid(cell)) if frm is None else F.getChipEffectiveArea(self.id, _cid(cell), _cid(frm)))
        # Toutes les puces du jeu. list[Chip].
        @staticmethod
        def getAll(): return _chps(F.getAllChips())
        # La puce d'id `id`, ou None si l'id n'est pas celui d'une puce.
        @staticmethod
        def get(id):
            i = _items_by_id.get(id)
            return i if isinstance(i, Chip) else None
        # La valeur est-elle un id de puce valide.
        @staticmethod
        def isChip(value): return F.isChip(_cpid(value))

    # Effet ACTIF/lancé : [type, value, caster, turns, critical, item, target, modifiers]
    class Effect(_ReadOnly):
        def __init__(self, raw): object.__setattr__(self, 'raw', raw)
        @property
        def type(self): return self.raw[0]
        @property
        def value(self): return self.raw[1]
        @property
        def caster(self): return _ent(self.raw[2])
        @property
        def turns(self): return self.raw[3]
        @property
        def critical(self): return self.raw[4]
        @property
        def item(self):
            i = self.raw[5]
            return _items_by_id.get(i) if i else None
        @property
        def target(self): return _ent(self.raw[6])
        @property
        def modifiers(self): return self.raw[7]
        # Liste des ids de TYPES d'effets existants (Effect.DAMAGE, Effect.HEAL...). list[int].
        @staticmethod
        def getAll(): return F.getAllEffects()

    # Feature : CARACTÉRISTIQUE déclarée par une arme/puce (ou effet passif) : ce que l'item PEUT faire
    # (dégâts, poison, téléport, inversion...). Potentiel, pas encore appliqué -> distinct d'Effect
    # (actif sur une entité). Brut = [type, minValue, maxValue, turns, targets, modifiers].
    class Feature(_ReadOnly):
        def __init__(self, raw): object.__setattr__(self, 'raw', raw)
        @property
        def type(self): return self.raw[0]
        @property
        def minValue(self): return self.raw[1]
        @property
        def maxValue(self): return self.raw[2]
        @property
        def turns(self): return self.raw[3]
        @property
        def targets(self): return self.raw[4]
        @property
        def modifiers(self): return self.raw[5]

    def _effs(arr): return [Effect(e) for e in (arr or [])]
    def _feats(arr): return [Feature(e) for e in (arr or [])]

    class Entity(_ReadOnly):
        def __init__(self, id): object.__setattr__(self, 'id', id)
        # Genre d'entite (Entity.Type.LEEK/BULB/TURRET/CHEST/MOB). Ne pas
        # confondre avec .type des sous-classes (sous-variante : Bulb.Type.*, etc.).
        @property
        def entityType(self): return F.getType(self.id)
        @property
        def life(self): return F.getLife(self.id)
        @property
        def maxLife(self): return F.getTotalLife(self.id)
        @property
        def tp(self): return F.getTP(self.id)
        @property
        def maxTP(self): return F.getTotalTP(self.id)
        @property
        def mp(self): return F.getMP(self.id)
        @property
        def maxMP(self): return F.getTotalMP(self.id)
        @property
        def strength(self): return F.getStrength(self.id)
        @property
        def agility(self): return F.getAgility(self.id)
        @property
        def wisdom(self): return F.getWisdom(self.id)
        @property
        def resistance(self): return F.getResistance(self.id)
        @property
        def science(self): return F.getScience(self.id)
        @property
        def magic(self): return F.getMagic(self.id)
        @property
        def power(self): return F.getPower(self.id)
        @property
        def level(self): return F.getLevel(self.id)
        @property
        def name(self): return F.getName(self.id)
        @property
        def absoluteShield(self): return F.getAbsoluteShield(self.id)
        @property
        def relativeShield(self): return F.getRelativeShield(self.id)
        @property
        def damageReturn(self): return F.getDamageReturn(self.id)
        @property
        def frequency(self): return F.getFrequency(self.id)
        @property
        def cores(self): return F.getCores(self.id)
        @property
        def ram(self): return F.getRAM(self.id)
        @property
        def cell(self): return _pooled_cell(F.getCell(self.id))
        @property
        def weapon(self): return _weap(F.getWeapon(self.id))
        @property
        def weapons(self): return _weaps(F.getWeapons(self.id))
        @property
        def chips(self): return _chps(F.getChips(self.id))
        # Composants equipes, en ids d'objet (Entity.Component.*), ceux de getInventory et setLoadout.
        @property
        def components(self): return list(F.getComponents(self.id) or [])
        @property
        def effects(self): return _effs(F.getEffects(self.id))
        @property
        def launchedEffects(self): return _effs(F.getLaunchedEffects(self.id))
        @property
        def passiveEffects(self): return _feats(F.getPassiveEffects(self.id))
        @property
        def states(self): return F.getStates(self.id)
        @property
        def summons(self): return _ents(F.getSummons(self.id))
        @property
        def summoner(self): return _ent(F.getSummoner(self.id))
        @property
        def summoned(self): return F.isSummon(self.id)
        @property
        def alive(self): return F.isAlive(self.id)
        @property
        def dead(self): return F.isDead(self.id)
        # L'entité ne peut pas bouger (tourelle, coffre...).
        @property
        def isStatic(self): return F.isStatic(self.id)
        @property
        def birthTurn(self): return F.getBirthTurn(self.id)
        @property
        def turnOrder(self): return F.getEntityTurnOrder(self.id)
        # Rayon de la zone d'Eveil, en cases : 0 pour une entite qui joue son tour, 3 pour
        # une plante a zone (Mais, Piment), qui elle ne joue qu'aux entrees dans sa zone.
        @property
        def awakeningZone(self): return F.getAwakeningZone(self.id)
        # Entites qui ont deja reveille cette plante depuis le debut de leur dernier tour : y entrer
        # de nouveau ne la reveillera pas avant leur prochain tour. Vide pour une entite sans zone.
        @property
        def plantTriggers(self): return _ents(F.getPlantTriggers(self.id))
        # Les memes, avec celles qui sont mortes depuis : ressuscitees avant leur tour, elles ne la
        # reveilleront pas non plus.
        @property
        def plantTriggersWithDead(self): return _ents(F.getPlantTriggers(self.id, True))
        @property
        def side(self): return F.getSide(self.id)
        @property
        def leekID(self): return F.getLeekID(self.id)
        @property
        def teamID(self): return F.getTeamID(self.id)
        @property
        def teamName(self): return F.getTeamName(self.id)
        @property
        def compositionName(self): return F.getCompositionName(self.id)
        @property
        def farmerID(self): return F.getFarmerID(self.id)
        @property
        def farmerName(self): return F.getFarmerName(self.id)
        @property
        def farmerCountry(self): return F.getFarmerCountry(self.id)
        @property
        def aiID(self): return F.getAIID(self.id)
        @property
        def aiName(self): return F.getAIName(self.id)
        @property
        def aiPath(self): return F.getAIPath(self.id)
        def isAlly(self): return F.isAlly(self.id)
        def isEnemy(self): return F.isEnemy(self.id)
        # Valeur d'une caractéristique par sa constante (Entity.Stat.STRENGTH...).
        def stat(self, stat): return F.getStat(stat, self.id)
        def distance(self, target): return F.getCellDistance(F.getCell(self.id), _cid(target))
        # Entite d'id `id` (typee : Leek, Bulb, Mob...), ou None s'il est invalide. Chemin inverse
        # des ids acceptes partout par l'API : relire un id d'entite range dans un registre.
        @staticmethod
        def get(id): return _ent(id)

    class Me(Entity):
        def __init__(self): super().__init__(-1)  # id jetable : la property ci-dessous le rend dynamique
        # SEUL objet de l'API qui reste inscriptible, volontairement : `me` n'est pas une enveloppe
        # poolee mais un singleton qui vit tout le combat, donc le joueur peut deja y ranger son propre
        # etat d'un tour sur l'autre (me.cible = ...) et ca marche. Le garde de _ReadOnly casserait ce
        # comportement existant sans rien proteger : il n'y a qu'un seul `me`, et son id est une
        # property a setter no-op, donc deja immunise contre une ecriture.
        def __setattr__(self, name, value): object.__setattr__(self, name, value)
        def __delattr__(self, name): object.__delattr__(self, name)
        # me suit l'entite COURANTE. Pendant le tour d'un bulbe (summon), BulbAI rebascule mEntity de l'IA
        # invocatrice sur le bulbe -> me.id doit renvoyer le bulbe. Setter no-op OBLIGATOIRE (Entity.__init__
        # fait self.id = id). Property posee SEULEMENT sur Me : Entity/Cell/Weapon/Chip gardent un id fige.
        @property
        def id(self): return F.getEntity()
        @id.setter
        def id(self, value): pass
        # Donnees de `me` imbrique (liste, message) : l'etat que le joueur y range, plus son id, absent de
        # __dict__ (cf TypeMarshaller.toLeekMap ; miroir de l'id enumerable de Me en JS).
        def __getstate__(self): return {**self.__dict__, 'id': self.id}
        def moveToward(self, target, mp=None):
            if isinstance(target, Cell):
                return F.moveTowardCell(target.id) if mp is None else F.moveTowardCell(target.id, mp)
            return F.moveToward(_eid(target)) if mp is None else F.moveToward(_eid(target), mp)
        def moveAwayFrom(self, target, mp=None):
            if isinstance(target, Cell):
                return F.moveAwayFromCell(target.id) if mp is None else F.moveAwayFromCell(target.id, mp)
            return F.moveAwayFrom(_eid(target)) if mp is None else F.moveAwayFrom(_eid(target), mp)
        # Variantes plurielles / géométriques du déplacement (mp = limite de PM à dépenser).
        def moveTowardCells(self, cells, mp=None):
            ids = _cidlist(cells)
            return F.moveTowardCells(ids) if mp is None else F.moveTowardCells(ids, mp)
        def moveTowardEntities(self, entities, mp=None):
            ids = _unwrap(entities)
            return F.moveTowardEntities(ids) if mp is None else F.moveTowardEntities(ids, mp)
        def moveTowardLine(self, a, b, mp=None):
            return F.moveTowardLine(_cid(a), _cid(b)) if mp is None else F.moveTowardLine(_cid(a), _cid(b), mp)
        def moveAwayFromCells(self, cells, mp=None):
            ids = _cidlist(cells)
            return F.moveAwayFromCells(ids) if mp is None else F.moveAwayFromCells(ids, mp)
        def moveAwayFromEntities(self, entities, mp=None):
            ids = _unwrap(entities)
            return F.moveAwayFromEntities(ids) if mp is None else F.moveAwayFromEntities(ids, mp)
        def moveAwayFromLine(self, a, b, mp=None):
            return F.moveAwayFromLine(_cid(a), _cid(b)) if mp is None else F.moveAwayFromLine(_cid(a), _cid(b), mp)
        def useWeapon(self, target): return F.useWeapon(_eid(target))
        def useWeaponOnCell(self, cell): return F.useWeaponOnCell(_cid(cell))
        # Une puce passe d'abord ; ordre inverse tolere, ici comme dans canUseChip et chipTargets.
        def useChip(self, chip, target=None):
            if isinstance(target, Chip): chip, target = target, chip
            return F.useChip(_cpid(chip)) if target is None else F.useChip(_cpid(chip), _eid(target))
        def useChipOnCell(self, chip, cell):
            if isinstance(cell, Chip): chip, cell = cell, chip
            return F.useChipOnCell(_cpid(chip), _cid(cell))
        def setWeapon(self, weapon): return F.setWeapon(_wid(weapon))
        def say(self, message): return F.say(message)
        # Fait dire « lama » à l'entité (trophée).
        def lama(self): return F.lama()
        # Peut-on utiliser l'arme (celle equipee, ou `weapon`) sur target. Meme forme que weaponCell et
        # weaponTargets -- cible d'abord, arme optionnelle ensuite ; l'ordre inverse reste accepte.
        def canUseWeapon(self, target, weapon=None):
            if isinstance(target, Weapon): target, weapon = weapon, target
            return F.canUseWeapon(_eid(target)) if weapon is None else F.canUseWeapon(_wid(weapon), _eid(target))
        def canUseWeaponOnCell(self, cell, weapon=None):
            if isinstance(cell, Weapon): cell, weapon = weapon, cell
            return F.canUseWeaponOnCell(_cid(cell)) if weapon is None else F.canUseWeaponOnCell(_wid(weapon), _cid(cell))
        def canUseChip(self, chip, target):
            if isinstance(target, Chip): chip, target = target, chip
            return F.canUseChip(_cpid(chip), _eid(target))
        def canUseChipOnCell(self, chip, cell):
            if isinstance(cell, Chip): chip, cell = cell, chip
            return F.canUseChipOnCell(_cpid(chip), _cid(cell))
        def resurrect(self, target, cell, chip=None):
            return F.resurrect(_eid(target), _cid(cell)) if chip is None else F.resurrect(_eid(target), _cid(cell), _cpid(chip))
        # Nombre d'utilisations de l'item (arme ou puce) par l'entité courante ce tour.
        def itemUses(self, item): return F.getItemUses(_unwrap(item))
        # Change l'équipement courant (nom du loadout). changeStats = appliquer aussi la
        # répartition de capital du loadout (defaut True).
        def setLoadout(self, name, changeStats=None):
            return F.setLoadout(name) if changeStats is None else F.setLoadout(name, changeStats)
        # Objets dont l'entite dispose pour un equipement construit en code ; None si inconnu.
        def getInventory(self):
            data = getattr(F, '__getInventory')()
            if data is None: return None
            import json as _json
            return _json.loads(data)
        # Equipement porte en ce moment, au format de setLoadout(objet) : alterations des composants et capital investi.
        def getCurrentLoadout(self):
            import json as _json
            return _json.loads(getattr(F, '__getCurrentLoadout')())
        # Invoque un bulbe : callback = fonction guest rejouee a chaque tour du bulbe (me/getEntity() = bulbe).
        def summon(self, chip, cell, callback, name=None):
            return F.summon(_cpid(chip), _cid(cell), callback) if name is None else F.summon(_cpid(chip), _cid(cell), callback, name)
        # Helpers de ciblage : LES MEMES fonctions que Fight.weaponCell... (cf _weaponCell), gardees
        # ici parce que l'API les a d'abord exposees sur `me`. staticmethod et non un passe-plat :
        # une signature recopiee finirait par diverger, et les noms d'arguments sont publics en
        # Python (me.weaponCells(target=..., weapon=...)).
        weaponCell = staticmethod(_weaponCell)
        weaponCells = staticmethod(_weaponCells)
        chipCell = staticmethod(_chipCell)
        chipCells = staticmethod(_chipCells)
        weaponTargets = staticmethod(_weaponTargets)
        chipTargets = staticmethod(_chipTargets)

    # Sous-types d'entite : _ent() renvoie l'instance TYPEE selon getType() -> isinstance(x, Mob) marche.
    # Ceux qui ont une sous-categorie exposent leur propre .type (chest.type == Chest.Type.WOOD).
    class Leek(Entity): pass
    class Turret(Entity): pass
    class Bulb(Entity):
        @property
        def type(self): return F.getBulbType(self.id)
    class Chest(Entity):
        @property
        def type(self): return F.getChestType(self.id)
    class Mob(Entity):
        @property
        def type(self): return F.getMobType(self.id)
    # Plante (invocation enracinee) : un type d'entite a part, pas un bulbe. `type` donne l'espece
    # (Plant.Type.CORN...), getBulbType renverrait -1 sur elle.
    class Plant(Entity):
        @property
        def type(self): return F.getPlantType(self.id)

    # Message : un message d'equipe recu (cf Network).
    class Message(_ReadOnly):
        def __init__(self, raw): object.__setattr__(self, 'raw', raw)
        @property
        def author(self): return _ent(F.getMessageAuthor(self.raw))
        @property
        def type(self): return F.getMessageType(self.raw)
        @property
        def params(self): return F.getMessageParams(self.raw)

    class _Fight:
        # L'IA courante (votre entite). Remplace l'ancien global `me` : me = Fight.me
        @property
        def me(self): return _me_self
        @property
        def turn(self): return F.getTurn()
        @property
        def id(self): return F.getFightID()
        @property
        def type(self): return F.getFightType()
        @property
        def context(self): return F.getFightContext()
        # Combat lancé dans un lot : même type et même contexte qu'un combat seul.
        @property
        def batched(self): return F.isBatchFight()
        @property
        def boss(self): return F.getFightBoss()
        @property
        def winner(self): return F.getWinner()
        @property
        def alliesLife(self): return F.getAlliesLife()
        @property
        def enemiesLife(self): return F.getEnemiesLife()
        def getNearestEnemy(self): return _ent(F.getNearestEnemy())
        def getNearestAlly(self): return _ent(F.getNearestAlly())
        def getFarthestEnemy(self): return _ent(F.getFarthestEnemy())
        def getFarthestAlly(self): return _ent(F.getFarthestAlly())
        def getNearestEnemyTo(self, target): return _ent(F.getNearestEnemyTo(_eid(target)))
        def getNearestAllyTo(self, target): return _ent(F.getNearestAllyTo(_eid(target)))
        def getNearestEnemyToCell(self, cell): return _ent(F.getNearestEnemyToCell(_cid(cell)))
        def getNearestAllyToCell(self, cell): return _ent(F.getNearestAllyToCell(_cid(cell)))
        def getEnemies(self): return _ents(F.getEnemies())
        def getAllies(self): return _ents(F.getAllies())
        def getAliveEnemies(self): return _ents(F.getAliveEnemies())
        def getAliveAllies(self): return _ents(F.getAliveAllies())
        def getDeadEnemies(self): return _ents(F.getDeadEnemies())
        def getDeadAllies(self): return _ents(F.getDeadAllies())
        def getEnemiesCount(self): return F.getEnemiesCount()
        def getAlliesCount(self): return F.getAlliesCount()
        def getAliveEnemiesCount(self): return F.getAliveEnemiesCount()
        def getAliveAlliesCount(self): return F.getAliveAlliesCount()
        def getDeadEnemiesCount(self): return F.getDeadEnemiesCount()
        def getDeadAlliesCount(self): return F.getDeadAlliesCount()
        def getAlliedTurret(self): return _ent(F.getAlliedTurret())
        def getEnemyTurret(self): return _ent(F.getEnemyTurret())
        # Capture du drapeau : drapeaux (None hors du mode) et cases des zones de chaque équipe.
        def getAlliedFlag(self): return _ent(F.getAlliedFlag())
        def getEnemyFlag(self): return _ent(F.getEnemyFlag())
        def getAlliedFlagZone(self): return _cells(F.getAlliedFlagZone())
        def getEnemyFlagZone(self): return _cells(F.getEnemyFlagZone())
        # Joueur suivant / precedent dans l'ordre de jeu (defaut : relatif a soi).
        def getNextPlayer(self, entity=None): return _ent(F.getNextPlayer() if entity is None else F.getNextPlayer(_eid(entity)))
        def getPreviousPlayer(self, entity=None): return _ent(F.getPreviousPlayer() if entity is None else F.getPreviousPlayer(_eid(entity)))
        # Entites vivantes dans l'ordre de jeu ; celles qui jouent avant mon prochain tour.
        def getTurnOrder(self): return _ents(F.getTurnOrder())
        def getNextPlayers(self): return _ents(F.getNextPlayers())
        # Finit le tour tout de suite, sans erreur ; abandonne le combat (en test seulement).
        def endTurn(self): F.endTurn()
        def surrender(self): F.surrender()
        # L'eleveur a-t-il ce trophee ? Son code est dans l'adresse de sa page.
        def hasTrophy(self, code): return F.hasTrophy(code)
        # Paroles prononcees (say) par les entites : liste de [entite, message].
        def listen(self): return F.listen()
        # Ciblage : d'ou peut-on atteindre une cible, et qui serait touche. Ne dependent d'aucune
        # entite en particulier -- l'arme equipee n'est qu'un DEFAUT (cf _weaponCell). Egalement
        # exposes sur `me`, ou l'API les a publies en premier.
        weaponCell = staticmethod(_weaponCell)
        weaponCells = staticmethod(_weaponCells)
        chipCell = staticmethod(_chipCell)
        chipCells = staticmethod(_chipCells)
        weaponTargets = staticmethod(_weaponTargets)
        chipTargets = staticmethod(_chipTargets)

    class _Field:
        @property
        def type(self): return F.getMapType()
        def cellFromXY(self, x, y):
            c = F.getCellFromXY(x, y)
            return _cell(c)
        def getObstacles(self): return _cells(F.getObstacles())
        # Distance en nombre de cases, comme Cell.distance et Entity.distance (alias : cellDistance).
        def distance(self, a, b): return F.getCellDistance(_cid(a), _cid(b))
        def cellDistance(self, a, b): return F.getCellDistance(_cid(a), _cid(b))
        # Distance a vol d'oiseau (reel), l'ancien getDistance.
        def euclideanDistance(self, a, b): return F.getDistance(_cid(a), _cid(b))
        def pathLength(self, a, b, ignoredCells=None):
            return F.getPathLength(_cid(a), _cid(b)) if ignoredCells is None else F.getPathLength(_cid(a), _cid(b), _cidlist(ignoredCells))
        def lineOfSight(self, a, b, ignoredEntities=None):
            return F.lineOfSight(_cid(a), _cid(b)) if ignoredEntities is None else F.lineOfSight(_cid(a), _cid(b), _unwrap(ignoredEntities))
        def onSameLine(self, a, b): return F.isOnSameLine(_cid(a), _cid(b))
        # Chemin (liste de cellules) de a a b. Retour list[Cell].
        def path(self, a, b, ignoredCells=None):
            return _cells(F.getPath(_cid(a), _cid(b)) if ignoredCells is None else F.getPath(_cid(a), _cid(b), _cidlist(ignoredCells)))

    # Network : messages d'equipe entre IA alliees.
    class _Network:
        # Envoie un message type (Message.Type.*) a une entite alliee.
        def sendTo(self, entity, type, params): return F.sendTo(_eid(entity), type, params)
        # Envoie un message type a toutes les entites alliees.
        def sendAll(self, type, params): return F.sendAll(type, params)
        # Messages recus (de `entity` seulement si fourni). Retour list[Message].
        def getMessages(self, entity=None):
            raw = F.getMessages() if entity is None else F.getMessages(_eid(entity))
            return [Message(m) for m in (raw or [])]

    class _Registers:
        def get(self, key): return F.getRegister(key)
        def set(self, key, value): return F.setRegister(key, value)
        def delete(self, key): return F.deleteRegister(key)
        def all(self): return F.getRegisters()

    class _Debug:
        # Ecrit dans le journal de combat, eventuellement en couleur (cf Color). print() existe aussi.
        def log(self, value, color=None):
            # Un objet de l'API s'affiche comme avec print() : `Cell(42)`. Imbriqué dans une liste ou un
            # objet, il passe en données, comme dans un message : ["id" : 42].
            if isinstance(value, _ReadOnly): value = repr(value)
            return F.debug(value) if color is None else F.debugC(value, color)
        def mark(self, cells, color=None, duration=None):
            if color is None: return F.mark(_cidlist(cells))
            if duration is None: return F.mark(_cidlist(cells), color)
            return F.mark(_cidlist(cells), color, duration)
        def markText(self, cells, text, color=None, duration=None):
            if color is None: return F.markText(_cidlist(cells), text)
            if duration is None: return F.markText(_cidlist(cells), text, color)
            return F.markText(_cidlist(cells), text, color, duration)
        def clearMarks(self): return F.clearMarks()
        def show(self, cell, color=None):
            return F.show(_cid(cell)) if color is None else F.show(_cid(cell), color)
        def pause(self): return F.pause()

    # System : budget d'execution et horloge du combat. L'implementation de `operations` est
    # SWAPPABLE : PolyglotEntityAI y branche (via le hook one-shot __lw_set_ops sur builtins,
    # consomme avant tout code joueur) la lecture GUEST du compteur de statements (rapide),
    # a la place de l'aller-retour hote. cf PY_GETOPS_OVERRIDE.
    _ops_impl = [lambda: F.getOperations()]
    class _System:
        # Operations consommees ce tour (a comparer a maxOperations pour borner une recherche).
        @property
        def operations(self): return _ops_impl[0]()
        @property
        def maxOperations(self): return F.getMaxOperations()
        @property
        def instructionsCount(self): return F.getInstructionsCount()
        @property
        def usedRAM(self): return F.getUsedRAM()
        @property
        def maxRAM(self): return F.getMaxRAM()
        # Place prise et place totale du journal de debug de l'eleveur, en caracteres.
        @property
        def usedDebug(self): return F.getUsedDebug()
        @property
        def maxDebug(self): return F.getMaxDebug()
        @property
        def date(self): return F.getDate()
        @property
        def time(self): return F.getTime()
        @property
        def timestamp(self): return F.getTimestamp()
        # Texte d'un fichier de l'IA, relatif au module qui appelle ; None s'il est introuvable ou trop gros.
        # getattr : dans une classe, F.__x serait renomme en F._System__x (name mangling).
        def fileRead(self, path): return getattr(F, '__fileRead')(_caller_module(), path)
        # Equipement ecrit en JSON, items en ids ; liste s'il y en a plusieurs, None sinon.
        def getLoadout(self, path):
            data = getattr(F, '__getLoadout')(_caller_module(), path)
            if data is None: return None
            import json as _json
            return _json.loads(data)
        # Notification pour votre eleveur, remise apres le combat (50 par jour au plus) ; False si refusee.
        def sendNotification(self, title, message=None): return F.sendNotification(title, message)
    # Module du joueur qui appelle (/ai/...), lu dans la pile ; None hors module (l'hote prend l'entree).
    def _caller_module():
        import sys as _sys
        f = _sys._getframe(1)
        while f is not None:
            name = f.f_code.co_filename
            if isinstance(name, str) and name.startswith('/ai/'): return name
            f = f.f_back
        return None
    def _set_ops(fn):
        _ops_impl[0] = fn
        try:
            delattr(B, '__lw_set_ops')
        except Exception:
            pass
    setattr(B, '__lw_set_ops', _set_ops)

    # Color : couleurs du journal / des marquages.
    class _Color:
        # Compose une couleur depuis ses composantes 0-255.
        def rgb(self, r, g, b): return F.getColor(r, g, b)
        def red(self, color): return F.getRed(color)
        def green(self, color): return F.getGreen(color)
        def blue(self, color): return F.getBlue(color)

    # Trous de GraalPy par rapport a CPython 3.11+ : `math.cbrt` et `math.exp2` manquent alors que
    # le runtime s'annonce 3.12. On les comble DANS le module `math`, la ou un auteur
    # Python les cherche, seulement s'ils manquent, et en Python pur : pas d'aller-retour hote
    # (invisible au compteur d'operations) et les memes erreurs que CPython (float(x) leve
    # TypeError / OverflowError). Racine cubique par puissance 1/3 puis un pas de Newton, exacte
    # sur les cubes parfaits (64 -> 4.0 la ou 64 ** (1/3) donne 3.9999999999999996).
    import math as _math
    def _cbrt(x):
        x = float(x)
        if x == 0.0 or not _math.isfinite(x):
            return x
        a = abs(x)
        y = a ** (1.0 / 3.0)
        y -= (y * y * y - a) / (3.0 * y * y)
        return -y if x < 0 else y
    def _exp2(x):
        return 2.0 ** float(x)
    try:
        if not hasattr(_math, 'cbrt'): _math.cbrt = _cbrt
        if not hasattr(_math, 'exp2'): _math.exp2 = _exp2
    except Exception:
        pass  # module fige par une future image : une IA sans cbrt vaut mieux qu'aucune IA Python

    # Math : UNIQUEMENT ce que Python n'a pas. Le module `math`, les builtins (abs, round, min,
    # max, pow) et `random` restent la reference — le moteur seede deja `random` (cf.
    # PY_DETERMINISM_GUARD), donc random.randrange() est deterministe et utilisable tel quel.
    #
    # On ne double PAS la stdlib : un conteneur Math qui reprendrait sqrt/cos/round ferait
    # cohabiter `Math` et `math` a une majuscule pres, pour un doublon integral. Et surtout, une
    # IA Python doit se comporter comme du Python : `round(2.5)` y vaut 2 (arrondi bancaire) et
    # c'est ce que son auteur attend, meme si LeekScript et JS donnent 3. L'ecart est reel entre
    # les langages, la doc le signale plutot que le masquer.
    #
    # Restent donc les fonctions sans contrepartie native, la plupart en 64 bits.
    _MATH_NAMES = (
        'isPermutation', 'signum',
        'setBit', 'testBit', 'bitReverse', 'byteReverse',
        'rotateLeft', 'rotateRight', 'leadingZeros', 'trailingZeros',
        'realBits', 'bitsToReal',
    )

    class _Math: pass

    Math = _Math()
    for _mn in _MATH_NAMES:
        # getattr conditionnel : le bridge filtre par min/maxVersion, une fonction retiree du
        # langage n'est pas dans le sac et ne doit pas faire echouer le prelude entier.
        _mf = getattr(F, _mn, None)
        if _mf is not None:
            setattr(Math, _mn, _mf)

    Fight = _Fight()
    Field = _Field()
    Network = _Network()
    Registers = _Registers()
    Debug = _Debug()
    System = _System()
    Color = _Color()
    # Instance unique de l'IA courante, exposee via Fight.me (pas de global `me`). Une seule instance
    # suffit : son id est un accessor dynamique qui suit l'entite courante (cf classe Me).
    _me_self = Me()

    # Conteneur des constantes d'etat special (State.UNHEALABLE...).
    class State: pass

    # Namespace vide pour les sous-conteneurs (Fight.Type, Item.LaunchType...).
    class _NS: pass

    # Range les constantes plates du bridge (WEAPON_*, EFFECT_*, STATE_*...) en membres OBJET, par
    # famille : ITEMS (WEAPON_/CHIP_) -> INSTANCES poolees camelCase (Weapon.pistol), le reste ->
    # CATEGORIES en MAJUSCULES (Effect.DAMAGE, State.UNHEALABLE, Fight.Type.SOLO...). Les constantes sans
    # famille (PI, SORT_*, TYPE_*...) ne sont PAS exposees : elles n'ont pas de sens en Python (math.pi, type()...).
    def _camel(s):
        parts = s.lower().split('_')
        return parts[0] + ''.join(p.capitalize() for p in parts[1:])

    # Constantes attachees TELLES QUELLES a un conteneur (pas de prefixe a retirer).
    _EXACT = { 'OPERATIONS_LIMIT': System, 'INSTRUCTIONS_LIMIT': System,
               'CRITICAL_FACTOR': Fight, 'MAX_TURNS': Fight, 'SUMMON_LIMIT': Fight }
    # prefixe -> ('item'|'cat', conteneur, poolfn_ou_souscategorie). Le plus long prefixe gagne
    # (EFFECT_MODIFIER_ avant EFFECT_).
    _RULES = {
        'WEAPON_': ('item', Weapon, _weap),
        'CHIP_': ('item', Chip, _chp),
        'LAUNCH_TYPE_': ('cat', Item, 'LaunchType'),
        'FIGHT_TYPE_': ('cat', Fight, 'Type'),
        'FIGHT_CONTEXT_': ('cat', Fight, 'Context'),
        'AREA_': ('cat', Item, 'Area'),
        'STAT_': ('cat', Entity, 'Stat'),
        # Composants : des ids (Entity.Component.NEPHELIUM), directement utilisables dans setLoadout.
        'COMPONENT_': ('cat', Entity, 'Component'),
        'ENTITY_': ('cat', Entity, 'Type'),
        'CELL_': ('cat', Cell, 'Type'),
        'CHEST_': ('cat', Chest, 'Type'),
        'BULB_': ('cat', Bulb, 'Type'),
        'PLANT_': ('cat', Plant, 'Type'),
        'MOB_': ('cat', Mob, 'Type'),
        'BOSS_': ('cat', Fight, 'Boss'),
        'EROSION_': ('cat', Fight, 'Erosion'),
        'USE_': ('cat', Fight, 'Use'),
        'MESSAGE_': ('cat', Message, 'Type'),
        'MAP_': ('cat', Field, None),
        # EFFECT_* melangeait trois familles a plat : les TYPES d'effet (DAMAGE, HEAL...), les
        # MODIFICATEURS (bitmask de effect.modifiers) et les CIBLES (bitmask de feature.targets).
        # Les deux dernieres passent en sous-conteneurs.
        'EFFECT_MODIFIER_': ('cat', Effect, 'Modifier'),
        'EFFECT_TARGET_': ('cat', Effect, 'Target'),
        'EFFECT_': ('cat', Effect, None),
        'STATE_': ('cat', State, None),
        'COLOR_': ('cat', Color, None),
    }

    def _sub(container, name):
        # __dict__ (pas getattr) : Bulb(Entity) HERITERAIT Entity.Type ; sans ce test on polluerait
        # Entity.Type au lieu de creer un Bulb.Type propre. Pour une INSTANCE (Fight, Field...),
        # __dict__ est son dict d'attributs : meme logique.
        if name not in container.__dict__:
            setattr(container, name, _NS())
        return container.__dict__[name]

    for _k, _v in constants:
        if _k in _EXACT:
            try: setattr(_EXACT[_k], _k, _v)
            except Exception: pass
            continue
        _p = _k
        while _p and _p not in _RULES: _p = _p[:_p.rfind('_', 0, -1) + 1]
        if not _p: continue
        _mode, _c, _extra = _RULES[_p]
        try:
            _name = _k[len(_p):]
            if _mode == 'item':
                # Alimente au passage _items_by_id (id -> instance), qui sert a Effect.item et
                # aux accesseurs Item.get/Weapon.get/Chip.get sans jamais rappeler l'hote.
                _inst = _extra(_v)
                _items_by_id[_v] = _inst
                setattr(_c, _camel(_name), _inst)
            else:
                _box = _c if _extra is None else _sub(_c, _extra)
                setattr(_box, _name, _v)
        except Exception:
            pass  # nom reserve : on saute

    return {
        'Cell': Cell, 'Entity': Entity, 'Leek': Leek, 'Turret': Turret, 'Bulb': Bulb, 'Plant': Plant,
        'Chest': Chest, 'Mob': Mob, 'Item': Item, 'Weapon': Weapon, 'Chip': Chip,
        'Effect': Effect, 'Feature': Feature, 'Message': Message, 'Me': Me, 'State': State,
        'Fight': Fight, 'Field': Field, 'Network': Network, 'Registers': Registers,
        'Debug': Debug, 'System': System, 'Color': Color, 'Math': Math,
    }


# Rendue à l'hôte, qui l'appelle avec les membres du bridge : nombre f de fonctions, puis nom, valeur, nom, valeur...
# (les fonctions d'abord). sweepInternalNames retire ensuite les deux noms _lw_* du scope du joueur.
def _lw_install(f, *members):
    members = list(zip(members[::2], members[1::2]))
    api = _lw_build(members, members[f:])
    # Les noms publics vont sur BUILTINS : visibles depuis le fichier principal ET les modules importes.
    import builtins
    for name, value in api.items():
        setattr(builtins, name, value)

_lw_install
