package org.youtopia.ui

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.Batch
import com.badlogic.gdx.scenes.scene2d.Actor
import org.youtopia.data.Tribe
import org.youtopia.utils.UnitVisuals
import kotlin.math.min

class UnitIconActor(
    private val unitName: String,
    private val tribe: Tribe,
    private val playerColor: Color = Color.WHITE,
) : Actor() {
    private val restoreColor = Color()
    private val drawColor = Color()
    private val parts by lazy { UnitVisuals.partsFor(unitName, tribe) }
    private val fallback by lazy { UnitVisuals.regionFor(unitName) }

    override fun draw(batch: Batch, parentAlpha: Float) {
        restoreColor.set(batch.color)
        if (parts.isNotEmpty()) {
            drawParts(batch, parentAlpha)
        } else {
            drawFallback(batch, parentAlpha)
        }
        batch.color = restoreColor
    }

    private fun drawParts(batch: Batch, parentAlpha: Float) {
        val scale = min(width, height) / NATURAL_SIZE
        val baseX = x + (width - NATURAL_SIZE * scale) / 2f
        val baseY = y + (height - NATURAL_SIZE * scale) / 2f
        parts.forEach { part ->
            drawColor.set(if (part.tintWithPlayerColor) playerColor else Color.WHITE)
            drawColor.a *= parentAlpha
            batch.color = drawColor
            batch.draw(
                part.region,
                baseX + part.x * scale,
                baseY + part.y * scale,
                part.region.regionWidth * part.scale * scale,
                part.region.regionHeight * part.scale * scale,
            )
        }
    }

    private fun drawFallback(batch: Batch, parentAlpha: Float) {
        val region = fallback ?: return
        val scale = min(width / region.regionWidth, height / region.regionHeight)
        val drawWidth = region.regionWidth * scale
        val drawHeight = region.regionHeight * scale
        drawColor.set(playerColor)
        drawColor.a *= parentAlpha
        batch.color = drawColor
        batch.draw(
            region,
            x + (width - drawWidth) / 2f,
            y + (height - drawHeight) / 2f,
            drawWidth,
            drawHeight,
        )
    }

    companion object {
        private const val NATURAL_SIZE = 150f
    }
}
