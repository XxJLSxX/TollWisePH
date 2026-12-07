package ph.tollwise.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.util.zip.ZipInputStream

/**
 * The routing graph ships inside the APK as assets/graph.zip (built by tools/graph-builder).
 * GraphHopper needs real files to memory-map, so on first launch, and after each app update,
 * the zip is unpacked into the app's private storage.
 */
class GraphInstaller(private val context: Context) {
    val graphDir = File(context.filesDir, "graph")
    private val marker = File(graphDir, ".installed")

    fun hasBundledGraph(): Boolean =
        runCatching { context.assets.openFd(ASSET).use { true } }.getOrDefault(false)

    fun isInstalled(): Boolean = marker.exists() && marker.readText() == stamp()

    suspend fun install(onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val total = context.assets.openFd(ASSET).use { it.length }.toFloat()
        graphDir.deleteRecursively()
        graphDir.mkdirs()
        var read = 0L
        val counting = object : FilterInputStream(context.assets.open(ASSET)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it > 0) { read += it; onProgress(read / total) } }
        }
        ZipInputStream(counting.buffered(1 shl 16)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                // Graph files are flat. Ignore anything with a path, so a bad zip can't write outside graphDir.
                if (entry.isDirectory || entry.name.contains('/') || entry.name.contains('\\')) continue
                File(graphDir, entry.name).outputStream().buffered(1 shl 16).use { out -> zip.copyTo(out, 1 shl 16) }
            }
        }
        marker.writeText(stamp())
    }

    /** Changes with every app update, so a newer bundled graph replaces the old one. */
    private fun stamp(): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        return "$version-${info.lastUpdateTime}"
    }

    private companion object {
        const val ASSET = "graph.zip"
    }
}
