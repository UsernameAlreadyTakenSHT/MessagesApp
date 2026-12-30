package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.widthIn
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.util.LruCache
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.usernamealreadytakensht.messagesapp.MediaFiles
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.SealedFile
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A kept file as Android's players read it: any part, decrypted as it is asked for. Nothing of
 * a film or a voice is written in the clear to be played.
 */
internal class SealedSource(private val reader: SealedFile.Reader) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
        if (size == 0) 0 else reader.read(position, buffer, offset, size)

    override fun getSize(): Long = reader.size

    override fun close() = reader.close()
}

/**
 * "1:05" for a minute and five seconds. How long something lasts is said in whole seconds
 * [up] from what it is, so that nothing that can be heard is said to last no time at all.
 */
internal fun clock(ms: Long, up: Boolean = false): String {
    val seconds = (ms.coerceAtLeast(0) + if (up) 999 else 0) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

/** What a picture or a film shows, decoded: null when it cannot be, the file gone or not what it says. */
internal class Picture(val bitmap: Bitmap?)

/** Pictures decoded lately, at the size they were wanted, so that scrolling does not decode again. */
internal object Pictures {
    const val THUMBNAIL_SIDE = 640
    const val FULL_SIDE = 2048

    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private fun key(attachment: Attachment, side: Int) = "${attachment.file}@$side"

    fun cached(attachment: Attachment, side: Int): Bitmap? = cache.get(key(attachment, side))

    /** What was decoded of [attachment] is not held any longer: it was to be looked at once. */
    fun forget(attachment: Attachment) {
        for (side in listOf(THUMBNAIL_SIDE, FULL_SIDE)) cache.remove(key(attachment, side))
    }

    suspend fun load(media: MediaFiles, attachment: Attachment, side: Int): Bitmap? = withContext(Dispatchers.IO) {
        cached(attachment, side) ?: try {
            if (attachment.kind == Attachment.Kind.VIDEO) frame(media, attachment, side) else still(media.bytes(attachment), side)
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            // What a peer sent as a picture or a film need not be one.
            null
        }?.also { cache.put(key(attachment, side), it) }
    }

    /** A picture no larger than it needs to be: never decoded at a size a peer chose. */
    fun still(bytes: ByteArray, side: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun frame(media: MediaFiles, attachment: Attachment, side: Int): Bitmap? {
        val source = SealedSource(media.open(attachment))
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source)
            return retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side)
        } finally {
            try {
                retriever.release()
            } catch (_: IOException) {
            }
            source.close()
        }
    }
}

/** The picture of [attachment], once decoded; null until then. */
@Composable
internal fun rememberPicture(media: MediaFiles, attachment: Attachment, side: Int): State<Picture?> =
    produceState(Pictures.cached(attachment, side)?.let(::Picture), attachment.file, side) {
        if (value == null) value = Picture(Pictures.load(media, attachment, side))
    }

/** Width over height, as the sender has it; something reasonable when it does not say. */
private fun aspect(attachment: Attachment): Float =
    if (attachment.width > 0 && attachment.height > 0) {
        (attachment.width.toFloat() / attachment.height).coerceIn(0.5f, 2f)
    } else {
        4f / 3
    }

/** A picture or a film in a conversation: small, cut to its bubble. A film says how long it is. */
@Composable
internal fun Thumbnail(media: MediaFiles, attachment: Attachment) {
    val aspect = aspect(attachment)
    val (width, height) = if (aspect >= 1f) 260.dp to 260.dp / aspect else 300.dp * aspect to 300.dp
    val picture by rememberPicture(media, attachment, Pictures.THUMBNAIL_SIDE)
    val film = attachment.kind == Attachment.Kind.VIDEO
    Box(
        Modifier
            .size(width, height)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = picture?.bitmap
        if (bitmap != null) {
            Image(
                bitmap.asImageBitmap(),
                contentDescription = stringResource(if (film) R.string.media_video else R.string.media_image),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else if (picture != null) {
            Text(
                stringResource(R.string.media_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (film && (bitmap != null || picture == null)) {
            Box(
                Modifier
                    .size(48.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp))
            }
            Text(
                clock(attachment.durationMs, up = true),
                Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
            )
        }
    }
}

/**
 * Plays the voice messages of a conversation, one at a time: starting one stops the other.
 * Read from the kept file as it plays.
 */
internal class VoicePlayer(private val media: MediaFiles) {
    /** The file of the voice that is loaded, playing or paused; null when none is. */
    var loaded by mutableStateOf<String?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var positionMs by mutableIntStateOf(0)
        private set
    var failed by mutableStateOf<String?>(null)
        private set

    /** Whether the voice last started was heard to its end. */
    var ended by mutableStateOf(false)
        private set

    /** How fast voices play: 1, 1.5 or 2 times. Kept from one voice to the next. */
    var speed by mutableFloatStateOf(1f)
        private set

    private var player: MediaPlayer? = null
    private var source: SealedSource? = null

    /** On to the next speed, at once for a voice that is playing. */
    fun nextSpeed() {
        speed = when (speed) {
            1f -> 1.5f
            1.5f -> 2f
            else -> 1f
        }
        if (running) applySpeed()
    }

    /** Only for a voice that plays: given a speed, one that is paused would start. */
    private fun applySpeed() {
        try {
            player?.let { it.playbackParams = it.playbackParams.setSpeed(speed) }
        } catch (_: IllegalStateException) {
        } catch (_: IllegalArgumentException) {
            // A phone that cannot play faster: at its own pace then.
        }
    }

    fun toggle(attachment: Attachment) {
        val current = player
        if (current != null && loaded == attachment.file) {
            try {
                if (running) current.pause() else current.start()
                running = !running
                if (running) applySpeed()
            } catch (_: IllegalStateException) {
                stop()
            }
            return
        }
        stop()
        failed = null
        ended = false
        try {
            val opened = SealedSource(media.open(attachment)).also { source = it }
            val made = MediaPlayer().also { player = it }
            made.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            made.setDataSource(opened)
            made.setOnPreparedListener {
                if (player === it) {
                    it.start()
                    running = true
                    applySpeed()
                }
            }
            made.setOnCompletionListener {
                if (player === it) {
                    stop()
                    ended = true
                }
            }
            made.setOnErrorListener { failing, _, _ ->
                if (player === failing) {
                    stop()
                    failed = attachment.file
                }
                true
            }
            loaded = attachment.file
            made.prepareAsync()
        } catch (_: IOException) {
            stop()
            failed = attachment.file
        } catch (_: RuntimeException) {
            stop()
            failed = attachment.file
        }
    }

    /** Looks at how far it is; to be called now and then while it runs. */
    fun tick() {
        try {
            player?.takeIf { running }?.let { positionMs = it.currentPosition }
        } catch (_: IllegalStateException) {
        }
    }

    fun stop() {
        player?.release()
        player = null
        source?.close()
        source = null
        loaded = null
        running = false
        positionMs = 0
    }
}

/** A voice message in its bubble: a button to play it, how far it is, how long it lasts. */
@Composable
internal fun VoiceRow(player: VoicePlayer, attachment: Attachment, content: Color) {
    val mine = player.loaded == attachment.file
    val running = mine && player.running
    val unavailable = player.failed == attachment.file
    Row(
        Modifier.width(220.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(content.copy(alpha = 0.16f))
                .clickable(onClickLabel = stringResource(if (running) R.string.media_pause else R.string.media_play)) {
                    player.toggle(attachment)
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (running) MediaIcons.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (running) R.string.media_pause else R.string.media_play),
                tint = content,
            )
        }
        val duration = attachment.durationMs.coerceAtLeast(1)
        LinearProgressIndicator(
            progress = { if (mine) (player.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f },
            modifier = Modifier.weight(1f),
            color = content,
            trackColor = content.copy(alpha = 0.24f),
            drawStopIndicator = {},
        )
        Text(
            if (unavailable) stringResource(R.string.media_unavailable)
            else if (mine) clock(player.positionMs.toLong()) else clock(attachment.durationMs, up = true),
            style = MaterialTheme.typography.labelMedium,
            color = content,
        )
        // How fast, on the voice that is being listened to: touched, on to the next speed.
        if (mine) {
            val speed = if (player.speed == 1.5f) "1.5×" else "${player.speed.toInt()}×"
            val described = stringResource(R.string.voice_speed, speed)
            Text(
                speed,
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(content.copy(alpha = 0.16f))
                    .clickable(onClickLabel = described, role = Role.Button) { player.nextSpeed() }
                    .widthIn(min = 38.dp)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                color = content,
            )
        }
    }
}

/** A picture or a film over the whole screen, until closed. */
@Composable
internal fun MediaViewer(media: MediaFiles, attachment: Attachment, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (attachment.kind == Attachment.Kind.VIDEO) FilmPlayer(media, attachment) else FullPicture(media, attachment)
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .safeDrawingPadding()
                    .padding(8.dp)
                    .background(Color.Black.copy(alpha = 0.4f), CircleShape),
            ) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close), tint = Color.White)
            }
        }
    }
}

@Composable
private fun Unavailable() {
    Text(stringResource(R.string.media_unavailable), color = Color.White, style = MaterialTheme.typography.bodyMedium)
}

/** A picture as large as the screen lets it be; two fingers make it larger and move it about. */
@Composable
internal fun FullPicture(media: MediaFiles, attachment: Attachment) {
    val picture by rememberPicture(media, attachment, Pictures.FULL_SIDE)
    val bitmap = picture?.bitmap
    if (bitmap == null) {
        if (picture != null) Unavailable()
        return
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Image(
        bitmap.asImageBitmap(),
        contentDescription = stringResource(R.string.media_image),
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
        contentScale = ContentScale.Fit,
    )
}

/**
 * A film, played from the kept file. Touching it stops it and starts it again. [onEnded] is
 * told when it was played to its end.
 */
@Composable
internal fun FilmPlayer(media: MediaFiles, attachment: Attachment, onEnded: (() -> Unit)? = null) {
    val whenEnded by rememberUpdatedState(onEnded)
    val player = remember { MediaPlayer() }
    var released by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var positionMs by remember { mutableIntStateOf(0) }
    var durationMs by remember { mutableIntStateOf(attachment.durationMs.toInt()) }
    var aspect by remember {
        mutableFloatStateOf(if (attachment.width > 0 && attachment.height > 0) attachment.width.toFloat() / attachment.height else 9f / 16)
    }

    DisposableEffect(Unit) {
        var source: SealedSource? = null
        try {
            source = SealedSource(media.open(attachment))
            player.setDataSource(source)
            player.setOnVideoSizeChangedListener { _, width, height -> if (width > 0 && height > 0) aspect = width.toFloat() / height }
            player.setOnPreparedListener {
                if (!released) {
                    durationMs = it.duration.coerceAtLeast(1)
                    it.start()
                    running = true
                }
            }
            player.setOnCompletionListener {
                running = false
                ended = true
                positionMs = durationMs
                whenEnded?.invoke()
            }
            player.setOnErrorListener { _, _, _ ->
                running = false
                failed = true
                true
            }
            player.prepareAsync()
        } catch (_: IOException) {
            failed = true
        } catch (_: RuntimeException) {
            failed = true
        }
        onDispose {
            released = true
            player.release()
            source?.close()
        }
    }
    val used = LocalUsed.current
    LaunchedEffect(running) {
        while (running) {
            used()
            try {
                positionMs = player.currentPosition
            } catch (_: IllegalStateException) {
            }
            delay(100)
        }
    }

    if (failed) {
        Unavailable()
        return
    }
    Box(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                try {
                    if (running) {
                        player.pause()
                        running = false
                    } else {
                        if (ended) player.seekTo(0)
                        ended = false
                        player.start()
                        running = true
                    }
                } catch (_: IllegalStateException) {
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var surface: Surface? = null

                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                            if (released) return
                            surface = Surface(texture).also {
                                try {
                                    player.setSurface(it)
                                } catch (_: IllegalStateException) {
                                }
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                            if (!released) {
                                try {
                                    player.setSurface(null)
                                } catch (_: IllegalStateException) {
                                }
                            }
                            surface?.release()
                            surface = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                    }
                }
            },
            modifier = Modifier.aspectRatio(aspect),
        )
        if (!running) {
            Box(
                Modifier
                    .size(72.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = stringResource(R.string.media_play),
                    tint = Color.White,
                    modifier = Modifier.size(44.dp),
                )
            }
        }
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(clock(positionMs.toLong()), color = Color.White, style = MaterialTheme.typography.labelMedium)
            LinearProgressIndicator(
                progress = { (positionMs.toFloat() / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.weight(1f),
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.3f),
                drawStopIndicator = {},
            )
            Text(clock(durationMs.toLong(), up = true), color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}
