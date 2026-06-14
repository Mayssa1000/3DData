package com.example

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

data class MapLayer(
    val id: String,
    val name: String,
    val visible: Boolean,
    val colorHex: String,
    val heightMultiplier: Float,
    val count: Int,
    val type: String
)

sealed interface ImportState {
    object Idle : ImportState
    object Loading : ImportState
    data class Success(val message: String) : ImportState
    data class Error(val errorMessage: String) : ImportState
}

class MapViewModel : ViewModel() {

    private val _layers = MutableStateFlow<List<MapLayer>>(emptyList())
    val layers = _layers.asStateFlow()

    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState = _importState.asStateFlow()

    private val _cameraLon = MutableStateFlow(-74.006)
    val cameraLon = _cameraLon.asStateFlow()

    private val _cameraLat = MutableStateFlow(40.7128)
    val cameraLat = _cameraLat.asStateFlow()

    private val _cameraZoom = MutableStateFlow(11f)
    val cameraZoom = _cameraZoom.asStateFlow()

    private val _selectedTab = MutableStateFlow(0) // 0: Layers, 1: Importer, 2: Chrono, 3: Camera, 4: Help
    val selectedTab = _selectedTab.asStateFlow()

    private val _timelineProgress = MutableStateFlow(50f)
    val timelineProgress = _timelineProgress.asStateFlow()

    private val _isAnimating = MutableStateFlow(false)
    val isAnimating = _isAnimating.asStateFlow()

    private val _timelineLabel = MutableStateFlow("Heure de la journée (Simulé)")
    val timelineLabel = _timelineLabel.asStateFlow()

    private val _timelineValueString = MutableStateFlow("12:00")
    val timelineValueString = _timelineValueString.asStateFlow()

    private val _githubUrl = MutableStateFlow("https://raw.githubusercontent.com/visgl/deck.gl-data/master/examples/arc/arcs.json")
    val githubUrl = _githubUrl.asStateFlow()

    private val _driveUrl = MutableStateFlow("")
    val driveUrl = _driveUrl.asStateFlow()

    private val _is3DEnabled = MutableStateFlow(true)
    val is3DEnabled = _is3DEnabled.asStateFlow()

    private val _mapTheme = MutableStateFlow("dark") // dark, voyager, positron
    val mapTheme = _mapTheme.asStateFlow()

    private val _showWebControlPanel = MutableStateFlow(false)
    val showWebControlPanel = _showWebControlPanel.asStateFlow()

    // Trigger commands to Javascript WebView
    val jsCommandQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()

    init {
        // Pre-populate initial configurations so they render while waiting for WebView connection
        _layers.value = listOf(
            MapLayer("demo_arcs", "NYC Taxi 3D Arcs", false, "#3b82f6", 1.0f, 400, "arc"),
            MapLayer("demo_hexagons", "NYC Taxi 3D Hexagons", false, "#f97316", 1.0f, 800, "hex"),
            MapLayer("demo_earthquakes", "World Earthquakes", false, "#ef4444", 1.0f, 1500, "hex"),
            MapLayer("imported", "Imported Dataset", true, "#a855f7", 2.5f, 0, "auto")
        )
    }

    fun setSelectedTab(index: Int) {
        _selectedTab.value = index
    }

    fun setGithubUrl(url: String) {
        _githubUrl.value = url
    }

    fun setDriveUrl(url: String) {
        _driveUrl.value = url
    }

    fun updateCamera(lon: Double, lat: Double, zoom: Float) {
        _cameraLon.value = lon
        _cameraLat.value = lat
        _cameraZoom.value = zoom
    }

    fun setImportState(state: ImportState) {
        _importState.value = state
    }

    // Parses JSON details sent from WebView to synchronise real layer variables
    fun syncLayersFromWeb(jsonString: String) {
        try {
            val array = JSONArray(jsonString)
            val updatedList = mutableListOf<MapLayer>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                updatedList.add(
                    MapLayer(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        visible = obj.getBoolean("visible"),
                        colorHex = obj.getString("colorHex"),
                        heightMultiplier = obj.getDouble("heightMultiplier").toFloat(),
                        count = obj.getInt("count"),
                        type = obj.getString("type")
                    )
                )
            }
            if (updatedList.isNotEmpty()) {
                _layers.value = updatedList
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // Toggles layer visibility using Android JS bridge interface
    fun toggleLayer(layerId: String, visible: Boolean) {
        // Send command to WebView
        runJs("toggleMapLayer('$layerId', $visible)")
        
        // Optimistic update in state
        _layers.value = _layers.value.map {
            if (it.id == layerId) it.copy(visible = visible) else it
        }
    }

    // Updates layer multiplier parameter dynamically
    fun setLayerHeight(layerId: String, scale: Float) {
        runJs("setLayerHeightScale('$layerId', $scale)")
        _layers.value = _layers.value.map {
            if (it.id == layerId) it.copy(heightMultiplier = scale) else it
        }
    }

    // Updates a layer's primary hex color
    fun setLayerColor(layerId: String, hexColor: String) {
        runJs("setLayerColorHex('$layerId', '$hexColor')")
        _layers.value = _layers.value.map {
            if (it.id == layerId) it.copy(colorHex = hexColor) else it
        }
    }

    // Modifies 3D view angles preset (pitch and bearing)
    fun setPerspective(is3D: Boolean) {
        _is3DEnabled.value = is3D
        if (is3D) {
            runJs("adjustCameraAngles(45, 15)")
        } else {
            runJs("adjustCameraAngles(0, 0)")
        }
    }

    // Modifies underlying map styling theme (dark, voyager, positron)
    fun setMapStyle(style: String) {
        _mapTheme.value = style
        runJs("setBaseMapStyle('$style')")
    }

    fun setShowWebControlPanel(show: Boolean) {
        _showWebControlPanel.value = show
        runJs("forceShowWebPanel($show)")
    }

    // Triggers Javascript loading from remote urls (Github or GDrive)
    fun loadFromUrl(url: String, forcedType: String = "auto") {
        if (url.trim().isEmpty()) {
            _importState.value = ImportState.Error("URL cannot be blank.")
            return
        }
        _importState.value = ImportState.Loading
        runJs("importDataFromUrl('${url.trim()}', '$forcedType')")
    }

    // Triggers local text file injection to WebView map
    fun injectLocalRaw(base64Content: String, filename: String, forcedType: String = "auto") {
        _importState.value = ImportState.Loading
        runJs("injectLocalFile('$base64Content', '$filename', '$forcedType')")
    }

    // Synergizes timeline elements from the browser frame
    fun syncTimelineFromWeb(progress: Float, label: String, valueStr: String) {
        _timelineProgress.value = progress
        _timelineLabel.value = label
        _timelineValueString.value = valueStr
    }

    // Communicates progress settings to Webview JS
    fun setTimelineProgress(progress: Float) {
        _timelineProgress.value = progress
        runJs("setMapTimelineProgress($progress)")
    }

    // Direct temporal playback selector
    fun toggleAnimation() {
        val nextState = !_isAnimating.value
        _isAnimating.value = nextState
        runJs("toggleMapAnimation($nextState)")
    }

    fun setAnimatingState(animState: Boolean) {
        _isAnimating.value = animState
    }

    // Trigger high visual export commands
    fun requestScreenshot() {
        runJs("triggerScreenshot()")
    }

    fun startRecording() {
        runJs("startVideoRecording()")
    }

    fun stopRecording() {
        runJs("stopVideoRecording()")
    }

    // Helper to queue Javascript strings securely
    fun runJs(jsString: String) {
        jsCommandQueue.add(jsString)
    }
}
