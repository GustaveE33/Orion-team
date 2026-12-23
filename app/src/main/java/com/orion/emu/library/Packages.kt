package com.orion.emu.library

import android.content.Context
import com.orion.emu.BuildConfig
import android.net.Uri
import androidx.preference.PreferenceManager
import com.orion.emu.R
import com.orion.emu.container.ContainerManager
import com.orion.emu.contents.AdrenotoolsManager
import com.orion.emu.contents.BundledTurnip
import com.orion.emu.contents.ContentProfile
import com.orion.emu.contents.ContentProfile.ContentType
import com.orion.emu.contents.ContentsManager
import com.orion.emu.contents.OldPaths
import com.orion.emu.core.FileUtils
import com.orion.emu.core.GPUInformation
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * The packages Orion can be given on top of what it brings: Wine, the Direct3D translators, the processor emulators
 * and graphics drivers. Everything here reads and writes files or the network: call it off the main thread.
 */
class Packages(context: Context) {

    private val app = context.applicationContext

    enum class Kind(val title: String, val types: List<ContentType>, val bundled: List<Int>) {
        WINE("Wine", listOf(ContentType.CONTENT_TYPE_WINE, ContentType.CONTENT_TYPE_PROTON), listOf(R.array.wine_entries)),
        DXML("DXML", listOf(ContentType.CONTENT_TYPE_DXML), listOf(R.array.dxml_version_entries)),
        DXVK("DXVK", listOf(ContentType.CONTENT_TYPE_DXVK), listOf(R.array.dxvk_version_entries)),
        VKD3D("VKD3D", listOf(ContentType.CONTENT_TYPE_VKD3D), listOf(R.array.vkd3d_version_entries)),
        D7VK("D7VK", listOf(ContentType.CONTENT_TYPE_D7VK), emptyList()),
        FEXCORE("FEXCore", listOf(ContentType.CONTENT_TYPE_FEXCORE), listOf(R.array.fexcore_version_entries)),
        BOX64("Box64", listOf(ContentType.CONTENT_TYPE_BOX64, ContentType.CONTENT_TYPE_WOWBOX64, ContentType.CONTENT_TYPE_BOX64EC), listOf(R.array.box64_version_entries, R.array.wowbox64_version_entries)),
    }

    data class Listing(val installed: List<ContentProfile>, val bundled: List<String>, val offered: List<ContentProfile>)

    /**
     * A package unpacked into [folder] and checked, waiting to be installed. [outside] are the files it puts where
     * packages of its kind normally do not.
     */
    class Unpacked(val profile: ContentProfile, val outside: List<String>, val folder: File)

    /** [from] is the [DriverOffer.stamp] it was downloaded as, if it was. */
    data class Driver(val id: String, val name: String, val version: String, val from: String? = null)

    /** [bundled] are the drivers Orion brings that run on this phone's [card]. */
    data class Graphics(val card: String, val installed: List<Driver>, val bundled: List<String>)

    private val preferences get() = PreferenceManager.getDefaultSharedPreferences(app)

    /** The address of the user's own list. */
    val ownAddress: String get() = preferences.getString(OWN_ADDRESS, "").orEmpty().takeIf { it.startsWith("https://") }.orEmpty()

    val source: PackageSource
        get() = PackageSource.entries.firstOrNull { it.id == preferences.getString(SOURCE, null) } ?: PackageSource.BANNERLATOR

    fun choose(source: PackageSource, ownAddress: String? = null) {
        val edit = preferences.edit().putString(SOURCE, source.id)
        if (ownAddress != null) edit.putString(OWN_ADDRESS, ownAddress)
        edit.apply()
    }

    /** The chosen list of what can be downloaded; null when it cannot be had. */
    fun offers(source: PackageSource): String? = try {
        val address = if (source == PackageSource.OWN) ownAddress else source.address
        val text = if (source == PackageSource.ORION) orionOffers()
        else if (address.startsWith("asset:")) app.assets.open(address.removePrefix("asset:")).bufferedReader().use { it.readText() }
        else connect(address).inputStream.bufferedReader().use { it.readText() }
        text.takeIf { runCatching { JSONArray(it) }.isSuccess }
    } catch (e: IOException) {
        null
    }

    /** Orion's own builds from its signed list, with the older ones that the app knows of. */
    private fun orionOffers(): String {
        val known = app.assets.open("components.json").bufferedReader().use { it.readText() }
        val manifest = try {
            ManifestStore.refresh(app)
        } catch (e: IOException) {
            ManifestStore.cached(app)
        }
        val ours = manifest?.offers(setOf("Wine", "Proton", "DXML", "DXVK", "VKD3D", "D7VK", "FEXCore", "Box64", "WOWBox64"), BuildConfig.VERSION_CODE, ManifestStore.bucket(app)) ?: JSONArray()
        val merged = JSONArray()
        val seen = HashSet<String>()
        for (list in listOf(ours, JSONArray(known))) {
            for (at in 0 until list.length()) {
                val entry = list.getJSONObject(at)
                if (seen.add(entry.optString("verName").lowercase())) merged.put(entry)
            }
        }
        return merged.toString()
    }

    /** Copies an entry's file when the list says what it is: it goes on from a part, tries each address, and is checked. */
    fun fetchChecked(urls: List<String>, size: Long, sha256: String, target: File, progress: (Long, Long) -> Unit) {
        target.parentFile?.mkdirs()
        // unpacked, a package takes several times its size
        Downloader().fetch(Download(urls, target, size, sha256, spare = size * 3), progress)
    }

    fun listing(kind: Kind, offers: String?): Listing {
        val contents = ContentsManager(app).apply { if (offers != null) setRemoteProfiles(offers) else syncContents() }
        val all = kind.types.flatMap { contents.getProfiles(it).orEmpty() }
        return Listing(
            installed = all.filter { it.remoteUrl == null }.sortedWith(NEWEST),
            bundled = kind.bundled.flatMap { app.resources.getStringArray(it).toList() }.filter { it != "None" }.distinct(),
            offered = all.filter { it.remoteUrl != null }.sortedWith(NEWEST),
        )
    }

    /** What a package is made for, in a few words. */
    fun about(profile: ContentProfile): List<String> {
        val name = profile.verName.lowercase()
        val added = profile.remoteUrl == null
        return when (profile.type) {
            ContentType.CONTENT_TYPE_WINE, ContentType.CONTENT_TYPE_PROTON -> {
                val arm = if (added) File(ContentsManager.getInstallDir(app, profile), profile.wineLibPath + "/wine/aarch64-windows").isDirectory else "arm64ec" in name
                listOfNotNull(
                    if (arm) "arm64ec, runs with FEXCore" else "x86_64, runs with Box64",
                    "made for NTSync, which this phone has not".takeIf { "ntsync" in name && !File("/dev/ntsync").exists() },
                    "takes FEXCore's Unix library".takeIf { "unix" in name },
                )
            }
            ContentType.CONTENT_TYPE_DXVK, ContentType.CONTENT_TYPE_VKD3D -> listOf(if ("arm64ec" in name) "arm64ec" else "x86")
            ContentType.CONTENT_TYPE_FEXCORE -> {
                val unix = if (added) profile.fileList.orEmpty().any { it.target.endsWith(".so") } else "unix" in name
                listOf(if (unix) "with a Unix library, for a Wine that takes one" else "Windows libraries")
            }
            ContentType.CONTENT_TYPE_BOX64 -> listOf("for x86_64 Wine")
            ContentType.CONTENT_TYPE_WOWBOX64 -> listOf("32-bit programs on arm64ec Wine")
            ContentType.CONTENT_TYPE_BOX64EC -> listOf("64-bit programs on arm64ec Wine")
            ContentType.CONTENT_TYPE_D7VK -> listOf("DirectDraw and Direct3D 7")
            else -> emptyList()
        }
    }

    private val sizes = ConcurrentHashMap<String, Long>()

    /** How large a download is, as its server says; 0 when it does not. */
    fun size(address: String): Long = sizes[address] ?: try {
        val connection = connect(address, "HEAD")
        connection.contentLengthLong.coerceAtLeast(0).also {
            sizes[address] = it
            connection.disconnect()
        }
    } catch (e: IOException) {
        0
    }

    fun connect(address: String, method: String = "GET"): HttpURLConnection {
        if (!Downloader.acceptable(address)) throw IOException("Not an https address")
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        if (connection.responseCode !in 200..299) throw IOException("The server answered ${connection.responseCode}")
        return connection
    }

    /**
     * Copies [address] into [target], telling the bytes done and in all (0 when unknown) after each block. It tries
     * again after a failure, takes only https, and fails when the file is shorter than the server said.
     */
    fun fetch(address: String, target: File, progress: (Long, Long) -> Unit) {
        target.parentFile?.mkdirs()
        val size = size(address)
        // unpacked, a package takes several times its size
        if (size * 4 > (target.parentFile ?: target).usableSpace) throw IOException("There is not enough free space")
        Downloader().fetch(Download(listOf(address), target, spare = size * 3, limit = PACKAGE_LIMIT), progress)
    }

    /**
     * Unpacks a .wcp package into [folder] and checks it. Nothing is installed yet. [offer] is the list entry it
     * was downloaded for, if it was.
     */
    fun unpack(source: Uri, folder: File = ContentsManager.getTmpDir(app), offer: ContentProfile? = null): Unpacked {
        val contents = ContentsManager(app)
        var found: ContentProfile? = null
        var failure: ContentsManager.InstallFailedReason? = null
        val answer = object : ContentsManager.OnInstallFinishedCallback {
            override fun onFailed(reason: ContentsManager.InstallFailedReason, e: Exception?) {
                failure = reason
            }

            override fun onSucceed(profile: ContentProfile) {
                found = profile
            }
        }
        try {
            contents.extraContentFile(source, folder, answer)
            if (failure == ContentsManager.InstallFailedReason.ERROR_NOPROFILE && offer != null && describeWine(folder, offer)) {
                failure = null
                contents.check(folder, answer)
            }
            val profile = found ?: throw IOException(reason(failure))
            profile.sourceUrl = offer?.remoteUrl
            OldPaths.fix(folder)
            return Unpacked(profile, contents.getUnTrustedContentFiles(profile).map { it.target }, folder)
        } catch (e: IOException) {
            FileUtils.delete(folder)
            throw e
        }
    }

    /** Some Wine builds are a bare tree of files: this writes the description a package of one has. */
    private fun describeWine(folder: File, offer: ContentProfile): Boolean {
        if (offer.type != ContentType.CONTENT_TYPE_WINE && offer.type != ContentType.CONTENT_TYPE_PROTON) return false
        if (!File(folder, "bin").isDirectory || !File(folder, "lib/wine").isDirectory) return false
        var prefix = listOf("prefixPack.txz", "prefixPack.tzst", "container_pattern.tzst").firstOrNull { File(folder, it).isFile }
        if (prefix == null) {
            val address = offer.prefixUrl ?: throw IOException("This Wine comes without the Windows folder a container is made from")
            prefix = "prefixPack.tzst"
            val target = File(folder, prefix)
            val check = offer.prefixSha256
            if (check != null) fetchChecked(listOf(address) + offer.prefixAlternates.orEmpty(), offer.prefixSize, check, target) { _, _ -> }
            else fetch(address, target) { _, _ -> }
        }
        val profile = JSONObject()
            .put(ContentProfile.MARK_TYPE, offer.type.toString())
            .put(ContentProfile.MARK_VERSION_NAME, offer.verName)
            .put(ContentProfile.MARK_VERSION_CODE, offer.verCode)
            .put(ContentProfile.MARK_DESC, "")
            .put(ContentProfile.MARK_FILE_LIST, JSONArray())
            .put(ContentProfile.MARK_WINE, JSONObject().put(ContentProfile.MARK_WINE_BINPATH, "bin").put(ContentProfile.MARK_WINE_LIBPATH, "lib").put(ContentProfile.MARK_WINE_PREFIX_PACK, prefix))
        File(folder, ContentsManager.PROFILE_NAME).writeText(profile.toString(2))
        return true
    }

    fun install(unpacked: Unpacked) {
        var failure: ContentsManager.InstallFailedReason? = null
        ContentsManager(app).finishInstallContent(unpacked.profile, unpacked.folder, object : ContentsManager.OnInstallFinishedCallback {
            override fun onFailed(reason: ContentsManager.InstallFailedReason, e: Exception?) {
                failure = reason
            }

            override fun onSucceed(profile: ContentProfile) {}
        })
        failure?.let {
            FileUtils.delete(unpacked.folder)
            throw IOException(reason(it))
        }
    }

    fun discard() = ContentsManager.cleanTmpDir(app)

    private fun reason(of: ContentsManager.InstallFailedReason?): String = app.getString(
        when (of) {
            ContentsManager.InstallFailedReason.ERROR_BADTAR -> R.string.file_cannot_be_recognied
            ContentsManager.InstallFailedReason.ERROR_NOPROFILE -> R.string.profile_not_found_in_content
            ContentsManager.InstallFailedReason.ERROR_BADPROFILE -> R.string.profile_cannot_be_recognized
            ContentsManager.InstallFailedReason.ERROR_EXIST -> R.string.content_already_exist
            ContentsManager.InstallFailedReason.ERROR_MISSINGFILES -> R.string.content_is_incomplete
            ContentsManager.InstallFailedReason.ERROR_UNTRUSTPROFILE -> R.string.content_cannot_be_trusted
            else -> R.string.unable_to_install_content
        },
    )

    /** Removes an installed package; a Wine that a container is made with stays. */
    fun remove(profile: ContentProfile) {
        if (profile.type == ContentType.CONTENT_TYPE_WINE || profile.type == ContentType.CONTENT_TYPE_PROTON) {
            val entry = ContentsManager.getEntryName(profile)
            ContainerManager(app).containers.firstOrNull { it.wineVersion.equals(entry, ignoreCase = true) }
                ?.let { throw IOException("${it.name} is made with this Wine, so it stays") }
        }
        val contents = ContentsManager(app).apply { syncContents() }
        val same = contents.getProfiles(profile.type).orEmpty().firstOrNull { it.remoteUrl == null && it.verName == profile.verName && it.verCode == profile.verCode } ?: return
        contents.removeContent(same)
    }

    fun graphics(): Graphics {
        val drivers = AdrenotoolsManager(app)
        return Graphics(
            card = GPUInformation.getRenderer(null, app),
            installed = drivers.enumarateInstalledDrivers().map {
                val source = File(drivers.getDriverPath(it), ContentProfile.SOURCE_FILE)
                // shown by the name it is chosen by in a game's settings
                Driver(it, it, drivers.getDriverVersion(it), if (source.isFile) source.readText().trim() else null)
            },
            bundled = BundledTurnip.fitting(app),
        )
    }

    fun addDriver(source: Uri, from: String? = null) {
        val drivers = AdrenotoolsManager(app)
        val added = drivers.installDriver(source)
        if (added.isEmpty()) throw IOException("That is not a driver package, or the driver is already installed")
        if (from != null) File(drivers.getDriverPath(added), ContentProfile.SOURCE_FILE).writeText(from)
    }

    fun chip(): Chip = Chip.of(GPUInformation.getRenderer(null, app))

    /** The source chosen for drivers; until one is, the one that suits this phone. */
    fun driverSource(): DriverSource = DriverSource.entries.firstOrNull { it.id == preferences.getString(DRIVER_SOURCE, null) } ?: DriverSource.firstFor(chip())

    fun chooseDriverSource(source: DriverSource) = preferences.edit().putString(DRIVER_SOURCE, source.id).apply()

    /** What a source of drivers has; null when it cannot be had. */
    fun driverOffers(source: DriverSource): List<DriverOffer>? = try {
        source.read(connect(source.address).inputStream.bufferedReader().use { it.readText() }, chip())
    } catch (e: IOException) {
        null
    } catch (e: JSONException) {
        null
    }

    fun removeDriver(id: String) = AdrenotoolsManager(app).removeDriver(id)

    companion object {
        /** No package is bigger than this. */
        const val PACKAGE_LIMIT = 3L shl 30

        private const val SOURCE = "components_source"
        private const val OWN_ADDRESS = "downloadable_contents_url"
        private const val DRIVER_SOURCE = "driver_source"

        /** Higher versions first: the numbers in two names are compared as numbers. */
        val NEWEST: Comparator<ContentProfile> = Comparator { a, b ->
            compareVersions(b.verName, a.verName).takeIf { it != 0 } ?: b.verCode.compareTo(a.verCode)
        }

        private val PIECES = Regex("\\d+|\\D+")

        fun compareVersions(a: String, b: String): Int {
            val left = PIECES.findAll(a.lowercase()).map { it.value }.toList()
            val right = PIECES.findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until minOf(left.size, right.size)) {
                val x = left[i]
                val y = right[i]
                val order = if (x[0].isDigit() && y[0].isDigit()) x.trimStart('0').length.compareTo(y.trimStart('0').length).takeIf { it != 0 }
                    ?: x.trimStart('0').compareTo(y.trimStart('0')) else x.compareTo(y)
                if (order != 0) return order
            }
            return left.size.compareTo(right.size)
        }
    }
}
