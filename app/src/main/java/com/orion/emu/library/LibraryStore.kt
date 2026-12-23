package com.orion.emu.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File

/** Broadcasts when any store catalog or sign-in state changes on disk so the Home library refreshes automatically. */
object StoreSync {
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    fun notifyChanged() {
        _version.update { it + 1L }
    }

    /** True when [force] is requested or [lastAt] is missing / older than [intervalMs]. */
    fun isDue(lastAt: Long?, now: Long, force: Boolean, intervalMs: Long): Boolean =
        force || lastAt == null || now < lastAt || now - lastAt >= intervalMs
}

/** What the library knows about a game beyond its shortcut: one folder per game with a JSON file and the pictures. */
class LibraryStore(private val root: File) {

    enum class Art { COVER, WIDE, HERO, LOGO }

    /** NONE: nothing was looked up yet. FOUND: from a store. ICON: made from the program's icon. OWN: the user's choice. */
    enum class ArtState { NONE, FOUND, ICON, OWN }

    data class Info(
        val program: String? = null,
        val title: String? = null,
        val source: String? = null,
        val sourceId: String? = null,
        val steamId: String? = null,
        val year: Int? = null,
        val details: String = "",
        val trailer: String? = null,
        val clip: String? = null,
        val artState: ArtState = ArtState.NONE,
        val added: Long = 0,
        val lastPlayed: Long = 0,
        val favourite: Boolean = false,
        /** The user's own labels, for filtering the library. */
        val tags: List<String> = emptyList(),
        val trailerRule: Int = 0,
        /** The user chose the trailer, or chose to have none: it is not replaced on its own. */
        val trailerOwn: Boolean = false,
        val heroRule: Int = 0,
        /** The folder a game was in before Orion moved it to drive C. */
        val cameFrom: String? = null,
    )

    private fun dir(id: String): File {
        require(id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' }) { "bad game id" }
        return File(root, id)
    }

    fun read(id: String): Info {
        val file = File(dir(id), "info.json")
        val j = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return Info()
        fun text(key: String) = j.optString(key).ifEmpty { null }
        return Info(
            program = text("program"), title = text("title"), source = text("source"), sourceId = text("sourceId"),
            steamId = text("steamId"), year = j.optInt("year").takeIf { it > 0 }, details = j.optString("details"),
            trailer = text("trailer"), clip = text("clip"),
            artState = ArtState.entries.firstOrNull { it.name == j.optString("art") } ?: ArtState.NONE,
            added = j.optLong("added"), lastPlayed = j.optLong("lastPlayed"), favourite = j.optBoolean("favourite"),
            tags = j.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty(),
            trailerRule = j.optInt("trailerRule"), trailerOwn = j.optBoolean("trailerOwn"), heroRule = j.optInt("heroRule"), cameFrom = text("cameFrom"),
        )
    }

    @Synchronized
    fun update(id: String, change: (Info) -> Info): Info {
        val info = change(read(id))
        val j = JSONObject()
        mapOf(
            "program" to info.program, "title" to info.title, "source" to info.source, "sourceId" to info.sourceId,
            "steamId" to info.steamId, "year" to info.year, "details" to info.details, "trailer" to info.trailer,
            "clip" to info.clip, "art" to info.artState.name, "added" to info.added, "lastPlayed" to info.lastPlayed,
            "favourite" to info.favourite, "tags" to info.tags.takeIf { it.isNotEmpty() }?.let { org.json.JSONArray(it) }, "trailerRule" to info.trailerRule, "trailerOwn" to info.trailerOwn, "heroRule" to info.heroRule, "cameFrom" to info.cameFrom,
        ).forEach { (key, value) -> if (value != null) j.put(key, value) }
        val folder = dir(id).apply { mkdirs() }
        val part = File(folder, "info.json.part")
        part.writeText(j.toString())
        val target = File(folder, "info.json")
        if (!part.renameTo(target)) {
            target.delete()
            part.renameTo(target)
        }
        return info
    }

    fun artFile(id: String, kind: Art): File = File(dir(id), kind.name.lowercase())

    fun art(id: String, kind: Art): File? = artFile(id, kind).takeIf { it.isFile && it.length() > 0 }

    /**
     * Replaces a game's pictures and store facts with a match's. Pictures the match cannot supply are removed, so that
     * nothing of an earlier, wrong match stays behind. Returns false, changing nothing, when no cover can be had.
     */
    fun apply(id: String, match: ArtFinder.Match, download: (List<String>, File) -> Boolean = ArtFinder::download): Boolean {
        val wanted = mapOf(Art.COVER to match.covers, Art.WIDE to match.wides, Art.HERO to match.heroes, Art.LOGO to match.logos)
        // the four pictures come at once, so a game takes as long as its slowest one and not all of them added up
        val pool = java.util.concurrent.Executors.newFixedThreadPool(wanted.size)
        val fresh = try {
            wanted.map { (kind, urls) ->
                kind to pool.submit(java.util.concurrent.Callable<File?> {
                    val next = File(dir(id), kind.name.lowercase() + ".new")
                    next.delete()
                    next.takeIf { urls.isNotEmpty() && download(urls, next) }
                })
            }.associate { (kind, result) -> kind to result.get() }
        } finally {
            pool.shutdown()
        }
        if (fresh[Art.COVER] == null && fresh[Art.WIDE] == null) {
            fresh.values.forEach { it?.delete() }
            return false
        }
        for ((kind, next) in fresh) {
            val target = artFile(id, kind)
            target.delete()
            next?.renameTo(target)
        }
        update(id) {
            // the user's own trailer outlives new pictures of the same game, not a change to another game
            val keep = it.trailerOwn && it.steamId == match.steamId
            it.copy(
                title = match.title, source = match.source.name, sourceId = match.id, steamId = match.steamId,
                year = match.year, trailer = if (keep) it.trailer else match.trailer, clip = if (keep) it.clip else match.clip,
                artState = ArtState.FOUND, trailerRule = ArtFinder.TRAILER_RULE, trailerOwn = keep, heroRule = 0,
            )
        }
        return true
    }

    fun delete(id: String) {
        dir(id).deleteRecursively()
    }
}
