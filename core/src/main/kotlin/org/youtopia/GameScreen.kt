package org.youtopia

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.InputMultiplexer
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.OrthographicCamera
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.graphics.glutils.ShapeRenderer
import com.badlogic.gdx.maps.tiled.TiledMapRenderer
import com.badlogic.gdx.math.Rectangle
import com.badlogic.gdx.scenes.scene2d.Stage
import com.badlogic.gdx.utils.Scaling
import com.badlogic.gdx.utils.viewport.ScalingViewport
import com.badlogic.gdx.utils.viewport.ScreenViewport
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import ktx.app.KtxScreen
import ktx.assets.disposeSafely
import ktx.async.KtxAsync
import ktx.graphics.use
import ktx.scene2d.Scene2DSkin
import org.youtopia.effects.renderGameEffect
import org.youtopia.input.CameraController
import org.youtopia.input.CombiningInputMultiplexer
import org.youtopia.map.CULLING_BORDER
import org.youtopia.map.HALF_TILE_HEIGHT
import org.youtopia.map.HALF_TILE_WIDTH
import org.youtopia.map.IsometricMapRenderer
import org.youtopia.map.SelectableTiledMap
import org.youtopia.data.Game
import org.youtopia.data.GameEffect
import org.youtopia.data.GeneralAction
import org.youtopia.data.Building
import org.youtopia.data.Position
import org.youtopia.data.Tribe
import org.youtopia.map.TileSelectionHook
import org.youtopia.passandplay.PassAndPlayCoordinator
import org.youtopia.passandplay.PassAndPlaySave
import org.youtopia.passandplay.SaveManager
import org.youtopia.passandplay.TechTree
import org.youtopia.passandplay.splitGameForPassAndPlay
import org.youtopia.server.zipline.generateGame
import org.youtopia.server.zipline.performGeneralAction
import org.youtopia.server.zipline.syncGame
import org.youtopia.ui.CityLabel
import org.youtopia.ui.TiledMapStage
import org.youtopia.ui.UiStage
import org.youtopia.ui.bottomButtons
import org.youtopia.ui.defaultSkin
import org.youtopia.utils.Ref
import kotlin.math.abs

@Suppress("TooManyFunctions")
internal class GameScreen(
    private val main: Main,
    private val isPassAndPlay: Boolean = false,
    private val isBotGame: Boolean = false,
    private val mapSide: Int = DEFAULT_MAP_SIDE,
    private val mapChoice: MapChoice = MapChoice.generated(MapType.DEFAULT),
    private val p1Tribe: Tribe = Tribe.IMPERIUS,
    private val p2Tribe: Tribe = Tribe.IMPERIUS,
    private val savedGame: PassAndPlaySave? = null,
) : KtxScreen {

    private val game: Game = run {
        if (savedGame != null) {
            // Resuming: push the saved state straight to the server, skip generation/split.
            syncGame(savedGame.game)
            savedGame.game
        } else {
            val initial = mapChoice.customMap?.toGame(p1Tribe)
                ?: generateGame(mapSide to mapSide).withMapType(mapChoice.mapType ?: MapType.DEFAULT)
            val configured = if (isPassAndPlay || isBotGame) {
                splitGameForPassAndPlay(
                    initial,
                    p1Tribe,
                    p2Tribe,
                    p2StartingStarBonus = if (isBotGame) BOT_STARTING_STAR_BONUS else 0,
                    p2Name = if (isBotGame) BOT_PLAYER_NAME else "Player2",
                )
            } else {
                initial.withSinglePlayerTribe(p1Tribe)
            }
            if (configured != initial || mapChoice.customMap != null) syncGame(configured)
            configured
        }
    }

    private val playerColors: List<Color> = game.players.map { it.color.toGdxColor() }

    private val gameEffectQueue = MutableSharedFlow<GameEffect>(
        extraBufferCapacity = Int.MAX_VALUE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val passAndPlayCoordinator: PassAndPlayCoordinator? = if (isPassAndPlay || isBotGame) {
        PassAndPlayCoordinator(
            initialGame = game,
            gameEffectQueue = gameEffectQueue,
            playerColors = playerColors,
            viewerPlayerIdx = if (isBotGame) HUMAN_PLAYER_INDEX else null,
            saveId = savedGame?.id ?: SaveManager.newId(),
            initialTechs = savedGame?.playerTechs?.map { it.toSet() }
                ?: game.players.map { TechTree.startingTechsFor(it.tribe) },
            createdAt = savedGame?.createdAt ?: System.currentTimeMillis(),
        )
    } else null

    private val tileSelectionHook: TileSelectionHook =
        passAndPlayCoordinator ?: object : TileSelectionHook {}

    private var currentPlayerIdx: Int = game.currentPlayerIndex
    private val playerStars: IntArray = game.players.map { it.stars }.toIntArray()
    private val playerIncome: IntArray = game.players.map { it.income }.toIntArray()
    private val playerScore: IntArray = game.players.map { it.score }.toIntArray()

    private val batch by lazy { SpriteBatch() }

    private val camera by lazy { OrthographicCamera() }

    private val viewport by lazy { ScalingViewport(
        Scaling.fit,
        Gdx.graphics.width.toFloat(),
        Gdx.graphics.height.toFloat(),
        camera,
    ) }

    private val uiViewport by lazy { ScreenViewport() }

    private val score by lazy { MutableStateFlow(playerScore[currentPlayerIdx]) }
    private val stars by lazy { MutableStateFlow(playerStars[currentPlayerIdx]) }
    private val income by lazy { MutableStateFlow(playerIncome[currentPlayerIdx]) }
    private val turn by lazy { MutableStateFlow(game.turn) }

    private val tileMap: SelectableTiledMap by lazy { SelectableTiledMap(
        game.tiles,
        game.size,
        gameEffectQueue,
        bottomButtons,
        shouldHandleInput,
        playerColors,
        tileSelectionHook,
    ) }

    private val renderer: TiledMapRenderer by lazy { IsometricMapRenderer(tileMap, batch) }

    private val font by lazy { BitmapFont() }

    private val cityLabels by lazy { mutableMapOf<Position, CityLabel>() }

    private val mapStage: Stage by lazy { TiledMapStage(cityLabels, game, viewport, batch, tileMap, shouldHandleInput) }

    private val uiStage: UiStage by lazy {
        UiStage(
            uiViewport, batch, gameEffectQueue, shouldHandleInput, tileMap, bottomButtons,
            onMenuClick = { main.openMainMenu() },
            showTechButton = isPassAndPlay || isBotGame,
            onTechClick = {
                passAndPlayCoordinator?.let {
                    // Stars are tracked in GameScreen's per-player array (driven by server
                    // UpdateStars effects). Coordinator's view drifts from that as it doesn't
                    // listen to effects — push the current value before research happens.
                    it.syncCurrentPlayerStars(stars.value)
                    main.openTechTree(it)
                }
            },
            showFogToggle = passAndPlayCoordinator != null,
            initialFogEnabled = passAndPlayCoordinator?.isFogEnabled() ?: true,
            onFogToggle = { passAndPlayCoordinator?.toggleFog() ?: true },
        )
    }

    private val shapeRenderer: ShapeRenderer by lazy { ShapeRenderer() }

    private val cameraController: CameraController by lazy { CameraController(camera) }

    private val inputProcessor by lazy {
        InputMultiplexer(
            uiStage,
            CombiningInputMultiplexer(
                mapStage,
                cameraController,
            ),
        )
    }

    private val shouldHandleInput = Ref(true)

    private var initialized = false
    private var botTurnPending = false

    override fun show() {
        KtxAsync.initiate()
        Scene2DSkin.defaultSkin = defaultSkin
        Gdx.input.inputProcessor = inputProcessor

        if (initialized) return

        listenForGameEffects()
        passAndPlayCoordinator?.attach(tileMap, mapStage as TiledMapStage)
        passAndPlayCoordinator?.autosave()
        passAndPlayCoordinator?.let { coord ->
            coord.onGameOver = { msg -> uiStage.showGameOverOverlay(msg) { main.openMainMenu() } }
            coord.onShowInfo = { troop, _ -> uiStage.showUnitInfoOverlay(troop) {} }
            coord.onBotAction = { pos -> focusCameraOnPosition(pos) }
        }
        focusCameraOnCurrentCapital()
        camera.zoom = 3f
        uiStage.scoreLabel.setText(score.value)
        uiStage.starsLabel.setText("${stars.value} (+${income.value})")
        uiStage.turnLabel.setText(game.turn)
        initialized = true
    }

    override fun render(delta: Float) {
        viewport.apply()

        renderer.setView(camera)
        renderer.render()

        if (cameraController.isInteractionOn) {
            val width = camera.viewportWidth * camera.zoom
            val height = camera.viewportHeight * camera.zoom
            val w = (width * abs(camera.up.y.toDouble()) + height * abs(camera.up.x.toDouble())).toFloat()
            val h = (height * abs(camera.up.y.toDouble()) + width * abs(camera.up.x.toDouble())).toFloat()
            mapStage.root.cullingArea = Rectangle(
                camera.position.x - w / 2 - CULLING_BORDER,
                camera.position.y - h / 2 - CULLING_BORDER,
                w + CULLING_BORDER * 2,
                h + CULLING_BORDER * 2,
            )
            mapStage.draw()
        }

        drawGradientBorders()

        uiViewport.apply()

        uiStage.act(delta)
        uiStage.draw()

        batch.use {
            font.draw(batch, "FPS: " + Gdx.graphics.framesPerSecond, 10f, 20f)
        }
    }

    override fun dispose() {
        batch.disposeSafely()
    }

    override fun resize(width: Int, height: Int) {
        uiViewport.update(width, height, true)
    }

    internal fun syncUiFromCoordinator() {
        val coordinator = passAndPlayCoordinator ?: return
        val player = coordinator.currentPlayer()
        currentPlayerIdx = coordinator.currentPlayerIdx
        playerStars[currentPlayerIdx] = player.stars.coerceAtLeast(0)
        playerIncome[currentPlayerIdx] = player.income
        playerScore[currentPlayerIdx] = player.score
        stars.value = playerStars[currentPlayerIdx]
        income.value = playerIncome[currentPlayerIdx]
        score.value = playerScore[currentPlayerIdx]
        uiStage.starsLabel.setText("${stars.value} (+${income.value})")
        uiStage.scoreLabel.setText(score.value)
    }

    private fun listenForGameEffects() = KtxAsync.launch {
        gameEffectQueue.collect { gameEffect ->
            shouldHandleInput.value = false
            if (gameEffect is GameEffect.PassTurn && game.players.size > 1) {
                swapToNextPlayer()
            }
            // Mirror server effects into the coordinator BEFORE rendering so a follow-up sync (e.g.
            // from autosave / commit) doesn't push a stale view back to the server.
            passAndPlayCoordinator?.mirrorServerEffect(gameEffect)
            renderGameEffect(gameEffect, game.size, gameEffectQueue, tileMap, uiStage, score, stars, income, turn, cityLabels)
            if (gameEffect is GameEffect.UpdateStars) {
                passAndPlayCoordinator?.syncCurrentPlayerStars(stars.value)
            }
            shouldHandleInput.value = true
            if (shouldRunBotTurnAfter(gameEffect)) {
                runBotTurn()
            }
        }
    }

    private fun swapToNextPlayer() {
        playerStars[currentPlayerIdx] = stars.value
        playerIncome[currentPlayerIdx] = income.value
        playerScore[currentPlayerIdx] = score.value

        currentPlayerIdx = (currentPlayerIdx + 1) % game.players.size

        stars.value = playerStars[currentPlayerIdx]
        income.value = playerIncome[currentPlayerIdx]
        score.value = playerScore[currentPlayerIdx]

        uiStage.starsLabel.setText("${stars.value} (+${income.value})")
        uiStage.scoreLabel.setText(score.value)

        passAndPlayCoordinator?.onPassTurn()

        if (!isBotGame || currentPlayerIdx != BOT_PLAYER_INDEX) {
            focusCameraOnCurrentCapital()
        }
        if (isBotGame && currentPlayerIdx == BOT_PLAYER_INDEX) {
            botTurnPending = true
        }
    }

    private fun shouldRunBotTurnAfter(gameEffect: GameEffect): Boolean =
        isBotGame &&
            botTurnPending &&
            currentPlayerIdx == BOT_PLAYER_INDEX &&
            gameEffect is GameEffect.UpdateStars

    private fun runBotTurn() {
        val coordinator = passAndPlayCoordinator ?: return
        botTurnPending = false
        shouldHandleInput.value = false
        coordinator.playBotTurn()
        if (coordinator.gameOverMessage == null) {
            performGeneralAction(GeneralAction.PassTurn).forEach { gameEffect ->
                gameEffectQueue.tryEmit(gameEffect)
            }
        }
        shouldHandleInput.value = true
    }

    private fun focusCameraOnCurrentCapital() {
        val player = game.players[currentPlayerIdx]
        val target = player.cities.entries.firstOrNull { it.value.isCapital }?.key
            ?: player.cities.keys.firstOrNull()
            ?: return
        camera.position.set(
            cameraXFor(target),
            cameraYFor(target),
            0f,
        )
    }

    private fun focusCameraOnPosition(pos: Position) {
        camera.position.set(cameraXFor(pos), cameraYFor(pos), 0f)
    }

    private fun cameraXFor(pos: Position): Float =
        (pos % game.size.first + pos / game.size.first) * HALF_TILE_WIDTH + 375

    private fun cameraYFor(pos: Position): Float =
        (-pos % game.size.first + pos / game.size.first) * HALF_TILE_HEIGHT + 500

    private fun drawGradientBorders() {
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA)
        shapeRenderer.begin(ShapeRenderer.ShapeType.Filled)
        shapeRenderer.rect(
            0f,
            Gdx.graphics.height.toFloat() - 100f,
            Gdx.graphics.width.toFloat(),
            100f,
            Color.CLEAR,
            Color.CLEAR,
            Color.BLACK,
            Color.BLACK,
        )
        shapeRenderer.rect(
            0f,
            0f,
            Gdx.graphics.width.toFloat(),
            100f,
            Color.BLACK,
            Color.BLACK,
            Color.CLEAR,
            Color.CLEAR,
        )
        shapeRenderer.end()
        Gdx.gl.glDisable(GL20.GL_BLEND)
    }

    private companion object {
        const val DEFAULT_MAP_SIDE: Int = 50
        const val HUMAN_PLAYER_INDEX: Int = 0
        const val BOT_PLAYER_INDEX: Int = 1
        const val BOT_STARTING_STAR_BONUS: Int = 10
        const val BOT_PLAYER_NAME: String = "Bot"
    }
}

private fun Int.toGdxColor(): Color = Color(
    ((this shr 16) and 0xFF) / 255f,
    ((this shr 8) and 0xFF) / 255f,
    (this and 0xFF) / 255f,
    1f,
)

private fun Game.withSinglePlayerTribe(tribe: Tribe): Game {
    val player = players.singleOrNull() ?: return this
    if (player.tribe == tribe) return this
    return copy(
        tiles = tiles.map { tile ->
            val city = tile.building as? Building.City
            tile.copy(
                tribe = tribe,
                building = if (city != null) city.copy(tribe = tribe) else tile.building,
            )
        },
        players = listOf(player.copy(tribe = tribe)),
    )
}
