package com.rpve.oneclick

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Cached
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val uploads = ViewModelProvider(this)[UploadViewModel::class.java]
        setContent { OneClickApp(uploads) }
    }
}

@Composable
private fun OneClickApp(viewModel: UploadViewModel) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color.White,
            onPrimary = Color.Black,
            background = Color(0xFF090A0C),
            surface = Color(0xFF15171B),
            onSurface = Color.White,
            outline = Color(0xFF34373D),
        ),
    ) {
        val settings by viewModel.settings.collectAsStateWithLifecycle()
        val captures by viewModel.uploads.captures.collectAsStateWithLifecycle()
        val showTransferStatus by viewModel.showTransferStatus.collectAsStateWithLifecycle()
        var settingsOpen by rememberSaveable { mutableStateOf(false) }
        if (settingsOpen) {
            SettingsScreen(
                settings = settings,
                showTransferStatus = showTransferStatus,
                onShowTransferStatusChange = viewModel::setShowTransferStatus,
                onSave = viewModel::saveTarget,
                onDelete = viewModel::deleteTarget,
                onReload = viewModel::loadTargets,
                onDone = { settingsOpen = false },
            )
        } else {
            CameraScreen(
                settings = settings,
                captures = captures,
                showTransferStatus = showTransferStatus,
                onTargetEnabled = viewModel::setEnabled,
                onEnqueue = viewModel::enqueue,
                onRetry = viewModel.uploads::retry,
                onSettings = { settingsOpen = true },
            )
        }
    }
}

@Composable
private fun CameraScreen(
    settings: TargetSettings,
    captures: List<CaptureUpload>,
    showTransferStatus: Boolean,
    onTargetEnabled: (String, Boolean) -> Unit,
    onEnqueue: (File, List<TargetConfig>) -> Unit,
    onRetry: (String) -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    val enabledTargets = settings.targets.filter { it.enabled }
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { ContextCompat.getMainExecutor(context) }
    var hasCamera by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var hasAudio by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        hasCamera = grants[Manifest.permission.CAMERA] == true
        hasAudio = grants[Manifest.permission.RECORD_AUDIO] == true
    }
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var flash by remember { mutableStateOf(false) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    val cameraState = remember { mutableStateOf<Camera?>(null) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var videoMode by remember { mutableStateOf(false) }
    var captureError by remember { mutableStateOf<String?>(null) }
    val cameraProviderState = remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCamera) permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    LaunchedEffect(hasCamera, lensFacing) {
        if (!hasCamera) return@LaunchedEffect
        val provider = ProcessCameraProvider.getInstance(context)
        provider.addListener({
            val cameraProvider = provider.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                .build()
            val recorder = Recorder.Builder()
                .setQualitySelector(androidx.camera.video.QualitySelector.from(androidx.camera.video.Quality.HIGHEST))
                .build()
            val videos = VideoCapture.withOutput(recorder)
            cameraProvider.unbindAll()
            cameraProviderState.value = cameraProvider
            cameraState.value = cameraProvider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.Builder().requireLensFacing(lensFacing).build(),
                preview,
                capture,
                videos,
            )
            imageCapture = capture
            videoCapture = videos
        }, executor)
    }

    DisposableEffect(Unit) {
        onDispose {
            recording?.stop()
            cameraProviderState.value?.unbindAll()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (hasCamera) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
                update = { view ->
                    view.setOnTouchListener { _, event ->
                        if (event.action == android.view.MotionEvent.ACTION_UP) {
                            cameraState.value?.cameraControl?.startFocusAndMetering(
                                FocusMeteringAction.Builder(
                                    view.meteringPointFactory.createPoint(event.x, event.y),
                                ).build(),
                            )
                        }
                        true
                    }
                },
            )

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                        ),
                    ),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f)),
                        ),
                    ),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassIconButton(
                    onClick = {
                        flash = !flash
                        imageCapture?.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
                    },
                    description = if (flash) "Turn flash off" else "Turn flash on",
                ) {
                    Icon(
                        if (flash) Icons.Default.FlashOn else Icons.Default.FlashOff,
                        contentDescription = null,
                        tint = if (flash) Color(0xFFFFD54F) else Color.White,
                    )
                }
                Text(
                    text = "ONECLICK",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.4.sp,
                )
                GlassIconButton(
                    onClick = onSettings,
                    description = "Open upload settings",
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, tint = Color.White)
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 20.dp,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (showTransferStatus) UploadStatusPanel(captures, onRetry)
                captureError?.let { Text(it, color = Color(0xFFFFC4C4)) }
                settings.error?.let { Text(it, color = Color(0xFFFFC4C4)) }
                TargetToggles(
                    targets = settings.targets,
                    enabled = settings.ready && !settings.saving,
                    onTargetEnabled = onTargetEnabled,
                )
                if (enabledTargets.isEmpty()) {
                    Text("Enable a target", color = Color.White)
                    if (settings.targets.isEmpty()) {
                        OutlinedButton(onClick = onSettings) { Text("Add target") }
                    }
                }

                ModeSelector(
                    videoMode = videoMode,
                    enabled = recording == null,
                    onPhoto = { videoMode = false },
                    onVideo = { videoMode = true },
                )

                Box(Modifier.fillMaxWidth()) {
                    GlassIconButton(
                        onClick = {
                            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                                CameraSelector.LENS_FACING_FRONT
                            } else {
                                CameraSelector.LENS_FACING_BACK
                            }
                        },
                        description = "Switch camera",
                        modifier = Modifier.align(Alignment.CenterStart),
                    ) {
                        Icon(Icons.Default.Cached, contentDescription = null, tint = Color.White)
                    }

                    ShutterButton(
                        videoMode = videoMode,
                        recording = recording != null,
                        enabled = canUseShutter(recording != null, settings.ready && !settings.saving, enabledTargets.size) &&
                            (recording != null || if (videoMode) videoCapture != null else imageCapture != null),
                        onClick = {
                            if (videoMode) {
                                if (recording != null) {
                                    recording?.stop()
                                } else {
                                    val file = File(context.filesDir, "captures/${System.currentTimeMillis()}.mp4")
                                        .also { it.parentFile?.mkdirs() }
                                    val snapshot = enabledTargets.map { it.copy() }
                                    captureError = null
                                    val pending = videoCapture?.output?.prepareRecording(
                                        context,
                                        FileOutputOptions.Builder(file).build(),
                                    )
                                    recording = (if (hasAudio) pending?.withAudioEnabled() else pending)?.start(executor) { event ->
                                        if (event is VideoRecordEvent.Finalize) {
                                            recording = null
                                            if (!event.hasError()) {
                                                onEnqueue(file, snapshot)
                                            } else {
                                                captureError = "Video capture failed (${event.error})."
                                                if (!deleteTransferredCapture(file)) {
                                                    captureError = "$captureError Could not remove incomplete video."
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                val file = File(context.filesDir, "captures/${System.currentTimeMillis()}.jpg")
                                    .also { it.parentFile?.mkdirs() }
                                val snapshot = enabledTargets.map { it.copy() }
                                captureError = null
                                imageCapture?.takePicture(
                                    ImageCapture.OutputFileOptions.Builder(file).build(),
                                    executor,
                                    object : ImageCapture.OnImageSavedCallback {
                                        override fun onError(exception: ImageCaptureException) {
                                            captureError = "Photo capture failed: ${exception.message ?: "camera error"}"
                                            if (!deleteTransferredCapture(file)) {
                                                captureError = "$captureError Could not remove incomplete photo."
                                            }
                                        }

                                        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                            onEnqueue(file, snapshot)
                                        }
                                    },
                                )
                            }
                        },
                        modifier = Modifier.align(Alignment.Center),
                    )

                    Spacer(
                        Modifier
                            .size(48.dp)
                            .align(Alignment.CenterEnd),
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Surface(
                    modifier = Modifier.size(72.dp),
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.08f),
                ) {
                    Icon(
                        Icons.Default.PhotoCamera,
                        contentDescription = null,
                        modifier = Modifier.padding(20.dp),
                        tint = Color.White,
                    )
                }
                Text(
                    "Camera access required",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                )
                Text(
                    "Allow camera access to take photos and record video.",
                    color = Color.White.copy(alpha = 0.62f),
                )
                Button(
                    onClick = {
                        permissionLauncher.launch(
                            arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                    ),
                ) {
                    Text("Allow access")
                }
            }
        }
    }
}

@Composable
private fun GlassIconButton(
    onClick: () -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .size(48.dp)
            .semantics { contentDescription = description },
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.38f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
internal fun TargetToggles(
    targets: List<TargetConfig>,
    enabled: Boolean,
    onTargetEnabled: (String, Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "${targets.count { it.enabled }} of ${targets.size} targets enabled",
            color = Color.White,
            fontSize = 12.sp,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            targets.forEach { target ->
                Surface(
                    modifier = Modifier
                        .toggleable(
                            value = target.enabled,
                            enabled = enabled,
                            role = Role.Switch,
                            onValueChange = { onTargetEnabled(target.id, it) },
                        )
                        .semantics {
                            contentDescription = "${target.name}, ${target.type.label()}"
                            stateDescription = if (target.enabled) "Enabled" else "Disabled"
                        },
                    shape = RoundedCornerShape(18.dp),
                    color = Color.Black.copy(alpha = 0.42f),
                    border = BorderStroke(
                        1.dp,
                        if (target.enabled) Color.White else Color.White.copy(alpha = 0.14f),
                    ),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${target.name} - ${target.type.label()}\n${if (target.enabled) "On" else "Off"}",
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                        Switch(checked = target.enabled, onCheckedChange = null, enabled = enabled)
                    }
                }
            }
        }
    }
}

@Composable
private fun UploadStatusPanel(captures: List<CaptureUpload>, onRetry: (String) -> Unit) {
    val visible = captures.filter { it.active || it.canRetry } +
        captures.lastOrNull { !it.active && !it.canRetry }.let { listOfNotNull(it) }
    if (visible.isEmpty()) return
    Surface(
        color = Color.Black.copy(alpha = 0.65f),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 180.dp)
                .verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            visible.forEach { capture ->
                Text(capture.file.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                capture.transfers.forEach { transfer ->
                    val detail = when (transfer.status) {
                        TransferStatus.QUEUED -> "Queued"
                        TransferStatus.UPLOADING -> transfer.progress?.let { "${it.bytesSent}/${it.totalBytes} bytes" } ?: "Uploading"
                        TransferStatus.SUCCEEDED -> "Complete: ${transfer.message}"
                        TransferStatus.FAILED -> "Failed: ${transfer.message}"
                    }
                    Text(
                        "${transfer.target.name}: $detail",
                        color = if (transfer.status == TransferStatus.FAILED) Color(0xFFFFC4C4) else Color.White,
                        fontSize = 12.sp,
                    )
                }
                capture.cleanupError?.let { Text(it, color = Color(0xFFFFC4C4), fontSize = 12.sp) }
                if (capture.canRetry) {
                    OutlinedButton(onClick = { onRetry(capture.id) }) {
                        Text(if (capture.cleanupError != null) "Retry cleanup" else "Retry failed targets")
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeSelector(
    videoMode: Boolean,
    enabled: Boolean,
    onPhoto: () -> Unit,
    onVideo: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color.Black.copy(alpha = 0.42f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
    ) {
        Row(Modifier.padding(4.dp)) {
            ModeOption("PHOTO", selected = !videoMode, enabled = enabled, onClick = onPhoto)
            ModeOption("VIDEO", selected = videoMode, enabled = enabled, onClick = onVideo)
        }
    }
}

@Composable
private fun ModeOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .background(
                if (selected) Color.White else Color.Transparent,
                RoundedCornerShape(18.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) Color.Black else Color.White.copy(alpha = 0.66f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
        )
    }
}

@Composable
private fun ShutterButton(
    videoMode: Boolean,
    recording: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(84.dp)
            .border(4.dp, Color.White.copy(alpha = if (enabled) 1f else 0.35f), CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics {
                contentDescription = if (recording) "Stop recording" else if (videoMode) "Start recording" else "Take photo"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(if (recording) 30.dp else 66.dp)
                .background(
                    color = (if (videoMode) Color(0xFFFF3B30) else Color.White).copy(alpha = if (enabled) 1f else 0.35f),
                    shape = if (recording) RoundedCornerShape(8.dp) else CircleShape,
                ),
        )
    }
}

@Composable
private fun SettingsScreen(
    settings: TargetSettings,
    showTransferStatus: Boolean,
    onShowTransferStatusChange: (Boolean) -> Unit,
    onSave: (TargetConfig, () -> Unit) -> Unit,
    onDelete: (String, () -> Unit) -> Unit,
    onReload: () -> Unit,
    onDone: () -> Unit,
) {
    var editing by remember { mutableStateOf<TargetConfig?>(null) }
    val editable = settings.ready && !settings.saving
    androidx.activity.compose.BackHandler {
        if (!settings.saving) {
            if (editing != null) editing = null else onDone()
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(
                onClick = { if (!settings.saving) { if (editing != null) editing = null else onDone() } },
                description = "Back to camera",
            ) {
                Icon(Icons.Default.ArrowBack, contentDescription = null, tint = Color.White)
            }
            OutlinedButton(
                onClick = { editing = TargetConfig(name = "") },
                enabled = editable && editing == null,
                shape = RoundedCornerShape(18.dp),
            ) {
                Text("Add target")
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Upload targets",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Configure destinations here. Enable any combination on the camera screen.",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f),
            )
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = showTransferStatus,
                    role = Role.Switch,
                    onValueChange = onShowTransferStatusChange,
                )
                .semantics {
                    contentDescription = "Show transfer status"
                    stateDescription = if (showTransferStatus) "Shown" else "Hidden"
                },
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Row(
                Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Show transfer status", fontWeight = FontWeight.SemiBold)
                    Text("Display upload progress, results, and retry actions on the camera screen.")
                }
                Switch(checked = showTransferStatus, onCheckedChange = null)
            }
        }
        settings.error?.let { Text(it, color = Color(0xFFFF8A8A)) }
        if (!settings.ready) {
            OutlinedButton(onClick = onReload, enabled = !settings.saving) {
                Text(if (settings.saving) "Loading targets..." else "Retry loading targets")
            }
        }
        val config = editing
        if (config != null) {
            TargetEditor(
                initial = config,
                enabled = editable,
                canDelete = settings.targets.size > 1 && settings.targets.any { it.id == config.id },
                onSave = { onSave(it) { editing = null } },
                onDelete = { onDelete(config.id) { editing = null } },
                onCancel = { editing = null },
            )
        } else {
            if (settings.ready && settings.targets.isEmpty()) {
                Text("No targets yet. Add a Webhook, WebDAV, or FTP destination to get started.")
            }
            settings.targets.forEach { target ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(target.name, fontWeight = FontWeight.SemiBold)
                            Text("${target.type.label()} - ${if (target.enabled) "Enabled" else "Disabled"}")
                            Text(target.url, fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { editing = target }, enabled = editable) { Text("Edit") }
                    }
                }
            }
        }
        Button(
            onClick = onDone,
            enabled = !settings.saving,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.White,
                contentColor = Color.Black,
            ),
        ) {
            Text("Back to camera", fontWeight = FontWeight.SemiBold)
        }
        Spacer(
            Modifier.height(
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
        )
    }
}

@Composable
internal fun TargetEditor(
    initial: TargetConfig,
    enabled: Boolean,
    canDelete: Boolean,
    onSave: (TargetConfig) -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    var error by remember(initial.id) { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Target details", style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DestinationType.entries.forEach { type ->
                OutlinedButton(
                    onClick = { draft = draft.copy(type = type) },
                    enabled = enabled,
                    modifier = Modifier.weight(1f).semantics {
                        stateDescription = if (draft.type == type) "Selected" else "Not selected"
                    },
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (draft.type == type) Color.White else Color.Transparent,
                        contentColor = if (draft.type == type) Color.Black else Color.White,
                    ),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                ) { Text(type.label(), fontSize = 12.sp) }
            }
        }
        if (draft.type == DestinationType.FTP) {
            Text("Standard FTP is unencrypted and can expose credentials and media. Prefer HTTPS WebDAV or a secure webhook.",
                color = Color(0xFFFFDF9E))
        }
        OutlinedTextField(draft.name, { draft = draft.copy(name = it) }, enabled = enabled,
            label = { Text("Target name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(draft.url, { draft = draft.copy(url = it) }, enabled = enabled,
            label = { Text(draft.type.urlLabel()) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(draft.username, { draft = draft.copy(username = it) }, enabled = enabled,
            label = { Text("Username (optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(draft.password, { draft = draft.copy(password = it) }, enabled = enabled,
            label = { Text("Password or token (optional)") }, visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        error?.let { Text(it, color = Color(0xFFFF8A8A)) }
        Button(onClick = {
            val cleaned = draft.copy(name = draft.name.trim(), url = draft.url.trim(), username = draft.username.trim())
            when (val result = DestinationValidator.validate(
                DestinationDraft(cleaned.name, cleaned.type, cleaned.url, cleaned.username, cleaned.password),
            )) {
                ValidationResult.Valid -> { error = null; onSave(cleaned) }
                is ValidationResult.Invalid -> error = result.message
            }
        }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Save target") }
        OutlinedButton(onClick = onCancel, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
        if (canDelete) {
            OutlinedButton(onClick = onDelete, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text("Delete target", color = Color(0xFFFF8A8A))
            }
        }
    }
}

@Composable
private fun ReviewScreen(file: File, onDelete: () -> Unit, onKeep: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("My server") }
    var url by remember { mutableStateOf("https://example.test/upload") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var uploadType by remember { mutableStateOf(DestinationType.WEBHOOK) }
    var status by remember { mutableStateOf<String?>(null) }
    var uploading by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Capture ready", style = MaterialTheme.typography.headlineSmall)
        Text(file.name)
        Text("Choose what to do with this new capture. Uploading is always explicit.")
        Text("Upload mode", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DestinationType.values().forEach { type ->
                if (type == uploadType) {
                    Button(onClick = { uploadType = type }) { Text(type.label()) }
                } else {
                    OutlinedButton(onClick = { uploadType = type }) { Text(type.label()) }
                }
            }
        }
        if (uploadType == DestinationType.FTP) {
            Text("Warning: standard FTP is unencrypted. Prefer HTTPS WebDAV or a secure webhook when possible.")
        }
        OutlinedTextField(name, { name = it }, label = { Text("Destination name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            url,
            { url = it },
            label = { Text(uploadType.urlLabel()) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(username, { username = it }, label = { Text("Username (optional)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, label = { Text("Password or token (optional)") }, modifier = Modifier.fillMaxWidth())
        status?.let { Text(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onKeep) { Text("Keep locally") }
            OutlinedButton(onClick = onDelete) { Text("Delete") }
        }
        Button(enabled = !uploading, onClick = {
            val draft = DestinationDraft(name, uploadType, url, username, password)
            when (val validation = DestinationValidator.validate(draft)) {
                is ValidationResult.Invalid -> status = validation.message
                ValidationResult.Valid -> {
                    uploading = true
                    status = "Uploading to $name…"
                    scope.launch {
                        val destination = Destination("review", name, uploadType, url, username, "review-secret")
                        CredentialStore(context).save("review-secret", password)
                        val result = UploadManager(context).upload(destination, password, file) { progress ->
                            status = "Uploaded ${progress.bytesSent}/${progress.totalBytes} bytes…"
                        }
                        status = when (result) {
                            is UploadResult.Success -> {
                                if (deleteTransferredCapture(file)) {
                                    "Upload complete. Server response: ${result.response ?: "(empty)"}"
                                } else {
                                    "Upload complete, but ${file.name} could not be deleted from app storage."
                                }
                            }
                            is UploadResult.Failure -> "Upload failed: ${result.message}"
                        }
                        uploading = false
                    }
                }

            }
        }) { Text(if (uploading) "Uploading…" else "Upload") }
        OutlinedButton(onClick = onKeep) { Text("Retry capture") }
    }
}

internal fun canUseShutter(recording: Boolean, settingsReady: Boolean, enabledTargetCount: Int): Boolean =
    recording || (settingsReady && enabledTargetCount > 0)

private fun DestinationType.label(): String = when (this) {
    DestinationType.FTP -> "FTP"
    DestinationType.WEBDAV -> "WebDAV"
    DestinationType.WEBHOOK -> "Webhook"
}

private fun DestinationType.urlLabel(): String = when (this) {
    DestinationType.FTP -> "FTP URL (ftp://...)"
    DestinationType.WEBDAV -> "WebDAV URL (https://...)"
    DestinationType.WEBHOOK -> "Webhook URL (https://...)"
}
