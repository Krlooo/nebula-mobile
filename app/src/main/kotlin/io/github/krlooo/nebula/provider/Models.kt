package io.github.krlooo.nebula.provider

import io.github.krlooo.nebula.net.Provider
import okhttp3.HttpUrl

enum class TorBoxKind(val path: String, val idParameter: String) {
    TORRENT("torrents", "torrent_id"),
    WEBDL("webdl", "web_id"),
    USENET("usenet", "usenet_id"),
}

/** What the queue stores to ask for a fresh download link later. Never a signed link. */
sealed interface SourceRef {
    val provider: Provider
    fun encode(): String

    data class AllDebrid(val link: String) : SourceRef {
        override val provider get() = Provider.ALLDEBRID
        override fun encode() = "ad:$link"
        override fun toString() = "AllDebrid"
    }

    data class TorBox(val kind: TorBoxKind, val itemId: Long, val fileId: Long) : SourceRef {
        override val provider get() = Provider.TORBOX
        override fun encode() = "tb:${kind.path}:$itemId:$fileId"
    }

    companion object {
        fun decode(value: String): SourceRef? {
            if (value.startsWith("ad:")) return value.drop(3).takeIf { it.isNotEmpty() }?.let(::AllDebrid)
            val parts = value.split(':')
            if (parts.size != 4 || parts[0] != "tb") return null
            val kind = TorBoxKind.entries.find { it.path == parts[1] } ?: return null
            return TorBox(kind, parts[2].toLongOrNull() ?: return null, parts[3].toLongOrNull() ?: return null)
        }
    }
}

/** Opaque: only the client that produced it understands [id]. */
data class FolderRef(val id: String)

data class LibraryFolder(val ref: FolderRef, val name: String, val size: Long?) {
    override fun toString() = "LibraryFolder"
}

data class LibraryFile(val ref: SourceRef, val name: String, val size: Long?, val selectable: Boolean = true) {
    override fun toString() = "LibraryFile"
}

/** [truncated] means the account holds more than was listed. */
data class LibraryPage(val folders: List<LibraryFolder>, val files: List<LibraryFile>, val truncated: Boolean = false)

/** A signed link: use it at once, never store or print it. */
class ResolvedSource(val url: HttpUrl, val name: String?, val size: Long?)

/** Failures are thrown as TransferException. */
interface LibrarySource {
    suspend fun browse(folder: FolderRef?): LibraryPage
    suspend fun resolve(ref: SourceRef): ResolvedSource
}
