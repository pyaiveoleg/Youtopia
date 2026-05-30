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
fun splitGameForPassAndPlay(
    originalGame: Game,
    p1Tribe: Tribe = Tribe.IMPERIUS,
    p2Tribe: Tribe = Tribe.IMPERIUS,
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

    // Drop original troops — game starts clean on both sides.
    val newPlayer0 = originalPlayer.copy(
        cities = player0Cities,
        income = player0Income,
        stars = STARTING_STARS,
        score = originalPlayer.score / 2,
        troops = emptyMap(),
        color = PLAYER0_COLOR,
        tribe = p1Tribe,
    )

    val newPlayer1 = Player(
        id = 1,
        name = "Player2",
        tribe = p2Tribe,
        color = PLAYER1_COLOR,
        score = originalPlayer.score / 2,
        stars = STARTING_STARS,
        income = player1Income,
        fog = emptySet(),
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

private const val STARTING_STARS = 5
