package org.youtopia.passandplay

import com.badlogic.gdx.Gdx

/**
 * Stats for a recruitable unit, mirroring the columns of [units.csv]:
 *  `name, cost, , attack, defence, hp, movement, range, skills_list`
 *
 * The empty header column after `cost` is a quirk of the source file — data rows have one fewer
 * field than the header, so the parser reads by position from the data row and ignores the
 * header's spurious empty cell.
 *
 * `attack` and `defense` are floats because the Polytopia v116 set has units like Knight
 * (attack=3.5) and Cloak (defense=0.5).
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
)

object UnitTypes {

    private val cached: List<UnitType> by lazy { loadFromAssets() }

    fun all(): List<UnitType> = cached

    fun byName(name: String): UnitType? = cached.firstOrNull { it.name.equals(name, ignoreCase = true) }

    private fun loadFromAssets(): List<UnitType> {
        val file = Gdx.files.internal("units.csv")
        if (!file.exists()) return emptyList()
        return file.readString().lineSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() }
            .drop(1) // header
            .mapNotNull(::parseRow)
            .toList()
    }

    @Suppress("ReturnCount", "MagicNumber", "ComplexCondition")
    private fun parseRow(line: String): UnitType? {
        val cols = splitCsv(line)
        if (cols.size < 8) return null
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
        )
    }

    /** CSV split that respects double-quoted fields (commas inside `"..."` are not separators). */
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

    /** Turn the `skills_list` cell (e.g. `['dash', 'fortify']` or `[]`) into a List<String>. */
    private fun parseSkillsCell(raw: String): List<String> {
        val inner = raw.trim().trim('[', ']').trim()
        if (inner.isEmpty()) return emptyList()
        return inner.split(',').map { it.trim().trim('\'', '"') }.filter { it.isNotEmpty() }
    }
}
