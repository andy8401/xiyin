package com.andy8401.mygo.car.player

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.andy8401.mygo.car.data.Track
import java.util.concurrent.atomic.AtomicReference

/**
 * Last known track metadata for the MediaSession item.
 *
 * Why a cache instead of reading the facade inside MediaOutput.load():
 * Go calls `b.media.Load(url, headers)` while holding `b.mu`
 * (facade/player.go openCurrent, line 187-214), and the "track" event that
 * carries the Track is emitted only AFTER Load returns (line 221). Calling
 * back into Facade from load() would deadlock on b.mu. So the UI writes the
 * metadata here when it receives the "track" event, and load() reads the
 * most recent snapshot without any JNI call.
 */
object PlaybackMetadataStore {

    data class Meta(
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val artworkUri: String = "",
        val durationMs: Long = 0L
    )

    private val current = AtomicReference(Meta())

    fun update(track: Track?) {
        if (track == null) {
            current.set(Meta())
            return
        }
        current.set(
            Meta(
                title = track.name,
                artist = track.artistText,
                album = track.album?.name ?: "",
                artworkUri = track.imageUrl.ifBlank { track.album?.imageUrl ?: "" },
                durationMs = track.durationMs
            )
        )
    }

    fun snapshot(): Meta = current.get()

    /** Attach the cached metadata to a MediaItem being built for ExoPlayer. */
    fun decorate(builder: MediaItem.Builder): MediaItem.Builder {
        val m = current.get()
        if (m.title.isBlank() && m.artist.isBlank() && m.artworkUri.isBlank()) return builder
        val md = MediaMetadata.Builder()
            .setTitle(m.title.ifBlank { null })
            .setArtist(m.artist.ifBlank { null })
            .setAlbumTitle(m.album.ifBlank { null })
            .setArtworkUri(m.artworkUri.ifBlank { null }?.let { Uri.parse(it) })
            .setDurationMs(if (m.durationMs > 0) m.durationMs else null)
            .build()
        return builder.setMediaMetadata(md)
    }

    /**
     * Re-apply the cached metadata to the item already loaded in ExoPlayer.
     * load() may run before the "track" event arrives, so the first item can
     * be built without metadata; this patch fills it in once the event lands.
     * replaceMediaItem keeps the current URI and playback position.
     */
    fun patchLoadedItem() {
        val player = PlaybackHolder.current() ?: return
        val item = player.currentMediaItem ?: return
        val m = current.get()
        if (m.title.isBlank() && m.artist.isBlank() && m.artworkUri.isBlank()) return
        val existing = item.mediaMetadata
        if (existing.title?.toString() == m.title &&
            existing.artist?.toString() == m.artist &&
            existing.artworkUri?.toString() == m.artworkUri
        ) return
        val md = MediaMetadata.Builder()
            .setTitle(m.title.ifBlank { null })
            .setArtist(m.artist.ifBlank { null })
            .setAlbumTitle(m.album.ifBlank { null })
            .setArtworkUri(m.artworkUri.ifBlank { null }?.let { Uri.parse(it) })
            .setDurationMs(if (m.durationMs > 0) m.durationMs else null)
            .build()
        val patched = item.buildUpon().setMediaMetadata(md).build()
        // Same player thread as load(): never touch ExoPlayer off the main
        // thread. replaceMediaItem swaps metadata without reloading the URI.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            player.replaceMediaItem(player.currentMediaItemIndex, patched)
        } else {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                player.replaceMediaItem(player.currentMediaItemIndex, patched)
            }
        }
    }
}
