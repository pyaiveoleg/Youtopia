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

/**
 * Pre-game setup for Pass-and-Play: pick the side of the map and the tribe for each player.
 *
 * Map side defaults to 18 and is adjustable with `-` / `+` (range [MIN_SIDE, MAX_SIDE]); a
 * "Total cells: side²" line updates live. Tribes are picked with `<` / `>` cycle buttons over
 * [TRIBE_OPTIONS] (the list of tribes that have visual assets in the atlas, so the rendered
 * cities look right).
 */
internal class PassAndPlaySetupScreen(private val main: Main) : KtxScreen {

    private val batch by lazy { SpriteBatch() }
    private val viewport by lazy { ScreenViewport() }
    private val stage: Stage by lazy { Stage(viewport, batch) }

    private var sideSize: Int = DEFAULT_SIDE
    private var p1TribeIdx: Int = TRIBE_OPTIONS.indexOf(Tribe.IMPERIUS).coerceAtLeast(0)
    private var p2TribeIdx: Int = TRIBE_OPTIONS.indexOf(Tribe.XIN_XI).coerceAtLeast(0)

    private lateinit var sideLabel: Label
    private lateinit var totalLabel: Label
    private lateinit var p1Label: Label
    private lateinit var p2Label: Label

    override fun show() {
        Scene2DSkin.defaultSkin = defaultSkin
        Gdx.input.inputProcessor = stage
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

                label("Pass and Play Setup", style = "title") { setFontScale(2f) }
                row().padTop(30f).padBottom(10f)

                // Map side: [-] 18 [+]
                horizontalGroup {
                    space(20f)
                    label("Map side:")
                    textButton(" - ") {
                        onClick { changeSide(-1) }
                    }
                    sideLabel = label(sideSize.toString())
                    textButton(" + ") {
                        onClick { changeSide(+1) }
                    }
                }
                row().padTop(10f)

                totalLabel = label("Total cells: ${sideSize * sideSize}")
                row().padTop(30f)

                // Player 1 tribe: < IMPERIUS >
                horizontalGroup {
                    space(20f)
                    label("Player 1 tribe:")
                    textButton(" < ") { onClick { cycleTribe(player = 1, step = -1) } }
                    p1Label = label(TRIBE_OPTIONS[p1TribeIdx].displayName())
                    textButton(" > ") { onClick { cycleTribe(player = 1, step = +1) } }
                }
                row().padTop(10f)

                // Player 2 tribe: < XIN_XI >
                horizontalGroup {
                    space(20f)
                    label("Player 2 tribe:")
                    textButton(" < ") { onClick { cycleTribe(player = 2, step = -1) } }
                    p2Label = label(TRIBE_OPTIONS[p2TribeIdx].displayName())
                    textButton(" > ") { onClick { cycleTribe(player = 2, step = +1) } }
                }
                row().padTop(30f)

                horizontalGroup {
                    space(40f)
                    textButton("Cancel", style = "menu_button") { onClick { main.openMainMenu() } }
                    textButton("Start", style = "menu_button") {
                        onClick {
                            main.beginPassAndPlay(
                                sideSize = sideSize,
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

    private fun refresh() {
        sideLabel.setText(sideSize.toString())
        totalLabel.setText("Total cells: ${sideSize * sideSize}")
        p1Label.setText(TRIBE_OPTIONS[p1TribeIdx].displayName())
        p2Label.setText(TRIBE_OPTIONS[p2TribeIdx].displayName())
    }

    private fun Tribe.displayName(): String =
        name.lowercase().replaceFirstChar { it.uppercaseChar() }

    private companion object {
        const val DEFAULT_SIDE = 18
        const val MIN_SIDE = 6
        const val MAX_SIDE = 50

        // Tribes that have full visual assets in visuals.atlas (capital + house textures).
        // Everything else would fall back to broken rendering.
        val TRIBE_OPTIONS: List<Tribe> = listOf(Tribe.IMPERIUS, Tribe.XIN_XI)
    }
}
