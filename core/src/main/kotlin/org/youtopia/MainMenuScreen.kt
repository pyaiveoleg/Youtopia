package org.youtopia

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.scenes.scene2d.Stage
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.badlogic.gdx.utils.viewport.ScreenViewport
import ktx.actors.onClick
import ktx.app.KtxScreen
import ktx.assets.disposeSafely
import ktx.scene2d.Scene2DSkin
import ktx.scene2d.actors
import ktx.scene2d.label
import ktx.scene2d.scene2d
import ktx.scene2d.table
import ktx.scene2d.textButton
import org.youtopia.passandplay.PassAndPlaySave
import org.youtopia.passandplay.SaveManager
import org.youtopia.ui.defaultSkin

internal class MainMenuScreen(private val main: Main) : KtxScreen {

    private val batch by lazy { SpriteBatch() }
    private val viewport by lazy { ScreenViewport() }

    // Lazy because `scene2d.table { ... }` reads `Scene2DSkin.defaultSkin`, which is a `lateinit`
    // that we set inside `show()` — accessing it at construction time would throw
    // `UninitializedPropertyAccessException` and the app would never get past Main.create().
    private val savesList: Table by lazy { scene2d.table { defaults().pad(6f).left() } }
    private val stage: Stage by lazy { Stage(viewport, batch).also { stage -> buildUi(stage) } }

    private fun buildUi(stage: Stage) {
        stage.actors {
            table {
                setFillParent(true)
                center()

                label("Youtopia", style = "title") { setFontScale(2.4f) }
                row().padTop(32f)

                label("Select game mode") { setFontScale(1.4f) }
                row().padTop(20f).padBottom(10f)

                textButton("Sandbox", style = "menu_button") {
                    onClick { main.startSandbox() }
                }
                row().padTop(16f)

                textButton("Pass and Play", style = "menu_button") {
                    onClick { main.startPassAndPlay() }
                }
                row().padTop(16f)

                textButton("Bot 1:1", style = "menu_button") {
                    onClick { main.startBotGame() }
                }
                row().padTop(40f)

                label("Continue", style = "title")
                row().padTop(12f)
                // Larger viewport for the saved-games table so the player can see all rows.
                val width = Gdx.graphics.width.toFloat().coerceAtLeast(900f)
                val height = Gdx.graphics.height.toFloat().coerceAtLeast(400f)
                add(ScrollPane(savesList))
                    .maxHeight((height * 0.45f).coerceAtMost(600f))
                    .width((width * 0.7f).coerceAtMost(1100f))
            }
        }
    }

    override fun show() {
        Scene2DSkin.defaultSkin = defaultSkin
        Gdx.input.inputProcessor = stage
        refreshSavesList()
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

    /** Rebuild the saved-games list every time we re-enter the menu so it reflects new saves. */
    private fun refreshSavesList() {
        savesList.clearChildren()
        val saves = runCatching { SaveManager.list() }.getOrDefault(emptyList())
        if (saves.isEmpty()) {
            savesList.add(scene2d.label("No saved games yet") { setFontScale(1.4f) })
            return
        }
        saves.forEach { save -> savesList.add(savedGameRow(save)).fillX(); savesList.row() }
    }

    private fun savedGameRow(save: PassAndPlaySave): Table = scene2d.table {
        defaults().pad(6f)
        textButton("Resume", style = "menu_button") {
            onClick { main.resumePassAndPlay(save) }
        }
        label(save.displayLine()) { setFontScale(1.2f) }
        textButton("Delete", style = "danger_button") {
            onClick { SaveManager.delete(save.id); refreshSavesList() }
        }
    }
}
