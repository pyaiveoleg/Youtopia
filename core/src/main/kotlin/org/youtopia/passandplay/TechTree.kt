package org.youtopia.passandplay

/**
 * Single tech node. Mirrors one entry in `assets/tech.json`:
 *   "organization": { "require": null, "actions": ["fruit"] }
 */
data class TechNode(
    val id: String,
    val requires: String?,
    val actions: List<String>,
) {
    val displayName: String get() = id.replaceFirstChar { it.uppercaseChar() }
}

/**
 * Static configuration of the tech tree, the Kotlin translation of `assets/tech.json`.
 *
 * Each tech has a parent (`requires`); the depth in the tree is its `level`. Cost to research
 * scales with the number of cities the player owns:
 *
 *   cost = COST_BASE + cityCount * level
 *
 * Examples (per user spec): organization=lvl1, farming=lvl2, diplomacy=lvl3.
 */
object TechTree {

    /** Insertion order doubles as the vertical layout order within each level. */
    val nodes: Map<String, TechNode> = linkedMapOf(
        "organization" to TechNode("organization", requires = null, actions = listOf("fruit")),
        "farming" to TechNode("farming", requires = "organization", actions = listOf("farm")),
        "construction" to TechNode("construction", requires = "farming", actions = listOf("windmill", "destroy")),
        "strategy" to TechNode("strategy", requires = "organization", actions = listOf("defender")),
        "diplomacy" to TechNode("diplomacy", requires = "strategy", actions = emptyList()),
    )

    val all: List<TechNode> get() = nodes.values.toList()

    fun byId(id: String): TechNode? = nodes[id]

    private val levelCache: Map<String, Int> by lazy {
        nodes.keys.associateWith { computeLevel(it) }
    }

    private fun computeLevel(id: String): Int {
        var depth = 1
        var current = nodes[id]?.requires
        while (current != null) {
            depth++
            current = nodes[current]?.requires
        }
        return depth
    }

    /** Depth in the tree, where roots (no `requires`) are level 1. */
    fun level(id: String): Int = levelCache[id] ?: 1

    /** Cost to research: 4 + cityCount * level. */
    fun cost(id: String, cityCount: Int): Int = COST_BASE + cityCount * level(id)

    /** Action-id (as it appears in tech.json `actions` lists) → tech that unlocks it. */
    val actionToTech: Map<String, String> by lazy {
        nodes.values.flatMap { node -> node.actions.map { action -> action to node.id } }.toMap()
    }

    private const val COST_BASE = 4
}
