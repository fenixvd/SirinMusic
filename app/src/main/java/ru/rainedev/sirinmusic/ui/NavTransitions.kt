package ru.rainedev.sirinmusic.ui

import androidx.activity.BackEventCompat
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry

private val topLevelRoutes = setOf("home", "library", "playlists", "profile")

internal fun NavBackStackEntry.routeKey(): String? = destination.route

internal fun isTopLevelRoute(route: String?): Boolean = route in topLevelRoutes

internal fun isPlayerRoute(route: String?): Boolean = route == "now"

internal fun swipeBackExit(edge: Int): ExitTransition =
    slideOutHorizontally(tween(240, easing = LinearEasing)) { width ->
        if (edge == BackEventCompat.EDGE_RIGHT) -width else width
    }

/** Material fade through: peer destinations such as bottom-navigation tabs. */
internal fun fadeThroughEnter(): EnterTransition =
    fadeIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing)) +
        scaleIn(initialScale = 0.92f, animationSpec = tween(210, delayMillis = 90, easing = LinearOutSlowInEasing))

internal fun fadeThroughExit(): ExitTransition =
    fadeOut(tween(90, easing = FastOutLinearInEasing))

/** Material shared axis X: hierarchical forward/back, the standard Android screen change. */
internal fun Density.sharedAxisXEnter(forward: Boolean): EnterTransition {
    val offset = if (forward) 30.dp else (-30).dp
    return fadeIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing)) +
        slideInHorizontally(tween(300)) { offset.roundToPx() }
}

internal fun Density.sharedAxisXExit(forward: Boolean): ExitTransition {
    val offset = if (forward) (-30).dp else 30.dp
    return fadeOut(tween(90, easing = FastOutLinearInEasing)) +
        slideOutHorizontally(tween(300)) { offset.roundToPx() }
}

/** Material shared axis Y: player sheet rising from the mini player. */
internal fun Density.sharedAxisYEnter(forward: Boolean): EnterTransition {
    val offset = if (forward) 30.dp else (-30).dp
    return fadeIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing)) +
        slideInVertically(tween(300)) { offset.roundToPx() }
}

internal fun Density.sharedAxisYExit(forward: Boolean): ExitTransition {
    val offset = if (forward) (-30).dp else 30.dp
    return fadeOut(tween(90, easing = FastOutLinearInEasing)) +
        slideOutVertically(tween(300)) { offset.roundToPx() }
}

internal fun Density.screenEnter(from: String?, to: String?, popping: Boolean): EnterTransition = when {
    isPlayerRoute(to) || isPlayerRoute(from) && popping -> sharedAxisYEnter(forward = !popping)
    isTopLevelRoute(from) && isTopLevelRoute(to) -> fadeThroughEnter()
    else -> sharedAxisXEnter(forward = !popping)
}

internal fun Density.screenExit(from: String?, to: String?, popping: Boolean): ExitTransition = when {
    isPlayerRoute(to) || isPlayerRoute(from) && popping -> sharedAxisYExit(forward = !popping)
    isTopLevelRoute(from) && isTopLevelRoute(to) -> fadeThroughExit()
    else -> sharedAxisXExit(forward = !popping)
}

internal fun Density.settingsTransition(forward: Boolean): ContentTransform =
    sharedAxisXEnter(forward) togetherWith sharedAxisXExit(forward)
