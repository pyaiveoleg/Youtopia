package org.youtopia

import com.badlogic.gdx.Gdx
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.youtopia.data.Building
import org.youtopia.data.City
import org.youtopia.data.Game
import org.youtopia.data.Player
import org.youtopia.data.Position
import org.youtopia.data.Resource
import org.youtopia.data.Terrain
import org.youtopia.data.Tile
import org.youtopia.data.Tribe
import org.youtopia.passandplay.PLAYER0_COLOR
import org.youtopia.utils.getFileHandle

@Serializable
internal data class CustomMapSpec(
    val name: String,
    val width: Int,
    val height: Int,
    val rows: List<String>,
)

internal data class MapChoice(
    val displayName: String,
    val mapType: MapType? = null,
    val customMap: CustomMapSpec? = null,
) {
    companion object {
        fun generated(type: MapType): MapChoice = MapChoice(type.displayName, mapType = type)
    }
}

internal object CustomMapCatalog {
    private val json = Json { ignoreUnknownKeys = true }

    fun choices(): List<MapChoice> =
        MapType.entries.map { MapChoice.generated(it) } + loadCustomMaps().map { spec ->
            MapChoice(displayName = "Custom: ${spec.name}", customMap = spec)
        }

    private fun loadCustomMaps(): List<CustomMapSpec> =
        loadInternal("custom_maps") + loadExternal("custom_maps") + loadLocal("custom_maps")

    private fun loadInternal(path: String): List<CustomMapSpec> =
        readDirectory(Gdx.files.internal(path))

    private fun loadExternal(path: String): List<CustomMapSpec> =
        readDirectory(getFileHandle(path))

    private fun loadLocal(path: String): List<CustomMapSpec> =
        readDirectory(Gdx.files.local(path))

    private fun readDirectory(dir: com.badlogic.gdx.files.FileHandle): List<CustomMapSpec> {
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.list(".json").mapNotNull { file ->
            runCatching { json.decodeFromString<CustomMapSpec>(file.readString()) }
                .getOrNull()
                ?.takeIf { spec -> spec.rows.size == spec.height && spec.rows.all { row -> row.length == spec.width } }
        }
    }
}

internal fun CustomMapSpec.toGame(tribe: Tribe): Game {
    val cityPositions = rows.flatMapIndexed { y, row ->
        row.mapIndexedNotNull { x, ch -> if (ch == 'C') y * width + x else null }
    }.ifEmpty { listOf((height / 2) * width + width / 2) }

    val cities = cityPositions.mapIndexed { idx, pos ->
        pos to City(
            name = "${name.take(8)} ${idx + 1}",
            territory = squareAround(pos, radius = 1),
            isCapital = idx == 0,
            income = if (idx == 0) 2 else 1,
        )
    }.toMap()

    val cityByTile = mutableMapOf<Position, Position>()
    cities.forEach { (cityPos, city) ->
        city.territory.forEach { cityByTile[it] = cityPos }
    }

    val tiles = (0..<width * height).map { pos ->
        val ch = rows[pos / width][pos % width]
        val city = cities[pos]
        val building = when {
            city != null -> Building.City(
                name = city.name,
                tribe = tribe,
                isCapital = city.isCapital,
            )
            ch == 'V' -> Building.Village
            ch == 'R' || ch == 'u' || ch == 'U' -> Building.Ruin
            else -> null
        }
        Tile(
            terrain = terrainFor(ch),
            tribe = tribe,
            resource = resourceFor(ch),
            building = building,
            owner = if (pos in cityByTile) 0 else null,
            city = cityByTile[pos],
        )
    }

    val allPositions = (0..<width * height).toSet()
    val capital = cities.entries.firstOrNull { it.value.isCapital }?.key ?: cities.keys.first()
    val player = Player(
        id = 0,
        name = "Player",
        tribe = tribe,
        color = PLAYER0_COLOR,
        score = 0,
        stars = STARTING_STARS,
        income = cities.values.sumOf { it.income },
        fog = allPositions - squareAround(capital, radius = 1),
        cities = cities,
        troops = emptyMap(),
    )

    return Game(
        tiles = tiles,
        size = width to height,
        players = listOf(player),
        turn = 0,
        currentPlayerIndex = 0,
    )
}

private fun CustomMapSpec.squareAround(center: Int, radius: Int): Set<Int> = buildSet {
    val cx = center % width
    val cy = center / width
    for (dy in -radius..radius) for (dx in -radius..radius) {
        val x = cx + dx
        val y = cy + dy
        if (x in 0 until width && y in 0 until height) add(y * width + x)
    }
}

private fun terrainFor(ch: Char): Terrain = when (ch) {
    'f' -> Terrain.FOREST
    'm', 'x' -> Terrain.MOUNTAIN
    'w', 's', '$', 'u' -> Terrain.WATER
    'o', 'U' -> Terrain.OCEAN
    else -> Terrain.FIELD
}

private fun resourceFor(ch: Char): Resource? = when (ch) {
    'a' -> Resource.Fruit
    'h' -> Resource.Game
    'c' -> Resource.Crop
    'x' -> Resource.Metal
    's' -> Resource.Fish
    '$' -> Resource.Starfish
    else -> null
}

private const val STARTING_STARS = 5
