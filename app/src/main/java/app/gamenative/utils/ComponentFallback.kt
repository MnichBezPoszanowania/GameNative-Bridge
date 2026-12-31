package app.gamenative.utils

import android.content.Context
import app.gamenative.R
import com.winlator.container.Container
import com.winlator.contents.ContentsManager
import com.winlator.core.DefaultVersion
import timber.log.Timber

/**
 * A container names its Proton and FEXCore build. Builds get dropped from the online list, and a launch without
 * its Proton ends in a bare "unable to open file /bin/wine". So before a launch, a build that is neither installed
 * nor listed any more is replaced, and [protonMissing] tells when there is still none after the downloads.
 */
object ComponentFallback {
    private val PROTON = Regex("^proton-(.+?)-(arm64ec|x86_64)(?:-(\\d+))?$", RegexOption.IGNORE_CASE)
    private val FEX = Regex("^(\\d{4}(?:-gn)?)()-(\\d+)$", RegexOption.IGNORE_CASE)

    private class Build(val id: String, val series: String, val arch: String, val number: Int) {
        val order: List<Int> = Regex("\\d+").findAll(series).map { it.value.toIntOrNull() ?: 0 }.toList() + number
    }

    private val newestLast = Comparator<Build> { a, b ->
        (0 until maxOf(a.order.size, b.order.size)).firstNotNullOfOrNull { i ->
            (a.order.getOrElse(i) { 0 } compareTo b.order.getOrElse(i) { 0 }).takeIf { it != 0 }
        } ?: 0
    }

    private fun Regex.build(id: String): Build? = matchEntire(id.trim())?.destructured?.let { (series, arch, number) ->
        Build(id, series.lowercase(), arch.lowercase(), number.toIntOrNull() ?: 0)
    }

    fun proton(wanted: String, installed: List<String>, listed: List<String>, default: String) =
        choose(PROTON, wanted, installed, listed, default)

    fun fexcore(wanted: String, installed: List<String>, listed: List<String>, default: String) =
        choose(FEX, wanted, installed, listed, default)

    /**
     * [wanted] when it can be used or nothing better is known, else a build for the same processor type: the tested
     * default first when it needs no download, then a later build of the same version, then what can be downloaded.
     */
    private fun choose(form: Regex, wanted: String, installed: List<String>, listed: List<String>, default: String): String {
        // an empty list means it was never loaded, not that the build is gone
        if (listed.isEmpty() || ManifestComponentHelper.versionExists(wanted, installed + listed)) return wanted
        val old = form.build(wanted) ?: return wanted
        fun builds(ids: List<String>) = ids.mapNotNull { form.build(it) }.filter { it.arch == old.arch }.sortedWith(newestLast)
        val here = builds(installed)
        val online = builds(listed)
        fun List<Build>.same() = filter { it.series == old.series }
        val pick = here.firstOrNull { it.id.equals(default, ignoreCase = true) }
            ?: here.same().lastOrNull { it.number >= old.number }
            ?: online.firstOrNull { it.id.equals(default, ignoreCase = true) }
            ?: online.same().lastOrNull()
            ?: here.lastOrNull()
            ?: online.lastOrNull()
        return pick?.id ?: wanted
    }

    /** Replaces builds of [container] that can no longer be had. Returns a message for the user when it changed one. */
    suspend fun repair(context: Context, container: Container): String? {
        if (!container.containerVariant.equals(Container.BIONIC, ignoreCase = true)) return null
        val installed = ManifestComponentHelper.loadInstalledContentLists(context).installed
        val manifest = ManifestRepository.loadManifest(context)
        fun listed(type: String) = ManifestComponentHelper
            .filterManifestByVariant(manifest.items[type].orEmpty(), Container.BIONIC).map { it.id }
        fun base(array: Int) = context.resources.getStringArray(array).toList()

        val changes = mutableListOf<Pair<String, String>>()
        val wine = container.wineVersion.orEmpty()
        val proton = proton(
            wine,
            base(R.array.bionic_wine_entries) + installed.proton + installed.wine,
            listed(ManifestContentTypes.PROTON) + listed(ManifestContentTypes.WINE),
            DefaultVersion.WINE_VERSION,
        )
        if (proton != wine) {
            container.wineVersion = proton
            changes += wine to proton
        }
        val fex = container.fexCoreVersion.orEmpty()
        val newFex = fexcore(
            fex,
            base(R.array.fexcore_version_entries) + installed.fexcore,
            listed(ManifestContentTypes.FEXCORE),
            DefaultVersion.FEXCORE,
        )
        if (newFex != fex) {
            container.fexCoreVersion = newFex
            changes += "FEXCore $fex" to "FEXCore $newFex"
        }
        if (changes.isEmpty()) return null
        container.saveData()
        Timber.tag("ComponentFallback").w("No longer available, replaced: $changes")
        return changes.joinToString("\n") { (from, to) -> context.getString(R.string.component_replaced, from, to) }
    }

    /** The Proton [container] needs but does not have, or null. Older bundled ones are fetched later in the launch. */
    fun protonMissing(context: Context, container: Container): String? {
        val wine = container.wineVersion.orEmpty()
        if (!container.containerVariant.equals(Container.BIONIC, ignoreCase = true) || !wine.startsWith("proton-")) return null
        if (ManifestComponentHelper.versionExists(wine, context.resources.getStringArray(R.array.bionic_wine_entries).toList())) return null
        val contents = ContentsManager(context).apply { syncContents() }
        return wine.takeIf { contents.getProfileByEntryName(it) == null }
    }
}
