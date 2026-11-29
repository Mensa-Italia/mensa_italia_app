package it.mensa.app.features.leaderboard

import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import it.mensa.app.features.members.MembersRoutes

object LeaderboardRoutes {
    const val BOARD = "leaderboard"

    /** Only the regions' ranking, no switch: from the "Gruppo locale" tab. */
    const val REGIONS = "leaderboard/regions"
}

/** The ranking, opened from Today's card; [LeaderboardRoutes.REGIONS] from the "Gruppo locale" tab. */
fun NavGraphBuilder.leaderboardNavGraph(navController: NavController) {
    slide(LeaderboardRoutes.BOARD) {
        LeaderboardScreen(
            onNavigateBack = { navController.popBackStack() },
            onMemberClick = { id -> navController.navigate(MembersRoutes.detail(id)) },
        )
    }
    slide(LeaderboardRoutes.REGIONS) {
        LeaderboardScreen(onNavigateBack = { navController.popBackStack() }, regionsOnly = true)
    }
}

private fun NavGraphBuilder.slide(route: String, content: @Composable () -> Unit) {
    composable(
        route = route,
        enterTransition = { slideInHorizontally(initialOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeIn() },
        exitTransition = { slideOutHorizontally(targetOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeOut() },
        popEnterTransition = { slideInHorizontally(initialOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeIn() },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeOut() },
    ) { content() }
}
