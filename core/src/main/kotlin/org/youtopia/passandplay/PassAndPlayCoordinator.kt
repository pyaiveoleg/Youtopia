package org.youtopia.passandplay

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.scenes.scene2d.Actor
import com.badlogic.gdx.scenes.scene2d.Touchable
import com.badlogic.gdx.scenes.scene2d.ui.Label
import com.badlogic.gdx.scenes.scene2d.ui.Table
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
import org.youtopia.data.Tribe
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
import org.youtopia.server.zipline.requestAvailableTileActions
import org.youtopia.server.zipline.syncGame
import org.youtopia.ui.TiledMapStage
import org.youtopia.ui.UnitIconActor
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
    private val viewerPlayerIdx: Int? = null,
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

    fun currentPlayerColor(): Color = playerColors.getOrNull(currentPlayerIdx) ?: Color.WHITE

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
    private val locallyCommittedEffectKeys: MutableList<String> = mutableListOf()

    /** Once set, the game is over and further interactions are disabled. */
    var gameOverMessage: String? = null
        private set
    var onGameOver: ((String) -> Unit)? = null
    var onShowInfo: ((Troop, Position) -> Unit)? = null
    var onBotAction: ((Position) -> Unit)? = null
    private var fogEnabled: Boolean = true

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
        revealForCurrentPlayer(currentPlayer().troops.keys + currentPlayer().cities.keys, sync = false)
        applyFogForCurrentPlayer()
    }

    fun currentPlayer(): Player = _game.players[currentPlayerIdx]

    fun isFogEnabled(): Boolean = fogEnabled

    fun toggleFog(): Boolean {
        fogEnabled = !fogEnabled
        applyFogForCurrentPlayer()
        return fogEnabled
    }

    // ============================================================
    // TileSelectionHook
    // ============================================================

    override fun extraActionsAt(pos: Position): List<TileExtraAction> {
        if (gameOverMessage != null) return emptyList()
        val actions = mutableListOf<TileExtraAction>()

        // Recruit buttons appear on tiles that are one of the current player's cities AND the tile
        // is unoccupied by any troop.
        if (pos in currentPlayer().cities && _game.players.none { it.troops.containsKey(pos) }) {
            val recruitTribe = currentPlayer().tribe
            val recruitColor = playerColors.getOrNull(currentPlayerIdx) ?: Color.WHITE
            UnitTypes.recruitable().forEach { unit ->
                if (unit.name.equals("raft", ignoreCase = true)) return@forEach
                val state = when {
                    !isUnitUnlocked(unit) -> ExtraActionState.NOT_RESEARCHED
                    currentPlayer().stars < unit.cost -> ExtraActionState.EXPENSIVE
                    else -> ExtraActionState.AVAILABLE
                }
                actions.add(TileExtraAction(
                    label = "Recruit ${unit.name} (${unit.cost}*)",
                    state = state,
                    iconFactory = { UnitIconActor(unit.name, recruitTribe, recruitColor) },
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

        if (ownTroopHere != null && _game.tiles[pos].building is Building.Ruin &&
            (ownTroopHere.readyToMove || ownTroopHere.readyToAttack)
        ) {
            actions.add(TileExtraAction(label = "Examine") {
                examineRuin(pos)
            })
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

        emitLocallyCommittedEffect(GameEffect.UpdateStars(-unitType.cost))
        addTroopActor(cityPos, currentPlayerIdx)
        revealForCurrentPlayer(listOf(cityPos))
        refreshActionHighlights()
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
        val search = dijkstra(from, troop, mpLeftStart)
        val mpUsed = search.costs[to] ?: 0f
        val mpRemaining = (mpLeftStart - mpUsed).coerceAtLeast(0f)
        val travelPath = reconstructPath(search, from, to)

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
        val originalRaftTroop = raftOriginal.remove(from)
        if (originalRaftTroop != null) {
            // Keep the memory keyed by current raft pos.
            raftOriginal[to] = originalRaftTroop
        }

        commit(updatedPlayer)
        revealForCurrentPlayer(travelPath)
        disarmMove()
        tileMap.deselect()
        refreshActionHighlights()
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
        revealForCurrentPlayer(listOf(pos))

        tileMap.deselect()
        checkWinCondition()
        refreshActionHighlights()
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
        recalculateScores()
        syncGame(_game)

        val cell = tileMap.getTilesLayerCell(villagePos)
        cell.buildingObject = null
        cell.addCity(villagePos, newTiles[villagePos].building as Building.City)
        cell.isCity = true
        cell.owner = currentPlayerIdx
        cell.city = villagePos
        mapStage.addCityLabel(villagePos, newCity)

        emitLocallyCommittedEffect(GameEffect.UpdateTerritory(villagePos, territory))
        emitLocallyCommittedEffect(GameEffect.UpdateIncome(newCity.income))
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
        recalculateScores()
        syncGame(_game)

        // Re-skin city cell to new owner.
        val cell = tileMap.getTilesLayerCell(cityPos)
        cell.owner = currentPlayerIdx
        cell.city = cityPos

        emitLocallyCommittedEffect(GameEffect.UpdateTerritory(cityPos, cityData.territory))
        emitLocallyCommittedEffect(GameEffect.UpdateIncome(cityData.income))

        // Track who lost a capital — used by the end-game check.
        if (cityData.isCapital) {
            lostCapitalPlayers.add(ownerIdx)
        }
    }

    private val lostCapitalPlayers: MutableSet<Int> = mutableSetOf()

    private fun examineRuin(pos: Position) {
        val troop = currentPlayer().troops[pos] ?: return
        val tile = _game.tiles[pos]
        if (tile.building !is Building.Ruin) return

        val exhaustedTroop = troop.copy(readyToMove = false, readyToAttack = false)
        val newTiles = _game.tiles.toMutableList()
        newTiles[pos] = tile.copy(building = null)
        _game = _game.copy(
            tiles = newTiles,
            players = _game.players.toMutableList().apply {
                this[currentPlayerIdx] = currentPlayer().copy(
                    troops = currentPlayer().troops + (pos to exhaustedTroop),
                )
            },
        )
        movementLeft.remove(pos)
        recalculateScores()
        syncGame(_game)
        autosave()
        emitLocallyCommittedEffect(GameEffect.DestroyBuilding(pos, underlyingResource = null, underlyingResourceTribe = null))

        val isWaterRuin = tile.terrain == Terrain.WATER || tile.terrain == Terrain.OCEAN
        if (isWaterRuin) {
            replaceTroopFromRuin(pos, "rammer")
        } else {
            when (RuinReward.entries[(pos + _game.turn + currentPlayerIdx) % RuinReward.entries.size]) {
                RuinReward.RESOURCES -> gameEffectQueue.tryEmit(GameEffect.UpdateStars(RUIN_RESOURCE_STARS))
                RuinReward.POPULATION -> {
                    val capital = currentPlayer().cities.entries.firstOrNull { it.value.isCapital }?.key
                        ?: currentPlayer().cities.keys.firstOrNull()
                    if (capital != null) repeat(RUIN_POPULATION) {
                        gameEffectQueue.tryEmit(GameEffect.AddPopulation(from = pos, to = capital))
                    }
                }
                RuinReward.EXPLORER -> revealExactForCurrentPlayer(visibleAround(pos, EXPLORER_REVEAL_RADIUS))
                RuinReward.NEW_FRIENDS -> replaceTroopFromRuin(pos, "swordsman", veteran = true)
            }
        }

        refreshTroopLabel(pos)
        tileMap.deselect()
        refreshActionHighlights()
    }

    private fun replaceTroopFromRuin(pos: Position, unitName: String, veteran: Boolean = false) {
        val unitType = UnitTypes.byName(unitName) ?: return
        val troop = Troop(
            name = unitType.name,
            readyToMove = false,
            readyToAttack = false,
            hp = unitType.hp,
            maxHp = unitType.hp,
            attack = unitType.attack.roundToInt(),
            defense = unitType.defense.roundToInt(),
            range = unitType.range,
            movement = unitType.movement,
            experience = if (veteran) 3 else 0,
            veteranExperience = 3,
            isVeteran = veteran,
            price = unitType.cost,
            city = 0,
            skills = unitType.skills.mapNotNull(Skills::parse),
        )
        _game = _game.copy(players = _game.players.toMutableList().apply {
            this[currentPlayerIdx] = currentPlayer().copy(troops = currentPlayer().troops + (pos to troop))
        })
        recalculateScores()
        syncGame(_game)
        autosave()
    }

    private enum class RuinReward {
        RESOURCES,
        POPULATION,
        EXPLORER,
        NEW_FRIENDS,
    }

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
        val attackerMovesIntoDefenderTile = killedDefender && attackerType.range == 1
        val attackerFinalPos = if (attackerMovesIntoDefenderTile) defenderPos else attackerPos

        val newPlayers = _game.players.toMutableList()

        // Update or remove attacker
        if (attackerHpAfter <= 0) {
            troopActors.remove(attackerPos)?.remove()
            movementLeft.remove(attackerPos)
            raftOriginal.remove(attackerPos)
            newPlayers[currentPlayerIdx] = attackerPlayer.copy(troops = attackerPlayer.troops - attackerPos)
        } else {
            // Persist: if defender died, attacker may attack again. Escape: a rider-style unit
            // may move after a non-lethal hit even if it had already spent movement this turn.
            val keepAttack = killedDefender && hasPersist
            val keepMove = hasEscape && !killedDefender
            val updatedAttacker = attackerTroop.copy(
                hp = attackerHpAfter,
                readyToMove = keepMove,
                readyToAttack = keepAttack,
            )
            newPlayers[currentPlayerIdx] = attackerPlayer.copy(
                troops = (attackerPlayer.troops - attackerPos) + (attackerFinalPos to updatedAttacker),
            )
            if (attackerFinalPos != attackerPos) {
                troopActors.remove(attackerPos)?.remove()
                addTroopActor(attackerFinalPos, currentPlayerIdx)
                arrivedThisTurn.remove(attackerPos)
                arrivedThisTurn.add(attackerFinalPos)
                raftOriginal.remove(attackerPos)?.let { raftOriginal[attackerFinalPos] = it }
            }
            movementLeft.remove(attackerPos)
            if (keepMove) {
                movementLeft[attackerFinalPos] = max(movementLeft[attackerFinalPos] ?: 0f, attackerTroop.movement.toFloat())
            } else {
                movementLeft.remove(attackerFinalPos)
            }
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

        if (attackerHpAfter > 0) refreshTroopLabel(attackerFinalPos)
        if (defenderHpAfter > 0) refreshTroopLabel(defenderPos)
        // After resolving, decide whether to re-arm the attacker for a follow-up action.
        disarmMove()
        val survivor = currentPlayer().troops[attackerFinalPos]
        if (survivor != null && (survivor.readyToAttack || survivor.readyToMove)) {
            armMove(attackerFinalPos)
        } else {
            tileMap.deselect()
        }
        checkWinCondition()
        refreshActionHighlights()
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
            if (pos in effectiveCurrentPlayerFog()) continue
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
        if (consumeLocallyCommittedEffect(effect)) {
            recalculateScores()
            autosave()
            return
        }
        _game = _game.applyMirroredEffect(effect, currentPlayerIdx)
        recalculateScores()
        autosave()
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
        return true
    }

    // ============================================================
    // Bot
    // ============================================================

    fun playBotTurn() {
        if (gameOverMessage != null) return

        recruitForBot()
        var actions = 0
        while (actions < BOT_ACTION_LIMIT) {
            if (gameOverMessage != null) return
            val progressed = captureBestBotTarget() || attackBestBotTarget() || moveBestBotTroop()
            if (!progressed) break
            actions++
        }
        recruitForBot()
        checkWinCondition()
        autosave()
    }

    private fun captureBestBotTarget(): Boolean {
        val target = currentPlayer().troops.keys
            .filter(::canCaptureAt)
            .maxByOrNull(::captureScoreAt)
            ?: return false
        notifyVisibleBotAction(target)
        captureAt(target)
        return true
    }

    private fun attackBestBotTarget(): Boolean {
        val best = currentPlayer().troops.entries
            .filter { (_, troop) -> troop.readyToAttack }
            .flatMap { (from, troop) ->
                enemyTargetsInRange(from, troop.range).map { target -> from to target }
            }
            .maxByOrNull { (from, target) -> attackScore(from, target) }
            ?: return false
        notifyVisibleBotAction(best.second)
        performAttack(best.first, best.second)
        return true
    }

    @Suppress("ReturnCount")
    private fun moveBestBotTroop(): Boolean {
        val candidates = currentPlayer().troops.entries
            .filter { (_, troop) -> troop.readyToMove }
            .flatMap { (from, troop) ->
                val mpLeft = movementLeft[from] ?: troop.movement.toFloat()
                if (mpLeft <= MP_EPSILON) return@flatMap emptyList<BotMove>()
                val search = dijkstra(from, troop, mpLeft)
                search.reachable.map { to ->
                    BotMove(from = from, to = to, score = moveScoreFor(to) - moveScoreFor(from))
                }
            }
        val best = candidates.maxByOrNull { it.score } ?: return false
        if (best.score <= BOT_MIN_MOVE_GAIN) return false
        notifyVisibleBotAction(best.to)
        performMove(best.from, best.to)
        return true
    }

    private fun recruitForBot() {
        val recruitable = UnitTypes.recruitable()
            .filterNot { it.name.equals(RAFT_NAME, ignoreCase = true) }
            .filter(::isUnitUnlocked)
            .sortedByDescending(::unitPower)

        currentPlayer().cities.keys
            .sortedBy { distanceToNearestEnemyCapital(it) }
            .forEach { cityPos ->
                val player = currentPlayer()
                if (_game.players.any { it.troops.containsKey(cityPos) }) return@forEach
            val unit = recruitable.firstOrNull { it.cost <= player.stars } ?: return@forEach
            notifyVisibleBotAction(cityPos)
            recruit(cityPos, unit)
            }
    }

    private fun notifyVisibleBotAction(pos: Position) {
        if (pos in effectiveViewerFog()) return
        onBotAction?.invoke(pos)
        Thread.sleep(BOT_ACTION_PAUSE_MS)
    }

    private fun canCaptureAt(pos: Position): Boolean {
        val troop = currentPlayer().troops[pos] ?: return false
        if (!troop.readyToMove || pos in arrivedThisTurn) return false
        val tile = _game.tiles[pos]
        return pos !in currentPlayer().cities &&
            (tile.building is Building.Village || tile.building is Building.City)
    }

    private fun captureScoreAt(pos: Position): Int {
        val tile = _game.tiles[pos]
        val ownerIdx = _game.players.indexOfFirst { pos in it.cities }
        val city = ownerIdx.takeIf { it >= 0 }?.let { _game.players[it].cities[pos] }
        return when {
            city?.isCapital == true -> 10_000
            tile.building is Building.City -> 2_000
            tile.building is Building.Village -> 800
            else -> 0
        }
    }

    @Suppress("ReturnCount")
    private fun attackScore(attackerPos: Position, defenderPos: Position): Int {
        val attacker = currentPlayer().troops[attackerPos] ?: return Int.MIN_VALUE
        val defenderOwnerIdx = _game.players.indexOfFirst { defenderPos in it.troops }
        if (defenderOwnerIdx < 0 || defenderOwnerIdx == currentPlayerIdx) return Int.MIN_VALUE
        val defenderPlayer = _game.players[defenderOwnerIdx]
        val defender = defenderPlayer.troops[defenderPos] ?: return Int.MIN_VALUE
        val damage = estimateAttackDamage(attacker, defender, defenderPlayer, defenderPos)
        val killBonus = if (defender.hp - damage.first <= 0) 900 else 0
        val capitalBonus = if (defenderPos in defenderPlayer.cities &&
            defenderPlayer.cities[defenderPos]?.isCapital == true
        ) 500 else 0
        return damage.first * 30 - damage.second * 18 + killBonus + capitalBonus + defender.price * 20
    }

    private fun estimateAttackDamage(
        attacker: Troop,
        defender: Troop,
        defenderPlayer: Player,
        defenderPos: Position,
    ): Pair<Int, Int> {
        val attackerType = UnitTypes.byName(attacker.name) ?: return 0 to 0
        val defenderType = UnitTypes.byName(defender.name) ?: return 0 to 0
        val attackForce = attackerType.attack * (attacker.hp.toFloat() / attacker.maxHp.toFloat())
        val defenceBonus = if (defenderPos in defenderPlayer.cities) CITY_DEFENCE_BONUS else 1f
        val defenceForce = defenderType.defense * (defender.hp.toFloat() / defender.maxHp.toFloat()) * defenceBonus
        val total = attackForce + defenceForce
        val attackResult = if (total > 0f) safeRound((attackForce / total) * attackerType.attack * COMBAT_MULT) else 0
        val defenceResult = if (total > 0f) safeRound((defenceForce / total) * defenderType.defense * COMBAT_MULT) else 0
        val skipRetaliation = attackerType.range > 1 ||
            Skills.hasSurprise(attacker.skills) ||
            Skills.hasStiff(defender.skills)
        return attackResult to if (skipRetaliation || defender.hp - attackResult <= 0) 0 else defenceResult
    }

    private fun moveScoreFor(pos: Position): Int {
        val tile = _game.tiles[pos]
        val captureScore = if (canApproachForCapture(pos)) captureScoreAt(pos) else 0
        val enemyCapitalPressure = 700 - distanceToNearestEnemyCapital(pos) * 35
        val enemyCityPressure = 420 - distanceToNearestEnemyCity(pos) * 24
        val homeDefence = 260 - distanceToNearestThreatenedOwnCity(pos) * 18
        val terrainBonus = if (tile.terrain == Terrain.MOUNTAIN) 35 else 0
        return captureScore + enemyCapitalPressure + enemyCityPressure + homeDefence + terrainBonus
    }

    private fun canApproachForCapture(pos: Position): Boolean =
        pos !in currentPlayer().cities &&
            (_game.tiles[pos].building is Building.Village || _game.tiles[pos].building is Building.City)

    private fun distanceToNearestEnemyCapital(pos: Position): Int =
        enemyPlayerIndices()
            .flatMap { idx -> _game.players[idx].cities.filter { it.value.isCapital }.keys }
            .minOfOrNull { distance(pos, it) }
            ?: BOT_FAR_DISTANCE

    private fun distanceToNearestEnemyCity(pos: Position): Int =
        enemyPlayerIndices()
            .flatMap { idx -> _game.players[idx].cities.keys }
            .minOfOrNull { distance(pos, it) }
            ?: BOT_FAR_DISTANCE

    private fun distanceToNearestThreatenedOwnCity(pos: Position): Int {
        val enemyTroops = enemyPlayerIndices().flatMap { idx -> _game.players[idx].troops.keys }
        if (enemyTroops.isEmpty()) return BOT_FAR_DISTANCE
        return currentPlayer().cities.keys
            .filter { cityPos -> enemyTroops.any { distance(cityPos, it) <= BOT_CITY_THREAT_RANGE } }
            .minOfOrNull { distance(pos, it) }
            ?: BOT_FAR_DISTANCE
    }

    private fun enemyPlayerIndices(): List<Int> =
        _game.players.indices.filter { it != currentPlayerIdx && it !in lostCapitalPlayers }

    private fun distance(a: Position, b: Position): Int {
        val width = _game.size.first
        return max(abs(a % width - b % width), abs(a / width - b / width))
    }

    private fun unitPower(unit: UnitType): Float {
        val skillScore = unit.skills.sumOf {
            when (it.lowercase()) {
                "persist" -> 7
                "dash", "escape", "surprise" -> 4
                "fortify" -> 2
                "stiff" -> 1
                else -> 0
            }.toInt()
        }
        return unit.attack * 5f + unit.defense * 3f + unit.hp / 2f +
            unit.movement * 4f + unit.range * 3f + skillScore - unit.cost * 0.35f
    }

    private data class BotMove(
        val from: Position,
        val to: Position,
        val score: Int,
    )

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
        recalculateScores()
        autosave()
        disarmMove()

        // Reset MP for whichever player is now active. Old per-turn state is dropped.
        movementLeft.clear()
        arrivedThisTurn.clear()
        currentPlayer().troops.forEach { (pos, troop) -> movementLeft[pos] = troop.movement.toFloat() }
        revealForCurrentPlayer(currentPlayer().troops.keys + currentPlayer().cities.keys, sync = false)
        applyFogForCurrentPlayer()
        // Refresh visuals — previous player's troops switch from "greyed self" to "full enemy",
        // and the now-active player's troops snap from "enemy" to "ready self".
        refreshAllTroopLabels()
        refreshActionHighlights()
    }

    // ============================================================
    // Rendering
    // ============================================================

    private fun addTroopActor(pos: Position, ownerIdx: Int) {
        if (!::mapStage.isInitialized) return
        if (pos in effectiveViewerFog()) return
        val baseColor = playerColors.getOrNull(ownerIdx) ?: Color.WHITE
        val troop = _game.players[ownerIdx].troops[pos]
        val tribe = _game.players[ownerIdx].tribe
        val isOwnTurn = ownerIdx == currentPlayerIdx
        val canAct = troop != null && isOwnTurn && (troop.readyToMove || troop.readyToAttack)
        // Dim used-up units belonging to the current player so the player sees at a glance which
        // troops still have actions left this turn.
        val color = if (isOwnTurn && !canAct && troop != null) baseColor.cpy().mul(GREYED_OUT, GREYED_OUT, GREYED_OUT, 1f) else baseColor
        val actor = troopVisualActor(troop, tribe, color)
        // Critical: the troop label is a purely visual overlay on top of the tile actor — if it
        // were touchable the tile underneath would never receive the click and the action menu
        // wouldn't open when the player taps their unit.
        actor.touchable = Touchable.disabled
        val mapWidth = _game.size.first
        val tileOriginX = (pos % mapWidth * HALF_TILE_WIDTH) + (pos / mapWidth * HALF_TILE_WIDTH) + TROOP_TILE_LEFT_OFFSET
        val tileOriginY = (pos / mapWidth * HALF_TILE_HEIGHT) - (pos % mapWidth * HALF_TILE_HEIGHT) + TROOP_TILE_BOTTOM_OFFSET
        actor.setBounds(tileOriginX, tileOriginY, TILE_WIDTH_INT.toFloat(), TILE_HEIGHT_INT.toFloat())
        mapStage.addActor(actor)
        troopActors[pos] = actor
    }

    private fun troopVisualActor(troop: Troop?, tribe: Tribe, color: Color): Actor {
        if (troop == null) {
            val style = Label.LabelStyle(troopFont, color)
            return Label(troopLabelText(null, null), style).apply {
                setAlignment(Align.center)
            }
        }

        return Table().apply {
            center()
            add(UnitIconActor(troop.name, tribe, color)).size(TROOP_IMAGE_SIZE)
            row()
            add(Label(troop.hp.toString(), Label.LabelStyle(troopFont, color)).apply {
                setAlignment(Align.center)
            }).width(TROOP_IMAGE_SIZE).height(TROOP_HP_LABEL_HEIGHT)
        }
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

    private fun revealForCurrentPlayer(origins: Iterable<Position>, sync: Boolean = true) {
        if (revealForPlayer(currentPlayerIdx, origins) && sync) {
            syncGame(_game)
            autosave()
        }
        applyFogForCurrentPlayer()
    }

    private fun revealExactForCurrentPlayer(positions: Set<Position>) {
        val player = currentPlayer()
        val newFog = player.fog - positions
        if (newFog == player.fog) return
        _game = _game.copy(players = _game.players.toMutableList().apply {
            this[currentPlayerIdx] = player.copy(fog = newFog)
        })
        recalculateScores()
        syncGame(_game)
        autosave()
        applyFogForCurrentPlayer()
    }

    @Suppress("ReturnCount")
    private fun revealForPlayer(playerIdx: Int, origins: Iterable<Position>): Boolean {
        val player = _game.players[playerIdx]
        if (player.fog.isEmpty()) return false
        val revealed = origins.flatMap { visibleAround(it, visibilityRadiusAt(it)) }.toSet()
        val newFog = player.fog - revealed
        if (newFog == player.fog) return false
        _game = _game.copy(players = _game.players.toMutableList().apply {
            this[playerIdx] = player.copy(fog = newFog)
        })
        recalculateScores()
        return true
    }

    private fun applyFogForCurrentPlayer() {
        if (!::tileMap.isInitialized || !::mapStage.isInitialized) return
        val fog = effectiveViewerFog()
        tileMap.setFog(fog)
        mapStage.setVisiblePositions(allPositions() - fog)
        refreshAllTroopLabels()
        refreshActionHighlights()
    }

    private fun refreshActionHighlights() {
        if (!::tileMap.isInitialized) return
        if (gameOverMessage != null || viewerPlayerIdx != null && viewerPlayerIdx != currentPlayerIdx) {
            tileMap.clearActionHighlights()
            return
        }
        val fog = effectiveViewerFog()
        val activeUnits = currentPlayer().troops
            .filter { (pos, troop) -> pos !in fog && (troop.readyToMove || troop.readyToAttack) }
            .keys
        val recruitCities = currentPlayer().cities.keys.filter { pos ->
            pos !in fog && _game.players.none { it.troops.containsKey(pos) } && canRecruitAt(pos)
        }
        val availableTileActions = currentPlayer().cities.values
            .flatMap { it.territory }
            .filter { pos -> pos !in fog && pos in _game.tiles.indices }
            .filter { pos ->
                requestAvailableTileActions(pos).any { action ->
                    transformAvailability(action) == TileActionAvailability.AVAILABLE
                }
            }
        tileMap.setActionHighlights((activeUnits + recruitCities + availableTileActions).toSet())
    }

    private fun canRecruitAt(pos: Position): Boolean =
        pos in currentPlayer().cities &&
            UnitTypes.recruitable()
                .filterNot { it.name.equals(RAFT_NAME, ignoreCase = true) }
                .any { isUnitUnlocked(it) && currentPlayer().stars >= it.cost }

    private fun viewerFog(): Set<Position> {
        val viewerIdx = viewerPlayerIdx ?: currentPlayerIdx
        return _game.players.getOrNull(viewerIdx)?.fog ?: currentPlayer().fog
    }

    private fun effectiveViewerFog(): Set<Position> =
        if (fogEnabled) viewerFog() else emptySet()

    private fun effectiveCurrentPlayerFog(): Set<Position> =
        if (fogEnabled) currentPlayer().fog else emptySet()

    private fun visibilityRadiusAt(pos: Position): Int =
        if (_game.tiles[pos].terrain == Terrain.MOUNTAIN) MOUNTAIN_VISIBILITY_RADIUS else NORMAL_VISIBILITY_RADIUS

    private fun visibleAround(center: Position, radius: Int): Set<Position> {
        val width = _game.size.first
        val height = _game.size.second
        val cx = center % width
        val cy = center / width
        return buildSet {
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val nx = cx + dx
                val ny = cy + dy
                if (nx in 0 until width && ny in 0 until height) add(ny * width + nx)
            }
        }
    }

    private fun allPositions(): Set<Position> = (0..<_game.size.first * _game.size.second).toSet()

    // ============================================================
    // Helpers
    // ============================================================

    private fun commit(updatedPlayer: Player) {
        _game = _game.copy(players = _game.players.toMutableList().apply {
            this[currentPlayerIdx] = updatedPlayer
        })
        recalculateScores()
        syncGame(_game)
        autosave()
    }

    private fun recalculateScores() {
        _game = _game.withRecalculatedScores(playerTechs.map { it.toSet() })
    }

    private fun emitLocallyCommittedEffect(effect: GameEffect) {
        locallyCommittedEffectKeys += effect.localMirrorKey()
        gameEffectQueue.tryEmit(effect)
    }

    private fun consumeLocallyCommittedEffect(effect: GameEffect): Boolean {
        val idx = locallyCommittedEffectKeys.indexOf(effect.localMirrorKey())
        if (idx < 0) return false
        locallyCommittedEffectKeys.removeAt(idx)
        return true
    }

    private fun GameEffect.localMirrorKey(): String = when (this) {
        is GameEffect.UpdateStars -> "stars:$delta"
        is GameEffect.UpdateIncome -> "income:$delta"
        is GameEffect.UpdateTerritory -> "territory:$city:${territory.sorted().joinToString(",")}"
        is GameEffect.DestroyBuilding -> "destroy:$cell"
        else -> toString()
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

    private data class MoveSearch(
        val costs: Map<Position, Float>,
        val reachable: Set<Position>,
        val previous: Map<Position, Position>,
    )

    @Suppress("CyclomaticComplexMethod")
    private fun dijkstra(
        from: Position,
        troop: Troop,
        mpLeft: Float,
    ): MoveSearch {
        val isRaft = troop.name.equals(RAFT_NAME, ignoreCase = true)
        val occupied = _game.players.flatMap { it.troops.keys }.toSet() - from
        val costs = mutableMapOf(from to 0f)
        val previous = mutableMapOf<Position, Position>()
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
                if (next in effectiveCurrentPlayerFog()) continue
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
                    previous[next] = cur
                    if (next !in occupied) reachable.add(next)
                    queue.addLast(next)
                }
            }
        }
        return MoveSearch(costs, reachable, previous)
    }

    private fun reachableCellsFor(from: Position, troop: Troop, mpLeft: Float): Set<Position> {
        return dijkstra(from, troop, mpLeft).reachable - from
    }

    private fun reconstructPath(search: MoveSearch, from: Position, to: Position): List<Position> {
        if (from == to) return listOf(from)
        val path = mutableListOf(to)
        var cur = to
        while (cur != from) {
            cur = search.previous[cur] ?: return listOf(from, to)
            path.add(cur)
        }
        return path.asReversed()
    }

    @Suppress("ReturnCount")
    private fun canTraverse(isRaft: Boolean, tile: org.youtopia.data.Tile): Boolean {
        val isWater = tile.terrain == Terrain.WATER || tile.terrain == Terrain.OCEAN
        if (isRaft) {
            // Raft can enter water, OR a port (returning to land).
            return isWater || tile.building is Building.Port
        }
        // Land troop: cannot enter water, EXCEPT onto a port tile (where it becomes a raft).
        if (isWater) return tile.building is Building.Port
        if (tile.terrain == Terrain.MOUNTAIN && "climbing" !in currentUnlockedTechs()) return false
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
        const val TROOP_IMAGE_SIZE: Float = 235f
        const val TROOP_HP_LABEL_HEIGHT: Float = 60f
        // Matches the offsets used by TiledMapActor/TiledMapStage when placing tile actors.
        const val TROOP_TILE_LEFT_OFFSET: Float = 120f
        const val TROOP_TILE_BOTTOM_OFFSET: Float = 178f
        const val NORMAL_COST: Float = 1f
        const val ROAD_COST: Float = 0.5f
        const val NORMAL_VISIBILITY_RADIUS: Int = 1
        const val MOUNTAIN_VISIBILITY_RADIUS: Int = 2
        const val MP_EPSILON: Float = 1e-3f
        const val GREYED_OUT: Float = 0.45f
        const val BOT_ACTION_LIMIT: Int = 80
        const val BOT_MIN_MOVE_GAIN: Int = 4
        const val BOT_FAR_DISTANCE: Int = 1000
        const val BOT_CITY_THREAT_RANGE: Int = 5
        const val BOT_ACTION_PAUSE_MS: Long = 450L
        const val RUIN_RESOURCE_STARS: Int = 10
        const val RUIN_POPULATION: Int = 3
        const val EXPLORER_REVEAL_RADIUS: Int = 5
        const val RAFT_NAME: String = "Raft"
        const val RAFT_MOVEMENT: Int = 2
    }
}
