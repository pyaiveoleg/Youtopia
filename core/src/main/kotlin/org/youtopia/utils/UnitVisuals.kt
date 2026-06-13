package org.youtopia.utils

import com.badlogic.gdx.graphics.g2d.TextureRegion
import org.youtopia.data.Tribe

data class UnitVisualPart(
    val region: TextureRegion,
    val x: Float,
    val y: Float,
    val scale: Float = 1f,
    val tintWithPlayerColor: Boolean = false,
)

@Suppress("TooManyFunctions")
object UnitVisuals {
    private val unitRegions = mapOf(
        "warrior" to "body_default",
        "rider" to "body_rider",
        "giant" to "body_giant",
        "archer" to "weapon_bow",
        "defender" to "unit_shield_defender",
        "mindbender" to "body_priest",
        "swordsman" to "weapon_sword",
        "catapult" to "unit_catapult_default",
        "knight" to "body_knighthorse",
        "cloak" to "body_cloak",
        "dagger" to "body_dagger",
        "polytaur" to "polytaur_imperius",
        "raft" to "unit_scoutship",
        "boat" to "unit_scoutship",
        "ship" to "unit_transportship",
        "rammer" to "unit_rammer",
        "hexapod" to "cymanthi_hexapod",
        "kiton" to "cymanthi_kiton_tint",
        "doomux" to "cymanthi_doomux_tint",
        "raychi" to "cymanthi_raychi",
        "exida" to "cymanthi_exida",
        "shaman" to "cymanthi_shaman",
        "centipede" to "cymanthi_centipede_head",
        "battlesled" to "polaris_battlesled",
        "fortress" to "polaris_fortress",
        "icemaker" to "polaris_icemaker",
        "dragon" to "elyrion_dragon_large",
        "egg" to "elyrion_egg",
        "seamonster" to "elyrion_seamonster",
        "crab" to "aquarion_crab_swamp",
    )

    fun partsFor(unitName: String, tribe: Tribe): List<UnitVisualPart> {
        val normalized = normalize(unitName)
        val head = tribeHead(tribe)
        val parts = when (normalized) {
            "warrior" -> defaultBody(head, weapon = "weapon_club")
            "swordsman" -> defaultBody(head, weapon = "weapon_sword", weaponX = 33f, weaponY = 58f)
            "defender" -> defaultBody(
                head = head,
                extraFront = listOf(
                    part("unit_shield_defender", 78f, 43f, 1.05f),
                    part("unit_shieldtint_defender", 78f, 43f, 1.05f, tint = true),
                ),
            )
            "rider" -> riderBody(head)
            "knight" -> knightBody(head)
            "archer" -> defaultBody(head, weapon = "weapon_bow", weaponX = 22f, weaponY = 38f, weaponScale = 0.92f)
            "mindbender" -> priestBody(head)
            "giant" -> giantBody(head)
            "cloak" -> cloakBody(head)
            "dagger" -> daggerBody(head)
            "catapult" -> catapultBody(head)
            else -> emptyList()
        }
        return parts.filterNotNull()
    }

    fun regionFor(unitName: String): TextureRegion? {
        val normalized = normalize(unitName)
        return find(unitRegions[normalized]) ?: find(normalized)
    }

    private fun find(regionName: String?): TextureRegion? =
        regionName?.let { unitAtlas.findRegion(it) }

    private fun normalize(unitName: String): String = unitName.lowercase()
        .replace(" ", "_")
        .replace("-", "_")

    private fun defaultBody(
        head: String,
        weapon: String? = null,
        weaponX: Float = 24f,
        weaponY: Float = 48f,
        weaponScale: Float = 1f,
        extraFront: List<UnitVisualPart?> = emptyList(),
    ): List<UnitVisualPart?> = listOf(
        part("unit_shadow", 35f, 2f, 1.15f),
        part("bodytint_default", 39f, 18f, 1.08f, tint = true),
        part("body_default", 39f, 18f, 1.08f),
        weapon?.let { part(it, weaponX, weaponY, weaponScale) },
        headPart(head, 54f, 87f),
    ) + extraFront

    private fun riderBody(head: String): List<UnitVisualPart?> = listOf(
        part("unit_shadow", 30f, 0f, 1.25f),
        part("bodytint_knighthorse", 2f, 18f, 0.70f, tint = true),
        part("body_knighthorse", 2f, 18f, 0.70f),
        headPart(head, 58f, 96f),
    )

    private fun knightBody(head: String): List<UnitVisualPart?> = listOf(
        part("unit_shadow", 30f, 0f, 1.25f),
        part("bodytint_knighthorse", 2f, 18f, 0.72f, tint = true),
        part("body_knighthorse", 2f, 18f, 0.72f),
        headPart(head, 58f, 97f),
    )

    private fun priestBody(head: String): List<UnitVisualPart?> = listOf(
        part("unit_shadow", 35f, 2f, 1.15f),
        part("bodytint_priest", 42f, 12f, 1.02f, tint = true),
        part("body_priest", 42f, 12f, 1.02f),
        part("weapon_priest", 30f, 16f, 0.88f),
        headPart(head, 55f, 88f),
    )

    private fun giantBody(head: String): List<UnitVisualPart?> = listOf(
        part("unit_shadow", 31f, 0f, 1.25f),
        part("bodytint_giant", 25f, 9f, 1.14f, tint = true),
        part("body_giant", 25f, 9f, 1.14f),
        headPart(head, 56f, 94f, 0.28f),
    )

    private fun cloakBody(head: String): List<UnitVisualPart?> = listOf(
        part("unit_shadow", 35f, 2f, 1.15f),
        part("bodytint_cloak", 49f, 20f, 1.05f, tint = true),
        part("body_cloak", 49f, 20f, 1.05f),
        headPart(head, 55f, 88f),
    )

    private fun daggerBody(head: String): List<UnitVisualPart?> = listOf(
        part("unit_shadow", 35f, 2f, 1.15f),
        part("bodytint_dagger", 49f, 20f, 1.05f, tint = true),
        part("body_dagger", 49f, 20f, 1.05f),
        part("weapon_dagger", 29f, 54f, 0.92f),
        headPart(head, 55f, 88f),
    )

    private fun catapultBody(head: String): List<UnitVisualPart?> = listOf(
        part("unit_shadow", 35f, 2f, 1.15f),
        part("unit_catapult_default", 8f, 7f, 0.95f),
        headPart(head, 57f, 87f, 0.25f),
    )

    private fun part(
        regionName: String,
        x: Float,
        y: Float,
        scale: Float,
        tint: Boolean = false,
    ): UnitVisualPart? = find(regionName)?.let { UnitVisualPart(it, x, y, scale, tint) }

    private fun headPart(
        regionName: String,
        x: Float,
        y: Float,
        scale: Float = 0.26f,
    ): UnitVisualPart? =
        tribeHeadsAtlas.findRegion(regionName)?.let { UnitVisualPart(it, x, y, scale, tintWithPlayerColor = false) }
            ?: part("${regionName}_Outline", x, y, 1f, tint = true)
            ?: part("head_Outline", x, y, 1f, tint = true)

    private fun tribeHead(tribe: Tribe): String {
        val suffix = when (tribe) {
            Tribe.AI_MO -> "aimo"
            Tribe.XIN_XI -> "xinxi"
            else -> tribe.name.lowercase()
        }
        return "head_$suffix"
    }
}
