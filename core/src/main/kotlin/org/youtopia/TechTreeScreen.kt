package org.youtopia

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Input
import com.badlogic.gdx.InputAdapter
import com.badlogic.gdx.InputMultiplexer
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.graphics.glutils.ShapeRenderer
import com.badlogic.gdx.scenes.scene2d.InputEvent
import com.badlogic.gdx.scenes.scene2d.Stage
import com.badlogic.gdx.scenes.scene2d.Touchable
import com.badlogic.gdx.scenes.scene2d.ui.Image
import com.badlogic.gdx.scenes.scene2d.ui.Label
import com.badlogic.gdx.scenes.scene2d.ui.Table
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable
import com.badlogic.gdx.utils.Align
import com.badlogic.gdx.utils.viewport.ScreenViewport
import ktx.actors.onClick
import ktx.app.KtxScreen
import ktx.assets.disposeSafely
import ktx.scene2d.Scene2DSkin
import ktx.scene2d.actors
import ktx.scene2d.container
import ktx.scene2d.horizontalGroup
import ktx.scene2d.imageButton
import ktx.scene2d.label
import ktx.scene2d.table
import org.youtopia.passandplay.PassAndPlayCoordinator
import org.youtopia.passandplay.TechNode
import org.youtopia.passandplay.TechTree
import org.youtopia.passandplay.UnitTypes
import org.youtopia.ui.ButtonImage
import org.youtopia.ui.UnitIconActor
import org.youtopia.ui.defaultSkin
import org.youtopia.utils.tilesAtlas

/**
 * Tech-tree overlay screen.
 *
 * Visualises [TechTree] as circles laid out by level (level=column) connected by arrows from
 * parent to child. Click a researchable circle (parent unlocked, enough stars) to research it;
 * the active player's stars are debited via [PassAndPlayCoordinator.research].
 *
 * Exits back to [GameScreen] via the on-screen "Back" button or the Android BACK key.
 */
@Suppress("TooManyFunctions")
internal class TechTreeScreen(
    private val main: Main,
    private val coordinator: PassAndPlayCoordinator,
) : KtxScreen {

    private val batch by lazy { SpriteBatch() }
    private val viewport by lazy { ScreenViewport() }
    private val stage: Stage by lazy { Stage(viewport, batch) }
    private val shapeRenderer: ShapeRenderer by lazy { ShapeRenderer() }

    private val nodeActors: MutableMap<String, Table> = mutableMapOf()
    private lateinit var starsLabel: Label
    private var treeZoom: Float = DEFAULT_TREE_ZOOM
    private var treePanX: Float = 0f
    private var treePanY: Float = 0f

    private val backKeyHandler = object : InputAdapter() {
        override fun keyDown(keycode: Int): Boolean {
            if (keycode == Input.Keys.BACK || keycode == Input.Keys.ESCAPE) {
                main.closeTechTree()
                return true
            }
            return false
        }
    }

    private val treeInputHandler = object : InputAdapter() {
        override fun scrolled(amountX: Float, amountY: Float): Boolean {
            adjustZoom(-amountY * ZOOM_STEP)
            return true
        }

        override fun keyDown(keycode: Int): Boolean {
            when (keycode) {
                Input.Keys.PLUS,
                Input.Keys.EQUALS,
                Input.Keys.NUMPAD_ADD,
                -> adjustZoom(ZOOM_STEP)
                Input.Keys.MINUS,
                Input.Keys.NUMPAD_SUBTRACT,
                -> adjustZoom(-ZOOM_STEP)
                Input.Keys.LEFT -> treePanX += PAN_STEP
                Input.Keys.RIGHT -> treePanX -= PAN_STEP
                Input.Keys.UP -> treePanY -= PAN_STEP
                Input.Keys.DOWN -> treePanY += PAN_STEP
                else -> return false
            }
            applyTreeTransform()
            return true
        }
    }

    private val unlockedFill = Color(0.30f, 0.62f, 0.32f, 1f)   // green
    private val availableFill = Color(0.22f, 0.45f, 0.78f, 1f)  // blue
    private val lockedFill = Color(0.30f, 0.30f, 0.34f, 1f)     // gray
    private val expensiveFill = Color(0.55f, 0.45f, 0.20f, 1f)  // dark amber — can't afford yet

    private val nodeDrawableCache: MutableMap<Int, TextureRegionDrawable> = mutableMapOf()

    override fun show() {
        Scene2DSkin.defaultSkin = defaultSkin
        Gdx.input.inputProcessor = InputMultiplexer(backKeyHandler, treeInputHandler, stage)
        Gdx.input.setCatchKey(Input.Keys.BACK, true)

        if (nodeActors.isEmpty()) buildTree()
        refresh()
    }

    override fun hide() {
        Gdx.input.setCatchKey(Input.Keys.BACK, false)
    }

    override fun render(delta: Float) {
        Gdx.gl.glClearColor(0.08f, 0.10f, 0.14f, 1f)
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT)

        viewport.apply()
        stage.act(delta)
        applyTreeTransform()

        // Draw arrows underneath the nodes.
        drawArrows()

        stage.draw()
    }

    override fun resize(width: Int, height: Int) {
        viewport.update(width, height, true)
        applyTreeTransform()
    }

    override fun dispose() {
        batch.disposeSafely()
        stage.disposeSafely()
        shapeRenderer.disposeSafely()
    }

    // ============================================================
    // UI construction
    // ============================================================

    @Suppress("LongMethod")
    private fun buildTree() {
        val positions = layoutPositions()

        stage.actors {
            // Top: title + active player's stars.
            table {
                setFillParent(true)
                top()
                pad(20f)
                label("Tech Tree", style = "title") { setFontScale(2f) }
                row()
                starsLabel = label("Stars: ${coordinator.currentPlayer().stars}")
            }

            table {
                setFillParent(true)
                top()
                right()
                pad(20f)

                horizontalGroup {
                    imageButton("button_available") {
                        onClick { adjustZoom(ZOOM_STEP) }
                    }.add(Label("+", defaultSkin))
                    imageButton("button_available") {
                        onClick { adjustZoom(-ZOOM_STEP) }
                    }.add(Label("-", defaultSkin))
                }
            }

            // Bottom-left: Back button, Pass-Turn-style round button.
            table {
                setFillParent(true)
                bottom()
                left()
                pad(20f)

                table {
                    horizontalGroup {
                        padLeft(10f)
                        padRight(10f)
                        imageButton("button_available") {
                            onClick { main.closeTechTree() }
                        }.add(ButtonImage("end_turn"))
                    }
                    row()
                    container {
                        prefWidth(90f)
                        prefHeight(50f)
                        center()
                        label("Back") {
                            wrap = true
                            setAlignment(Align.top, Align.center)
                        }
                    }
                }
            }
        }

        // Tech-node cards are absolutely positioned, so we add them to the stage directly
        // rather than going through the scene2d DSL.
        TechTree.all.forEach { node ->
            val pos = positions.getValue(node.id)
            val card = buildNodeCard(node)
            card.setOrigin(NODE_DIAMETER / 2f, NODE_DIAMETER / 2f)
            card.x = pos.first - NODE_DIAMETER / 2f
            card.y = pos.second - NODE_DIAMETER / 2f
            stage.addActor(card)
            nodeActors[node.id] = card
        }
    }

    private fun buildNodeCard(node: TechNode): Table {
        val table = Table()
        table.setSize(NODE_DIAMETER.toFloat(), NODE_DIAMETER.toFloat())
        table.touchable = Touchable.enabled
        table.addListener(object : ClickListener() {
            override fun clicked(event: InputEvent?, x: Float, y: Float) {
                if (coordinator.research(node.id)) refresh()
            }
        })

        val nameLabel = Label(node.displayName, defaultSkin).apply { setAlignment(Align.center) }
        val costLabel = Label("", defaultSkin).apply { setAlignment(Align.center) }
        nameLabel.name = "name"
        costLabel.name = "cost"

        val iconsGroup = Table()
        node.actions.forEach { action ->
            val unit = UnitTypes.byName(action)
            val region = tilesAtlas.findRegion(atlasNameForAction(action))
            if (unit != null) {
                iconsGroup.add(UnitIconActor(unit.name, coordinator.currentPlayer().tribe, coordinator.currentPlayerColor()))
                    .size(UNIT_ICON_SIZE.toFloat())
                    .pad(1f)
            } else if (region != null) {
                val img = Image(region)
                iconsGroup.add(img).size(ICON_SIZE.toFloat()).pad(2f)
            } else if (action.isNotEmpty()) {
                iconsGroup.add(Label(action.first().uppercaseChar().toString(), defaultSkin)).pad(2f)
            }
        }

        table.pad(8f)
        table.add(nameLabel).expandX().center()
        table.row()
        table.add(iconsGroup).expand().center()
        table.row()
        table.add(costLabel).expandX().center()

        return table
    }

    /** Atlas region name used for an action icon, when one is available. */
    private fun atlasNameForAction(action: String): String = when (action) {
        "burn_forest" -> "burn_forest"
        "clear_forest" -> "clear_forest"
        "fish" -> "fish"
        "forge" -> "forge"
        "forest_temple" -> "forest_temple"
        "fruit" -> "fruit_imperius"
        "farm" -> "farm"
        "game" -> "game_imperius"
        "grow_forest" -> "grow_forest"
        "lumber_hut" -> "lumber_hut"
        "market" -> "market"
        "metal" -> "metal"
        "mine" -> "mine"
        "mountain_temple" -> "mountain_temple"
        "port" -> "port"
        "road" -> "build_road"
        "sawmill" -> "sawmill"
        "starfish" -> "starfish"
        "temple" -> "temple"
        "water_temple" -> "water_temple"
        "windmill" -> "windmill"
        "destroy" -> "destroy"
        "defender" -> "defender" // probably won't exist; falls back to text
        else -> action
    }

    private fun layoutPositions(): Map<String, Pair<Float, Float>> {
        val world = worldLayoutPositions()
        val screenWidth = Gdx.graphics.width.toFloat()
        val screenHeight = Gdx.graphics.height.toFloat()
        return world.mapValues { (_, pos) ->
            Pair(
                screenWidth / 2f + (pos.first - WORLD_CENTER_X) * treeZoom + treePanX,
                screenHeight / 2f + pos.second * treeZoom + treePanY,
            )
        }
    }

    private fun worldLayoutPositions(): Map<String, Pair<Float, Float>> {
        val childrenByParent = TechTree.all
            .filter { it.requires != null }
            .groupBy { it.requires.orEmpty() }
        val roots = TechTree.all.filter { it.requires == null }
        val result = mutableMapOf<String, Pair<Float, Float>>()
        roots.forEachIndexed { rootIndex, root ->
            val rootY = (roots.lastIndex / 2f - rootIndex) * ROOT_Y_SPACING
            result[root.id] = Pair(ROOT_X, rootY)
            childrenByParent[root.id].orEmpty().forEachIndexed { branchIndex, child ->
                val branchY = rootY + if (branchIndex == 0) BRANCH_Y_OFFSET else -BRANCH_Y_OFFSET
                result[child.id] = Pair(CHILD_X, branchY)
                childrenByParent[child.id].orEmpty().forEach { grandChild ->
                    result[grandChild.id] = Pair(GRANDCHILD_X, branchY)
                }
            }
        }
        return result
    }

    private fun adjustZoom(delta: Float) {
        treeZoom = (treeZoom + delta).coerceIn(MIN_TREE_ZOOM, MAX_TREE_ZOOM)
        applyTreeTransform()
    }

    private fun applyTreeTransform() {
        if (nodeActors.isEmpty()) return
        val positions = layoutPositions()
        nodeActors.forEach { (id, card) ->
            val pos = positions[id] ?: return@forEach
            card.setScale(treeZoom)
            card.x = pos.first - NODE_DIAMETER / 2f
            card.y = pos.second - NODE_DIAMETER / 2f
        }
    }

    private fun refresh() {
        val unlocked = coordinator.currentUnlockedTechs()
        starsLabel.setText("Stars: ${coordinator.currentPlayer().stars}")

        for (node in TechTree.all) {
            val card = nodeActors[node.id] ?: continue
            val isUnlocked = node.id in unlocked
            val parentUnlocked = node.requires == null || node.requires in unlocked
            val cost = coordinator.researchCost(node.id)
            val canAfford = coordinator.currentPlayer().stars >= cost
            val fill = when {
                isUnlocked -> unlockedFill
                !parentUnlocked -> lockedFill
                !canAfford -> expensiveFill
                else -> availableFill
            }
            card.background = circleDrawable(fill)
            val costLabel = card.findActor<Label>("cost")
            costLabel?.setText(if (isUnlocked) "Unlocked" else "${cost}*")
        }
    }

    private fun circleDrawable(color: Color): TextureRegionDrawable {
        val cacheKey = color.toIntBits()
        nodeDrawableCache[cacheKey]?.let { return it }
        val pix = Pixmap(NODE_DIAMETER, NODE_DIAMETER, Pixmap.Format.RGBA8888)
        pix.setColor(color)
        pix.fillCircle(NODE_DIAMETER / 2, NODE_DIAMETER / 2, NODE_DIAMETER / 2)
        val tex = Texture(pix)
        pix.dispose()
        val drawable = TextureRegionDrawable(tex)
        nodeDrawableCache[cacheKey] = drawable
        return drawable
    }

    private fun drawArrows() {
        val positions = layoutPositions()
        val radius = NODE_DIAMETER * treeZoom / 2f
        shapeRenderer.projectionMatrix = stage.camera.combined
        shapeRenderer.begin(ShapeRenderer.ShapeType.Filled)
        shapeRenderer.color = Color.LIGHT_GRAY
        for (node in TechTree.all) {
            val parentId = node.requires ?: continue
            val from = positions[parentId] ?: continue
            val to = positions[node.id] ?: continue
            // Line from parent's right edge to child's left edge.
            val x0 = from.first + radius
            val y0 = from.second
            val x1 = to.first - radius
            val y1 = to.second
            shapeRenderer.rectLine(x0, y0, x1, y1, ARROW_THICKNESS)
            // Arrowhead — two short legs pointing back from the tip.
            val dx = x1 - x0
            val dy = y1 - y0
            val len = kotlin.math.sqrt(dx * dx + dy * dy)
            if (len > 1f) {
                val ux = dx / len
                val uy = dy / len
                val hx = x1 - ARROW_HEAD * ux
                val hy = y1 - ARROW_HEAD * uy
                val px = -uy * ARROW_HEAD / 2
                val py = ux * ARROW_HEAD / 2
                shapeRenderer.rectLine(hx + px, hy + py, x1, y1, ARROW_THICKNESS)
                shapeRenderer.rectLine(hx - px, hy - py, x1, y1, ARROW_THICKNESS)
            }
        }
        shapeRenderer.end()
    }

    private companion object {
        const val NODE_DIAMETER: Int = 118
        const val ICON_SIZE: Int = 28
        const val UNIT_ICON_SIZE: Int = 42
        const val ROOT_X: Float = 0f
        const val CHILD_X: Float = 360f
        const val GRANDCHILD_X: Float = 720f
        const val WORLD_CENTER_X: Float = 360f
        const val ROOT_Y_SPACING: Float = 300f
        const val BRANCH_Y_OFFSET: Float = 92f
        const val DEFAULT_TREE_ZOOM: Float = 1.35f
        const val MIN_TREE_ZOOM: Float = 0.45f
        const val MAX_TREE_ZOOM: Float = 1.35f
        const val ZOOM_STEP: Float = 0.08f
        const val PAN_STEP: Float = 80f
        const val ARROW_THICKNESS: Float = 4f
        const val ARROW_HEAD: Float = 18f
    }
}
