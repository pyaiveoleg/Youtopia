package org.youtopia.ui

import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.Batch
import com.badlogic.gdx.scenes.scene2d.Stage
import com.badlogic.gdx.scenes.scene2d.ui.Label
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable
import com.badlogic.gdx.utils.Align
import com.badlogic.gdx.utils.viewport.Viewport
import kotlinx.coroutines.flow.MutableSharedFlow
import ktx.actors.onClick
import ktx.scene2d.actors
import ktx.scene2d.container
import ktx.scene2d.horizontalGroup
import ktx.scene2d.imageButton
import ktx.scene2d.label
import ktx.scene2d.scene2d
import ktx.scene2d.table
import ktx.scene2d.textButton
import ktx.scene2d.verticalGroup
import org.youtopia.data.GameEffect
import org.youtopia.data.GeneralAction
import org.youtopia.data.Troop
import org.youtopia.map.SelectableTiledMap
import org.youtopia.passandplay.Skills
import org.youtopia.passandplay.UnitTypes
import org.youtopia.server.zipline.performGeneralAction
import org.youtopia.utils.Ref

class UiStage(
    uiViewport: Viewport,
    batch: Batch,
    gameEffectQueue: MutableSharedFlow<GameEffect>,
    shouldHandleInput: Ref<Boolean>,
    tileMap: SelectableTiledMap,
    bottomButtons: Table,
    onMenuClick: () -> Unit,
    showTechButton: Boolean = false,
    onTechClick: () -> Unit = {},
    showFogToggle: Boolean = false,
    initialFogEnabled: Boolean = true,
    onFogToggle: () -> Boolean = { true },
) : Stage(uiViewport, batch) {
    val scoreLabel: Label
    val starsLabel: Label
    val turnLabel: Label

    var cityUpgradePopUp: Table? = null
    private var modalOverlay: Table? = null

    init {
        actors {
            // Top center: Score / Stars / Turn read-outs.
            table {
                setFillParent(true)
                top()
                right()
                pad(20f)

                if (showFogToggle) {
                    textButton(fogButtonText(initialFogEnabled), style = "debug_toggle_button") {
                        onClick {
                            setText(fogButtonText(onFogToggle()))
                        }
                    }
                }
            }

            // Top center: Score / Stars / Turn read-outs.
            table {
                setFillParent(true)
                top()

                horizontalGroup {
                    table {
                        label("Score")
                        row()
                        scoreLabel = label("")
                    }

                    space(100f)

                    table {
                        label("Stars")
                        row()
                        starsLabel = label("")
                    }

                    space(100f)

                    table {
                        label("Turn")
                        row()
                        turnLabel = label("0")
                    }
                }
            }

            // Bottom-left: Menu (and Research, when enabled) same round-button style as Pass Turn.
            table {
                setFillParent(true)
                bottom()
                left()
                pad(10f)

                add(roundButton(label = "Menu", icon = "capital_imperius") { onMenuClick() })
                if (showTechButton) {
                    add(roundButton(label = "Research", icon = "reward_workshop") { onTechClick() })
                }
            }

            addActor(bottomButtons)

            // Bottom-right: Pass Turn.
            table {
                setFillParent(true)
                bottom()
                right()
                pad(10f)

                add(roundButton(label = "Pass Turn", icon = "end_turn") {
                    if (!shouldHandleInput.value) return@roundButton
                    tileMap.deselect()
                    performGeneralAction(GeneralAction.PassTurn).forEach { gameEffect ->
                        gameEffectQueue.tryEmit(gameEffect)
                    }
                })
            }
        }
    }

    /** Build a Pass-Turn-style round button: circular [button_available] background + caption underneath. */
    private fun roundButton(label: String, icon: String, onClick: () -> Unit): Table {
        return Table().apply {
            val group = scene2d.horizontalGroup {
                padLeft(10f)
                padRight(10f)
                imageButton("button_available") {
                    onClick { onClick() }
                }.add(ButtonImage(icon))
            }
            add(group)
            row()
            add(scene2d.container {
                prefWidth(ROUND_BUTTON_LABEL_W)
                prefHeight(ROUND_BUTTON_LABEL_H)
                center()
                label(label) {
                    wrap = true
                    setAlignment(Align.top, Align.center)
                }
            })
        }
    }

    fun showGameOverOverlay(message: String, onClose: () -> Unit) {
        dismissModal()
        val overlay = scene2d.table {
            setFillParent(true)
            center()
            table {
                background(solidBackground(Color(0f, 0f, 0f, 0.85f)))
                pad(40f)
                verticalGroup {
                    space(20f)
                    label("Game Over", style = "title")
                    label(message)
                    horizontalGroup {
                        padTop(20f)
                        imageButton("button_available") {
                            onClick {
                                dismissModal()
                                onClose()
                            }
                        }.add(ButtonImage("end_turn"))
                    }
                }
            }
        }
        addActor(overlay)
        modalOverlay = overlay
    }

    fun showUnitInfoOverlay(troop: Troop, onClose: () -> Unit) {
        dismissModal()
        val unitType = UnitTypes.byName(troop.name)
        val skillNames = unitType?.skills
            ?.joinToString(", ") { it.replaceFirstChar { ch -> ch.uppercaseChar() } }
            ?: troop.skills.joinToString(", ") { Skills.nameOf(it) }
        val costText = unitType?.takeIf { it.recruitable }?.let { "${it.cost}*" } ?: "-"
        val attack = unitType?.attack?.formatStat() ?: troop.attack.toString()
        val defense = unitType?.defense?.formatStat() ?: troop.defense.toString()
        val range = unitType?.range ?: troop.range
        val movement = unitType?.movement ?: troop.movement
        val overlay = scene2d.table {
            setFillParent(true)
            center()
            table {
                background(solidBackground(Color(0f, 0f, 0f, 0.9f)))
                pad(40f)
                verticalGroup {
                    space(8f)
                    label(troop.name, style = "title")
                    label("Cost: $costText")
                    label("HP: ${troop.hp} / ${troop.maxHp}")
                    label("Attack: $attack")
                    label("Defense: $defense")
                    label("Range: $range")
                    label("Movement: $movement")
                    label("Skills: ${skillNames.ifEmpty { "-" }}")
                    if (troop.isVeteran) label("Veteran")
                    horizontalGroup {
                        padTop(20f)
                        imageButton("button_available") {
                            onClick {
                                dismissModal()
                                onClose()
                            }
                        }.add(ButtonImage("end_turn"))
                    }
                    label("Back to map")
                }
            }
        }
        addActor(overlay)
        modalOverlay = overlay
    }

    private fun dismissModal() {
        modalOverlay?.remove()
        modalOverlay = null
    }

    private fun solidBackground(color: Color): TextureRegionDrawable {
        val pixmap = Pixmap(1, 1, Pixmap.Format.RGBA8888)
        pixmap.setColor(color)
        pixmap.fill()
        val texture = Texture(pixmap)
        pixmap.dispose()
        return TextureRegionDrawable(texture)
    }

    private fun fogButtonText(enabled: Boolean): String = if (enabled) "Fog ON" else "Fog OFF"
}

private fun Float.formatStat(): String =
    if (this % 1f == 0f) toInt().toString() else toString()
