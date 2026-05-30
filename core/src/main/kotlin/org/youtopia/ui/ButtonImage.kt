package org.youtopia.ui

import com.badlogic.gdx.scenes.scene2d.ui.Image
import org.youtopia.utils.tilesAtlas
import kotlin.math.min

class ButtonImage(asset: String) : Image(tilesAtlas.findRegion(asset)) {
    private val scale = min(BUTTON_ICON_SIZE / super.getPrefWidth(), BUTTON_ICON_SIZE / super.getPrefHeight())
    override fun getPrefWidth(): Float = super.getPrefWidth() * scale
    override fun getPrefHeight(): Float = super.getPrefHeight() * scale

    companion object {
        /** Icon target size — scales with the bigger round-button background defined in skin.kt. */
        const val BUTTON_ICON_SIZE: Float = 96f
    }
}
