package com.oak404.redcast.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import com.oak404.redcast.data.Gif

/*
 * Places in the shared screens that another build of Redcast can fill in with its own controls.
 * This build adds nothing to any of them, so each one is empty and draws nothing.
 */

/** Something drawn over the whole page (a sheet, say), handed the way to close itself. */
typealias Overlay = @Composable (dismiss: () -> Unit) -> Unit

/** The top bar's right side, before search, cast and account (which never move). */
@Composable
@Suppress("UNUSED_PARAMETER")
fun RowScope.HeaderExtras(viewModel: MainViewModel, show: (Overlay) -> Unit) = Unit

/** More rows in the account menu, above Settings. Call [close] before acting. */
@Composable
@Suppress("UNUSED_PARAMETER")
fun ColumnScope.AccountMenuExtras(viewModel: MainViewModel, close: () -> Unit) = Unit

/** A settings page that isn't one of [SettingsPage]: its title, or null if there is no such page. */
@Suppress("UNUSED_PARAMETER")
fun extraSettingsTitle(key: String): String? = null

/** Rows for more settings pages on the settings list, after the shared ones. */
@Composable
@Suppress("UNUSED_PARAMETER")
fun ColumnScope.ExtraSettingsRows(viewModel: MainViewModel) = Unit

/** The content of the extra settings page [key]. */
@Composable
@Suppress("UNUSED_PARAMETER")
fun ColumnScope.ExtraSettingsPage(viewModel: MainViewModel, key: String) = Unit

/** What the player shares with its extras. */
class PlayerSeam(
    val viewModel: MainViewModel,
    /** The clip on screen, if there is one. */
    val current: Gif?,
    val casting: Boolean,
    /** Draws [Overlay] over the player until it's dismissed. */
    val show: (Overlay) -> Unit,
)

/** In the player's top row, just after Back. */
@Composable
@Suppress("UNUSED_PARAMETER")
fun RowScope.PlayerTopExtras(seam: PlayerSeam) = Unit

/** At the foot of the player's button rail, under the clip menu. */
@Composable
@Suppress("UNUSED_PARAMETER")
fun ColumnScope.PlayerRailExtras(seam: PlayerSeam) = Unit
