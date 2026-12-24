package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import io.github.usernamealreadytakensht.messagesapp.p2p.Once
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.view.OrientationEventListener
import android.view.Surface
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** What was just taken, shown before it is sent or taken again. */
private sealed interface Shot {
    val bitmap: Bitmap?

    /** A picture, already brought down to the size it is sent at. */
    class Still(val jpeg: ByteArray, override val bitmap: Bitmap) : Shot

    /** A film, in a file that is only there until it is sent or given up. */
    class Film(val file: File, override val bitmap: Bitmap?, val durationMs: Long) : Shot
}

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/**
 * The camera of the app: a picture or a film is taken here and goes into the conversation,
 * without ever being in the phone's gallery.
 *
 * @param newFile an empty file for a film being recorded.
 * @param onAsk called before the phone asks for a permission, which takes the app off screen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CameraScreen(
    newFile: () -> File,
    onAsk: () -> Unit,
    onPicture: (jpeg: ByteArray, width: Int, height: Int, Once?) -> Unit,
    onFilm: (File, durationMs: Long, Once?) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var allowed by remember { mutableStateOf(granted(context, Manifest.permission.CAMERA)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    // With or without the microphone, a film can be taken: without, it has no sound.
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (!allowed && !asked) {
            asked = true
            onAsk()
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    var film by rememberSaveable { mutableStateOf(false) }
    var front by rememberSaveable { mutableStateOf(false) }
    var shot by remember { mutableStateOf<Shot?>(null) }
    // Whether what was just taken leaves to be looked at once: asked while it is looked at again.
    var onceChoice by remember { mutableIntStateOf(ONCE_OFF) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var recordedMs by remember { mutableLongStateOf(0L) }
    // Set once the screen is left: what is still being recorded then is of no use to anyone.
    val left = remember { booleanArrayOf(false) }

    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val imageCapture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }
    val videoCapture = remember {
        VideoCapture.withOutput(
            Recorder.Builder()
                // Small on purpose: it has to get through Tor.
                .setQualitySelector(QualitySelector.from(Quality.SD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                .setTargetVideoEncodingBitRate(VIDEO_BITS_PER_SECOND)
                .build()
        )
    }
    val worker = remember { Executors.newSingleThreadExecutor() }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    DisposableEffect(allowed) {
        if (allowed && provider == null) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener(
                {
                    try {
                        provider = future.get()
                    } catch (_: Exception) {
                        failed = true
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
        }
        onDispose {}
    }

    // The camera is on while there is something to aim at, and off while a shot is looked at.
    DisposableEffect(provider, film, front, shot == null) {
        val cameras = provider
        if (cameras != null && shot == null) {
            try {
                cameras.unbindAll()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                cameras.bindToLifecycle(lifecycleOwner, selector, preview, if (film) videoCapture else imageCapture)
                failed = false
            } catch (_: Exception) {
                // No such camera on this phone, or it is taken.
                failed = true
            }
        }
        onDispose { cameras?.unbindAll() }
    }

    // A phone that is turned round without its screen following still takes pictures the right way up.
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                imageCapture.targetRotation = rotation
                // Not in the middle of a film: it keeps the way up it started with.
                if (recording == null) videoCapture.targetRotation = rotation
            }
        }
        listener.enable()
        onDispose {
            listener.disable()
            left[0] = true
            recording?.stop()
            (shot as? Shot.Film)?.file?.delete()
            worker.shutdown()
        }
    }

    fun discard() {
        (shot as? Shot.Film)?.file?.delete()
        shot = null
        onceChoice = ONCE_OFF
    }

    fun takePicture() {
        if (busy) return
        busy = true
        imageCapture.takePicture(
            worker,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val still = try {
                        image.use { still(it) }
                    } catch (_: RuntimeException) {
                        null
                    }
                    scope.launch {
                        busy = false
                        if (still == null) toast(context, R.string.camera_failed) else shot = still
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    scope.launch {
                        busy = false
                        toast(context, R.string.camera_failed)
                    }
                }
            },
        )
    }

    @SuppressLint("MissingPermission")
    fun startFilm() {
        val file = try {
            newFile()
        } catch (_: IOException) {
            toast(context, R.string.camera_failed)
            return
        }
        val options = FileOutputOptions.Builder(file)
            .setDurationLimitMillis(MAX_FILM_MS)
            .setFileSizeLimit(Attachment.MAX_BYTES - 1024 * 1024)
            .build()
        recordedMs = 0
        try {
            var pending = videoCapture.output.prepareRecording(context, options)
            if (granted(context, Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()
            recording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
                when (event) {
                    is VideoRecordEvent.Status -> recordedMs = event.recordingStats.recordedDurationNanos / 1_000_000
                    is VideoRecordEvent.Finalize -> {
                        recording = null
                        val whole = event.error == VideoRecordEvent.Finalize.ERROR_NONE ||
                            event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED ||
                            event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED ||
                            event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
                        if (left[0] || !whole || file.length() == 0L) {
                            file.delete()
                            if (!left[0]) toast(context, R.string.camera_failed)
                        } else {
                            val durationMs = event.recordingStats.recordedDurationNanos / 1_000_000
                            scope.launch {
                                val frame = withContext(Dispatchers.IO) { firstFrame(file) }
                                if (left[0]) file.delete() else shot = Shot.Film(file, frame, durationMs)
                            }
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            file.delete()
            recording = null
            toast(context, R.string.camera_failed)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        val taken = shot
        when {
            taken != null -> {
                taken.bitmap?.let {
                    Image(
                        it.asImageBitmap(),
                        contentDescription = stringResource(if (taken is Shot.Film) R.string.media_video else R.string.media_image),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                if (taken is Shot.Film) {
                    Text(
                        clock(taken.durationMs),
                        Modifier
                            .align(Alignment.TopCenter)
                            .safeDrawingPadding()
                            .padding(16.dp)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .safeDrawingPadding()
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    OnceChooser(onceChoice, { onceChoice = it }, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    OutlinedButton(
                        onClick = ::discard,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.camera_retake)) }
                    Button(
                        onClick = {
                            when (taken) {
                                is Shot.Still -> onPicture(taken.jpeg, taken.bitmap.width, taken.bitmap.height, onceOf(onceChoice))
                                is Shot.Film -> onFilm(taken.file, taken.durationMs, onceOf(onceChoice))
                            }
                            // It is in other hands from here: leaving does not take it away.
                            shot = null
                            onceChoice = ONCE_OFF
                            onClose()
                        },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.send)) }
                }
                }
            }

            !allowed || failed -> {
                Column(
                    Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        stringResource(if (!allowed) R.string.camera_denied else R.string.camera_unavailable),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                    if (!allowed) {
                        Button(
                            onClick = {
                                onAsk()
                                askCamera.launch(Manifest.permission.CAMERA)
                            },
                            shapes = ButtonDefaults.shapes(),
                        ) { Text(stringResource(R.string.camera_allow)) }
                    }
                }
            }

            else -> {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                val filming = recording != null
                if (filming) {
                    Text(
                        stringResource(R.string.camera_recording, clock(recordedMs), clock(MAX_FILM_MS)),
                        Modifier
                            .align(Alignment.TopCenter)
                            .safeDrawingPadding()
                            .padding(16.dp)
                            .background(Color(0xFFD32F2F), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .safeDrawingPadding()
                        .fillMaxWidth()
                        .padding(bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (!filming) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Mode(stringResource(R.string.camera_photo), selected = !film) { film = false }
                            Mode(stringResource(R.string.camera_video), selected = film) {
                                film = true
                                if (!granted(context, Manifest.permission.RECORD_AUDIO)) {
                                    onAsk()
                                    askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val label = stringResource(
                            when {
                                filming -> R.string.camera_stop
                                film -> R.string.camera_start
                                else -> R.string.camera_take
                            }
                        )
                        Box(
                            Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .border(4.dp, Color.White, CircleShape)
                                .clickable(onClickLabel = label, role = Role.Button, enabled = !busy) {
                                    val running = recording
                                    when {
                                        running != null -> running.stop()
                                        film -> startFilm()
                                        else -> takePicture()
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier
                                    .size(if (filming) 30.dp else 58.dp)
                                    .background(
                                        if (film) Color(0xFFD32F2F) else Color.White.copy(alpha = if (busy) 0.4f else 1f),
                                        if (filming) RoundedCornerShape(6.dp) else CircleShape,
                                    )
                            )
                        }
                        if (!filming) {
                            IconButton(
                                onClick = { front = !front },
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .padding(end = 40.dp)
                                    .background(Color.Black.copy(alpha = 0.4f), CircleShape),
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.camera_switch), tint = Color.White)
                            }
                        }
                    }
                }
            }
        }

        if (recording == null) {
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
private fun Mode(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color.White.copy(alpha = 0.22f) else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        color = Color.White,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        style = MaterialTheme.typography.labelLarge,
    )
}

private fun toast(context: Context, text: Int) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

/**
 * What the camera gave, brought down to the size a picture is sent at, the right way up, and
 * written again from the pixels alone: nothing of what a camera writes beside them, the place,
 * the phone, the time, goes with it.
 */
private fun still(image: ImageProxy): Shot.Still? {
    val buffer = image.planes[0].buffer
    val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val decoded = Pictures.still(bytes, MAX_PICTURE_SIDE) ?: return null
    val scale = minOf(1f, MAX_PICTURE_SIDE.toFloat() / maxOf(decoded.width, decoded.height))
    val matrix = Matrix().apply {
        postScale(scale, scale)
        postRotate(image.imageInfo.rotationDegrees.toFloat())
    }
    val bitmap = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, PICTURE_QUALITY, it) }.toByteArray()
    return Shot.Still(jpeg, bitmap)
}

/** A film's first picture, to show what was recorded. */
private fun firstFrame(file: File): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.path)
        retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, Pictures.FULL_SIDE, Pictures.FULL_SIDE)
    } catch (_: RuntimeException) {
        null
    } finally {
        try {
            retriever.release()
        } catch (_: IOException) {
        }
    }
}

private const val MAX_PICTURE_SIDE = 1600
private const val PICTURE_QUALITY = 82
private const val VIDEO_BITS_PER_SECOND = 1_500_000

/** A film is not longer than this: recording ends there by itself. */
private const val MAX_FILM_MS = 60_000L
