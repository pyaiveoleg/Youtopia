package org.youtopia.ui

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.scenes.scene2d.ui.Image
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable
import ktx.style.color
import ktx.style.imageButton
import ktx.style.label
import ktx.style.skin
import ktx.style.textButton
import org.youtopia.utils.mapUiAtlas
import org.youtopia.utils.tilesAtlas

/** Global UI scale: noticeably bigger buttons and fonts than the original Polytopia-ish defaults. */
const val UI_SCALE: Float = 2.2f
const val ROUND_BUTTON_SIZE: Float = 160f
const val ROUND_BUTTON_LABEL_W: Float = 200f
const val ROUND_BUTTON_LABEL_H: Float = 96f

private fun coloredDrawable(color: Color): TextureRegionDrawable {
    val pixmap = Pixmap(1, 1, Pixmap.Format.RGBA8888)
    pixmap.setColor(color)
    pixmap.fill()
    val texture = Texture(pixmap)
    pixmap.dispose()
    return TextureRegionDrawable(texture)
}

private fun loadFont(path: String, scale: Float = UI_SCALE): BitmapFont =
    BitmapFont(Gdx.files.internal(path)).apply { data.setScale(scale) }

private fun loadFontWithRegion(path: String, region: String, scale: Float = UI_SCALE): BitmapFont =
    BitmapFont(Gdx.files.internal(path), mapUiAtlas.findRegion(region)).apply { data.setScale(scale) }

val defaultSkin = skin {
    textButton {
        font = loadFont("fonts/josefin-sans-italic-16.fnt")
        fontColor = Color.WHITE
    }
    textButton(name = "menu_button") {
        font = loadFontWithRegion("fonts/josefin-sans-italic-24.fnt", "font", scale = UI_SCALE)
        fontColor = Color.WHITE
        up = coloredDrawable(Color(0.18f, 0.32f, 0.48f, 1f)).apply {
            minWidth = 640f
            minHeight = 128f
            leftWidth = 48f
            rightWidth = 48f
            topHeight = 24f
            bottomHeight = 24f
        }
        down = coloredDrawable(Color(0.10f, 0.22f, 0.36f, 1f)).apply {
            minWidth = 640f
            minHeight = 128f
            leftWidth = 48f
            rightWidth = 48f
            topHeight = 24f
            bottomHeight = 24f
        }
    }
    textButton(name = "danger_button") {
        font = loadFontWithRegion("fonts/josefin-sans-italic-24.fnt", "font", scale = UI_SCALE)
        fontColor = Color.WHITE
        up = coloredDrawable(Color(0.62f, 0.18f, 0.18f, 1f)).apply {
            minWidth = 140f
            minHeight = 96f
            leftWidth = 24f
            rightWidth = 24f
            topHeight = 18f
            bottomHeight = 18f
        }
        down = coloredDrawable(Color(0.42f, 0.10f, 0.10f, 1f)).apply {
            minWidth = 140f
            minHeight = 96f
            leftWidth = 24f
            rightWidth = 24f
            topHeight = 18f
            bottomHeight = 18f
        }
    }
    textButton(name = "setup_step_button") {
        font = loadFontWithRegion("fonts/josefin-sans-italic-24.fnt", "font", scale = UI_SCALE * 1.25f)
        fontColor = Color.WHITE
        up = coloredDrawable(Color(0.22f, 0.42f, 0.60f, 1f)).apply {
            minWidth = 160f
            minHeight = 132f
            leftWidth = 32f
            rightWidth = 32f
            topHeight = 24f
            bottomHeight = 24f
        }
        down = coloredDrawable(Color(0.12f, 0.28f, 0.44f, 1f)).apply {
            minWidth = 160f
            minHeight = 132f
            leftWidth = 32f
            rightWidth = 32f
            topHeight = 24f
            bottomHeight = 24f
        }
    }
    textButton(name = "debug_toggle_button") {
        font = loadFontWithRegion("fonts/josefin-sans-italic-24.fnt", "font", scale = UI_SCALE * 0.75f)
        fontColor = Color.WHITE
        up = coloredDrawable(Color(0.16f, 0.30f, 0.40f, 0.92f)).apply {
            minWidth = 260f
            minHeight = 92f
            leftWidth = 24f
            rightWidth = 24f
            topHeight = 18f
            bottomHeight = 18f
        }
        down = coloredDrawable(Color(0.09f, 0.20f, 0.30f, 0.95f)).apply {
            minWidth = 260f
            minHeight = 92f
            leftWidth = 24f
            rightWidth = 24f
            topHeight = 18f
            bottomHeight = 18f
        }
    }
    label {
        font = loadFont("fonts/josefin-sans-italic-16.fnt")
        fontColor = Color.WHITE
    }
    label(name = "city_name") { // Reusing the map UI texture to avoid expensive texture changes on the GPU
        font = loadFontWithRegion("fonts/josefin-sans-italic-24.fnt", "font", scale = UI_SCALE)
        fontColor = Color.WHITE
    }
    label(name = "title") {
        font = loadFontWithRegion("fonts/josefin-sans-italic-24.fnt", "font", scale = UI_SCALE)
        fontColor = Color.WHITE
    }
    label(name = "cost") {
        font = loadFont("fonts/josefin-sans-italic-16.fnt", scale = UI_SCALE * 0.8f)
        fontColor = Color(1f, 0.92f, 0.45f, 1f)
    }
    imageButton(name = "button_available") {
        up = Image(tilesAtlas.findRegion("button_available")).drawable.apply {
            minWidth = ROUND_BUTTON_SIZE
            minHeight = ROUND_BUTTON_SIZE
        }
    }
    imageButton(name = "button_expensive") {
        up = Image(tilesAtlas.findRegion("button_expensive")).drawable.apply {
            minWidth = ROUND_BUTTON_SIZE
            minHeight = ROUND_BUTTON_SIZE
        }
    }
    skin {
        color("white", red = 1f, green = 1f, blue = 1f)
        color("black", red = 0f, green = 0f, blue = 0f)
        color("red", red = 1f, green = 0f, blue = 0f)
    }
}
