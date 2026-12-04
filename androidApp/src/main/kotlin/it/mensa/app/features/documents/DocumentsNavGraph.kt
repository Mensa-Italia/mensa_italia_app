package it.mensa.app.features.documents

import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import android.util.Base64
import java.net.URLEncoder

object DocumentsRoutes {
    const val LIST = "documents/list"
    const val DETAIL = "documents/detail/{docId}"
    const val PDF = "documents/pdf/{urlEncoded}"
    const val FOLDER = "documents/folder/{pathEncoded}"
    fun detail(docId: String) = "documents/detail/$docId"
    fun pdf(url: String) = "documents/pdf/${URLEncoder.encode(url, "UTF-8")}"

    /**
     * Un file estratto da un archivio: passa dallo stesso visore, con il
     * percorso in Base64. Non come `file://` codificato: l'argomento viene
     * decodificato due volte (Navigation e poi il visore) e un nome con `%`
     * o `+` arriverebbe storpiato.
     */
    fun localFile(path: String) = pdf(LOCAL_PREFIX + encodePath(path))
    fun folder(path: String) = "documents/folder/${encodePath(path)}"

    const val LOCAL_PREFIX = "local:"

    fun encodePath(path: String): String =
        Base64.encodeToString(path.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    fun decodePath(encoded: String): String =
        String(Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
}

fun NavGraphBuilder.documentsNavGraph(navController: NavController) {
    composable(
        route = DocumentsRoutes.LIST,
        enterTransition = { slideInHorizontally(animationSpec = spring(0.8f, 300f)) { it } + fadeIn() },
        exitTransition = { slideOutHorizontally(animationSpec = spring(0.8f, 300f)) { -it / 3 } + fadeOut() },
        popEnterTransition = { slideInHorizontally(animationSpec = spring(0.8f, 300f)) { -it / 3 } + fadeIn() },
        popExitTransition = { slideOutHorizontally(animationSpec = spring(0.8f, 300f)) { it } + fadeOut() },
    ) {
        AreaDocumentsScreen(
            // La lista ha gia' il file: si apre il PDF senza passaggi intermedi.
            onOpenDocument = { url -> navController.navigate(DocumentsRoutes.pdf(url)) },
            onBack = { navController.popBackStack() },
        )
    }

    composable(
        route = DocumentsRoutes.DETAIL,
        arguments = listOf(navArgument("docId") { type = NavType.StringType }),
        enterTransition = { slideInHorizontally(animationSpec = spring(0.8f, 300f)) { it } + fadeIn() },
        exitTransition = { slideOutHorizontally(animationSpec = spring(0.8f, 300f)) { -it / 3 } + fadeOut() },
        popEnterTransition = { slideInHorizontally(animationSpec = spring(0.8f, 300f)) { -it / 3 } + fadeIn() },
        popExitTransition = { slideOutHorizontally(animationSpec = spring(0.8f, 300f)) { it } + fadeOut() },
    ) { backStackEntry ->
        val docId = backStackEntry.arguments?.getString("docId").orEmpty()
        DocumentOpenerScreen(
            docId = docId,
            onBack = { navController.popBackStack() },
            onOpenPdf = { url ->
                navController.navigate(DocumentsRoutes.pdf(url)) {
                    // Fuori dallo stack: "indietro" dal PDF torna alla lista,
                    // non a questa schermata di passaggio.
                    popUpTo(DocumentsRoutes.DETAIL) { inclusive = true }
                }
            },
        )
    }

    composable(
        route = DocumentsRoutes.PDF,
        arguments = listOf(navArgument("urlEncoded") { type = NavType.StringType }),
        enterTransition = { slideInHorizontally(animationSpec = spring(0.8f, 300f)) { it } + fadeIn() },
        exitTransition = { slideOutHorizontally(animationSpec = spring(0.8f, 300f)) { -it / 3 } + fadeOut() },
        popEnterTransition = { slideInHorizontally(animationSpec = spring(0.8f, 300f)) { -it / 3 } + fadeIn() },
        popExitTransition = { slideOutHorizontally(animationSpec = spring(0.8f, 300f)) { it } + fadeOut() },
    ) { backStackEntry ->
        val encodedUrl = backStackEntry.arguments?.getString("urlEncoded").orEmpty()
        DocumentViewerScreen(
            encodedUrl = encodedUrl,
            onBack = { navController.popBackStack() },
            onOpenFolder = { path -> navController.navigate(DocumentsRoutes.folder(path)) },
            onOpenFile = { path -> navController.navigate(DocumentsRoutes.localFile(path)) },
        )
    }

    composable(
        route = DocumentsRoutes.FOLDER,
        arguments = listOf(navArgument("pathEncoded") { type = NavType.StringType }),
        enterTransition = { slideInHorizontally(animationSpec = spring(0.8f, 300f)) { it } + fadeIn() },
        exitTransition = { slideOutHorizontally(animationSpec = spring(0.8f, 300f)) { -it / 3 } + fadeOut() },
        popEnterTransition = { slideInHorizontally(animationSpec = spring(0.8f, 300f)) { -it / 3 } + fadeIn() },
        popExitTransition = { slideOutHorizontally(animationSpec = spring(0.8f, 300f)) { it } + fadeOut() },
    ) { backStackEntry ->
        val path = DocumentsRoutes.decodePath(backStackEntry.arguments?.getString("pathEncoded").orEmpty())
        ArchiveFolderScreen(
            path = path,
            onBack = { navController.popBackStack() },
            onOpenFolder = { child -> navController.navigate(DocumentsRoutes.folder(child)) },
            onOpenFile = { file -> navController.navigate(DocumentsRoutes.localFile(file)) },
        )
    }
}
