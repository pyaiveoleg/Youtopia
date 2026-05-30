package org.youtopia.passandplay

import org.youtopia.data.Building
import org.youtopia.data.Resource
import org.youtopia.data.TileAction

/**
 * Maps a server-supplied [TileAction] onto the action-id used inside `assets/tech.json`
 * (and [TechTree.actionToTech]), so we can ask "is this action gated by a tech?".
 *
 * Returns `null` for actions that aren't gated by any tech (always available).
 */
fun techKeyOf(action: TileAction): String? = when (action) {
    is TileAction.CollectResource -> resourceTechKey(action.resource)
    is TileAction.Build -> buildingTechKey(action.building)
    is TileAction.DestroyBuilding -> "destroy"
    else -> null
}

private fun resourceTechKey(resource: Resource): String? = when (resource) {
    Resource.Fruit -> "fruit"
    else -> null
}

private fun buildingTechKey(building: Building): String? = when (building) {
    is Building.Farm -> "farm"
    is Building.Windmill -> "windmill"
    else -> null
}
