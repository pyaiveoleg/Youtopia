package org.youtopia.ui

import org.youtopia.data.Building
import org.youtopia.data.TileAction

/**
 * Hard-coded prices that mirror `server/.../requestAvailableTileActions.kt`. The server doesn't
 * pass the price down with the action, only the availability flag. We replicate the table here
 * so the UI can show "X stars" next to each button.
 *
 * Returns `null` for free actions (Clear Forest).
 */
fun priceOf(action: TileAction): Int? = when (action) {
    is TileAction.BuildRoad -> 3
    is TileAction.GrowForest -> 5
    is TileAction.BurnForest -> 5
    is TileAction.ClearForest -> null
    is TileAction.CollectResource -> 2
    is TileAction.DestroyBuilding -> null
    is TileAction.Recruit -> action.unit.price
    is TileAction.Build -> when (action.building) {
        is Building.Port -> 7
        is Building.LumberHut -> 3
        is Building.Mine -> 5
        is Building.Sawmill -> 5
        is Building.Windmill -> 5
        is Building.Forge -> 5
        is Building.Market -> 5
        is Building.Farm -> 5
        is Building.Bridge -> 5
        is Building.FieldTemple -> 20
        is Building.ForestTemple -> 15
        is Building.MountainTemple -> 20
        is Building.WaterTemple -> 20
        is Building.Monument -> 0
        is Building.City -> 0
        is Building.Village -> 0
        is Building.Lighthouse -> 0
        is Building.Ruin -> 0
    }
}
