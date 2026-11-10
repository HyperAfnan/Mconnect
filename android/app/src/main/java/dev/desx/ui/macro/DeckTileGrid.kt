package dev.desx.ui.macro

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.desx.model.DeckTile

@Composable
fun DeckTileGrid(
    tiles: List<DeckTile>,
    onTriggerAction: (String, (Boolean, String) -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
    ) {
        items(tiles, key = { it.id }) { tile ->
            DeckTileButton(
                tile = tile,
                onTrigger = { callback ->
                    onTriggerAction(tile.action, callback)
                }
            )
        }
    }
}
