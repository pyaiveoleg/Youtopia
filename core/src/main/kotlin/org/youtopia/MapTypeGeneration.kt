package org.youtopia

import org.youtopia.data.Building
import org.youtopia.data.Game
import org.youtopia.data.Resource
import org.youtopia.data.Terrain
import org.youtopia.data.Tile
import kotlin.math.abs
import kotlin.math.max

internal fun Game.withMapType(type: MapType): Game {
    val protectedLand = protectedLandPositions()
    val terrainPatched = if (type == MapType.DEFAULT) {
        this
    } else {
        applyTerrainProfile(type, protectedLand)
    }
    return terrainPatched.ensureRuins().ensureStarfish()
}

private fun Game.applyTerrainProfile(type: MapType, protectedLand: Set<Int>): Game {
    val landMask = tiles.indices.associateWith { pos ->
        pos in protectedLand || isProfileLand(type, pos)
    }
    val terrainTiles = tiles.mapIndexed { pos, tile ->
        val terrain = if (landMask.getValue(pos)) {
            if (tile.building is Building.City || tile.building is Building.Village) Terrain.FIELD else landTerrain(pos, tile)
        } else {
            Terrain.WATER
        }
        tile.copy(
            terrain = terrain,
            resource = compatibleResource(tile.resource, terrain, pos),
            building = compatibleBuilding(tile.building, terrain),
            road = tile.road && terrain.isLand(),
        )
    }
    val withOcean = terrainTiles.mapIndexed { pos, tile ->
        if (tile.terrain.isWater()) tile.copy(terrain = waterTerrain(pos, terrainTiles)) else tile
    }
    return copy(tiles = withOcean)
}

private fun Game.protectedLandPositions(): Set<Int> = buildSet {
    players.forEach { player ->
        player.cities.keys.forEach { city ->
            add(city)
            addAll(squareAround(city, radius = 1))
        }
    }
    tiles.forEachIndexed { pos, tile ->
        when (tile.building) {
            is Building.City,
            Building.Village -> {
                add(pos)
                addAll(squareAround(pos, radius = 1))
            }
            else -> Unit
        }
    }
}

private fun Game.isProfileLand(type: MapType, pos: Int): Boolean {
    val width = size.first
    val height = size.second
    val x = pos % width
    val y = pos / width
    val nx = x / max(1f, width - 1f)
    val ny = y / max(1f, height - 1f)
    val noise = smoothNoise(x, y, type.ordinal * 97 + 11)
    val center = max(abs(nx - 0.5f), abs(ny - 0.5f))
    val edge = max(abs(nx - 0.5f) * 2f, abs(ny - 0.5f) * 2f)

    return when (type) {
        MapType.DEFAULT -> tiles[pos].terrain.isLand()
        MapType.DRYLANDS -> noise > 0.06f
        MapType.LAKES -> noise > 0.28f
        MapType.CONTINENTS -> smoothNoise(x / 2, y / 2, 301) + (0.12f - edge * 0.08f) > 0.48f
        MapType.PANGEA -> center + noise * 0.32f < 0.58f
        MapType.ARCHIPELAGO -> smoothNoise(x, y, 503) > 0.64f || smoothNoise(x / 2, y / 2, 709) > 0.72f
        MapType.WATER_WORLD -> noise > 0.94f
    }
}

private fun Game.landTerrain(pos: Int, tile: Tile): Terrain {
    if (tile.terrain.isLand()) return tile.terrain
    val x = pos % size.first
    val y = pos / size.first
    val noise = smoothNoise(x, y, 41)
    return when {
        noise < 0.12f -> Terrain.MOUNTAIN
        noise < 0.38f -> Terrain.FOREST
        else -> Terrain.FIELD
    }
}

private fun Game.waterTerrain(pos: Int, tiles: List<Tile>): Terrain {
    val waterNeighbours = neighbours8(pos).count { tiles[it].terrain.isWater() }
    return if (waterNeighbours >= 7) Terrain.OCEAN else Terrain.WATER
}

private fun compatibleResource(resource: Resource?, terrain: Terrain, pos: Int): Resource? = when {
    terrain.isWater() -> when {
        resource is Resource.Fish || resource is Resource.Starfish -> resource
        noise01(pos, 919) < 0.10f -> Resource.Fish
        else -> null
    }
    resource is Resource.Fish || resource is Resource.Starfish -> null
    else -> resource
}

private fun compatibleBuilding(building: Building?, terrain: Terrain): Building? = when {
    building == null -> null
    building is Building.City || building is Building.Village -> building
    building is Building.Ruin -> building
    terrain.isWater() -> when (building) {
        is Building.Port,
        is Building.Lighthouse,
        is Building.Bridge -> building
        else -> null
    }
    building is Building.Port || building is Building.Lighthouse -> null
    else -> building
}

private fun Game.ensureRuins(): Game {
    val target = targetRuinCount(size.first * size.second)
    val existing = tiles.count { it.building is Building.Ruin }
    if (existing >= target) return this

    val newTiles = tiles.toMutableList()
    var placed = existing
    val candidates = tiles.indices
        .sortedWith(compareBy<Int> { noise01(it, 1701) }.thenBy { it })
    for (pos in candidates) {
        if (placed >= target) break
        val tile = newTiles[pos]
        if (!canPlaceRuin(pos, newTiles)) continue
        newTiles[pos] = tile.copy(building = Building.Ruin, resource = null, road = false)
        placed++
    }
    return copy(tiles = newTiles)
}

private fun Game.canPlaceRuin(pos: Int, tiles: List<Tile>): Boolean {
    val tile = tiles[pos]
    if (tile.building != null || tile.owner != null || tile.resource != null) return false
    if (tile.terrain != Terrain.FIELD && tile.terrain != Terrain.FOREST &&
        tile.terrain != Terrain.MOUNTAIN && tile.terrain != Terrain.OCEAN
    ) return false
    return neighbours8(pos).none { neighbour ->
        when (tiles[neighbour].building) {
            is Building.City,
            Building.Village,
            Building.Ruin -> true
            else -> false
        }
    }
}

private fun Game.ensureStarfish(): Game {
    val water = tiles.indices.filter { tiles[it].terrain.isWater() }
    val target = water.size / STARFISH_WATER_TILES
    val existing = tiles.count { it.resource is Resource.Starfish }
    if (existing >= target) return this

    val newTiles = tiles.toMutableList()
    var placed = existing
    val candidates = water.sortedWith(compareBy<Int> { noise01(it, 2309) }.thenBy { it })
    for (pos in candidates) {
        if (placed >= target) break
        val tile = newTiles[pos]
        if (tile.building != null || tile.resource != null) continue
        if (neighbours8(pos).any { newTiles[it].resource is Resource.Starfish }) continue
        newTiles[pos] = tile.copy(resource = Resource.Starfish)
        placed++
    }
    return copy(tiles = newTiles)
}

private fun Game.squareAround(center: Int, radius: Int): Set<Int> {
    val width = size.first
    val height = size.second
    val cx = center % width
    val cy = center / width
    return buildSet {
        for (dy in -radius..radius) for (dx in -radius..radius) {
            val x = cx + dx
            val y = cy + dy
            if (x in 0 until width && y in 0 until height) add(y * width + x)
        }
    }
}

private fun Game.neighbours8(pos: Int): List<Int> {
    val width = size.first
    val height = size.second
    val x = pos % width
    val y = pos / width
    return buildList {
        for (dy in -1..1) for (dx in -1..1) {
            if (dx == 0 && dy == 0) continue
            val nx = x + dx
            val ny = y + dy
            if (nx in 0 until width && ny in 0 until height) add(ny * width + nx)
        }
    }
}

private fun Terrain.isLand(): Boolean = this == Terrain.FIELD || this == Terrain.FOREST || this == Terrain.MOUNTAIN
private fun Terrain.isWater(): Boolean = this == Terrain.WATER || this == Terrain.OCEAN

private fun smoothNoise(x: Int, y: Int, salt: Int): Float {
    val center = noise01(x * 17 + y * 31, salt) * 0.45f
    val wide = noise01((x / 3) * 37 + (y / 3) * 43, salt + 13) * 0.35f
    val fine = noise01(x * 101 + y * 53, salt + 29) * 0.20f
    return center + wide + fine
}

private fun noise01(value: Int, salt: Int): Float {
    var n = value.toLong() * 1_103_515_245L + salt.toLong() * 12_345L
    n = (n xor (n shr 16)) * 2_246_822_519L
    n = (n xor (n shr 13)) * 3_266_489_917L
    n = n xor (n shr 16)
    return ((n and 0x7fffffffL).toFloat() / 0x7fffffffL.toFloat()).coerceIn(0f, 1f)
}

private fun targetRuinCount(area: Int): Int = when {
    area <= 121 -> 4
    area <= 196 -> 5
    area <= 256 -> 7
    area <= 324 -> 9
    area <= 400 -> 11
    else -> 23
}

private const val STARFISH_WATER_TILES = 25
