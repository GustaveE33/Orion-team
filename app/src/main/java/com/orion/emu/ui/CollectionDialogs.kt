package com.orion.emu.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.orion.emu.library.Game
import com.orion.emu.library.GameCollections
import com.orion.emu.library.LibraryView

/** "3 games" or "1 game". */
private fun games(count: Int) = if (count == 1) "1 game" else "$count games"

/** Why a collection cannot have this name, or null when it can; [except] is the collection being renamed. */
private fun problem(model: LibraryViewModel, name: String, except: String? = null): String? {
    val clean = GameCollections.clean(name)
    return if (clean.isNotEmpty() && model.collections.any { it.id != except && it.name.equals(clean, ignoreCase = true) }) "You already have a collection called \"$clean\"." else null
}

private const val NAME_HINT = "Shooters, To finish, With friends"

/** The library's collection filter: every game, or one collection. Counts follow the tag that is chosen, so that a pair is never a surprise. */
@Composable
fun CollectionChoice(model: LibraryViewModel, onDismiss: () -> Unit, onManage: () -> Unit, onPick: (String?) -> Unit) {
    val all = model.games.orEmpty()
    GlassDialog("Collection", onDismiss) {
        SettingRow(
            "Any collection", onClick = { onPick(null) }, icon = Icons.Folder,
            detail = games(LibraryView.within(all, model.tag, null).size),
            trailing = { if (model.collection == null) Icon(Icons.Check, "Chosen", Modifier.size(20.dp), tint = Amber) },
        )
        model.collections.forEach { c ->
            SettingRow(
                c.name, onClick = { onPick(c.id) }, icon = Icons.Folder,
                detail = games(LibraryView.within(all, model.tag, c.games).size),
                trailing = { if (model.collection == c.id) Icon(Icons.Check, "Chosen", Modifier.size(20.dp), tint = Amber) },
            )
        }
        Spacer(Modifier.height(6.dp))
        SettingRow("Make or change collections", onClick = onManage, icon = Icons.Pencil)
    }
}

/** Which of the manager's pages is open. */
private sealed interface Page {
    data object Listed : Page
    data object New : Page
    data class Edit(val id: String) : Page
    data class Games(val id: String) : Page
    data class Rename(val id: String) : Page
    data class Delete(val id: String) : Page
}

/** Where collections are made, renamed, filled and deleted. */
@Composable
fun CollectionManager(model: LibraryViewModel, onDismiss: () -> Unit) {
    var page by remember { mutableStateOf<Page>(Page.Listed) }
    val back = { page = Page.Listed }
    val shown = page
    val chosen = (shown as? Page.Edit)?.id ?: (shown as? Page.Games)?.id ?: (shown as? Page.Rename)?.id ?: (shown as? Page.Delete)?.id
    val collection = chosen?.let { id -> model.collections.firstOrNull { it.id == id } }
    // a page about a collection that is gone (deleted a moment ago) has nothing left to show
    if (chosen != null && collection == null) {
        back()
        return
    }
    when (shown) {
        Page.Listed -> GlassDialog("Collections", onDismiss) {
            SettingRow("New collection", onClick = { page = Page.New }, icon = Icons.Add)
            if (model.collections.isEmpty()) Text(
                "A collection is a folder of your own: Shooters, To finish, Games for the couch. A game can be in several, and you can narrow the library by a collection and a tag together.",
                Modifier.padding(horizontal = 8.dp, vertical = 10.dp), color = InkSoft, style = MaterialTheme.typography.bodyMedium,
            )
            model.collections.forEach { c ->
                SettingRow(c.name, onClick = { page = Page.Edit(c.id) }, icon = Icons.Folder, detail = games(c.games.size))
            }
        }
        Page.New -> TextDialog("New collection", "", NAME_HINT, "Create", back, reject = { problem(model, it) }) {
            model.createCollection(it)
            back()
        }
        is Page.Edit -> GlassDialog(collection!!.name, back) {
            SettingRow("Games in it", value = games(collection.games.size), onClick = { page = Page.Games(collection.id) }, icon = Icons.Layers)
            SettingRow("Show only these games", onClick = {
                model.chooseCollection(collection.id)
                onDismiss()
            }, icon = Icons.Eye)
            SettingRow("Rename", onClick = { page = Page.Rename(collection.id) }, icon = Icons.Pencil)
            SettingRow("Delete", onClick = { page = Page.Delete(collection.id) }, icon = Icons.Trash)
        }
        is Page.Rename -> TextDialog("Rename collection", collection!!.name, NAME_HINT, "Rename", { page = Page.Edit(collection.id) }, reject = { problem(model, it, collection.id) }) {
            model.renameCollection(collection.id, it)
            page = Page.Edit(collection.id)
        }
        is Page.Delete -> GlassDialog(
            "Delete \"${collection!!.name}\"?", { page = Page.Edit(collection.id) },
            actions = {
                ButtonRow {
                    GlassButton("Cancel") { page = Page.Edit(collection.id) }
                    GlassButton("Delete", tint = Danger) {
                        model.deleteCollection(collection.id)
                        back()
                    }
                }
            },
        ) {
            Text(
                "The collection goes. The games in it stay in your library, with their tags.",
                Modifier.padding(horizontal = 8.dp), color = InkSoft, style = MaterialTheme.typography.bodyMedium,
            )
        }
        is Page.Games -> {
            val start = collection!!.games
            var picked by remember(collection.id) { mutableStateOf(start) }
            var term by remember { mutableStateOf("") }
            val list = model.games.orEmpty().filter { term.isBlank() || it.name.contains(term.trim(), ignoreCase = true) }
            GlassDialog(
                "Games in ${collection.name}", { page = Page.Edit(collection.id) }, scrolls = false,
                actions = {
                    ButtonRow {
                        GlassButton("Cancel") { page = Page.Edit(collection.id) }
                        AccentButton("Save") {
                            model.setCollectionGames(collection.id, picked)
                            page = Page.Edit(collection.id)
                        }
                    }
                },
            ) {
                GlassField(term, { term = it }, "Search your games", icon = Icons.Search)
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(list, key = { it.id }) { game ->
                        val inside = game.id in picked
                        SettingRow(
                            game.name, onClick = { picked = if (inside) picked - game.id else picked + game.id },
                            trailing = { if (inside) Icon(Icons.Check, "In the collection", Modifier.size(20.dp), tint = Amber) else Spacer(Modifier.size(20.dp)) },
                        )
                    }
                }
            }
        }
    }
}

/** A game's own collections: tick the ones it is in, or make a new one with it already inside. */
@Composable
fun GameCollectionsDialog(model: LibraryViewModel, game: Game, onDismiss: () -> Unit) {
    var making by remember { mutableStateOf(false) }
    if (making) {
        TextDialog("New collection", "", NAME_HINT, "Create", { making = false }, reject = { problem(model, it) }) {
            model.createCollection(it, setOf(game.id))
            making = false
        }
        return
    }
    GlassDialog("Collections of ${game.name}", onDismiss) {
        model.collections.forEach { c ->
            val inside = game.id in c.games
            SettingRow(
                c.name, onClick = { model.putInCollection(c.id, game, !inside) }, icon = Icons.Folder,
                trailing = { Toggle(inside) { model.putInCollection(c.id, game, it) } }, focusToggleAtTrailing = true,
            )
        }
        SettingRow("New collection", onClick = { making = true }, icon = Icons.Add)
    }
}
