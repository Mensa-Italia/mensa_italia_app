package it.mensa.app.features.tableport

import android.net.Uri
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.composable
import it.mensa.app.features.tableport.medals.MedalCabinetScreen
import it.mensa.app.features.tableport.medals.RegionMedalsScreen

object TableportRoutes {
    const val PASSPORT = "tableport/passport"
    const val SCAN     = "tableport/scan"
    const val MEDALS   = "tableport/medals"
    private const val REGION_MEDALS = "tableport/region_medals"

    const val ARG_REGION_KEY = "key"
    const val ARG_REGION_NAME = "name"

    /** The medals of one region, whichever the member's is: the "Gruppo locale" tab's office. */
    const val REGION_MEDALS_PATTERN = "$REGION_MEDALS?$ARG_REGION_KEY={$ARG_REGION_KEY}&$ARG_REGION_NAME={$ARG_REGION_NAME}"

    /** [REGION_MEDALS_PATTERN] for the region [key] (a `RegionKey`), titled [name]. */
    fun regionMedals(key: String, name: String): String =
        "$REGION_MEDALS?$ARG_REGION_KEY=${Uri.encode(key)}&$ARG_REGION_NAME=${Uri.encode(name)}"
}

/**
 * tableportNavGraph — wires Tableport routes into an existing [NavGraphBuilder].
 *
 * Routes:
 *  - [TableportRoutes.PASSPORT] → PassportScreen (skeuomorphic passport with stamps)
 *  - [TableportRoutes.SCAN]     → QrScannerScreen (CameraX + ML Kit QR detection)
 *  - [TableportRoutes.MEDALS]   → MedalCabinetScreen (the medal collection)
 *  - [TableportRoutes.REGION_MEDALS_PATTERN] → RegionMedalsScreen (one region's medals)
 */
fun NavGraphBuilder.tableportNavGraph(navController: NavController) {
    composable(
        route = TableportRoutes.PASSPORT,
        // Sale dal basso come una scheda e ci torna chiudendolo, come su iOS
        // (`fullScreenCover`). Verso scanner e medagliere resta orizzontale.
        enterTransition = {
            slideInVertically(initialOffsetY = { it }, animationSpec = spring(0.9f, 400f))
        },
        exitTransition = {
            slideOutHorizontally(targetOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeOut()
        },
        popEnterTransition = {
            slideInHorizontally(initialOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeIn()
        },
        popExitTransition = {
            slideOutVertically(targetOffsetY = { it }, animationSpec = spring(0.9f, 400f))
        },
    ) { backStackEntry ->
        PassportScreen(
            onNavigateToScanner = { navController.navigate(TableportRoutes.SCAN) },
            onNavigateToMedals = { navController.navigate(TableportRoutes.MEDALS) },
            onNavigateBack = { navController.popBackStack() },
            backStackEntry = backStackEntry,
        )
    }

    composable(
        route = TableportRoutes.MEDALS,
        enterTransition = { slideInHorizontally(initialOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeIn() },
        exitTransition = { slideOutHorizontally(targetOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeOut() },
        popEnterTransition = { slideInHorizontally(initialOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeIn() },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeOut() },
    ) {
        MedalCabinetScreen(onNavigateBack = { navController.popBackStack() })
    }

    composable(
        route = TableportRoutes.REGION_MEDALS_PATTERN,
        arguments = listOf(
            navArgument(TableportRoutes.ARG_REGION_KEY) { type = NavType.StringType; defaultValue = "" },
            navArgument(TableportRoutes.ARG_REGION_NAME) { type = NavType.StringType; defaultValue = "" },
        ),
        enterTransition = { slideInHorizontally(initialOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeIn() },
        exitTransition = { slideOutHorizontally(targetOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeOut() },
        popEnterTransition = { slideInHorizontally(initialOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeIn() },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeOut() },
    ) { entry ->
        RegionMedalsScreen(
            regionKey = entry.arguments?.getString(TableportRoutes.ARG_REGION_KEY).orEmpty(),
            regionName = entry.arguments?.getString(TableportRoutes.ARG_REGION_NAME).orEmpty(),
            onNavigateBack = { navController.popBackStack() },
        )
    }

    composable(
        route = TableportRoutes.SCAN,
        enterTransition = { slideInHorizontally(initialOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeIn() },
        exitTransition = { slideOutHorizontally(targetOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeOut() },
        popEnterTransition = { slideInHorizontally(initialOffsetX = { -it / 3 }, animationSpec = spring(0.8f, 300f)) + fadeIn() },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { it }, animationSpec = spring(0.8f, 300f)) + fadeOut() },
    ) {
        QrScannerScreen(
            onScanned = { stampId, code ->
                // Pop back to passport and pass the scan result via SavedStateHandle
                navController.previousBackStackEntry
                    ?.savedStateHandle
                    ?.set("qr_stamp_id", stampId)
                navController.previousBackStackEntry
                    ?.savedStateHandle
                    ?.set("qr_code", code)
                navController.popBackStack()
            },
            onCancel = { navController.popBackStack() },
        )
    }
}
