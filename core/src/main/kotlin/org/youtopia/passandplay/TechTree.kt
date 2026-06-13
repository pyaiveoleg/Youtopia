package org.youtopia.passandplay

import org.youtopia.data.Tribe

/**
 * Single tech node in the Polytopia human-tribe technology tree.
 */
data class TechNode(
    val id: String,
    val requires: String?,
    val actions: List<String>,
) {
    val displayName: String get() = id.split('_').joinToString(" ") { word ->
        word.replaceFirstChar { it.uppercaseChar() }
    }
}

/**
 * Static configuration of the regular human-tribe technology tree.
 *
 * Each tech has a parent (`requires`); the depth in the tree is its `level`. Cost to research
 * scales with the number of cities the player owns:
 *
 *   cost = COST_BASE + cityCount * level
 */
object TechTree {

    /** Insertion order doubles as the vertical layout order within each level. */
    val nodes: Map<String, TechNode> = linkedMapOf(
        "climbing" to TechNode("climbing", requires = null, actions = listOf("mountain", "metal")),
        "mining" to TechNode("mining", requires = "climbing", actions = listOf("mine")),
        "smithery" to TechNode("smithery", requires = "mining", actions = listOf("forge", "swordsman")),
        "meditation" to TechNode("meditation", requires = "climbing", actions = listOf("mountain_temple", "pacifist")),
        "philosophy" to TechNode("philosophy", requires = "meditation", actions = listOf("mindbender", "literacy", "genius")),

        "fishing" to TechNode("fishing", requires = null, actions = listOf("fish", "port", "raft", "starfish")),
        "sailing" to TechNode("sailing", requires = "fishing", actions = listOf("scout", "ocean")),
        "navigation" to TechNode("navigation", requires = "sailing", actions = listOf("bomber", "starfish")),
        "ramming" to TechNode("ramming", requires = "fishing", actions = listOf("rammer")),
        "aquatism" to TechNode("aquatism", requires = "ramming", actions = listOf("water_temple", "water_defense")),

        "hunting" to TechNode("hunting", requires = null, actions = listOf("game")),
        "archery" to TechNode("archery", requires = "hunting", actions = listOf("archer", "forest_defense")),
        "spiritualism" to TechNode("spiritualism", requires = "archery", actions = listOf("forest_temple", "grow_forest")),
        "forestry" to TechNode("forestry", requires = "hunting", actions = listOf("lumber_hut", "clear_forest")),
        "mathematics" to TechNode("mathematics", requires = "forestry", actions = listOf("catapult", "sawmill")),

        "organization" to TechNode("organization", requires = null, actions = listOf("fruit", "crop")),
        "farming" to TechNode("farming", requires = "organization", actions = listOf("farm")),
        "construction" to TechNode("construction", requires = "farming", actions = listOf("windmill", "burn_forest")),
        "strategy" to TechNode("strategy", requires = "organization", actions = listOf("defender", "peace_treaty")),
        "diplomacy" to TechNode("diplomacy", requires = "strategy", actions = listOf("cloak", "embassy", "capital_vision")),

        "riding" to TechNode("riding", requires = null, actions = listOf("rider")),
        "roads" to TechNode("roads", requires = "riding", actions = listOf("road", "network")),
        "trade" to TechNode("trade", requires = "roads", actions = listOf("market", "wealth")),
        "free_spirit" to TechNode("free_spirit", requires = "riding", actions = listOf("temple", "disband")),
        "chivalry" to TechNode("chivalry", requires = "free_spirit", actions = listOf("knight", "destroy")),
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

    /** Action-id (as it appears in the node `actions` lists) to tech that unlocks it. */
    val actionToTech: Map<String, String> by lazy {
        nodes.values.flatMap { node -> node.actions.map { action -> action to node.id } }.toMap()
    }

    fun startingTechsFor(tribe: Tribe): Set<String> = when (tribe) {
        Tribe.XIN_XI -> setOf("climbing")
        Tribe.KICKOO -> setOf("fishing")
        Tribe.BARDUR -> setOf("hunting")
        Tribe.IMPERIUS -> setOf("organization")
        Tribe.OUMAJI -> setOf("riding")
        Tribe.HOODRICK -> setOf("archery")
        Tribe.ZEBASI -> setOf("farming")
        Tribe.YADAKK -> setOf("roads")
        Tribe.QUETZALI -> setOf("strategy")
        Tribe.VENGIR -> setOf("smithery")
        Tribe.AI_MO -> setOf("philosophy")
        Tribe.LUXIDOOR -> emptySet()
    }

    private const val COST_BASE = 4
}
