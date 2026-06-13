package org.youtopia.passandplay

import org.youtopia.data.Building
import org.youtopia.data.City
import org.youtopia.data.Game
import org.youtopia.data.Player
import org.youtopia.data.Position
import org.youtopia.data.Tribe

const val PLAYER0_COLOR: Int = 0x3E68E0
const val PLAYER1_COLOR: Int = 0xE03E3E

/**
 * Take a freshly generated single-player [Game] and produce a two-player game where each player
 * owns exactly one city — their capital — and everything else that was generated as a city is
 * turned into an unowned [Building.Village] on the map. The leftmost city on the left half
 * becomes player 0's capital; the rightmost city on the right half becomes player 1's. Tiles that
 * were owned in the original (the 3×3 around every generated city) are reset to ownerless except
 * for the 3×3 around the two chosen capitals.
 *
 * If all generated cities happened to land on a single side of the map the original game is
 * returned unchanged.
 */
@Suppress("LongMethod")
fun splitGameForPassAndPlay(
    originalGame: Game,
    p1Tribe: Tribe = Tribe.IMPERIUS,
    p2Tribe: Tribe = Tribe.IMPERIUS,
    p2StartingStarBonus: Int = 0,
    p2Name: String = "Player2",
): Game {
    require(originalGame.players.size == 1) { "Expected single-player game to split" }
    val originalPlayer = originalGame.players[0]
    val midX = originalGame.size.first / 2

    fun isPlayer0Tile(pos: Position): Boolean = pos % originalGame.size.first < midX

    val leftSideCities = originalPlayer.cities.filter { (pos, _) -> isPlayer0Tile(pos) }
    val rightSideCities = originalPlayer.cities.filter { (pos, _) -> !isPlayer0Tile(pos) }

    if (leftSideCities.isEmpty() || rightSideCities.isEmpty()) return originalGame

    val player0CapitalPos = leftSideCities.keys.minBy { it % originalGame.size.first }
    val player1CapitalPos = rightSideCities.keys.maxBy { it % originalGame.size.first }

    val newTiles = originalGame.tiles.toMutableList()
    val tribeAreaOwners = buildBalancedTribeAreas(originalGame.size, player0CapitalPos, player1CapitalPos)
    for (pos in newTiles.indices) {
        newTiles[pos] = newTiles[pos].copy(tribe = if (tribeAreaOwners[pos] == 0) p1Tribe else p2Tribe)
    }

    fun adjustCapitalCity(original: City): City =
        original.copy(isCapital = true, income = original.level + 1)

    fun replaceTileBuildingWithCity(pos: Position, tribe: Tribe) {
        val tile = newTiles[pos]
        val current = tile.building
        if (current is Building.City) {
            newTiles[pos] = tile.copy(building = current.copy(isCapital = true, tribe = tribe))
        }
    }

    fun replaceTileBuildingWithVillage(pos: Position) {
        newTiles[pos] = newTiles[pos].copy(building = Building.Village)
    }

    // Step 1: clear ownership and city refs from EVERY tile that was previously owned.
    // We will re-establish ownership only for the chosen capitals' 3x3 areas below.
    originalPlayer.cities.values.forEach { city ->
        city.territory.forEach { tilePos ->
            newTiles[tilePos] = newTiles[tilePos].copy(owner = null, city = null)
        }
    }

    // Step 2: turn every previously-generated city into a Village,
    // except for the two chosen capitals which remain Building.City.
    originalPlayer.cities.keys.forEach { cityPos ->
        when (cityPos) {
            player0CapitalPos -> replaceTileBuildingWithCity(cityPos, p1Tribe)
            player1CapitalPos -> replaceTileBuildingWithCity(cityPos, p2Tribe)
            else -> replaceTileBuildingWithVillage(cityPos)
        }
    }

    // Step 3: re-establish ownership of each capital's 3x3 territory.
    val player0Capital = adjustCapitalCity(leftSideCities.getValue(player0CapitalPos))
    val player1Capital = adjustCapitalCity(rightSideCities.getValue(player1CapitalPos))

    fun assignOwnership(territoryPositions: Set<Position>, ownerId: Int, cityPos: Position) {
        territoryPositions.forEach { pos ->
            newTiles[pos] = newTiles[pos].copy(owner = ownerId, city = cityPos)
        }
    }
    assignOwnership(player0Capital.territory, ownerId = 0, cityPos = player0CapitalPos)
    assignOwnership(player1Capital.territory, ownerId = 1, cityPos = player1CapitalPos)

    val player0Cities = mapOf(player0CapitalPos to player0Capital)
    val player1Cities = mapOf(player1CapitalPos to player1Capital)

    val player0Income = player0Cities.values.sumOf { it.income }
    val player1Income = player1Cities.values.sumOf { it.income }
    val allPositions = (0..<originalGame.size.first * originalGame.size.second).toSet()

    fun startingFog(capitalPos: Position): Set<Position> =
        allPositions - visibleAround(originalGame.size, capitalPos)

    // Drop original troops — game starts clean on both sides.
    val newPlayer0 = originalPlayer.copy(
        cities = player0Cities,
        income = player0Income,
        stars = STARTING_STARS,
        score = originalPlayer.score / 2,
        fog = startingFog(player0CapitalPos),
        troops = emptyMap(),
        color = PLAYER0_COLOR,
        tribe = p1Tribe,
    )

    val newPlayer1 = Player(
        id = 1,
        name = p2Name,
        tribe = p2Tribe,
        color = PLAYER1_COLOR,
        score = originalPlayer.score / 2,
        stars = STARTING_STARS + p2StartingStarBonus,
        income = player1Income,
        fog = startingFog(player1CapitalPos),
        cities = player1Cities,
        troops = emptyMap(),
        taskProgress = emptyMap(),
    )

    return originalGame.copy(
        tiles = newTiles,
        players = listOf(newPlayer0, newPlayer1),
        currentPlayerIndex = 0,
    )
}

@Suppress("NestedBlockDepth")
private fun buildBalancedTribeAreas(
    size: Pair<Int, Int>,
    player0Capital: Position,
    player1Capital: Position,
): IntArray {
    val length = size.first * size.second
    val owners = IntArray(length) { UNASSIGNED_AREA }
    val frontiers = listOf(ArrayDeque<Position>(), ArrayDeque<Position>())
    val counts = IntArray(2)

    fun seed(owner: Int, pos: Position) {
        owners[pos] = owner
        frontiers[owner].add(pos)
        counts[owner] = 1
    }

    seed(0, player0Capital)
    seed(1, player1Capital)
    var assigned = 2

    while (assigned < length) {
        val preferred = if (counts[0] <= counts[1]) 0 else 1
        val ownerOrder = intArrayOf(preferred, 1 - preferred)
        var progressed = false

        for (owner in ownerOrder) {
            while (frontiers[owner].isNotEmpty() && !progressed) {
                val from = frontiers[owner].removeFirst()
                val next = neighbours(from, size).firstOrNull { owners[it] == UNASSIGNED_AREA }
                if (next != null) {
                    owners[next] = owner
                    counts[owner]++
                    assigned++
                    frontiers[owner].addLast(from)
                    frontiers[owner].addLast(next)
                    progressed = true
                }
            }
        }

        if (!progressed) {
            val fallback = owners.indexOfFirst { it == UNASSIGNED_AREA }
            if (fallback < 0) break
            val owner = if (distance(size, fallback, player0Capital) <= distance(size, fallback, player1Capital)) 0 else 1
            owners[fallback] = owner
            counts[owner]++
            assigned++
            frontiers[owner].addLast(fallback)
        }
    }

    return owners
}

private fun neighbours(pos: Position, size: Pair<Int, Int>): List<Position> = buildList {
    val width = size.first
    val height = size.second
    val x = pos % width
    val y = pos / width
    if (x > 0) add(pos - 1)
    if (x < width - 1) add(pos + 1)
    if (y > 0) add(pos - width)
    if (y < height - 1) add(pos + width)
}

private fun distance(size: Pair<Int, Int>, from: Position, to: Position): Int {
    val width = size.first
    val dx = from % width - to % width
    val dy = from / width - to / width
    return dx * dx + dy * dy
}

private fun visibleAround(size: Pair<Int, Int>, center: Position, radius: Int = 1): Set<Position> {
    val width = size.first
    val height = size.second
    val cx = center % width
    val cy = center / width
    return buildSet {
        for (dy in -radius..radius) for (dx in -radius..radius) {
            val nx = cx + dx
            val ny = cy + dy
            if (nx in 0 until width && ny in 0 until height) add(ny * width + nx)
        }
    }
}

private const val STARTING_STARS = 5
private const val UNASSIGNED_AREA = -1
