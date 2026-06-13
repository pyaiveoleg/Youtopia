package org.youtopia.map

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.TextureRegion
import com.badlogic.gdx.maps.tiled.TiledMap
import com.badlogic.gdx.maps.tiled.TiledMapTileLayer
import com.badlogic.gdx.maps.tiled.objects.TiledMapTileMapObject
import com.badlogic.gdx.maps.tiled.tiles.StaticTiledMapTile
import com.badlogic.gdx.scenes.scene2d.Actor
import com.badlogic.gdx.scenes.scene2d.Touchable
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.badlogic.gdx.utils.Align
import kotlinx.coroutines.flow.MutableSharedFlow
import ktx.actors.onClick
import ktx.scene2d.container
import ktx.scene2d.horizontalGroup
import ktx.scene2d.imageButton
import ktx.scene2d.label
import ktx.scene2d.scene2d
import ktx.scene2d.table
import org.youtopia.data.Building
import org.youtopia.data.GameEffect
import org.youtopia.data.Position
import org.youtopia.data.Terrain
import org.youtopia.data.Tile
import org.youtopia.data.TileAction
import org.youtopia.data.TileActionAvailability
import org.youtopia.server.zipline.performTileAction
import org.youtopia.server.zipline.requestAvailableTileActions
import org.youtopia.ui.ButtonImage
import org.youtopia.ui.priceOf
import org.youtopia.utils.Ref
import org.youtopia.utils.getResourceAtlasName
import org.youtopia.utils.getTerrainAtlasName
import org.youtopia.utils.image
import org.youtopia.utils.tilesAtlas

/**
 * Hook for plugging in extra interaction logic (currently used by pass-and-play to add Recruit /
 * Move / Capture buttons to the bottom sheet, to intercept tile clicks when a unit is in movement
 * mode, and to downgrade action availability for tech-gated actions).
 */
interface TileSelectionHook {
    /** Extra buttons to append to the bottom sheet of `pos`. */
    fun extraActionsAt(pos: Position): List<TileExtraAction> = emptyList()

    /**
     * Called before the default tile-selection logic runs. Return `true` to swallow the click
     * entirely (e.g. consumed by movement mode). The default returns `false`, letting normal
     * selection proceed.
     */
    fun interceptTileClick(pos: Position): Boolean = false

    /**
     * Lets the hook downgrade an action's availability (e.g. mark it [TileActionAvailability.NOT_RESEARCHED]
     * when its tech requirement isn't unlocked yet). The default is identity.
     */
    fun transformAvailability(action: TileAction): TileActionAvailability = action.availability

    /** Fired after the default selection logic has finished (selection cell drawn, bottom sheet built). */
    fun onTileSelected(pos: Position) {}

    /** Fired when the current selection is cleared (tile deselected or replaced). */
    fun onTileDeselected() {}
}

enum class ExtraActionState { AVAILABLE, EXPENSIVE, NOT_RESEARCHED }

data class TileExtraAction(
    val label: String,
    val state: ExtraActionState = ExtraActionState.AVAILABLE,
    val iconFactory: (() -> Actor)? = null,
    val onClick: () -> Unit,
)

@Suppress("TooManyFunctions")
class SelectableTiledMap(
    gameTiles: List<Tile>,
    private val gameSize: Pair<Int, Int>,
    private val gameEffectQueue: MutableSharedFlow<GameEffect>,
    private val bottomButtons: Table,
    private val shouldHandleInput: Ref<Boolean>,
    val playerColors: List<Color> = listOf(Color.BLUE),
    private val hook: TileSelectionHook = object : TileSelectionHook {},
) : TiledMap() {

    private var selectedTile: Pair<Int, Int>? = null

    private val tilesLayer get() = layers[TILES_LAYER_NAME] as TiledMapTileLayer
    private val actionLayer get() = layers[ACTION_LAYER_NAME] as TiledMapTileLayer
    private val selectionLayer get() = layers[SELECTION_LAYER_NAME] as TiledMapTileLayer

    init {
        addTilesLayer(gameTiles)
        addActionLayer()
        addSelectionLayer()
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun addTilesLayer(gameTiles: List<Tile>) {
        val cityPositions = mutableListOf<Position>()
        val tilesLayer = TiledMapTileLayer(gameSize.first, gameSize.second, TILE_WIDTH_INT, TILE_HEIGHT_INT)
        tilesLayer.name = TILES_LAYER_NAME
        layers.add(tilesLayer)
        for (position in 0..<gameSize.first * gameSize.second) {
            val x = position % gameSize.first
            val y = position / gameSize.first
            val tile = gameTiles[position]
            val cell = GameCell(
                StaticTiledMapTile(tilesAtlas.findRegion(getTerrainAtlasName(tile.terrain, tile.tribe, position, gameSize))),
                x,
                y,
                mapWidth = gameSize.first,
            )
            cell.addFog(position)
            tilesLayer.setCell(x, y, cell)

            when (tile.terrain) {
                Terrain.FOREST -> {
                    cell.addTerrain(position, "forest_${tile.tribe.name.lowercase()}")
                }
                Terrain.MOUNTAIN -> {
                    cell.addTerrain(position, "mountain_${tile.tribe.name.lowercase()}")
                }
                else -> Unit
            }

            tile.resource?.let {
                cell.addResource(position, getResourceAtlasName(it, tile.tribe))
            }

            tile.building?.let {
                when (it) {
                    is Building.City -> {
                        cell.addCity(position, it)
                        cell.addPath(position, 8, Path.ROAD)
                        cell.isRoad = true
                        cityPositions.add(position)
                    }

                    is Building.Market -> {
                        cell.addMarket(position, it)
                    }

                    is Building.Lighthouse -> {
                        cell.addLighthouse(position, it)
                    }

                    else -> {
                        cell.addBuilding(position, it)
                    }
                }
            }

            tile.owner?.let { owner ->
                val borderColor = playerColors.getOrNull(owner) ?: Color.BLUE
                if (x == 0 || gameTiles[position - 1].owner != owner) {
                    cell.addBorderMapObject(position, BorderDirection.TOP_LEFT, borderColor)
                }
                if ((position + 1) % gameSize.first == 0 || gameTiles[position + 1].owner != owner) {
                    cell.addBorderMapObject(position, BorderDirection.BOTTOM_RIGHT, borderColor)
                }
                if (y == 0 || gameTiles[position - gameSize.first].owner != owner) {
                    cell.addBorderMapObject(position, BorderDirection.BOTTOM_LEFT, borderColor)
                }
                if (y == gameSize.second - 1 || gameTiles[position + gameSize.first].owner != owner) {
                    cell.addBorderMapObject(position, BorderDirection.TOP_RIGHT, borderColor)
                }
            }
        }

        cityPositions.forEach { cityPos ->
            for (neighbour in neighbours(cityPos, gameSize) + cityPos) {
                getTilesLayerCell(neighbour).apply {
                    city = cityPos
                    owner = gameTiles[neighbour].owner ?: 0
                }
            }
        }
    }

    private fun addSelectionLayer() {
        val selectionLayer = TiledMapTileLayer(gameSize.first, gameSize.second, TILE_WIDTH_INT, TILE_HEIGHT_INT)
        selectionLayer.name = SELECTION_LAYER_NAME
        layers.add(selectionLayer)
    }

    private fun addActionLayer() {
        val actionLayer = TiledMapTileLayer(gameSize.first, gameSize.second, TILE_WIDTH_INT, TILE_HEIGHT_INT)
        actionLayer.name = ACTION_LAYER_NAME
        layers.add(actionLayer)
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount")
    fun select(x: Int, y: Int) {
        val clickedPos = x + y * gameSize.first
        if (getTilesLayerCell(clickedPos).isFogged) return
        if (hook.interceptTileClick(clickedPos)) return
        selectedTile?.let {
            selectionLayer.setCell(it.first, it.second, null)
            if (selectedTile == x to y) {
                selectedTile = null
                bottomButtons.clearChildren()
                hook.onTileDeselected()
                return
            }
        }
        val pos = x + y * gameSize.first
        val cell = GameCell(tile = StaticTiledMapTile(tilesAtlas.findRegion("selection_active")), x, y, gameSize.first)
        val borderTile = StaticTiledMapTile(tilesAtlas.findRegion("city_border"))
        val borderTileFlipped = StaticTiledMapTile(TextureRegion(tilesAtlas.findRegion("city_border")).apply {
            flip(true, false)
        })
        val borderColor = Color.valueOf("0199FE")
        if (getTilesLayerCell(x + y * gameSize.first).isCity) {
            for (territory in round(pos, 2, gameSize)) {
                if (getTilesLayerCell(territory).city != pos) continue
                val xOffset = (territory % gameSize.first * HALF_TILE_WIDTH) + (territory / gameSize.first * HALF_TILE_WIDTH)
                val yOffset = (territory / gameSize.first * HALF_TILE_HEIGHT) - (territory % gameSize.first * HALF_TILE_HEIGHT)
                if (territory % gameSize.first == 0 || getTilesLayerCell(territory - 1).city != pos) {
                    cell.buildingPartObjects.add(TiledMapTileMapObject(borderTile, false, false).apply {
                        this.x = xOffset + 120
                        this.y = yOffset + 328
                        properties.put("color", borderColor)
                    })
                }
                if (territory % gameSize.first == gameSize.first - 1 || getTilesLayerCell(territory + 1).city != pos) {
                    cell.buildingPartObjects.add(TiledMapTileMapObject(borderTile, false, false).apply {
                        this.x = xOffset + 120 + HALF_TILE_WIDTH
                        this.y = yOffset + 174
                        properties.put("color", borderColor)
                    })
                }
                if (territory / gameSize.first == 0 || getTilesLayerCell(territory - gameSize.first).city != pos) {
                    // flip doesn't work here for some reason :/
                    cell.buildingPartObjects.add(TiledMapTileMapObject(borderTileFlipped, false, false).apply {
                        this.x = xOffset + 120
                        this.y = yOffset + 144 + 30
                        properties.put("color", borderColor)
                    })
                }
                if (territory / gameSize.first == gameSize.second - 1 || getTilesLayerCell(territory + gameSize.first).city != pos) {
                    cell.buildingPartObjects.add(TiledMapTileMapObject(borderTileFlipped, false, false).apply {
                        this.x = xOffset + 120 + HALF_TILE_WIDTH
                        this.y = yOffset + 298 + 30
                        properties.put("color", borderColor)
                    })
                }
            }
        }
        selectionLayer.setCell(x, y, cell)
        bottomButtons.clearChildren()
        // Wrap the action row in a scroll pane so it can't push the screen edge if the player
        // selects a tile with many actions (e.g. a city with many recruitable units).
        val pane = ScrollPane(bottomSheet(pos)).apply {
            setScrollingDisabled(false, true)
            fadeScrollBars = false
            setOverscroll(false, false)
        }
        bottomButtons.add(pane).maxWidth(com.badlogic.gdx.Gdx.graphics.width.toFloat() - 40f)

        selectedTile = x to y
        hook.onTileSelected(pos)
    }

    fun deselect() {
        selectedTile?.let {
            selectionLayer.setCell(it.first, it.second, null)
        }
        selectedTile = null
        bottomButtons.clearChildren()
        hook.onTileDeselected()
    }

    /** Clear the selection-layer cell at a single position. Used by movement-mode highlights. */
    fun clearSelectionCellAt(pos: Position) {
        selectionLayer.setCell(pos % gameSize.first, pos / gameSize.first, null)
    }

    fun setActionHighlights(positions: Set<Position>, regionName: String = "selection_active") {
        clearActionHighlights()
        positions.forEach { pos ->
            val x = pos % gameSize.first
            val y = pos / gameSize.first
            actionLayer.setCell(x, y, GameCell(
                tile = StaticTiledMapTile(tilesAtlas.findRegion(regionName)),
                x = x,
                y = y,
                mapWidth = gameSize.first,
            ))
        }
    }

    fun clearActionHighlights() {
        for (x in 0..<gameSize.first) {
            for (y in 0..<gameSize.second) {
                actionLayer.setCell(x, y, null)
            }
        }
    }

    fun getTilesLayerCell(pos: Position) = tilesLayer.getCell(pos % gameSize.first, pos / gameSize.first) as GameCell

    fun isFogged(pos: Position): Boolean = getTilesLayerCell(pos).isFogged

    fun setFog(fog: Set<Position>) {
        for (position in 0..<gameSize.first * gameSize.second) {
            getTilesLayerCell(position).isFogged = position in fog
        }
        deselect()
    }

    @Suppress("LongMethod")
    private fun bottomSheet(
        pos: Position,
    ) = scene2d.horizontalGroup {
        requestAvailableTileActions(pos).forEach { action ->
            val finalAvail = hook.transformAvailability(action)
            val price = priceOf(action)
            val labelText = buildString {
                append(if (finalAvail == TileActionAvailability.NOT_RESEARCHED) "${action.name} (locked)" else action.name)
                if (price != null && price > 0) append(" ($price*)")
            }
            table {
                horizontalGroup {
                    padLeft(10f)
                    padRight(10f)
                    when (finalAvail) {
                        TileActionAvailability.AVAILABLE -> imageButton("button_available") {
                            onClick {
                                if (!shouldHandleInput.value) return@onClick
                                selectedTile?.let {
                                    selectionLayer.setCell(
                                        it.first,
                                        it.second,
                                        null,
                                    )
                                    selectedTile = null
                                    bottomButtons.clearChildren()
                                    performTileAction(
                                        it.first + it.second * gameSize.first,
                                        action,
                                    ).forEach { gameEffect ->
                                        gameEffectQueue.tryEmit(gameEffect)
                                    }
                                }
                            }
                        }.apply { add(ButtonImage(action.image())) }
                        TileActionAvailability.NOT_ENOUGH_RESOURCES,
                        TileActionAvailability.NOT_RESEARCHED ->
                            imageButton("button_expensive").apply { add(ButtonImage(action.image())) }
                    }
                }
                row()
                container {
                    prefWidth(200f)
                    prefHeight(80f)
                    center()
                    label(labelText) {
                        wrap = true
                        setAlignment(Align.top, Align.center)
                    }
                }
            }
        }
        hook.extraActionsAt(pos).forEach { extra ->
            table {
                padLeft(10f)
                padRight(10f)
                val button = when (extra.state) {
                    ExtraActionState.AVAILABLE -> imageButton("button_available") {
                        onClick {
                            if (!shouldHandleInput.value) return@onClick
                            extra.onClick()
                        }
                    }
                    ExtraActionState.EXPENSIVE,
                    ExtraActionState.NOT_RESEARCHED -> imageButton("button_expensive")
                }
                extra.iconFactory?.invoke()?.let { icon ->
                    icon.touchable = Touchable.disabled
                    button.add(icon).size(ButtonImage.BUTTON_ICON_SIZE)
                }
                row()
                container {
                    prefWidth(220f)
                    prefHeight(80f)
                    center()
                    label(if (extra.state == ExtraActionState.NOT_RESEARCHED) "${extra.label} (locked)" else extra.label) {
                        wrap = true
                        setAlignment(Align.top, Align.center)
                    }
                }
            }
        }
    }

    /** Internal helper used by [TileSelectionHook] implementations to draw move-mode highlights. */
    fun setSelectionCell(pos: Position, regionName: String) {
        val x = pos % gameSize.first
        val y = pos / gameSize.first
        selectionLayer.setCell(x, y, GameCell(
            tile = StaticTiledMapTile(tilesAtlas.findRegion(regionName)),
            x = x,
            y = y,
            mapWidth = gameSize.first,
        ))
    }

    /** Clear all cells from the selection layer (highlight overlay). */
    fun clearSelectionLayer() {
        for (x in 0..<gameSize.first) {
            for (y in 0..<gameSize.second) {
                selectionLayer.setCell(x, y, null)
            }
        }
    }

    companion object {
        private const val TILES_LAYER_NAME = "tiles"
        private const val ACTION_LAYER_NAME = "actions"
        private const val SELECTION_LAYER_NAME = "selection"

        private fun circle(center: Int, radius: Int, mapSize: Pair<Int, Int>): Set<Int> = buildSet {
            val (width, height) = mapSize
            val row = center / width
            val column = center % width
            val bottomY = row - radius
            if (bottomY in 0..<height) {
                for (x in column - radius..<column + radius) {
                    if (x in 0..<width) add(bottomY * width + x)
                }
            }
            val topY = row + radius
            if (topY in 0..<height) {
                for (x in column + radius downTo column - radius + 1) {
                    if (x in 0..<width) add(topY * width + x)
                }
            }
            val leftX = column - radius
            if (leftX in 0..<width) {
                for (y in row + radius downTo row - radius + 1) {
                    if (y in 0..<height) add(y * width + leftX)
                }
            }
            val rightX = column + radius
            if (rightX in 0..<width) {
                for (y in row - radius..<row + radius) {
                    if (y in 0..<height) add(y * width + rightX)
                }
            }
        }

        fun round(center: Int, radius: Int, mapSize: Pair<Int, Int>): List<Int> = (1..radius).flatMap {
            circle(center, it, mapSize)
        } + center

        private fun neighbours(position: Position, size: Pair<Int, Int>): List<Position> = buildList {
            val notFirstColumn = position % size.first > 0
            val notLastColumn = position % size.first != size.first - 1
            val notFirstRow = position / size.first != 0
            val notLastRow = position / size.first != size.second - 1
            if (notFirstColumn) add(position - 1)
            if (notLastColumn) add(position + 1)
            if (notFirstRow) add(position - size.first)
            if (notLastRow) add(position + size.first)
            if (notFirstRow && notFirstColumn) add(position - size.first - 1)
            if (notFirstRow && notLastColumn) add(position - size.first + 1)
            if (notLastRow && notFirstColumn) add(position + size.first - 1)
            if (notLastRow && notLastColumn) add(position + size.first + 1)
        }
    }
}
