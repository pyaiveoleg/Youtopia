package org.youtopia.passandplay

import org.youtopia.data.Building
import org.youtopia.data.City
import org.youtopia.data.Game
import org.youtopia.data.GameEffect
import org.youtopia.data.Player
import org.youtopia.data.Position
import org.youtopia.data.Tile

/**
 * Apply a server-emitted [GameEffect] to a client-side [Game] snapshot.
 *
 * The server progresses its own state inside `GameEffectList.add` (see
 * `server/.../utils/utils.kt`) so its view is always up-to-date. The pass-and-play coordinator
 * keeps its own [Game] copy and otherwise has no way of mirroring those changes — without this
 * helper, every time the coordinator calls `syncGame(_game)` (after recruit/capture/pass turn)
 * the server's progress (population, stars, building changes) gets clobbered by the coordinator's
 * stale copy.
 *
 * Only the effects that matter for client-side gating (recruit affordability, win checks,
 * movement) need exact mirroring; the rest are no-ops here.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod", "ReturnCount")
internal fun Game.applyMirroredEffect(effect: GameEffect, currentPlayerIdx: Int): Game = when (effect) {
    is GameEffect.AddPopulation -> updateCity(currentPlayerIdx, effect.to) { city ->
        city.copy(population = city.population + 1)
    }
    is GameEffect.RemovePopulation -> updateCity(currentPlayerIdx, effect.from) { city ->
        city.copy(population = (city.population - 1).coerceAtLeast(0))
    }
    is GameEffect.UpgradeCity -> {
        val patched = updateCity(currentPlayerIdx, effect.cell) { city ->
            city.copy(level = city.level + 1, population = 0, targetPopulation = effect.targetPopulation)
        }
        patched.updateTile(effect.cell) { tile -> tile.copy(building = effect.city) }
    }
    is GameEffect.UpdateStars -> updatePlayer(currentPlayerIdx) { it.copy(stars = it.stars + effect.delta) }
    is GameEffect.UpdateIncome -> updatePlayer(currentPlayerIdx) { it.copy(income = it.income + effect.delta) }
    is GameEffect.Build -> updateTile(effect.cell) { it.copy(building = effect.building) }
    is GameEffect.BuildRoad -> updateTile(effect.cell) { it.copy(road = true) }
    is GameEffect.AddResource -> updateTile(effect.pos) { it.copy(resource = effect.resource, tribe = effect.tribe) }
    is GameEffect.RemoveResource -> updateTile(effect.pos) { it.copy(resource = null) }
    is GameEffect.DestroyBuilding -> updateTile(effect.cell) { it.copy(building = null) }
    is GameEffect.UpgradeBuilding -> updateTile(effect.cell) { it.copy(building = effect.building) }
    is GameEffect.DowngradeBuilding -> updateTile(effect.cell) { it.copy(building = effect.building) }
    is GameEffect.SwapTerrain -> updateTile(effect.cell) { it.copy(terrain = effect.newTerrain, tribe = effect.tribe) }
    is GameEffect.AddWorkshop -> updateTile(effect.pos) { it.copy(building = effect.city.copy(hasWorkshop = true)) }
    is GameEffect.AddPark -> updateTile(effect.pos) { it.copy(building = effect.city.copy(parksCount = effect.city.parksCount + 1)) }
    is GameEffect.AddWall -> updateTile(effect.pos) { it.copy(building = effect.city.copy(hasWalls = true)) }
    is GameEffect.ConnectToCapital -> updateCity(currentPlayerIdx, effect.pos) { it.copy(connectedToCapital = true) }
    is GameEffect.DisconnectFromCapital -> updateCity(currentPlayerIdx, effect.pos) { it.copy(connectedToCapital = false) }
    is GameEffect.DecrementTempleCounter -> updateTile(effect.pos) { tile ->
        val b = tile.building
        if (b is Building.Temple<*>) tile.copy(building = b.decrementCounter()) else tile
    }
    is GameEffect.UpdateTerritory -> {
        val patchedTiles = tiles.mapIndexed { pos, tile ->
            if (pos in effect.territory) tile.copy(owner = currentPlayerIdx, city = effect.city) else tile
        }
        copy(tiles = patchedTiles).updateCity(currentPlayerIdx, effect.city) { city ->
            city.copy(territory = effect.territory)
        }
    }
    // The rest don't affect coordinator-relevant state (water routes, pass turn).
    is GameEffect.ChartWaterRoutes,
    is GameEffect.EraseWaterRoutes,
    is GameEffect.PassTurn -> this
}

private fun Game.updateTile(pos: Position, block: (Tile) -> Tile): Game {
    val newTiles = tiles.toMutableList()
    newTiles[pos] = block(newTiles[pos])
    return copy(tiles = newTiles)
}

private fun Game.updatePlayer(idx: Int, block: (Player) -> Player): Game {
    val newPlayers = players.toMutableList()
    newPlayers[idx] = block(newPlayers[idx])
    return copy(players = newPlayers)
}

private fun Game.updateCity(playerIdx: Int, cityPos: Position, block: (City) -> City): Game = updatePlayer(playerIdx) { player ->
    val city = player.cities[cityPos] ?: return@updatePlayer player
    player.copy(cities = player.cities + (cityPos to block(city)))
}
