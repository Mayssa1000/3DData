package com.example

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ui.theme.MyApplicationTheme
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val viewModel: MapViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = Color(0xFF070709)
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        // 1. Core WebGL Map Viewer Base Layer
                        WebViewMapContainer(viewModel)

                        // 2. Layered Glassmorphic Overlay UI
                        InteractiveGlassOverlay(
                            viewModel = viewModel,
                            onPickLocalFile = { fileType ->
                                // Custom File Picking handled below via SAF Launcher
                            }
                        )
                    }
                }
            }
        }
    }
}

// Helper function to save exported PNG/PDF/WebM to local public Downloads securely
fun saveBytesToDownloads(context: android.content.Context, bytes: ByteArray, displayName: String, mimeType: String): Uri? {
    val resolver = context.contentResolver
    val contentValues = android.content.ContentValues().apply {
        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
        }
    }
    
    val uri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
        resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
    } else {
        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        if (!downloadsDir.exists()) downloadsDir.mkdirs()
        val file = java.io.File(downloadsDir, displayName)
        try {
            java.io.FileOutputStream(file).use { it.write(bytes) }
            Uri.fromFile(file)
        } catch (e: java.lang.Exception) {
            e.printStackTrace()
            null
        }
    }
    
    uri?.let {
        try {
            resolver.openOutputStream(it)?.use { os ->
                os.write(bytes)
            }
        } catch (e: java.lang.Exception) {
            e.printStackTrace()
        }
    }
    return uri
}

// Simple and stable bridge class to communicate with deck.gl.js
class MapBridge(
    private val viewModel: MapViewModel,
    private val ctx: android.content.Context,
    private val runOnUi: (Runnable) -> Unit
) {
    @JavascriptInterface
    fun postStatus(status: String, details: String) {
        runOnUi(Runnable {
            viewModel.setImportState(
                when (status) {
                    "IMPORTING" -> ImportState.Loading
                    "SUCCESS" -> ImportState.Success(details)
                    "ERROR" -> ImportState.Error(details)
                    else -> ImportState.Idle
                }
            )
        })
    }

    @JavascriptInterface
    fun updateLayerDetails(layersJson: String) {
        runOnUi(Runnable {
            viewModel.syncLayersFromWeb(layersJson)
        })
    }

    @JavascriptInterface
    fun onCameraChanged(lon: Double, lat: Double, zoom: Float) {
        runOnUi(Runnable {
            viewModel.updateCamera(lon, lat, zoom)
        })
    }

    @JavascriptInterface
    fun onTimelineChanged(progress: Float, label: String, valueStr: String) {
        runOnUi(Runnable {
            viewModel.syncTimelineFromWeb(progress, label, valueStr)
        })
    }

    @JavascriptInterface
    fun onScreenshotCaptured(base64Png: String) {
        runOnUi(Runnable {
            try {
                val cleanBase64 = if (base64Png.startsWith("data:image")) {
                    base64Png.substringAfter("base64,")
                } else {
                    base64Png
                }
                val bytes = android.util.Base64.decode(cleanBase64, android.util.Base64.DEFAULT)
                
                // 1. Save PNG image to downloads
                val currentSec = System.currentTimeMillis() / 1000
                val imgName = "deckgl_snapshot_$currentSec.png"
                val imgUri = saveBytesToDownloads(ctx, bytes, imgName, "image/png")

                // 2. Generate a professional Apple-inspired Dark PDF alongside it
                val pdfName = "deckgl_report_$currentSec.pdf"
                val pdfBytes = generateHighEndPdfReport(bytes)
                val pdfUri = saveBytesToDownloads(ctx, pdfBytes, pdfName, "application/pdf")

                if (imgUri != null && pdfUri != null) {
                    viewModel.setImportState(ImportState.Success("Image & PDF exportés avec succès !\n• $imgName (PNG)\n• $pdfName (PDF)"))
                } else {
                    viewModel.setImportState(ImportState.Success("Image exportée :\n• $imgName"))
                }
            } catch (e: java.lang.Exception) {
                viewModel.setImportState(ImportState.Error("Échec export image/pdf : ${e.message}"))
            }
        })
    }

    @JavascriptInterface
    fun onVideoCaptured(base64Webm: String) {
        runOnUi(Runnable {
            try {
                val bytes = android.util.Base64.decode(base64Webm, android.util.Base64.DEFAULT)
                val currentSec = System.currentTimeMillis() / 1000
                val videoName = "deckgl_animation_$currentSec.webm"
                val videoUri = saveBytesToDownloads(ctx, bytes, videoName, "video/webm")
                if (videoUri != null) {
                    viewModel.setImportState(ImportState.Success("Vidéo d'animation enregistrée :\n• $videoName (WebM)"))
                } else {
                    viewModel.setImportState(ImportState.Error("Une erreur s'est produite lors du packaging vidéo."))
                }
            } catch (e: java.lang.Exception) {
                viewModel.setImportState(ImportState.Error("Échec de l'encodage vidéo : ${e.message}"))
            }
        })
    }

    private fun generateHighEndPdfReport(pngBytes: ByteArray): ByteArray {
        val pdfDocument = android.graphics.pdf.PdfDocument()
        val pageInfo = android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, 1).create() // A4 Size
        val page = pdfDocument.startPage(pageInfo)
        val canvas = page.canvas
        val paint = android.graphics.Paint()

        // Slate Dark Background
        paint.color = android.graphics.Color.parseColor("#0C0C0E")
        canvas.drawRect(0f, 0f, 595f, 842f, paint)

        // Title Box Header
        paint.color = android.graphics.Color.parseColor("#121216")
        canvas.drawRect(20f, 20f, 575f, 100f, paint)

        // Glowing Apple Blue highlight border
        paint.color = android.graphics.Color.parseColor("#007AFF")
        paint.strokeWidth = 2f
        paint.style = android.graphics.Paint.Style.STROKE
        canvas.drawRect(20f, 20f, 575f, 100f, paint)
        paint.style = android.graphics.Paint.Style.FILL

        // Header Title in White Sans-serif
        paint.color = android.graphics.Color.WHITE
        paint.textSize = 15f
        paint.isAntiAlias = true
        paint.typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        canvas.drawText("RAPPORT D'ANALYSE GÉOSPATIALE 3D", 40f, 55f, paint)

        // Tagline
        paint.color = android.graphics.Color.parseColor("#8E8E93")
        paint.textSize = 10f
        paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        canvas.drawText("Visualisation de haute performance deck.gl • Rendu WebGL fluidifié", 40f, 80f, paint)

        // Draw Map Frame Image
        try {
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
            if (bitmap != null) {
                val srcRect = android.graphics.Rect(0, 0, bitmap.width, bitmap.height)
                val destRect = android.graphics.RectF(30f, 130f, 565f, 530f)
                canvas.drawBitmap(bitmap, srcRect, destRect, paint)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // Add telemetry variables
        paint.color = android.graphics.Color.WHITE
        paint.textSize = 12f
        paint.typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        canvas.drawText("MÉTADONNÉES TECHNIQUES ET PERSPECTIVES :", 30f, 570f, paint)

        // Draw line separator for visual beauty
        paint.color = android.graphics.Color.parseColor("#2C2C2E")
        paint.strokeWidth = 1f
        canvas.drawLine(30f, 580f, 565f, 580f, paint)

        // Parameters layout columns
        paint.color = android.graphics.Color.parseColor("#8E8E93")
        paint.textSize = 11f
        paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        
        val lonStr = "Longitude: " + "%.5f".format(viewModel.cameraLon.value)
        val latStr = "Latitude: " + "%.5f".format(viewModel.cameraLat.value)
        val zoomStr = "Zoom caméra: " + "%.1f".format(viewModel.cameraZoom.value)
        
        canvas.drawText("• Positionnement spatial :", 30f, 605f, paint)
        paint.color = android.graphics.Color.WHITE
        canvas.drawText("  $latStr  |  $lonStr", 30f, 622f, paint)

        paint.color = android.graphics.Color.parseColor("#8E8E93")
        canvas.drawText("• Niveau de grossissement :", 30f, 650f, paint)
        paint.color = android.graphics.Color.WHITE
        canvas.drawText("  $zoomStr", 30f, 667f, paint)

        paint.color = android.graphics.Color.parseColor("#8E8E93")
        canvas.drawText("• Projection perspective :", 30f, 695f, paint)
        paint.color = android.graphics.Color.WHITE
        val modeStr = if (viewModel.is3DEnabled.value) "3D relief incliné (45°)" else "2D orthogonale à plat (0°)"
        canvas.drawText("  $modeStr", 30f, 712f, paint)

        paint.color = android.graphics.Color.parseColor("#8E8E93")
        canvas.drawText("• Séquence temporelle active :", 30f, 740f, paint)
        paint.color = android.graphics.Color.WHITE
        canvas.drawText("  " + viewModel.timelineLabel.value + " • Filtre : " + viewModel.timelineValueString.value, 30f, 757f, paint)

        // Footer Branding in blue accent block
        paint.color = android.graphics.Color.parseColor("#007AFF")
        canvas.drawRect(20f, 792f, 575f, 796f, paint)

        pdfDocument.finishPage(page)
        val outStream = java.io.ByteArrayOutputStream()
        pdfDocument.writeTo(outStream)
        pdfDocument.close()
        return outStream.toByteArray()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewMapContainer(viewModel: MapViewModel) {
    var webViewInstance by remember { mutableStateOf<WebView?>(null) }

    // Periodically execute queued JavaScript strings directly onto deck.gl
    LaunchedEffect(webViewInstance) {
        while (true) {
            val nextCmd = viewModel.jsCommandQueue.poll()
            if (nextCmd != null && webViewInstance != null) {
                webViewInstance?.evaluateJavascript(nextCmd, null)
            }
            kotlinx.coroutines.delay(100)
        }
    }

    AndroidView(
        factory = { context ->
            WebView(context).apply {
                layoutParams = android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT
                )
                
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = true
                    allowFileAccessFromFileURLs = true
                    allowUniversalAccessFromFileURLs = true
                }

                // Attach JS interface bridge
                addJavascriptInterface(MapBridge(viewModel, context) { runnable ->
                    post(runnable)
                }, "AndroidBridge")

                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        // Trigger baseline theme set
                        evaluateJavascript("setBaseMapStyle('${viewModel.mapTheme.value}')", null)
                        evaluateJavascript("toggleMapLayer('imported', true)", null)
                        if (viewModel.showWebControlPanel.value) {
                            evaluateJavascript("forceShowWebPanel(true)", null)
                        }
                    }
                }

                webChromeClient = WebChromeClient()
                
                // Load local assets HTML file containing complete deck.gl integration
                loadUrl("file:///android_asset/deckgl_map.html")
                webViewInstance = this
            }
        },
        modifier = Modifier.fillMaxSize(),
        update = { webView ->
            webViewInstance = webView
        }
    )
}

@Composable
fun InteractiveGlassOverlay(
    viewModel: MapViewModel,
    onPickLocalFile: (String) -> Unit
) {
    val context = LocalContext.current
    val layers by viewModel.layers.collectAsState()
    val importState by viewModel.importState.collectAsState()
    val cameraLon by viewModel.cameraLon.collectAsState()
    val cameraLat by viewModel.cameraLat.collectAsState()
    val cameraZoom by viewModel.cameraZoom.collectAsState()
    val selectedTab by viewModel.selectedTab.collectAsState()
    val is3DEnabled by viewModel.is3DEnabled.collectAsState()
    val mapTheme by viewModel.mapTheme.collectAsState()
    val showWebControlPanel by viewModel.showWebControlPanel.collectAsState()

    val githubUrl by viewModel.githubUrl.collectAsState()
    val driveUrl by viewModel.driveUrl.collectAsState()

    var customImportType by remember { mutableStateOf("auto") } // auto, geojson, csv, shp

    // SAF Document Picker Setup inside Compose to safely load shapefiles, CSVs, GeoJSON files
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val cr = context.contentResolver
                val inputStream: InputStream? = cr.openInputStream(uri)
                val bytes = inputStream?.readBytes()
                inputStream?.close()

                if (bytes != null) {
                    val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    // Obtain clean file name
                    val filename = uri.path?.substringAfterLast('/') ?: "imported_dataset"
                    viewModel.injectLocalRaw(encoded, filename, customImportType)
                }
            } catch (e: Exception) {
                viewModel.setImportState(ImportState.Error("Failed to read local file: ${e.message}"))
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        // High-end translucent top bar displaying UTC time, status, coord locator
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("map_header")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF34C759)) // Active visual badge
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "GEOSPATIAL • 3D DECK.GL",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    // Pre-formatted nice UTC display
                    val currentTimeString = remember {
                        try {
                            val formatter = DateTimeFormatter.ofPattern("HH:mm:ss")
                                .withZone(ZoneId.of("UTC"))
                            formatter.format(Instant.parse("2026-06-13T14:50:23Z")) + " UTC"
                        } catch (e: Exception) {
                            "14:50:23 UTC"
                        }
                    }

                    Text(
                        text = currentTimeString,
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Sub-status pill representing data loading variables
            AnimatedVisibility(
                visible = importState !is ImportState.Idle,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                GlassCard(
                    modifier = Modifier
                        .wrapContentWidth()
                        .shadow(8.dp, RoundedCornerShape(20.dp)),
                    borderColor = Color(0x30FFFFFF)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        when (val state = importState) {
                            is ImportState.Loading -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF007AFF)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Traitement et rendu 3D en cours...", color = Color.White, fontSize = 11.sp)
                            }
                            is ImportState.Success -> {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF34C759), modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(state.message, color = Color(0xFF34C759), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.width(10.dp))
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    tint = Color.White.copy(alpha = 0.6f),
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { viewModel.setImportState(ImportState.Idle) }
                                )
                            }
                            is ImportState.Error -> {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFF3B30), modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(state.errorMessage, color = Color(0xFFFF3B30), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Spacer(modifier = Modifier.width(10.dp))
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    tint = Color.White.copy(alpha = 0.6f),
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { viewModel.setImportState(ImportState.Idle) }
                                )
                            }
                            else -> {}
                        }
                    }
                }
            }
        }

        // 3. Central Glassmorphic Drawer Sitting Nicely on the Bottom
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
        ) {
            // Elegant Apple-Style Tabs for Controlling WebGL Maps
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                shape = RoundedCornerShape(24.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    TabPill(title = "Couches", icon = Icons.Default.Menu, isActive = selectedTab == 0) {
                        viewModel.setSelectedTab(0)
                    }
                    TabPill(title = "Importer", icon = Icons.Default.AddCircle, isActive = selectedTab == 1) {
                        viewModel.setSelectedTab(1)
                    }
                    TabPill(title = "S-Temporel", icon = Icons.Default.PlayArrow, isActive = selectedTab == 2) {
                        viewModel.setSelectedTab(2)
                    }
                    TabPill(title = "Caméra", icon = Icons.Default.LocationOn, isActive = selectedTab == 3) {
                        viewModel.setSelectedTab(3)
                    }
                    TabPill(title = "Aide", icon = Icons.Default.Info, isActive = selectedTab == 4) {
                        viewModel.setSelectedTab(4)
                    }
                }
            }

            // High-Performance Translucent Control Panel
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 290.dp)
                    .animateContentSize(animationSpec = spring()),
                shape = RoundedCornerShape(24.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    when (selectedTab) {
                        0 -> LayersTabContent(layers, viewModel)
                        1 -> ImportersTabContent(
                            githubUrl,
                            driveUrl,
                            customImportType,
                            onGithubUrlChange = { viewModel.setGithubUrl(it) },
                            onDriveUrlChange = { viewModel.setDriveUrl(it) },
                            onTypeChange = { customImportType = it },
                            onLoadGithub = { viewModel.loadFromUrl(githubUrl, customImportType) },
                            onLoadDrive = { viewModel.loadFromUrl(driveUrl, customImportType) },
                            onTriggerLocalUpload = { filePickerLauncher.launch("*/*") }
                        )
                        2 -> SpatiotemporalExportTabContent(viewModel)
                        3 -> CameraSettingsTabContent(
                            cameraLon, cameraLat, cameraZoom,
                            is3DEnabled, mapTheme,
                            onToggle3D = { viewModel.setPerspective(it) },
                            onThemeChange = { viewModel.setMapStyle(it) },
                            showWebControlPanel = showWebControlPanel,
                            onToggleWebControlPanel = { viewModel.setShowWebControlPanel(it) }
                        )
                        4 -> QuickHelpTabContent()
                    }
                }
            }
        }
    }
}

@Composable
fun TabPill(
    title: String,
    icon: ImageVector,
    isActive: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (isActive) Color(0xFF007AFF) else Color.Transparent
    val textColor = if (isActive) Color.White else Color.White.copy(alpha = 0.6f)
    val scaleModifier = if (isActive) Modifier.shadow(4.dp, RoundedCornerShape(20.dp)) else Modifier

    Box(
        modifier = Modifier
            .then(scaleModifier)
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(containerColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = title,
                color = textColor,
                fontSize = 11.sp,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
            )
        }
    }
}

@Composable
fun LayersTabContent(layers: List<MapLayer>, viewModel: MapViewModel) {
    if (layers.isEmpty()) {
        Box(modifier = Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color(0xFF007AFF))
        }
        return
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "GESTIONNAIRE DES COUCHES 3D",
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
            Text(
                text = "${layers.filter { it.visible }.size} actives",
                color = Color(0xFF007AFF),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        
        Spacer(modifier = Modifier.height(8.dp))
        
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(layers) { layer ->
                var showSettings by remember { mutableStateOf(false) }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x1AFFFFFF), RoundedCornerShape(14.dp))
                        .border(1.dp, Color(0x0FFFFFFF), RoundedCornerShape(14.dp))
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            // Row of editable colors to dynamically color the mapping elements
                            val colorBubble = Color(android.graphics.Color.parseColor(layer.colorHex))
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(colorBubble)
                                    .clickable {
                                        // Simple cycle colors
                                        val colorsArr = listOf("#007AFF", "#F97316", "#EF4444", "#A855F7", "#34C759", "#FFD60A")
                                        val currentIndex = colorsArr.indexOf(layer.colorHex)
                                        val nextColor = colorsArr[(currentIndex + 1) % colorsArr.size]
                                        viewModel.setLayerColor(layer.id, nextColor)
                                    }
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = layer.name,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${layer.count} entités • Type: ${layer.type.uppercase()}",
                                    color = Color.White.copy(alpha = 0.5f),
                                    fontSize = 10.sp
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { showSettings = !showSettings },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = if (showSettings) Icons.Default.KeyboardArrowUp else Icons.Default.Settings,
                                    contentDescription = "Params",
                                    tint = Color.White.copy(alpha = 0.7f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Switch(
                                checked = layer.visible,
                                onCheckedChange = { viewModel.toggleLayer(layer.id, it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = Color(0xFF30D158),
                                    uncheckedThumbColor = Color.Gray,
                                    uncheckedTrackColor = Color(0x40FFFFFF)
                                ),
                                modifier = Modifier.scale(0.85f)
                            )
                        }
                    }

                    // Height modifier / slider settings drop down
                    AnimatedVisibility(visible = showSettings) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp)
                        ) {
                            Divider(color = Color(0x12FFFFFF), thickness = 1.dp)
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Élévation 3D:", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
                                Text("${"%.1f".format(layer.heightMultiplier)}x", color = Color(0xFF007AFF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            Slider(
                                value = layer.heightMultiplier,
                                onValueChange = { viewModel.setLayerHeight(layer.id, it) },
                                valueRange = 0.1f..6.0f,
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color(0xFF007AFF),
                                    inactiveTrackColor = Color(0x20FFFFFF)
                                ),
                                modifier = Modifier.height(26.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImportersTabContent(
    githubUrl: String,
    driveUrl: String,
    selectedType: String,
    onGithubUrlChange: (String) -> Unit,
    onDriveUrlChange: (String) -> Unit,
    onTypeChange: (String) -> Unit,
    onLoadGithub: () -> Unit,
    onLoadDrive: () -> Unit,
    onTriggerLocalUpload: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "CHARGER DES DONNÉES GÉOSPATIALES",
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
        }

        // Horizontal selections for document type configurations
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0x0FFFFFFF), RoundedCornerShape(10.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                listOf(
                    "auto" to "🪄 Auto",
                    "geojson" to "🗺️ GeoJSON",
                    "csv" to "📊 CSV",
                    "shp" to "🗃️ SHP (Zip)"
                ).forEach { (value, label) ->
                    val isSel = selectedType == value
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSel) Color(0xFF3A3A3C) else Color.Transparent)
                            .clickable { onTypeChange(value) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (isSel) Color.White else Color.White.copy(alpha = 0.6f),
                            fontSize = 10.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        // Standard Raw GitHub loader
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Lien brut GitHub (Raw):", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = githubUrl,
                        onValueChange = onGithubUrlChange,
                        placeholder = { Text("https://raw.githubusercontent.com/...", color = Color.Gray, fontSize = 11.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF007AFF),
                            unfocusedBorderColor = Color(0x30FFFFFF),
                            focusedContainerColor = Color(0x0FFFFFFF),
                            unfocusedContainerColor = Color(0x08FFFFFF)
                        ),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onLoadGithub,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF007AFF)),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(44.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Load", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // GDrive loader
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Lien de partage Google Drive:", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = driveUrl,
                        onValueChange = onDriveUrlChange,
                        placeholder = { Text("https://drive.google.com/file/d/.../view", color = Color.Gray, fontSize = 11.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                        textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF007AFF),
                            unfocusedBorderColor = Color(0x30FFFFFF),
                            focusedContainerColor = Color(0x0FFFFFFF),
                            unfocusedContainerColor = Color(0x08FFFFFF)
                        ),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onLoadDrive,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF007AFF)),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(44.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Load", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // Massive Desktop Local Upload Button
        item {
            Button(
                onClick = onTriggerLocalUpload,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent
                ),
                contentPadding = PaddingValues(0.dp),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .border(
                        1.dp,
                        Brush.linearGradient(listOf(Color(0xFF007AFF), Color(0xFF5856D6))),
                        RoundedCornerShape(14.dp)
                    )
                    .background(Color(0x15007AFF))
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, tint = Color(0xFF30B0FF), modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "📂 Importer un fichier locale sur l'appareil",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                }
            }
        }
    }
}

@Composable
fun CameraSettingsTabContent(
    cameraLon: Double,
    cameraLat: Double,
    cameraZoom: Float,
    is3DEnabled: Boolean,
    mapTheme: String,
    onToggle3D: (Boolean) -> Unit,
    onThemeChange: (String) -> Unit,
    showWebControlPanel: Boolean,
    onToggleWebControlPanel: (Boolean) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "PROJECTION, CAMÉRA ET FOND DE PLAN",
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
        
        Spacer(modifier = Modifier.height(10.dp))

        // Coordinates telemetry pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x0DFFFFFF), RoundedCornerShape(12.dp))
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Coordonnées de la caméra", color = Color.White.copy(alpha = 0.5f), fontSize = 10.sp)
                Text(
                    text = "${"%.5f".format(cameraLat)}° N, ${"%.5f".format(cameraLon)}° E",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                modifier = Modifier
                    .background(Color(0x1A007AFF), RoundedCornerShape(10.dp))
                    .border(1.dp, Color(0x30007AFF), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = "Zoom: ${"%.1f".format(cameraZoom)}",
                    color = Color(0xFF30B0FF),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Camera mode toggles options (2D vs 3D)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Rendu relief 3D", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("Incline la carte à 45° et extrude l'élévation", color = Color.White.copy(alpha = 0.5f), fontSize = 10.sp)
            }
            Switch(
                checked = is3DEnabled,
                onCheckedChange = onToggle3D,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Color(0xFF007AFF)
                )
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Themes options selection row
        Column(modifier = Modifier.fillMaxWidth()) {
            Text("Style du fond de plan", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "dark" to "🌌 Dark Matter",
                    "voyager" to "🛤️ Voyager",
                    "positron" to "📃 Positron"
                ).forEach { (style, name) ->
                    val select = mapTheme == style
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (select) Color(0xFF007AFF) else Color(0x0FFFFFFF))
                            .border(1.dp, if (select) Color.Transparent else Color(0x12FFFFFF), RoundedCornerShape(10.dp))
                            .clickable { onThemeChange(style) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = name,
                            color = if (select) Color.White else Color.White.copy(alpha = 0.7f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Toggle WebApp Floating control panel
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    text = "Interface Web overlay (Glassmorphic)",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Affiche l'interface web glassmorphic en incrustation par-dessus la carte",
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 10.sp
                )
            }
            Switch(
                checked = showWebControlPanel,
                onCheckedChange = onToggleWebControlPanel,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Color(0xFF30D158)
                )
            )
        }
    }
}

@Composable
fun QuickHelpTabContent() {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "RECOMMANDATIONS COMPATIBILITÉ DONNÉES",
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                HelpItemRow("🗺️ GeoJSON", "Prend en charge les fichiers standards FeatureCollection, polygones ou multi-polygones avec une propriété \"height\" ou \"population\" pour l'extrusion de hauteur 3D automatique.")
            }
            item {
                HelpItemRow("📊 Données CSV", "Recherche automatiquement des colonnes de coordonnées latitude/longitude (noms requis: \"lat\", \"lon\", \"latitude\", \"longitude\") et les agrège de manière fluide sous forme de colonnes de points ou d'hexagones.")
            }
            item {
                HelpItemRow("🗃️ Shapefiles (.zip)", "Sélectionnez directement un fichier ZIP contenant vos fichiers .shp, .shx, .dbf. L'application le décompresse et le convertit entièrement côté client en GeoJSON de manière transparente.")
            }
        }
    }
}

@Composable
fun HelpItemRow(header: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x0AFFFFFF), RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        Text(text = header, color = Color(0xFF30B0FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(3.dp))
        Text(text = body, color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp, lineHeight = 14.sp)
    }
}

// Custom Premium Apple-inspired Glass Card Container with fine glowing borders
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    borderColor: Color = Color(0x1AFFFFFF),
    shape: RoundedCornerShape = RoundedCornerShape(20.dp),
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0xE0131317)) // Slate Dark Translucent
            .border(
                width = 1.dp,
                color = borderColor,
                shape = shape
            )
            .shadow(
                elevation = 2.dp,
                shape = shape
            )
    ) {
        content()
    }
}

@Composable
fun SpatiotemporalExportTabContent(viewModel: MapViewModel) {
    val timelineProgress by viewModel.timelineProgress.collectAsState()
    val isAnimating by viewModel.isAnimating.collectAsState()
    val timelineLabel by viewModel.timelineLabel.collectAsState()
    val timelineValueString by viewModel.timelineValueString.collectAsState()
    
    var isRecordingVideo by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Timeline Title & Status Block
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = timelineLabel,
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = timelineValueString,
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            
            // Media Playback rounded action
            IconButton(
                onClick = { viewModel.toggleAnimation() },
                modifier = Modifier
                    .size(46.dp)
                    .background(
                        if (isAnimating) Color(0xFFFF453A) else Color(0xFF30D158),
                        CircleShape
                    )
            ) {
                Icon(
                    imageVector = if (isAnimating) Icons.Default.Close else Icons.Default.PlayArrow,
                    contentDescription = if (isAnimating) "Pause" else "Play",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        // Luxurious high density duration slider
        Slider(
            value = timelineProgress,
            onValueChange = { viewModel.setTimelineProgress(it) },
            valueRange = 0f..100f,
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF007AFF),
                activeTrackColor = Color(0xFF007AFF),
                inactiveTrackColor = Color.White.copy(alpha = 0.15f)
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Divider(color = Color.White.copy(alpha = 0.12f), thickness = 1.dp)

        // Action controls for image capturing
        Text(
            text = "OPTIONS D'EXPORTATION",
            color = Color.White.copy(alpha = 0.4f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(vertical = 2.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Button 1: Image & PDF Export
            Button(
                onClick = { viewModel.requestScreenshot() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF007AFF)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Image + PDF", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Button 2: Video Recording (WebM code)
            Button(
                onClick = {
                    if (isRecordingVideo) {
                        viewModel.stopRecording()
                        isRecordingVideo = false
                    } else {
                        viewModel.startRecording()
                        isRecordingVideo = true
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRecordingVideo) Color(0xFFFF453A) else Color.White.copy(alpha = 0.12f)
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .border(
                        width = 1.dp,
                        color = if (isRecordingVideo) Color(0xFFFF453A) else Color.White.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(12.dp)
                    )
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (isRecordingVideo) "🔴 Stop Rec" else "Vidéo WebM",
                        fontSize = 12.sp,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

// Custom float implementation modifier extensions
