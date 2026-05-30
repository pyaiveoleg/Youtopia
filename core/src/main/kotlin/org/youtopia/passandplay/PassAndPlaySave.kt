package org.youtopia.passandplay

import kotlinx.serialization.Serializable
import org.youtopia.data.Game

/**
 * One slot in the saved-games list for pass-and-play. The full server-side game state (tiles,
 * cities, troops, current player, turn) is captured in [game]; tech progress lives outside
 * [Game] so it's stored separately in [playerTechs] (one set of unlocked tech ids per player).
 *
 * [id] is a stable string for filenames + UI keys; [createdAt] is when the save was first
 * created, [updatedAt] when it was last written.
 */
@Serializable
data class PassAndPlaySave(
    val id: String,
    val createdAt: Long,
    val updatedAt: Long,
    val game: Game,
    val playerTechs: List<List<String>>,
) {
    /** "Turn N • side S • P1 vs P2" — what the main menu shows. */
    fun displayLine(): String {
        val side = game.size.first
        val p1 = game.players.getOrNull(0)?.tribe?.name?.lowercase()
            ?.replaceFirstChar { it.uppercaseChar() } ?: "?"
        val p2 = game.players.getOrNull(1)?.tribe?.name?.lowercase()
            ?.replaceFirstChar { it.uppercaseChar() } ?: "?"
        return "Turn ${game.turn} • side $side • $p1 vs $p2"
    }
}
