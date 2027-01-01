package ro.ak.vodunify.ui.navigation

import androidx.compose.runtime.staticCompositionLocalOf
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.StudioKind
import ro.ak.vodunify.core.catalog.TitleKind

/** Acțiuni de navigare în catalog, disponibile oricărui ecran fără a le pasa prin parametri. */
data class CatalogActions(
    val openTitle: (TitleKind, Long) -> Unit = { _, _ -> },
    val openPerson: (Long) -> Unit = {},
    val openStudio: (StudioKind, Long) -> Unit = { _, _ -> },
    val openSettings: () -> Unit = {},
    val openDiagnostics: () -> Unit = {},
    /** Meniul rapid al unui titlu (apăsare lungă pe poster): Lista mea, văzut, pagina titlului. */
    val titleMenu: (CatalogItem) -> Unit = {},
    /** Meniul rapid pentru un card aflat în mod Revizionare (cu codul primului episod nevăzut, dacă există). */
    val titleMenuForRewatch: (CatalogItem, String?) -> Unit = { _, _ -> },
    val playTitle: (CatalogItem) -> Unit = {},
    val playEpisode: (CatalogItem, Int, Int, String?) -> Unit = { item, _, _, _ -> playTitle(item) },
    val openWatchChooser: (CatalogItem) -> Unit = {},
    val openDiscoverGenre: (Genre) -> Unit = {},
)

val LocalCatalogActions = staticCompositionLocalOf { CatalogActions() }

object Routes {
    const val TITLE = "title/{kind}/{id}"
    const val PERSON = "person/{id}"
    const val STUDIO = "studio/{kind}/{id}"
    const val DIAGNOSTICS = "diagnostics"

    fun title(kind: TitleKind, id: Long) = "title/${kind.path}/$id"
    fun person(id: Long) = "person/$id"
    fun studio(kind: StudioKind, id: Long) = "studio/${kind.path}/$id"
}
