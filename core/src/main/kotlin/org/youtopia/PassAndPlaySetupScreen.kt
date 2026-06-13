package org.youtopia

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.scenes.scene2d.Stage
import com.badlogic.gdx.scenes.scene2d.ui.Label
import com.badlogic.gdx.utils.viewport.ScreenViewport
import ktx.actors.onClick
import ktx.app.KtxScreen
import ktx.assets.disposeSafely
import ktx.scene2d.Scene2DSkin
import ktx.scene2d.actors
import ktx.scene2d.horizontalGroup
import ktx.scene2d.label
import ktx.scene2d.table
import ktx.scene2d.textButton
import org.youtopia.data.Tribe
import org.youtopia.ui.defaultSkin

internal enum class GameSetupMode {
    SANDBOX,
    PASS_AND_PLAY,
    BOT_1V1,
}

/**
 * Pre-game setup shared by every local mode: map side and the relevant human tribes.
 */
internal class PassAndPlaySetupScreen(
    private val main: Main,
    private val mode: GameSetupMode,
) : KtxScreen {

    private val batch by lazy { SpriteBatch() }
    private val viewport by lazy { ScreenViewport() }
    private val stage: Stage by lazy { Stage(viewport, batch) }

    private var sideSize: Int = DEFAULT_SIDE
    private var mapChoiceIdx: Int = MapType.entries.indexOf(MapType.DEFAULT).coerceAtLeast(0)
    private var mapChoices: List<MapChoice> = listOf(MapChoice.generated(MapType.DEFAULT))
    private var p1TribeIdx: Int = TRIBE_OPTIONS.indexOf(Tribe.IMPERIUS).coerceAtLeast(0)
    private var p2TribeIdx: Int = TRIBE_OPTIONS.indexOf(Tribe.XIN_XI).coerceAtLeast(0)
    private val hasSecondPlayer: Boolean = mode != GameSetupMode.SANDBOX

    private lateinit var sideLabel: Label
    private lateinit var totalLabel: Label
    private lateinit var mapTypeLabel: Label
    private lateinit var p1Label: Label
    private lateinit var p2Label: Label

    override fun show() {
        Scene2DSkin.defaultSkin = defaultSkin
        Gdx.input.inputProcessor = stage
        mapChoices = CustomMapCatalog.choices().ifEmpty { listOf(MapChoice.generated(MapType.DEFAULT)) }
        if (mapChoiceIdx !in mapChoices.indices) mapChoiceIdx = 0
        if (stage.actors.isEmpty) buildUi()
        refresh()
    }

    override fun render(delta: Float) {
        Gdx.gl.glClearColor(0.06f, 0.08f, 0.12f, 1f)
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT)
        viewport.apply()
        stage.act(delta)
        stage.draw()
    }

    override fun resize(width: Int, height: Int) {
        viewport.update(width, height, true)
    }

    override fun dispose() {
        batch.disposeSafely()
        stage.disposeSafely()
    }

    private fun buildUi() {
        stage.actors {
            table {
                setFillParent(true)
                center()

                label(mode.title(), style = "title") { setFontScale(2f) }
                row().padTop(30f).padBottom(10f)

                horizontalGroup {
                    space(20f)
                    label("Map side:")
                    textButton("-", style = "setup_step_button") { onClick { changeSide(-1) } }
                    sideLabel = label(sideSize.toString())
                    textButton("+", style = "setup_step_button") { onClick { changeSide(+1) } }
                }
                row().padTop(10f)

                totalLabel = label("Total cells: ${sideSize * sideSize}")
                row().padTop(20f)

                horizontalGroup {
                    space(20f)
                    label("Map type:")
                    textButton("<", style = "setup_step_button") { onClick { cycleMapType(-1) } }
                    mapTypeLabel = label(mapChoices[mapChoiceIdx].displayName)
                    textButton(">", style = "setup_step_button") { onClick { cycleMapType(+1) } }
                }
                row().padTop(30f)

                horizontalGroup {
                    space(20f)
                    label(if (hasSecondPlayer) "Player 1 tribe:" else "Player tribe:")
                    textButton("<", style = "setup_step_button") { onClick { cycleTribe(player = 1, step = -1) } }
                    p1Label = label(TRIBE_OPTIONS[p1TribeIdx].displayName())
                    textButton(">", style = "setup_step_button") { onClick { cycleTribe(player = 1, step = +1) } }
                }
                row().padTop(10f)

                if (hasSecondPlayer) {
                    horizontalGroup {
                        space(20f)
                        label(if (mode == GameSetupMode.BOT_1V1) "Bot tribe:" else "Player 2 tribe:")
                        textButton("<", style = "setup_step_button") { onClick { cycleTribe(player = 2, step = -1) } }
                        p2Label = label(TRIBE_OPTIONS[p2TribeIdx].displayName())
                        textButton(">", style = "setup_step_button") { onClick { cycleTribe(player = 2, step = +1) } }
                    }
                    row().padTop(10f)
                }

                row().padTop(30f)

                horizontalGroup {
                    space(40f)
                    textButton("Cancel", style = "menu_button") { onClick { main.openMainMenu() } }
                    textButton("Start", style = "menu_button") {
                        onClick {
                            main.beginConfiguredGame(
                                mode = mode,
                                sideSize = sideSize,
                                mapChoice = mapChoices[mapChoiceIdx],
                                p1Tribe = TRIBE_OPTIONS[p1TribeIdx],
                                p2Tribe = TRIBE_OPTIONS[p2TribeIdx],
                            )
                        }
                    }
                }
            }
        }
    }

    private fun changeSide(step: Int) {
        sideSize = (sideSize + step).coerceIn(MIN_SIDE, MAX_SIDE)
        refresh()
    }

    private fun cycleTribe(player: Int, step: Int) {
        if (player == 1) {
            p1TribeIdx = (p1TribeIdx + step + TRIBE_OPTIONS.size) % TRIBE_OPTIONS.size
        } else {
            p2TribeIdx = (p2TribeIdx + step + TRIBE_OPTIONS.size) % TRIBE_OPTIONS.size
        }
        refresh()
    }

    private fun cycleMapType(step: Int) {
        mapChoiceIdx = (mapChoiceIdx + step + mapChoices.size) % mapChoices.size
        refresh()
    }

    private fun refresh() {
        val customMap = mapChoices.getOrNull(mapChoiceIdx)?.customMap
        if (customMap != null) {
            sideLabel.setText("${customMap.width}x${customMap.height}")
            totalLabel.setText("Total cells: ${customMap.width * customMap.height}")
        } else {
            sideLabel.setText(sideSize.toString())
            totalLabel.setText("Total cells: ${sideSize * sideSize}")
        }
        mapTypeLabel.setText(mapChoices[mapChoiceIdx].displayName)
        p1Label.setText(TRIBE_OPTIONS[p1TribeIdx].displayName())
        if (::p2Label.isInitialized) p2Label.setText(TRIBE_OPTIONS[p2TribeIdx].displayName())
    }

    private fun Tribe.displayName(): String =
        name.lowercase()
            .replace('_', ' ')
            .replaceFirstChar { it.uppercaseChar() }

    private fun GameSetupMode.title(): String = when (this) {
        GameSetupMode.SANDBOX -> "Sandbox Setup"
        GameSetupMode.PASS_AND_PLAY -> "Pass and Play Setup"
        GameSetupMode.BOT_1V1 -> "Bot 1:1 Setup"
    }

    private companion object {
        const val DEFAULT_SIDE = 18
        const val MIN_SIDE = 6
        const val MAX_SIDE = 50

        val TRIBE_OPTIONS: List<Tribe> = Tribe.entries.toList()
    }
}
