package org.youtopia.passandplay

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.scenes.scene2d.Actor
import com.badlogic.gdx.scenes.scene2d.Touchable
import com.badlogic.gdx.scenes.scene2d.ui.Label
import com.badlogic.gdx.utils.Align
import kotlinx.coroutines.flow.MutableSharedFlow
import org.youtopia.data.Building
import org.youtopia.data.City
import org.youtopia.data.Game
import org.youtopia.data.GameEffect
import org.youtopia.data.Player
import org.youtopia.data.Position
import org.youtopia.data.Skill
import org.youtopia.data.Terrain
import org.youtopia.data.Troop
import org.youtopia.map.HALF_TILE_HEIGHT
import org.youtopia.map.HALF_TILE_WIDTH
import org.youtopia.map.SelectableTiledMap
import org.youtopia.map.TILE_HEIGHT_INT
import org.youtopia.map.TILE_WIDTH_INT
import org.youtopia.data.TileAction
import org.youtopia.data.TileActionAvailability
import org.youtopia.map.ExtraActionState
import org.youtopia.map.TileExtraAction
import org.youtopia.map.TileSelectionHook
import org.youtopia.server.zipline.syncGame
import org.youtopia.ui.TiledMapStage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Owns the mutable per-client game state for pass-and-play mode:
 *  - Whose turn it is.
 *  - Troop positions, kept in sync with the server via [syncGame].
 *  - The recruit / move / attack / capture interactions and their visualisation.
 *
 * Wired into [SelectableTiledMap] through [TileSelectionHook]: the hook surfaces extra "Recruit"
 * / "Move" buttons on the bottom sheet, and intercepts tile clicks when the user has armed the
 * move mode (so a click on a highlighted destination cell either moves the unit, captures a
 * village, or attacks an enemy in range).
 */
@Suppress("TooManyFunctions", "LargeClass")
internal class PassAndPlayCoordinator(
    initialGame: Game,
    private val gameEffectQueue: MutableSharedFlow<GameEffect>,
    private val playerColors: List<Color>,
    /** Save-slot id used by [autosave]. A fresh one is minted from SaveManager for new games. */
    val saveId: String = SaveManager.newId(),
    initialTechs: List<Set<String>> = List(initialGame.players.size) { emptySet() },
    private val createdAt: Long = System.currentTimeMillis(),
) : TileSelectionHook {

    private var _game: Game = initialGame
    val game: Game get() = _game

    var currentPlayerIdx: Int = initialGame.currentPlayerIndex
        private set

    /** Per-player set of unlocked tech ids. Kept client-side (server doesn't know about techs). */
    private val playerTechs: List<MutableSet<String>> =
        List(initialGame.players.size) { idx -> initialTechs.getOrNull(idx)?.toMutableSet() ?: mutableSetOf() }

    fun unlockedTechs(playerIdx: Int): Set<String> = playerTechs[playerIdx]

    /** Convenience for the tech tree UI — works on the current active player. */
    fun currentUnlockedTechs(): Set<String> = playerTechs[currentPlayerIdx]

    // Map and stage references — assigned by GameScreen after they are constructed.
    private lateinit var tileMap: SelectableTiledMap
    private lateinit var mapStage: TiledMapStage

    /** Visible troop actors keyed by their map position. */
    private val troopActors: MutableMap<Position, Actor> = mutableMapOf()

    /** When the player armed Move mode, this is the troop's source position. */
    private var armedMoveFrom: Position? = null
    /** Cells the armed troop can reach this turn (subset of map positions). */
    private var armedMoveCells: Set<Position> = emptySet()
    /** Enemy-troop positions within the armed troop's attack range. */
    private var armedAttackTargets: Set<Position> = emptySet()

    /** Remaining movement points (float) per troop position. Reset each turn. */
    private val movementLeft: MutableMap<Position, Float> = mutableMapOf()
    /**
     * Troops that arrived at their current tile during the current player's turn (via [performMove]).
     * Used to block the Capture action on the same turn the troop moved onto the city/village —
     * capture is only offered on the next turn.
     */
    private val arrivedThisTurn: MutableSet<Position> = mutableSetOf()
    /**
     * Land unit "memory" while a troop is currently sailing as a Raft. Keyed by the raft's
     * position. When the raft returns to land at a port the original troop is restored from here.
     */
    private val raftOriginal: MutableMap<Position, Troop> = mutableMapOf()

    /** Once set, the game is over and further interactions are disabled. */
    var gameOverMessage: String? = null
        private set
    var onGameOver: ((String) -> Unit)? = null
    var onShowInfo: ((Troop, Position) -> Unit)? = null

    private val troopFont: BitmapFont by lazy { BitmapFont().apply { data.setScale(TROOP_FONT_SCALE) } }

    fun attach(tileMap: SelectableTiledMap, mapStage: TiledMapStage) {
        this.tileMap = tileMap
        this.mapStage = mapStage
        // Render any initial troops (the splitter drops them, so this is usually a no-op).
        game.players.forEachIndexed { idx, player ->
            player.troops.keys.forEach { pos -> addTroopActor(pos, idx) }
            // Seed movement for whichever player starts the turn (their units are ready).
            if (idx == currentPlayerIdx) {
                player.troops.forEach { (pos, troop) -> movementLeft[pos] = troop.movement.toFloat() }
            }
        }
    }

    fun currentPlayer(): Player = _game.players[currentPlayerIdx]

    // ============================================================
    // TileSelectionHook
    // ============================================================

    override fun extraActionsAt(pos: Position): List<TileExtraAction> {
        if (gameOverMessage != null) return emptyList()
        val actions = mutableListOf<TileExtraAction>()

        // Recruit buttons appear on tiles that are one of the current player's cities AND the tile
        // is unoccupied by any troop.
        if (pos in currentPlayer().cities && _game.players.none { it.troops.containsKey(pos) }) {
            UnitTypes.all().forEach { unit ->
                if (unit.name.equals("raft", ignoreCase = true)) return@forEach
                val state = when {
                    !isUnitUnlocked(unit) -> ExtraActionState.NOT_RESEARCHED
                    currentPlayer().stars < unit.cost -> ExtraActionState.EXPENSIVE
                    else -> ExtraActionState.AVAILABLE
                }
                actions.add(TileExtraAction(
                    label = "Recruit ${unit.name} (${unit.cost}*)",
                    state = state,
                ) { recruit(pos, unit) })
            }
        }

        // Info button — visible whenever the selected tile has any troop (own or enemy).
        val troopHere = _game.players.firstNotNullOfOrNull { it.troops[pos] }
        if (troopHere != null) {
            actions.add(TileExtraAction(label = "Info") {
                onShowInfo?.invoke(troopHere, pos)
            })
        }

        // Capture button: own troop standing on an enemy/neutral city or village. Only available
        // when the troop has not moved this turn (so the action consumes the turn just like a move)
        // AND the troop did not arrive at this tile this same turn — capture is a next-turn action.
        val ownTroopHere = currentPlayer().troops[pos]
        if (ownTroopHere != null && ownTroopHere.readyToMove && pos !in arrivedThisTurn) {
            val tile = _game.tiles[pos]
            val isOwnCity = pos in currentPlayer().cities
            val capturable = !isOwnCity && (
                tile.building is Building.Village ||
                    (tile.building is Building.City && pos !in currentPlayer().cities)
                )
            if (capturable) {
                actions.add(TileExtraAction(label = "Capture") {
                    captureAt(pos)
                })
            }
        }

        return actions
    }

    override fun onTileSelected(pos: Position) {
        if (gameOverMessage != null) return
        // If the player tapped one of their own units that can still move OR attack this turn,
        // arm movement-mode: highlight reachable cells + enemies in attack range.
        val troop = currentPlayer().troops[pos] ?: return
        if (!troop.readyToMove && !troop.readyToAttack) return
        armMove(pos)
    }

    override fun onTileDeselected() {
        disarmMove()
    }

    override fun transformAvailability(action: TileAction): TileActionAvailability {
        if (action.availability == TileActionAvailability.AVAILABLE) {
            val techKey = techKeyOf(action) ?: return action.availability
            val requiredTech = TechTree.actionToTech[techKey] ?: return action.availability
            if (requiredTech !in currentUnlockedTechs()) {
                return TileActionAvailability.NOT_RESEARCHED
            }
        }
        return action.availability
    }

    /** True iff the recruit action for [unit] is unlocked by the current player's techs. */
    private fun isUnitUnlocked(unit: UnitType): Boolean {
        val requiredTech = TechTree.actionToTech[unit.name.lowercase()] ?: return true
        return requiredTech in currentUnlockedTechs()
    }

    override fun interceptTileClick(pos: Position): Boolean {
        if (gameOverMessage != null) return true
        val from = armedMoveFrom ?: return false
        return when {
            pos in armedAttackTargets -> { performAttack(from, pos); true }
            pos in armedMoveCells -> { performMove(from, pos); true }
            // Click on the source unit or anywhere outside highlights: disarm and let the
            // default tile selection run — that will deselect / reselect normally.
            else -> { disarmMove(); false }
        }
    }

    // ============================================================
    // Recruit
    // ============================================================

    @Suppress("ReturnCount")
    private fun recruit(cityPos: Position, unitType: UnitType) {
        val player = currentPlayer()
        if (!isUnitUnlocked(unitType)) return
        if (player.stars < unitType.cost) return
        if (_game.players.any { it.troops.containsKey(cityPos) }) return

        val newTroop = Troop(
            name = unitType.name,
            readyToMove = false,
            readyToAttack = false,
            hp = unitType.hp,
            maxHp = unitType.hp,
            attack = unitType.attack.roundToInt(),
            defense = unitType.defense.roundToInt(),
            range = unitType.range,
            movement = unitType.movement,
            experience = 0,
            veteranExperience = 3,
            isVeteran = false,
            price = unitType.cost,
            city = 0,
            skills = unitType.skills.mapNotNull(Skills::parse),
        )

        val updatedPlayer = player.copy(
            stars = player.stars - unitType.cost,
            troops = player.troops + (cityPos to newTroop),
        )
        commit(updatedPlayer)

        gameEffectQueue.tryEmit(GameEffect.UpdateStars(-unitType.cost))
        addTroopActor(cityPos, currentPlayerIdx)
    }

    // ============================================================
    // Move + Capture
    // ============================================================

    private fun armMove(pos: Position) {
        if (!::tileMap.isInitialized) return
        val troop = currentPlayer().troops[pos] ?: return
        // Wipe any previous arm-mode highlights, but leave the selection cell at the clicked
        // tile (drawn by SelectableTiledMap.select before us) intact.
        clearArmedHighlights()
        armedMoveFrom = pos
        val mpLeft = movementLeft[pos] ?: troop.movement.toFloat()
        armedMoveCells = if (troop.readyToMove && mpLeft > 0f) reachableCellsFor(pos, troop, mpLeft) else emptySet()
        armedAttackTargets = if (troop.readyToAttack) enemyTargetsInRange(pos, troop.range) else emptySet()
        armedMoveCells.forEach { cell -> tileMap.setSelectionCell(cell, "selection_active") }
        armedAttackTargets.forEach { cell -> tileMap.setSelectionCell(cell, "selection_active") }
    }

    private fun disarmMove() {
        if (armedMoveFrom == null) return
        clearArmedHighlights()
        armedMoveFrom = null
        armedMoveCells = emptySet()
        armedAttackTargets = emptySet()
    }

    private fun clearArmedHighlights() {
        if (!::tileMap.isInitialized) return
        armedMoveCells.forEach { tileMap.clearSelectionCellAt(it) }
        armedAttackTargets.forEach { tileMap.clearSelectionCellAt(it) }
    }

    @Suppress("ReturnCount", "LongMethod")
    private fun performMove(from: Position, to: Position) {
        val player = currentPlayer()
        val troop = player.troops[from] ?: run { disarmMove(); return }

        // Compute MP cost from precomputed reachable map (we re-run the search to be safe;
        // for a small graph the cost is negligible).
        val mpLeftStart = movementLeft[from] ?: troop.movement.toFloat()
        val (costs, _) = dijkstra(from, troop, mpLeftStart)
        val mpUsed = costs[to] ?: 0f
        val mpRemaining = (mpLeftStart - mpUsed).coerceAtLeast(0f)

        val hasDash = Skills.hasDash(troop.skills)
        // After move: depleted MP means no further movement. Dash leaves attack available.
        val movedTroop = troop.copy(
            readyToMove = mpRemaining > MP_EPSILON,
            readyToAttack = hasDash && troop.readyToAttack,
        )

        // Sea / port mechanic: passing through a port toggles between land form and raft.
        val tileAt = _game.tiles[to]
        val isLand = tileAt.terrain == Terrain.FIELD || tileAt.terrain == Terrain.FOREST ||
            tileAt.terrain == Terrain.MOUNTAIN
        val transformedTroop = when {
            // Land troop arriving at port (port building over water) → becomes Raft. Remember
            // original troop so it can be restored when it returns to land.
            !troop.name.equals(RAFT_NAME, ignoreCase = true) && tileAt.building is Building.Port -> {
                raftOriginal[to] = movedTroop
                makeRaft(movedTroop)
            }
            // Raft arriving at land via port → restore original troop.
            troop.name.equals(RAFT_NAME, ignoreCase = true) && isLand -> {
                val original = raftOriginal.remove(from)
                original?.copy(
                    readyToMove = movedTroop.readyToMove,
                    readyToAttack = movedTroop.readyToAttack,
                    hp = movedTroop.hp.coerceAtMost(original.maxHp),
                ) ?: movedTroop
            }
            else -> movedTroop
        }

        val updatedTroops = (player.troops - from) + (to to transformedTroop)
        val updatedPlayer = player.copy(troops = updatedTroops)

        troopActors.remove(from)?.remove()
        addTroopActor(to, currentPlayerIdx)

        // Move per-turn state along with the troop.
        movementLeft.remove(from)
        movementLeft[to] = mpRemaining
        arrivedThisTurn.remove(from)
        arrivedThisTurn.add(to)
        if (raftOriginal.containsKey(from)) {
            // Keep the memory keyed by current raft pos.
            raftOriginal[to] = raftOriginal.remove(from)!!
        }

        commit(updatedPlayer)
        disarmMove()
        tileMap.deselect()
    }

    /**
     * Performs an immediate capture of the city/village under [pos] for the current player's
     * troop that stands on it. Drives the same logic that used to fire automatically on entering.
     */
    private fun captureAt(pos: Position) {
        val player = currentPlayer()
        val troop = player.troops[pos] ?: return
        val tile = _game.tiles[pos]

        when {
            tile.building is Building.Village -> captureVillage(pos)
            tile.building is Building.City && pos !in player.cities -> captureEnemyCity(pos)
            else -> return
        }

        // Capture consumes the troop's move + attack.
        val capturedTroop = troop.copy(readyToMove = false, readyToAttack = false)
        val refreshedPlayer = currentPlayer().copy(
            troops = currentPlayer().troops + (pos to capturedTroop),
        )
        movementLeft.remove(pos)
        commit(refreshedPlayer)

        tileMap.deselect()
        checkWinCondition()
    }

    private fun captureVillage(villagePos: Position) {
        val territory = neighbours(villagePos).toMutableSet().apply { add(villagePos) }

        val newCity = City(
            name = generateCityName(),
            territory = territory,
            isCapital = false,
        )

        val player = currentPlayer()
        val updatedPlayer = player.copy(
            cities = player.cities + (villagePos to newCity),
            income = player.income + newCity.income,
        )

        val newTiles = _game.tiles.toMutableList()
        newTiles[villagePos] = newTiles[villagePos].copy(
            building = Building.City(name = newCity.name, tribe = updatedPlayer.tribe, isCapital = false),
        )
        territory.forEach { pos ->
            newTiles[pos] = newTiles[pos].copy(owner = currentPlayerIdx, city = villagePos)
        }

        _game = _game.copy(
            tiles = newTiles,
            players = _game.players.toMutableList().apply { this[currentPlayerIdx] = updatedPlayer },
        )
        syncGame(_game)

        val cell = tileMap.getTilesLayerCell(villagePos)
        cell.buildingObject = null
        cell.addCity(villagePos, newTiles[villagePos].building as Building.City)
        cell.isCity = true
        cell.owner = currentPlayerIdx
        cell.city = villagePos
        mapStage.addCityLabel(villagePos, newCity)

        gameEffectQueue.tryEmit(GameEffect.UpdateTerritory(villagePos, territory))
        gameEffectQueue.tryEmit(GameEffect.UpdateIncome(newCity.income))
    }

    /** Transfer an enemy city to the current player. Triggers win check at the caller. */
    private fun captureEnemyCity(cityPos: Position) {
        val ownerIdx = _game.players.indexOfFirst { cityPos in it.cities }
        if (ownerIdx < 0 || ownerIdx == currentPlayerIdx) return
        val formerOwner = _game.players[ownerIdx]
        val cityData = formerOwner.cities[cityPos] ?: return

        val survivingOwner = formerOwner.copy(
            cities = formerOwner.cities - cityPos,
            income = (formerOwner.income - cityData.income).coerceAtLeast(0),
        )

        val newOwner = currentPlayer()
        val updatedNewOwner = newOwner.copy(
            cities = newOwner.cities + (cityPos to cityData.copy(isCapital = false)),
            income = newOwner.income + cityData.income,
        )

        val newTiles = _game.tiles.toMutableList()
        cityData.territory.forEach { pos ->
            newTiles[pos] = newTiles[pos].copy(owner = currentPlayerIdx, city = cityPos)
        }
        val cityBuilding = newTiles[cityPos].building
        if (cityBuilding is Building.City) {
            newTiles[cityPos] = newTiles[cityPos].copy(
                building = cityBuilding.copy(isCapital = false, tribe = updatedNewOwner.tribe),
            )
        }

        val newPlayers = _game.players.toMutableList()
        newPlayers[ownerIdx] = survivingOwner
        newPlayers[currentPlayerIdx] = updatedNewOwner
        _game = _game.copy(tiles = newTiles, players = newPlayers)
        syncGame(_game)

        // Re-skin city cell to new owner.
        val cell = tileMap.getTilesLayerCell(cityPos)
        cell.owner = currentPlayerIdx
        cell.city = cityPos

        gameEffectQueue.tryEmit(GameEffect.UpdateTerritory(cityPos, cityData.territory))

        // Track who lost a capital — used by the end-game check.
        if (cityData.isCapital) {
            lostCapitalPlayers.add(ownerIdx)
        }
    }

    private val lostCapitalPlayers: MutableSet<Int> = mutableSetOf()

    private fun checkWinCondition() {
        if (gameOverMessage != null) return
        val alivePlayers = _game.players.indices.filter { idx ->
            _game.players[idx].cities.any { it.value.isCapital } && idx !in lostCapitalPlayers
        }
        if (alivePlayers.size == 1 && _game.players.size > 1) {
            val winner = _game.players[alivePlayers.first()]
            val name = winner.tribe.name.lowercase().replaceFirstChar { it.uppercaseChar() }
            val msg = "$name wins! Capital captured."
            gameOverMessage = msg
            onGameOver?.invoke(msg)
        }
    }

    // ============================================================
    // Combat (Polytopia-style formula, ported from
    //   github.com/amigobrewbrew/polytopiacalculatorfirebase-public
    //   src/utils/damageFormulae.ts)
    //
    //   attackForce  = atk * (hp / maxHp)
    //   defenceForce = def * (hp / maxHp) * defenceBonus
    //   total        = attackForce + defenceForce
    //   attackResult = round((attackForce / total) * atk * 4.5)
    //   defenceResult= round((defenceForce / total) * def * 4.5)
    //
    // Retaliation is skipped if attacker.range > 1, attacker has 'surprise', or defender has 'stiff'.
    // ============================================================

    @Suppress("LongMethod", "ReturnCount", "CyclomaticComplexMethod")
    private fun performAttack(attackerPos: Position, defenderPos: Position) {
        val attackerPlayer = currentPlayer()
        val attackerTroop = attackerPlayer.troops[attackerPos] ?: run { disarmMove(); return }
        val defenderPlayerIdx = _game.players.indexOfFirst { it.troops.containsKey(defenderPos) }
        if (defenderPlayerIdx < 0 || defenderPlayerIdx == currentPlayerIdx) {
            disarmMove()
            return
        }
        val defenderPlayer = _game.players[defenderPlayerIdx]
        val defenderTroop = defenderPlayer.troops[defenderPos] ?: run { disarmMove(); return }

        val attackerType = UnitTypes.byName(attackerTroop.name) ?: run { disarmMove(); return }
        val defenderType = UnitTypes.byName(defenderTroop.name) ?: run { disarmMove(); return }

        val attack = attackerType.attack
        val defence = defenderType.defense
        val attackForce = attack * (attackerTroop.hp.toFloat() / attackerTroop.maxHp.toFloat())
        // 1.5x fortify/terrain bonus when defending on a tile that's owned by the defender as a city.
        val defenderOnOwnCity = defenderPos in defenderPlayer.cities
        val defenceBonus = if (defenderOnOwnCity) CITY_DEFENCE_BONUS else 1f
        val defenceForce = defence * (defenderTroop.hp.toFloat() / defenderTroop.maxHp.toFloat()) * defenceBonus
        val total = attackForce + defenceForce
        val attackResult = if (total > 0f) safeRound((attackForce / total) * attack * COMBAT_MULT) else 0
        val defenceResult = if (total > 0f) safeRound((defenceForce / total) * defence * COMBAT_MULT) else 0

        val defenderHpAfter = (defenderTroop.hp - attackResult).coerceAtLeast(0)
        val skipRetaliation = attackerType.range > 1 ||
            Skills.hasSurprise(attackerTroop.skills) ||
            Skills.hasStiff(defenderTroop.skills)
        val attackerHpAfter = if (defenderHpAfter > 0 && !skipRetaliation) {
            (attackerTroop.hp - defenceResult).coerceAtLeast(0)
        } else attackerTroop.hp

        val hasEscape = Skills.hasEscape(attackerTroop.skills)
        val hasPersist = Skills.hasPersist(attackerTroop.skills)
        val killedDefender = defenderHpAfter <= 0

        val newPlayers = _game.players.toMutableList()

        // Update or remove attacker
        if (attackerHpAfter <= 0) {
            troopActors.remove(attackerPos)?.remove()
            movementLeft.remove(attackerPos)
            raftOriginal.remove(attackerPos)
            newPlayers[currentPlayerIdx] = attackerPlayer.copy(troops = attackerPlayer.troops - attackerPos)
        } else {
            // Persist: if defender died, attacker may attack again. Escape: attacker may still move.
            val keepAttack = killedDefender && hasPersist
            val keepMove = hasEscape && (movementLeft[attackerPos] ?: 0f) > MP_EPSILON
            val updatedAttacker = attackerTroop.copy(
                hp = attackerHpAfter,
                readyToMove = keepMove,
                readyToAttack = keepAttack,
            )
            newPlayers[currentPlayerIdx] = attackerPlayer.copy(
                troops = attackerPlayer.troops + (attackerPos to updatedAttacker),
            )
        }

        // Update or remove defender (read fresh in case we just touched the same player; here they're distinct)
        if (defenderHpAfter <= 0) {
            troopActors.remove(defenderPos)?.remove()
            movementLeft.remove(defenderPos)
            raftOriginal.remove(defenderPos)
            newPlayers[defenderPlayerIdx] = defenderPlayer.copy(troops = defenderPlayer.troops - defenderPos)
        } else {
            val updatedDefender = defenderTroop.copy(hp = defenderHpAfter)
            newPlayers[defenderPlayerIdx] = defenderPlayer.copy(
                troops = defenderPlayer.troops + (defenderPos to updatedDefender),
            )
        }

        _game = _game.copy(players = newPlayers)
        syncGame(_game)

        if (attackerHpAfter > 0) refreshTroopLabel(attackerPos)
        if (defenderHpAfter > 0) refreshTroopLabel(defenderPos)

        // After resolving, decide whether to re-arm the attacker for a follow-up action.
        disarmMove()
        val survivor = newPlayers[currentPlayerIdx].troops[attackerPos]
        if (survivor != null && (survivor.readyToAttack || survivor.readyToMove)) {
            armMove(attackerPos)
        } else {
            tileMap.deselect()
        }
        checkWinCondition()
    }

    private fun enemyTargetsInRange(from: Position, range: Int): Set<Position> {
        val width = _game.size.first
        val height = _game.size.second
        val cx = from % width
        val cy = from / width
        val targets = mutableSetOf<Position>()
        for (dy in -range..range) for (dx in -range..range) {
            if (dx == 0 && dy == 0) continue
            if (max(abs(dx), abs(dy)) > range) continue
            val nx = cx + dx
            val ny = cy + dy
            if (nx !in 0 until width || ny !in 0 until height) continue
            val pos = ny * width + nx
            _game.players.forEachIndexed { idx, p ->
                if (idx != currentPlayerIdx && pos in p.troops) targets.add(pos)
            }
        }
        return targets
    }

    /** Replicates the calculator's `Math.round(x + 1e-10)` rounding. */
    private fun safeRound(value: Float): Int =
        kotlin.math.floor((value + 0.5f + EPSILON).toDouble()).toInt()

    // ============================================================
    // Tech research
    // ============================================================

    /** Cost to research [techId] for the active player, given their current city count. */
    fun researchCost(techId: String): Int =
        TechTree.cost(techId, currentPlayer().cities.size)

    /** Is the parent tech unlocked (so this tech becomes researchable at all)? */
    fun isTechAvailable(techId: String): Boolean {
        val node = TechTree.byId(techId) ?: return false
        if (techId in currentUnlockedTechs()) return false
        val parent = node.requires ?: return true
        return parent in currentUnlockedTechs()
    }

    /**
     * Push the canonical "stars right now" value into the coordinator so subsequent affordability
     * checks (recruit, research) see the same number the UI shows.
     */
    fun syncCurrentPlayerStars(stars: Int) {
        val player = currentPlayer()
        if (player.stars == stars) return
        _game = _game.copy(players = _game.players.toMutableList().apply {
            this[currentPlayerIdx] = player.copy(stars = stars)
        })
    }

    /**
     * Apply a server-emitted [GameEffect] to the coordinator's [Game] copy so it tracks
     * population, building changes, stars etc. that the server progressed via `GameEffectList.add`.
     * Without this, any later `syncGame(_game)` (recruit, capture, save) would push the coordinator's
     * stale view back over the server's progress — most visibly: city population resetting to 0
     * every turn, so cities never reach `targetPopulation` and never level up.
     */
    fun mirrorServerEffect(effect: GameEffect) {
        _game = _game.applyMirroredEffect(effect, currentPlayerIdx)
    }

    /** Try to research [techId] for the active player. Returns true on success. */
    fun research(techId: String): Boolean {
        if (!isTechAvailable(techId)) return false
        val cost = researchCost(techId)
        val player = currentPlayer()
        if (player.stars < cost) return false

        playerTechs[currentPlayerIdx].add(techId)
        val updatedPlayer = player.copy(stars = player.stars - cost)
        commit(updatedPlayer)
        gameEffectQueue.tryEmit(GameEffect.UpdateStars(-cost))
        return true
    }

    // ============================================================
    // Turn management
    // ============================================================

    fun onPassTurn() {
        if (gameOverMessage != null) return
        currentPlayerIdx = (currentPlayerIdx + 1) % _game.players.size
        // Only reset troop action flags locally — the server is already correct (it advanced
        // currentPlayerIndex + applied UpdateStars(income) inside its `GameEffectList.add` path)
        // and we mirror its remaining effects on the fly. Calling syncGame here would push the
        // coordinator's stale snapshot back and undo the server's population/star progress.
        val refreshed = _game.players.mapIndexed { idx, player ->
            if (idx == currentPlayerIdx) {
                player.copy(troops = player.troops.mapValues { (_, t) ->
                    t.copy(readyToMove = true, readyToAttack = true)
                })
            } else player
        }
        _game = _game.copy(
            players = refreshed,
            currentPlayerIndex = currentPlayerIdx,
            // Match the server's per-pass-turn bump so saves and UI agree.
            turn = _game.turn + 1,
        )
        autosave()
        disarmMove()

        // Reset MP for whichever player is now active. Old per-turn state is dropped.
        movementLeft.clear()
        arrivedThisTurn.clear()
        currentPlayer().troops.forEach { (pos, troop) -> movementLeft[pos] = troop.movement.toFloat() }
        // Refresh visuals — previous player's troops switch from "greyed self" to "full enemy",
        // and the now-active player's troops snap from "enemy" to "ready self".
        refreshAllTroopLabels()
    }

    // ============================================================
    // Rendering
    // ============================================================

    private fun addTroopActor(pos: Position, ownerIdx: Int) {
        if (!::mapStage.isInitialized) return
        val baseColor = playerColors.getOrNull(ownerIdx) ?: Color.WHITE
        val troop = _game.players[ownerIdx].troops[pos]
        val isOwnTurn = ownerIdx == currentPlayerIdx
        val canAct = troop != null && isOwnTurn && (troop.readyToMove || troop.readyToAttack)
        // Dim used-up units belonging to the current player so the player sees at a glance which
        // troops still have actions left this turn.
        val color = if (isOwnTurn && !canAct && troop != null) baseColor.cpy().mul(GREYED_OUT, GREYED_OUT, GREYED_OUT, 1f) else baseColor
        val text = troopLabelText(troop?.name, troop?.hp)
        val style = Label.LabelStyle(troopFont, color)
        val label = Label(text, style)
        label.setAlignment(Align.center)
        // Critical: the troop label is a purely visual overlay on top of the tile actor — if it
        // were touchable the tile underneath would never receive the click and the action menu
        // wouldn't open when the player taps their unit.
        label.touchable = Touchable.disabled
        val mapWidth = _game.size.first
        val tileOriginX = (pos % mapWidth * HALF_TILE_WIDTH) + (pos / mapWidth * HALF_TILE_WIDTH) + TROOP_TILE_LEFT_OFFSET
        val tileOriginY = (pos / mapWidth * HALF_TILE_HEIGHT) - (pos % mapWidth * HALF_TILE_HEIGHT) + TROOP_TILE_BOTTOM_OFFSET
        label.setBounds(tileOriginX, tileOriginY, TILE_WIDTH_INT.toFloat(), TILE_HEIGHT_INT.toFloat())
        mapStage.addActor(label)
        troopActors[pos] = label
    }

    private fun refreshTroopLabel(pos: Position) {
        troopActors.remove(pos)?.remove()
        val ownerIdx = _game.players.indexOfFirst { it.troops.containsKey(pos) }
        if (ownerIdx >= 0) addTroopActor(pos, ownerIdx)
    }

    private fun refreshAllTroopLabels() {
        val positions = _game.players.flatMap { it.troops.keys }
        positions.forEach(::refreshTroopLabel)
    }

    private fun troopLabelText(name: String?, hp: Int?): String {
        val letter = name?.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        val hpText = hp?.toString() ?: "?"
        return "$letter $hpText"
    }

    // ============================================================
    // Helpers
    // ============================================================

    private fun commit(updatedPlayer: Player) {
        _game = _game.copy(players = _game.players.toMutableList().apply {
            this[currentPlayerIdx] = updatedPlayer
        })
        syncGame(_game)
        autosave()
    }

    /** Persist current game + tech state under [saveId] so the player can resume later. */
    fun autosave() {
        runCatching {
            SaveManager.save(PassAndPlaySave(
                id = saveId,
                createdAt = createdAt,
                updatedAt = System.currentTimeMillis(),
                game = _game,
                playerTechs = playerTechs.map { it.toList() },
            ))
        }
    }

    // ============================================================
    // Movement search — float MP, road = 0.5, forest/mountain off-road = terminal.
    // ============================================================

    private fun dijkstra(
        from: Position,
        troop: Troop,
        mpLeft: Float,
    ): Pair<Map<Position, Float>, Set<Position>> {
        val isRaft = troop.name.equals(RAFT_NAME, ignoreCase = true)
        val occupied = _game.players.flatMap { it.troops.keys }.toSet() - from
        val costs = mutableMapOf(from to 0f)
        // Visited terminals are reachable but cannot be expanded further.
        val reachable = mutableSetOf<Position>()
        // Simple priority queue via a sorted ArrayDeque (small graphs in practice).
        val queue = ArrayDeque<Position>()
        queue.add(from)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val curCost = costs.getValue(cur)
            if (curCost > mpLeft) continue
            val curTile = _game.tiles[cur]
            val curIsCityRoad = curTile.road || curTile.building is Building.City
            // Don't expand from terminal terrain unless we arrived via road.
            val terminalHere = !curIsCityRoad && cur != from &&
                (curTile.terrain == Terrain.FOREST || curTile.terrain == Terrain.MOUNTAIN)
            if (terminalHere) continue
            for (next in neighbours(cur)) {
                if (next in occupied) continue
                val nextTile = _game.tiles[next]
                if (!canTraverse(isRaft, nextTile)) continue
                // A step along the road network is cheap. We count it as a road step if either
                // end of the step is on a road / city (which always counts as a road). That
                // matches "unit on road with movement=1 can traverse 2 tiles" — the first step
                // off the road is 0.5, the second on plain terrain is 1.0 → total 1.5? We
                // actually want 0.5 + 0.5 = 1.0 for 2 hops, so this rule fires only when the
                // *current* tile is a road, mimicking Polytopia's "roads let you keep going".
                val stepCost = if (curIsCityRoad) ROAD_COST else NORMAL_COST
                val newCost = curCost + stepCost
                if (newCost > mpLeft + MP_EPSILON) continue
                val prev = costs[next]
                if (prev == null || newCost < prev) {
                    costs[next] = newCost
                    reachable.add(next)
                    queue.addLast(next)
                }
            }
        }
        return costs to reachable
    }

    private fun reachableCellsFor(from: Position, troop: Troop, mpLeft: Float): Set<Position> {
        val (_, reachable) = dijkstra(from, troop, mpLeft)
        return reachable - from
    }

    private fun canTraverse(isRaft: Boolean, tile: org.youtopia.data.Tile): Boolean {
        val isWater = tile.terrain == Terrain.WATER || tile.terrain == Terrain.OCEAN
        if (isRaft) {
            // Raft can enter water, OR a port (returning to land).
            return isWater || tile.building is Building.Port
        }
        // Land troop: cannot enter water, EXCEPT onto a port tile (where it becomes a raft).
        if (isWater) return tile.building is Building.Port
        return true
    }

    /** Snapshot the original land troop and produce a 'Raft' overlay troop. */
    private fun makeRaft(original: Troop): Troop {
        // Raft: cheap default stats; preserve HP/maxHp from original.
        val raftType = UnitTypes.byName(RAFT_NAME)
        val movement = raftType?.movement ?: RAFT_MOVEMENT
        val range = raftType?.range ?: 1
        val attack = raftType?.attack?.roundToInt() ?: 0
        val defense = raftType?.defense?.roundToInt() ?: 1
        return original.copy(
            name = RAFT_NAME,
            movement = movement,
            range = range,
            attack = attack,
            defense = defense,
        )
    }

    private fun neighbours(pos: Position): List<Position> {
        val width = _game.size.first
        val height = _game.size.second
        val x = pos % width
        val y = pos / width
        return buildList {
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val nx = x + dx
                val ny = y + dy
                if (nx in 0 until width && ny in 0 until height) add(ny * width + nx)
            }
        }
    }

    private fun generateCityName(): String {
        val syllables = listOf("mo", "nu", "ma", "lus", "te", "ro", "ca", "mus", "ica", "lo", "re", "pi", "do", "res")
        val length = 3 + (0..2).random()
        return buildString {
            while (this.length < length) append(syllables.random())
        }.replaceFirstChar { it.uppercaseChar() }
    }

    private companion object {
        const val COMBAT_MULT: Float = 4.5f
        const val EPSILON: Float = 1e-7f
        const val CITY_DEFENCE_BONUS: Float = 1.5f
        const val TROOP_FONT_SCALE: Float = 5f
        // Matches the offsets used by TiledMapActor/TiledMapStage when placing tile actors.
        const val TROOP_TILE_LEFT_OFFSET: Float = 120f
        const val TROOP_TILE_BOTTOM_OFFSET: Float = 178f
        const val NORMAL_COST: Float = 1f
        const val ROAD_COST: Float = 0.5f
        const val MP_EPSILON: Float = 1e-3f
        const val GREYED_OUT: Float = 0.45f
        const val RAFT_NAME: String = "Raft"
        const val RAFT_MOVEMENT: Int = 2
    }
}

