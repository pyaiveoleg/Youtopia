package org.youtopia.passandplay

import org.youtopia.data.Skill

/**
 * Single source of truth for skill identifiers and their gameplay effects.
 *
 * Adding a new skill: append it to [byId] and any of the behaviour flags below.
 */
object Skills {

    val byId: Map<String, Skill> = mapOf(
        "dash" to Skill.Dash,
        "fortify" to Skill.Fortify,
        "escape" to Skill.Escape,
        "stiff" to Skill.Stiff,
        "surprise" to Skill.Surprise,
        "persist" to Skill.Persist,
        "splash" to Skill.Splash,
        "stomp" to Skill.Stomp,
        "scout" to Skill.Scout,
        "sneak" to Skill.Sneak,
        "hide" to Skill.Hide,
        "carry" to Skill.Carry,
        "convert" to Skill.Convert,
        "creep" to Skill.Creep,
        "float" to Skill.Float,
        "heal" to Skill.Heal,
        "independent" to Skill.Independent,
        "infiltrate" to Skill.Infiltrate,
        "static" to Skill.Static,
    )

    val byInstance: Map<Skill, String> = byId.entries.associate { (k, v) -> v to k }

    fun parse(name: String): Skill? = byId[name.lowercase()]

    fun nameOf(skill: Skill): String = byInstance[skill] ?: skill::class.simpleName.orEmpty().lowercase()

    /** Persist: after killing an enemy the attacker may attack again the same turn. */
    fun hasPersist(skills: Collection<Skill>): Boolean = Skill.Persist in skills

    /** Dash: after moving the unit may attack the same turn (if an enemy is in range). */
    fun hasDash(skills: Collection<Skill>): Boolean = Skill.Dash in skills

    /** Escape: after attacking the unit may still move the same turn. */
    fun hasEscape(skills: Collection<Skill>): Boolean = Skill.Escape in skills

    /** Stiff: defender ignores attacker's retaliation. */
    fun hasStiff(skills: Collection<Skill>): Boolean = Skill.Stiff in skills

    /** Surprise: attacker bypasses retaliation. */
    fun hasSurprise(skills: Collection<Skill>): Boolean = Skill.Surprise in skills
}
