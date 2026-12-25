package com.music.bitchord.data.sources.lossless

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import java.io.File

/**
 * Tidal's DASH manifests, which the broker hands over as text: each is written
 * to a file under [dir] and played from there.
 *
 * Only this one directory may be read as a stream. Everything else a source
 * names goes over the network as before — a source must never be able to point
 * the player, or a download, at some other file in the app's storage by
 * answering with a `file://` URL. [isOurs] is that check, made on the
 * canonical path so `..` cannot step out of the directory.
 */
object LosslessManifests {
    @Volatile private var dir: File? = null

    /** Called once at startup: clears what an earlier run left and starts saving into [cacheDir]/lossless-manifests. */
    fun install(cacheDir: File) {
        val target = File(cacheDir, "lossless-manifests")
        target.deleteRecursively()
        dir = target
        LosslessStore.manifestFile = { name, mpd ->
            if (name.isBlank() || name.contains('/') || name.contains('\\') || name.startsWith('.')) {
                null
            } else {
                runCatching {
                    target.mkdirs()
                    Uri.fromFile(File(target, name).apply { writeText(mpd) }).toString()
                }.getOrNull()
            }
        }
    }

    /** Whether [uri] is a manifest this app saved, and nothing else. */
    fun isOurs(uri: Uri): Boolean {
        if (uri.scheme != "file") return false
        return uri.path?.let { isInDir(File(it)) } == true
    }

    /**
     * As [isOurs], for a URL kept as text. Read the way the readers of such a
     * URL open it (`File(URI(url))`), so what is checked is what is opened; a
     * URL that doesn't name a plain local file is not ours.
     */
    fun isOurs(url: String): Boolean = url.startsWith("file:") &&
        runCatching { isInDir(File(java.net.URI(url))) }.getOrDefault(false)

    private fun isInDir(file: File): Boolean {
        val root = dir?.canonicalFile ?: return false
        return file.canonicalFile.parentFile == root
    }

    /** The manifest saved at [url], or an [java.io.IOException] for any file [isOurs] doesn't vouch for. */
    fun read(url: String): String {
        if (!isOurs(url)) throw java.io.IOException("Not a saved lossless manifest")
        return File(java.net.URI(url)).readText()
    }

    /**
     * Plays a saved manifest from its file and everything else through
     * [network]. A `file://` URL outside [dir] fails to open rather than being
     * read.
     */
    @OptIn(UnstableApi::class)
    class DataSourceFactory(private val network: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = Routing(network.createDataSource())
    }

    @OptIn(UnstableApi::class)
    private class Routing(private val network: DataSource) : DataSource {
        private val file = FileDataSource()
        private var current: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            network.addTransferListener(transferListener)
            file.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val target = if (dataSpec.uri.scheme == "file") {
                if (!isOurs(dataSpec.uri)) throw FileDataSource.FileDataSourceException(
                    "Not a saved lossless manifest",
                    null,
                    androidx.media3.common.PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
                )
                file
            } else {
                network
            }
            current = target
            return target.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            current?.read(buffer, offset, length) ?: throw IllegalStateException("read before open")

        override fun getUri(): Uri? = current?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

        override fun close() {
            try {
                current?.close()
            } finally {
                current = null
            }
        }
    }
}
