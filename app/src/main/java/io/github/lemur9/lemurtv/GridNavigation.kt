package io.github.lemur9.lemurtv

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*

/** Move by logical index, leaving the top and left edges to Compose. */
internal fun Modifier.gridNavigation(index: Int, size: Int, columns: Int, move: (Int) -> Unit) =
    onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val target = when (event.key) {
            Key.DirectionRight -> (index + 1).coerceAtMost(size - 1)
            Key.DirectionLeft -> if (index == 0) return@onPreviewKeyEvent false else index - 1
            Key.DirectionDown -> if (index / columns == (size - 1) / columns) index
                else (index + columns).coerceAtMost(size - 1)
            Key.DirectionUp -> if (index < columns) return@onPreviewKeyEvent false else index - columns
            else -> return@onPreviewKeyEvent false
        }
        if (target != index) move(target)
        true
    }
