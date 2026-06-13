package org.youtopia.passandplay

import com.badlogic.gdx.Gdx

/**
 * Stats for a unit type, mirroring the columns of `assets/units.csv`.
 *
 * `attack` and `defense` are floats because units like Knight and Cloak have fractional stats.
 * Super/special units can be present for combat/info while still being hidden from city recruit
 * buttons through [recruitable].
 */
data class UnitType(
    val name: String,
    val cost: Int,
    val attack: Float,
    val defense: Float,
    val hp: Int,
    val movement: Int,
    val range: Int,
    val skills: List<String>,
    val recruitable: Boolean,
)

object UnitTypes {

    private val cached: List<UnitType> by lazy { loadFromAssets() }

    fun all(): List<UnitType> = cached

    fun recruitable(): List<UnitType> = cached.filter(UnitType::recruitable)

    fun byName(name: String): UnitType? = cached.firstOrNull { it.name.equals(name, ignoreCase = true) }

    private fun loadFromAssets(): List<UnitType> {
        val file = Gdx.files.internal("units.csv")
        if (!file.exists()) return emptyList()
        return file.readString().lineSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() }
            .drop(1)
            .mapNotNull(::parseRow)
            .toList()
    }

    @Suppress("ReturnCount", "MagicNumber", "ComplexCondition")
    private fun parseRow(line: String): UnitType? {
        val cols = splitCsv(line)
        if (cols.size < 9) return null
        val cost = cols[1].trim().toIntOrNull()
        val attack = cols[2].trim().toFloatOrNull()
        val defense = cols[3].trim().toFloatOrNull()
        val hp = cols[4].trim().toIntOrNull()
        val movement = cols[5].trim().toIntOrNull()
        val range = cols[6].trim().toIntOrNull()
        if (cost == null || attack == null || defense == null ||
            hp == null || movement == null || range == null
        ) return null
        return UnitType(
            name = cols[0].trim(),
            cost = cost,
            attack = attack,
            defense = defense,
            hp = hp,
            movement = movement,
            range = range,
            skills = parseSkillsCell(cols[7]),
            recruitable = cols[8].trim().equals("true", ignoreCase = true),
        )
    }

    /** CSV split that respects double-quoted fields. */
    private fun splitCsv(line: String): List<String> {
        val out = mutableListOf<String>()
        val buf = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    out.add(buf.toString())
                    buf.clear()
                }
                else -> buf.append(ch)
            }
        }
        out.add(buf.toString())
        return out
    }

    /** Turn the `skills_list` cell into a list of skill ids. */
    private fun parseSkillsCell(raw: String): List<String> {
        val inner = raw.trim().trim('[', ']').trim()
        if (inner.isEmpty()) return emptyList()
        return inner.split(',').map { it.trim().trim('\'', '"') }.filter { it.isNotEmpty() }
    }
}
