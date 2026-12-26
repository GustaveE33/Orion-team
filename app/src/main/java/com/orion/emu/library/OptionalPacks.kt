package com.orion.emu.library

import android.content.Context
import android.util.Log
import com.orion.emu.container.Shortcut
import com.orion.emu.contents.ContentsManager
import com.orion.emu.core.DXMLPolicy
import com.orion.emu.core.DXVKConfig
import com.orion.emu.core.KeyValueSet
import com.orion.emu.core.Packs
import com.orion.emu.xenvironment.ImageFs
import java.io.File
import java.io.IOException

/**
 * The packs that are only fetched when something asks for them: another DXVK, VKD3D-Proton, a Box64, a DirectDraw
 * wrapper, a Windows component. The first start only brings what a default container needs; a container that is set
 * to anything else would otherwise start without the files it names. Here the settings pages tell what is still to be
 * downloaded, and a game that needs such a pack gets it before it starts.
 */
object OptionalPacks {
    private const val TAG = "OptionalPacks"

    fun id(folder: String, name: String) = "$folder/$name.tzst"

    fun dxvk(version: String) = id("dxwrapper", "dxvk-$version")
    fun vkd3d(version: String) = id("dxwrapper", "vkd3d-$version")
    fun box64(version: String, arm64ec: Boolean) = if (arm64ec) id("wowbox64", "wowbox64-$version") else id("box64", "box64-$version")

    /** What a pack is called to the player: "VKD3D-Proton 2.14.1". */
    fun title(id: String): String {
        val name = id.substringAfterLast('/').removeSuffix(".tzst")
        return when {
            name == "vkd3d-mld3d" -> "MLD3D"
            name.startsWith("vkd3d-") -> "VKD3D-Proton ${name.removePrefix("vkd3d-")}"
            name.startsWith("dxvk-") -> "DXVK ${name.removePrefix("dxvk-")}"
            name.startsWith("wowbox64-") -> "WoWBox64 ${name.removePrefix("wowbox64-")}"
            name.startsWith("box64-") -> "Box64 ${name.removePrefix("box64-")}"
            id.startsWith("wincomponents/") -> "the ${name} component"
            else -> VulkanWrappers.title(id) ?: name
        }
    }

    /** The size to show: "2.3 MB". */
    fun size(bytes: Long): String = if (bytes >= 1 shl 20) "%.1f MB".format(bytes / 1048576.0) else "${maxOf(1L, bytes / 1024)} KB"

    /** What the settings page may offer: the versions that are here, and those that can be downloaded, marked. */
    fun offer(context: Context, values: List<String>, idOf: (String) -> String?, manifest: Manifest? = ManifestStore.cached(context)): List<Choice> =
        values.distinct().mapNotNull { value ->
            val id = idOf(value) ?: return@mapNotNull Choice(value, value)
            if (Packs.exists(context, id)) return@mapNotNull Choice(value, value)
            val pack = manifest?.packs?.firstOrNull { it.id == id } ?: VulkanWrappers.pack(id) ?: return@mapNotNull null
            Choice(value, "$value · ${size(pack.asset.size)} download")
        }

    /**
     * The packs that this game needs and the phone does not have, from what the list of downloads offers. A pack that is
     * installed as a package, or that nothing offers, is not named.
     */
    @JvmOverloads
    fun missing(context: Context, shortcut: Shortcut, manifest: Manifest? = ManifestStore.cached(context)): List<Pack> {
        return neededBy(context, shortcut).distinct()
            .filter { !Packs.exists(context, it) }
            .mapNotNull { id -> manifest?.packs?.firstOrNull { it.id == id } ?: VulkanWrappers.pack(id) }
    }

    /** The ids of the packs that starting [shortcut] unpacks, apart from the ones that every container has. */
    fun neededBy(context: Context, shortcut: Shortcut): List<String> {
        val container = shortcut.container
        val contents = ContentsManager(context).apply { syncContents() }
        val arm64ec = com.orion.emu.core.WineInfo.fromIdentifier(context, contents, container.wineVersion).isArm64EC
        val ids = ArrayList<String>()

        val wrapperName = shortcut.getExtra("dxwrapper", container.dxWrapper)
        val configText = shortcut.getExtra("dxwrapperConfig", container.dxWrapperConfig)
        val wrapper = DXMLPolicy.wrapperOf(wrapperName, configText)
        if (wrapper != null && wrapper.contains("dxvk")) {
            val config = DXVKConfig.parseConfig(DXMLPolicy.configOf(wrapperName, configText))
            val version = config.get("version")
            if (version.isNotEmpty() && contents.getProfileByEntryName("dxvk-$version") == null) ids += dxvk(version)
            val vkd3d = config.get("vkd3dVersion")
            if (vkd3d.isNotEmpty() && vkd3d != "None" && contents.getProfileByEntryName("vkd3d-$vkd3d") == null) ids += vkd3d(vkd3d)
            val draw = config.get("ddrawrapper")
            if (draw.isNotEmpty() && !draw.contains("none") && !draw.startsWith("d7vk-")) ids += id("ddrawrapper", draw)
        }

        if (!DXMLPolicy.isDxml(wrapper)) {
            val driver = com.orion.emu.core.GraphicsDriverConfig.parseGraphicsDriverConfig(shortcut.getExtra("graphicsDriverConfig", container.graphicsDriverConfig))
            VulkanWrappers.byId(driver[VulkanWrappers.KEY]).pack?.let { ids += it }
        }

        val box = shortcut.getExtra("box64Version", container.box64Version)
        if (box.isNotEmpty() && contents.getProfileByEntryName((if (arm64ec) "wowbox64-" else "box64-") + box) == null) ids += box64(box, arm64ec)

        val components = KeyValueSet(shortcut.getExtra("wincomponents", container.winComponents))
        for (component in components) {
            if (component[1] == "1" && component[0] != "builtinDecoder" && component[0] != "softwareDecoding") ids += id("wincomponents", component[0])
        }
        return ids
    }

    /**
     * Downloads what [shortcut] needs and is not here, telling [wait] what is being fetched. Throws an [IOException] that
     * a player can read when a pack cannot be had. Not for the main thread.
     */
    fun ensure(context: Context, shortcut: Shortcut, wait: (String) -> Unit = {}) {
        val app = context.applicationContext
        if (!ImageFs.find(app).isValid) return
        val packs = missing(app, shortcut)
        if (packs.isEmpty()) return
        if (!Connection.possible(app)) {
            val names = packs.joinToString(" and ") { "${title(it.id)} (${size(it.asset.size)})" }
            throw IOException("$names must be downloaded before this game can start, and the phone has no internet connection. Connect to the internet and try again, or choose another version in the game's settings.")
        }
        val index = PackIndex(File(Packs.folder(app), "index.json"))
        for (pack in packs) {
            val what = title(pack.id)
            wait("Downloading $what (${size(pack.asset.size)})…")
            try {
                Downloader().fetch(pack.asset.download(Packs.file(app, pack.id)))
            } catch (e: IOException) {
                throw IOException("$what is not on this phone yet and could not be downloaded: ${Downloader.explain(e)}", e)
            }
            index.put(pack.id, pack.version)
            Log.i(TAG, "Fetched ${pack.id}")
        }
    }
}
