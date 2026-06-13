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
    is TileAction.BuildRoad -> "road"
    is TileAction.ClearForest -> "clear_forest"
    is TileAction.GrowForest -> "grow_forest"
    is TileAction.BurnForest -> "burn_forest"
    is TileAction.DestroyBuilding -> "destroy"
    else -> null
}

private fun resourceTechKey(resource: Resource): String? = when (resource) {
    Resource.Game -> "game"
    Resource.Fruit -> "fruit"
    Resource.Fish -> "fish"
    Resource.Starfish -> "starfish"
    Resource.Crop,
    Resource.Metal -> null
}

private fun buildingTechKey(building: Building): String? = when (building) {
    is Building.FieldTemple -> "temple"
    is Building.Farm -> "farm"
    is Building.ForestTemple -> "forest_temple"
    is Building.Forge -> "forge"
    is Building.LumberHut -> "lumber_hut"
    is Building.Market -> "market"
    is Building.Mine -> "mine"
    is Building.MountainTemple -> "mountain_temple"
    is Building.Port -> "port"
    is Building.Sawmill -> "sawmill"
    is Building.WaterTemple -> "water_temple"
    is Building.Windmill -> "windmill"
    else -> null
}
