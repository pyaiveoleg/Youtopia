package org.youtopia.passandplay

import org.youtopia.data.Building
import org.youtopia.data.Game
import org.youtopia.data.Player
import org.youtopia.data.Troop
import kotlin.math.min

internal fun Game.withRecalculatedScores(playerTechs: List<Set<String>>): Game = copy(
    players = players.mapIndexed { idx, player ->
        player.copy(score = calculateScore(idx, player, playerTechs.getOrNull(idx).orEmpty()))
    },
)

private fun Game.calculateScore(playerIdx: Int, player: Player, techs: Set<String>): Int {
    val territoryScore = tiles.count { it.owner == playerIdx } * 20
    val explorationScore = (tiles.size - player.fog.size) * 5
    val cityScore = player.cities.values.sumOf { city -> 100 + (city.level - 1).coerceAtLeast(0) * 50 }
    val unitScore = player.troops.values.sumOf(::unitScore)
    val parkScore = player.cities.keys.sumOf { pos ->
        (tiles[pos].building as? Building.City)?.parksCount?.times(250) ?: 0
    }
    val monumentScore = tiles.count { tile ->
        tile.owner == playerIdx && tile.building is Building.Monument
    } * 400
    val templeScore = tiles.sumOf { tile ->
        val temple = tile.building as? Building.Temple<*> ?: return@sumOf 0
        if (tile.owner == playerIdx) min(500, 100 + (temple.level - 1).coerceAtLeast(0) * 100) else 0
    }
    val techScore = techs.sumOf { techId -> TechTree.level(techId) * 100 }
    return territoryScore + explorationScore + cityScore + unitScore + parkScore + monumentScore + templeScore + techScore
}

private fun unitScore(troop: Troop): Int {
    val name = troop.name.lowercase()
    if (name in SUPER_UNITS) return 50
    val cost = troop.price.takeIf { it > 0 } ?: UnitTypes.byName(troop.name)?.cost ?: 0
    return cost * 5
}

private val SUPER_UNITS = setOf(
    "giant",
    "crab",
    "dragon",
    "baby dragon",
    "fire dragon",
)
