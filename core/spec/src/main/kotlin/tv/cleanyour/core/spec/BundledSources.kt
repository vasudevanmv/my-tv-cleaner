package tv.cleanyour.core.spec

import tv.cleanyour.core.model.BlobRef
import tv.cleanyour.core.model.DeviceFacts
import tv.cleanyour.core.model.HomeResolution
import tv.cleanyour.core.model.PackageName
import tv.cleanyour.core.model.PackageState
import tv.cleanyour.core.model.Profile
import tv.cleanyour.core.model.Sha256
import java.security.MessageDigest
import java.time.LocalDate

private fun resourceBytes(path: String): ByteArray? = BundledProfileSource::class.java.getResourceAsStream(path)?.use { it.readBytes() }

class BundledProfileSource(private val bundle: ProfileBundle = bundled, private val consent: CandidateConsent? = null) : HomeAwareProfileSource {
    override suspend fun all(): List<Profile> = bundle.profiles

    override suspend fun resolve(facts: DeviceFacts): ProfileResolution = resolve(facts, null)

    override suspend fun resolve(facts: DeviceFacts, home: HomeResolution?, packages: Map<PackageName, PackageState>?): ProfileResolution {
        val candidate = candidateFor(facts, home, packages)
        return resolveNow(facts, tryCandidate = candidate != null && consent?.tries(candidate.id) == true, home = home, packages = packages)
    }

    fun sureSets(): List<SureSet> = bundle.sureSets

    fun candidateFor(facts: DeviceFacts, home: HomeResolution? = null, packages: Map<PackageName, PackageState>? = null): Profile? =
        if (best(facts, candidates = false) != null) null else best(facts, candidates = true)?.takeIf { HomeFit.fits(it, home, packages) }

    private fun best(facts: DeviceFacts, candidates: Boolean): Profile? =
        bundle.profiles.filter { it.isCandidate == candidates }.mapNotNull { p -> score(p, facts)?.let { it to p } }
            .sortedWith(compareByDescending<Pair<Int, Profile>> { it.first }.thenByDescending { specificity(it.second) }.thenBy { it.second.id })
            .firstOrNull()?.second

    fun resolveNow(facts: DeviceFacts, tryCandidate: Boolean = false, home: HomeResolution? = null, packages: Map<PackageName, PackageState>? = null): ProfileResolution {
        val exact = (best(facts, candidates = false) ?: if (tryCandidate) best(facts, candidates = true) else null)?.takeIf { HomeFit.fits(it, home, packages) }
        if (exact != null) return ProfileResolution.Exact(exact)
        val sure = bundle.sureSets.firstOrNull { it.brand.equals(facts.brand, ignoreCase = true) || it.brand.equals(facts.manufacturer, ignoreCase = true) }
        if (sure != null) return ProfileResolution.BrandSureSet(sure.brand, sure.groups, sure.stockLaunchers)
        return ProfileResolution.None(KnownLaunchers.generic)
    }

    companion object {
        val bundled: ProfileBundle by lazy {
            val bytes = resourceBytes(ProfileBundleJson.RESOURCE) ?: error("profiles.json missing from the :core:spec resources")
            ProfileBundleJson.decode(bytes.decodeToString())
        }

        fun specificity(p: Profile): Int = p.match.fingerprintPrefix?.length ?: 0

        fun score(p: Profile, f: DeviceFacts): Int? {
            val m = p.match
            val model = m.models.any { it.equals(f.model, ignoreCase = true) }
            val device = m.devices.any { it.equals(f.device, ignoreCase = true) }
            if (!model && !device) return null
            val brand = m.brand
            if (brand != null && !brand.equals(f.brand, ignoreCase = true) && !brand.equals(f.manufacturer, ignoreCase = true)) return null
            val min = m.sdkMin
            val max = m.sdkMax
            val prefix = m.fingerprintPrefix
            if (min != null && f.sdk < min) return null
            if (max != null && f.sdk > max) return null
            if (prefix != null && !f.fingerprint.startsWith(prefix)) return null
            return (if (model) 2 else 0) + (if (device) 1 else 0)
        }
    }
}

fun interface CandidateConsent { suspend fun tries(profileId: String): Boolean }

class BundledFactsTable(private val facts: Map<PackageName, PackageFacts> = bundled) : FactsTable {
    override fun lookup(pkg: PackageName): PackageFacts? = facts[pkg]

    val size: Int get() = facts.size

    companion object {
        const val RESOURCE = "/tv/cleanyour/core/spec/facts.tsv"

        fun parse(text: String): Map<PackageName, PackageFacts> {
            val out = LinkedHashMap<PackageName, PackageFacts>()
            text.lineSequence().forEachIndexed { i, line ->
                if (line.isBlank() || line.startsWith("#")) return@forEachIndexed
                val f = line.split('\t')
                require(f.size == 4) { "facts.tsv:${i + 1}: expected 4 fields, got ${f.size}" }
                val pkg = PackageName(f[0])
                require(out.put(pkg, PackageFacts(f[1], f[2], f[3])) == null) { "facts.tsv:${i + 1}: ${f[0]} listed twice" }
            }
            return out
        }

        val bundled: Map<PackageName, PackageFacts> by lazy {
            parse(resourceBytes(RESOURCE)?.decodeToString() ?: error("facts.tsv missing from the :core:spec resources"))
        }
    }
}

class BundledThemeSource : ThemeSource, PictureSource {
    override fun bundled(): List<Theme> = themes

    override fun pictures(): List<Picture> = gallery

    private class Entry(val id: String, val name: String, val description: String, val dir: String)

    companion object {
        const val PREFIX = "bundled:"
        private const val THEMES = "/tv/cleanyour/core/spec/themes"
        private const val LOOKS = "/tv/cleanyour/core/spec/looks"
        private const val PICTURES = "/tv/cleanyour/core/spec/pictures"
        private val catalogue = listOf(
            Entry("default", "Default", "Black, four tiles a row, the dock at the very bottom.", THEMES),
            Entry("aurora", "Aurora", "A dark aurora picture on navy behind the apps.", THEMES),
            Entry("six-columns", "Six columns", "Six smaller tiles a row, and a row under the dock once it holds more than six apps.", THEMES),
            Entry("cinema", "Cinema", "Velvet curtains around a dark stage, and the focused app's name in large type.", LOOKS),
            Entry("console", "Console", "Seven small tiles, a big name and deep cobalt light.", LOOKS),
            Entry("horizon", "Horizon", "Mountain ridges under a sky that changes with the hour: blue by day, warm at sunrise and sunset, dark at night.", LOOKS),
            Entry("quiet", "Quiet black", "Pure black and nothing else, calm motion. Good for OLED and slow TVs.", LOOKS),
            Entry("diwali", "Diwali", "Lamps, a gold rangoli and festive icons, until 10 November.", LOOKS),
            Entry("library", "Library", "Every app on one calm page, no dock band, warm lamp light.", LOOKS),
            Entry("arcade", "Arcade", "A neon sun over a glowing grid, and tiles that bounce.", LOOKS),
            Entry("mist", "Mist", "Soft out of focus light in indigo, teal and peach.", LOOKS),
        )

        private fun prettyName(id: String): String =
            id.split('-', '_').filter { it.isNotEmpty() }
                .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

        private val upstreamIds: List<String> by lazy {
            resourceBytes("$THEMES/index.txt")
                ?.decodeToString()
                ?.lineSequence()
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toList()
                .orEmpty()
        }

        val themes: List<Theme> by lazy {
            val builtIn = catalogue.map { e ->
                val id = e.id
                val config = resourceBytes("${e.dir}/$id/config.json") ?: error("theme $id missing from the :core:spec resources")
                val doc = when (val r = LauncherConfigCodec.decode(config)) {
                    is DecodeResult.Ok -> r.doc
                    is DecodeResult.Rejected -> error("bundled theme $id does not decode: ${r.reason}")
                }
                val wallpaperPath = "${e.dir}/$id/wallpaper.jpg"
                val wallpaper = resourceBytes(wallpaperPath)?.let { BlobRef(sha256(it), it.size.toLong(), PREFIX + wallpaperPath.removePrefix("/")) }
                Theme(id, e.name, e.description, doc, wallpaper)
            }
            val knownIds = builtIn.map { it.id }.toSet()
            val extra = upstreamIds.filter { it !in knownIds }.mapNotNull { id ->
                val config = resourceBytes("$THEMES/$id/config.json") ?: return@mapNotNull null
                val doc = when (val r = LauncherConfigCodec.decode(config)) {
                    is DecodeResult.Ok -> r.doc
                    is DecodeResult.Rejected -> return@mapNotNull null
                }
                val wallpaperPath = "$THEMES/$id/wallpaper.jpg"
                val wallpaper = resourceBytes(wallpaperPath)?.let { BlobRef(sha256(it), it.size.toLong(), PREFIX + wallpaperPath.removePrefix("/")) }
                Theme(id, prettyName(id), "Synced from Gathin23/cleanyourtv.", doc, wallpaper)
            }
            builtIn + extra
        }

        private class GalleryEntry(val id: String, val name: String, val path: String, val background: Int, val until: LocalDate? = null,
            val festival: String? = null, val accent: String? = null, val sky: Int = 0)

        private val galleryEntries = listOf(
            GalleryEntry("diwali", "Diwali", "$LOOKS/diwali/wallpaper.jpg", 0xFF120809.toInt(), until = LocalDate.of(2026, 11, 10),
                festival = "diwali", accent = "#FFB23C"),
            GalleryEntry("aurora", "Aurora", "$THEMES/aurora/wallpaper.jpg", 0xFF070A14.toInt()),
            GalleryEntry("mist", "Mist", "$LOOKS/mist/wallpaper.jpg", 0xFF0E1022.toInt()),
            GalleryEntry("glass", "Navy", "$PICTURES/glass.jpg", 0xFF090C14.toInt()),
            GalleryEntry("ruska", "Autumn lake", "$PICTURES/ruska.jpg", 0xFF07080D.toInt()),
            GalleryEntry("curtains", "Curtains", "$LOOKS/cinema/wallpaper.jpg", 0xFF07060A.toInt()),
            GalleryEntry("mountains", "Mountains", "$LOOKS/horizon/wallpaper.jpg", 0xFF000000.toInt(), sky = 55),
            GalleryEntry("lamp", "Lamp light", "$LOOKS/library/wallpaper.jpg", 0xFF141210.toInt()),
            GalleryEntry("neon", "Neon", "$LOOKS/arcade/wallpaper.jpg", 0xFF0B0614.toInt()),
            GalleryEntry("cobalt", "Cobalt", "$LOOKS/console/wallpaper.jpg", 0xFF020611.toInt()),
        )

        val gallery: List<Picture> by lazy {
            val builtIn = galleryEntries.map { e ->
                val b = resourceBytes(e.path) ?: error("picture ${e.id} missing from the :core:spec resources")
                Picture(e.id, e.name, BlobRef(sha256(b), b.size.toLong(), PREFIX + e.path.removePrefix("/")), e.background, e.until,
                    e.festival, e.accent, e.sky)
            }
            val knownIds = builtIn.map { it.id }.toSet()
            val extra = upstreamIds.filter { it !in knownIds }.mapNotNull { id ->
                val path = "$THEMES/$id/wallpaper.jpg"
                val b = resourceBytes(path) ?: return@mapNotNull null
                Picture(id, prettyName(id), BlobRef(sha256(b), b.size.toLong(), PREFIX + path.removePrefix("/")), 0xFF000000.toInt())
            }
            builtIn + extra
        }

        fun bytes(blob: BlobRef): ByteArray? {
            if (!blob.path.startsWith(PREFIX)) return null
            val b = resourceBytes("/" + blob.path.removePrefix(PREFIX)) ?: return null
            return b.takeIf { sha256(it) == blob.sha256 }
        }

        private fun sha256(b: ByteArray) = Sha256(MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 0xff) })
    }
}
