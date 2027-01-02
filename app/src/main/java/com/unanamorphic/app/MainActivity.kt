package com.unanamorphic.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Typeface
import android.media.ExifInterface
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.unanamorphic.app.export.CodecPreference
import com.unanamorphic.app.export.ExportQuality
import com.unanamorphic.app.export.ImageExporter
import com.unanamorphic.app.export.ImageFormat
import com.unanamorphic.app.export.VideoExporter
import com.unanamorphic.app.model.LensParams
import com.unanamorphic.app.model.LensPreset
import com.unanamorphic.app.model.ParamSpec
import com.unanamorphic.app.model.ParamSpecs
import com.unanamorphic.app.model.Presets
import com.unanamorphic.app.native.NativeBridge
import com.unanamorphic.app.render.PreviewController
import com.unanamorphic.app.ui.CropOverlayView
import com.unanamorphic.app.ui.GuidesView
import com.unanamorphic.app.ui.LensMarkView
import com.unanamorphic.app.ui.PanelMotion
import com.unanamorphic.app.ui.SpringValue
import com.unanamorphic.app.ui.SliderRow
import com.unanamorphic.app.ui.Ui
import com.unanamorphic.app.ui.UiColors
import com.unanamorphic.app.util.FilePublish
import com.unanamorphic.app.util.FormatUtils
import com.unanamorphic.app.util.MediaProbe
import com.unanamorphic.app.util.MediaProbeInfo
import com.unanamorphic.app.util.TestPattern
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

/**
 * Unanamorphic — anamorphic lens player, simulator and exporter.
 * Single-activity UI built programmatically (no layout XML to drift out of
 * sync with the Kotlin); see docs/ARCHITECTURE.md.
 */
class MainActivity : AppCompatActivity() {

    // ---------------------------------------------------------------- state
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val exportCancelled = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null

    private var preview: PreviewController? = null
    private lateinit var glView: android.opengl.GLSurfaceView
    private lateinit var guidesView: GuidesView
    private lateinit var playerBox: FrameLayout
    private lateinit var emptyOverlay: LinearLayout
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingLabel: TextView
    private lateinit var transportRow: LinearLayout
    private lateinit var playPauseBtn: TextView
    private lateinit var seekTransport: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var mediaInfoLabel: TextView
    private lateinit var statusChip: TextView
    private lateinit var directVideoView: TextureView
    private lateinit var presetNameLabel: TextView
    private lateinit var guidesBtn: TextView

    private var params: LensParams = LensParams()
    private var current: CurrentMedia = CurrentMedia.None
    private var selectedPresetName: String? = null
    private val customPresets = mutableListOf<LensPreset>()
    private val sliderRows = HashMap<String, SliderRow>()
    private var squeezeRow: SliderRow? = null
    private var targetRow: SliderRow? = null
    private var modeSeg: SegControl? = null
    private val tabPanels = LinkedHashMap<String, View>()
    private val tabPills = LinkedHashMap<String, TextView>()
    private val presetChips = HashMap<String, TextView>()
    private val targetChips = HashMap<String, TextView>()
    private var squeezeChips = HashMap<TextView, Float>()
    private var guidesOn = true
    private var lastExportError: String? = null
    private var lastFramesSeen = 0L
    private var blackFramesSec = 0f
    private var fallbackAnnounced = false
    private var compareHeld = false
    private var cropMode = false
    private val cropRect = floatArrayOf(0f, 0f, 1f, 1f)
    private lateinit var cropOverlay: CropOverlayView
    private lateinit var cropToggleBtn: TextView
    private var flipH = false
    private var flipV = false
    private var zoomF = 1f
    private var panX = 0f
    private var panY = 0f
    private lateinit var touchView: android.view.View
    private var flipHBtn: TextView? = null
    private var flipVBtn: TextView? = null
    private var heightSpring: SpringValue? = null
    private var playStyledPlaying: Boolean? = null
    private var scrubbing = false
    private lateinit var presetGrid: LinearLayout

    private sealed class CurrentMedia {
        object None : CurrentMedia()
        data class Video(val file: File, val info: MediaProbeInfo) : CurrentMedia()
        data class Image(
            val file: File?,
            val info: MediaProbeInfo,
            val pattern: Bitmap? = null,
            /** PC-grade 16-bit RGB from LibRaw (RAW sources only). */
            val raw16: ByteArray? = null,
            val rawW: Int = 0,
            val rawH: Int = 0
        ) : CurrentMedia()
    }

    private val videoPicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> uri?.let { importVideo(it) } }
    private val imagePicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> uri?.let { importImage(it) } }

    private val transportTicker = object : Runnable {
        override fun run() {
            updateTransport()
            if (::statusChip.isInitialized) {
                preview?.refreshStatus()
                val st = preview?.statusText ?: "engine unavailable"
                statusChip.text = if (compareHeld) "BEFORE · original frame" else st
                statusChip.setTextColor(
                    when {
                        st.contains("UNAVAILABLE") || st.contains("⚠") ->
                            0xFFFF6B6B.toInt()
                        st.contains("FALLBACK") || st.contains("DIRECT VIEW") ->
                            0xFFFFC24B.toInt()
                        else -> 0xFF9FB6D0.toInt()
                    }
                )
            }
            runPreviewWatchdog()
            if (!isFinishing && !isDestroyed) mainHandler.postDelayed(this, 250L)
        }
    }

    /**
     * If a video is PLAYING (audio advancing) but the GL pipeline has drawn
     * zero frames for 3 s, switch to the direct TextureView so the footage
     * is always visible. The lens effects stay disabled until the GL path
     * is fixed — the status chip and diagnostics make that state explicit.
     */
    private fun runPreviewWatchdog() {
        if (current !is CurrentMedia.Video) return
        val p = preview ?: return
        if (p.isDirectMode()) return
        val frames = p.framesDrawn
        if (p.isPlaying() && (!p.glVideoReady() || frames == lastFramesSeen)) {
            blackFramesSec += 0.25f
            if (blackFramesSec >= 3f) {
                blackFramesSec = 0f
                triggerDirectFallback()
            }
        } else {
            blackFramesSec = 0f
        }
        lastFramesSeen = frames
    }

    private fun triggerDirectFallback() {
        if (fallbackAnnounced) return
        fallbackAnnounced = true
        val reason = preview?.statusText?.take(60) ?: "no GL frames"
        preview?.enableDirectVideo(reason)
        toast("Lens engine is not rendering on this device — video shown directly " +
            "without effects. Please use Lens tab → Share diagnostics so the " +
            "effects path can be fixed for your GPU.")
    }

    // ------------------------------------------------------------- lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashReporter()
        loadPrefs()
        setContentView(buildUi())
        try {
        preview = PreviewController(this, glView, directVideoView, object : PreviewController.Listener {
            override fun onPrepared(durationMs: Long) {
                runOnUiThread {
                    seekTransport.max = 1000
                    updateTransport()
                }
            }
            override fun onError(message: String) {
                runOnUiThread { toast(message) }
            }
            override fun onPositionHint() {
                runOnUiThread { updateTransport() }
            }
        })
        } catch (t: Throwable) {
            android.util.Log.e("MainActivity", "Preview controller init failed (UI still usable)", t)
            preview = null
        }
        try {
            applyParams(params, refreshControls = true)
        } catch (t: Throwable) {
            android.util.Log.e("MainActivity", "Initial params apply failed", t)
        }
        updateGuides()
        handleIntent(intent)
        mainHandler.post(transportTicker)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val type = intent.type ?: contentResolver.getType(uri) ?: ""
        when {
            type.startsWith("video") -> importVideo(uri)
            type.startsWith("image") -> importImage(uri)
            else -> importVideo(uri) // probe inside import decides / errors readably
        }
    }

    override fun onPause() {
        super.onPause()
        savePrefs()
        preview?.onActivityPause()
    }

    override fun onResume() {
        super.onResume()
        preview?.onActivityResume()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(transportTicker)
        preview?.releasePlayer()
        executor.shutdownNow()
        releaseWakeLock()
        super.onDestroy()
    }

    // ------------------------------------------------------------------- UI
    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiColors.ink)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Toolbar
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 8f)
            )
        }
        val logoBadge = TextView(this).apply {
            text = "U"
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(UiColors.accent)
            background = Ui.glassBg(UiColors.panelLight, UiColors.accent, 12f, this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(
                Ui.dp(this@MainActivity, 38f), Ui.dp(this@MainActivity, 38f)
            )
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = Ui.dp(this@MainActivity, 10f) }
        }
        titleCol.addView(
            Ui.label(this, "UNANAMORPHIC", 15f, UiColors.textHi, bold = true).apply {
                letterSpacing = 0.22f
            }
        )
        titleCol.addView(
            Ui.label(this, getString(R.string.app_tagline), 11f, UiColors.textMid)
        )
        val engineBadge = Ui.label(
            this,
            if (NativeBridge.isAvailable) "C++ NDK" else "Kotlin",
            10f, UiColors.amber, bold = true
        ).apply {
            background = Ui.glassBg(UiColors.panelLight, UiColors.stroke, 16f, this@MainActivity)
            setPadding(Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 4f),
                Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 4f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = Ui.dp(this@MainActivity, 8f) }
        }
        toolbar.addView(logoBadge)
        toolbar.addView(titleCol)
        toolbar.addView(engineBadge)
        toolbar.addView(Ui.ghostButton(this, "Import") { showImportChooser() })
        root.addView(toolbar)

        // Player box
        playerBox = FrameLayout(this).apply {
            background = Ui.glassBg(UiColors.panel, UiColors.stroke, 14f, this@MainActivity)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Ui.dp(this@MainActivity, 240f)
            ).apply {
                marginStart = Ui.dp(this@MainActivity, 12f)
                marginEnd = Ui.dp(this@MainActivity, 12f)
                topMargin = Ui.dp(this@MainActivity, 4f)
            }
        }
        glView = android.opengl.GLSurfaceView(this)
        playerBox.addView(
            glView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        // Guaranteed-visible video fallback path (shown only if the GL lens
        // pipeline fails to present frames on this device — see watchdog).
        directVideoView = TextureView(this).apply { visibility = View.GONE }
        playerBox.addView(
            directVideoView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        cropOverlay = CropOverlayView(this).apply {
            visibility = View.GONE
            listener = object : CropOverlayView.Listener {
                override fun onRectChanged() = syncCrop()
            }
        }
        playerBox.addView(
            cropOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        guidesView = GuidesView(this)
        playerBox.addView(
            guidesView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        // Transparent gesture layer (topmost inside the player): hold = Before
        // compare, pinch = zoom, drag (zoomed) = pan, double-tap = reset zoom.
        touchView = View(this)
        var gestureLastX = 0f
        var gestureLastY = 0f
        var gestureUpTime = 0L
        var gestureUpX = 0f
        var gestureUpY = 0f
        val scaleDetector = ScaleGestureDetector(this, object :
            ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean = true
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val z0 = zoomF
                val z1 = (z0 * d.scaleFactor).coerceIn(1f, 8f)
                // Keep the content under the pinch focus stationary.
                val fx = d.focusX / touchView.width.coerceAtLeast(1)
                panX += (fx - 0.5f) * (1f / z0 - 1f / z1)
                val fy = d.focusY / touchView.height.coerceAtLeast(1)
                panY += (fy - 0.5f) * (1f / z0 - 1f / z1)
                zoomF = z1
                clampPan()
                preview?.setZoom(zoomF, panX, panY)
                return true
            }
        })
        touchView.setOnTouchListener { _, event ->
            if (cropMode) return@setOnTouchListener false
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gestureLastX = event.x
                    gestureLastY = event.y
                    if (zoomF <= 1.01f && event.pointerCount == 1) {
                        compareHeld = true
                        preview?.setBypass(true)
                    }
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // Second finger = pinch: release the Before-compare hold.
                    if (compareHeld) {
                        compareHeld = false
                        preview?.setBypass(false)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 1 && zoomF > 1.01f) {
                        val dx = (event.x - gestureLastX) / touchView.width.coerceAtLeast(1)
                        val dy = (event.y - gestureLastY) / touchView.height.coerceAtLeast(1)
                        panX += dx / zoomF
                        panY += dy / zoomF
                        clampPan()
                        preview?.setZoom(zoomF, panX, panY)
                    }
                    gestureLastX = event.x
                    gestureLastY = event.y
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (compareHeld) {
                        compareHeld = false
                        preview?.setBypass(false)
                    }
                    // Double-tap resets the viewfinder zoom.
                    val quick = event.eventTime - gestureUpTime < 320
                    val near = (Math.abs(event.x - gestureUpX) < 60 &&
                        Math.abs(event.y - gestureUpY) < 60)
                    if (quick && near) {
                        zoomF = 1f
                        panX = 0f
                        panY = 0f
                        preview?.resetZoom()
                    }
                    gestureUpTime = event.eventTime
                    gestureUpX = event.x
                    gestureUpY = event.y
                    true
                }
                else -> true
            }
        }
        touchView.visibility = View.GONE
        playerBox.addView(
            touchView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        emptyOverlay = buildEmptyOverlay()
        playerBox.addView(
            emptyOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        loadingOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setBackgroundColor(0xCC080A0F.toInt())
        }
        loadingLabel = Ui.label(this, "Importing…", 13f, UiColors.textHi, bold = true)
        loadingOverlay.addView(loadingLabel)
        loadingOverlay.addView(ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                Ui.dp(this@MainActivity, 44f), Ui.dp(this@MainActivity, 44f)
            )
        })
        playerBox.addView(
            loadingOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        // Live engine status (GL shader mode, frames, player state, errors) —
        // makes pipeline problems visible instead of "mysteriously black".
        statusChip = TextView(this).apply {
            textSize = 9.5f
            setTextColor(0xFF9FB6D0.toInt())
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            background = Ui.glassBg(0xD20B0D14.toInt(), UiColors.stroke, 10f, this@MainActivity)
            setPadding(
                Ui.dp(this@MainActivity, 10f), Ui.dp(this@MainActivity, 3f),
                Ui.dp(this@MainActivity, 10f), Ui.dp(this@MainActivity, 3f)
            )
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
        }
        playerBox.addView(statusChip)
        root.addView(playerBox)

        playerBox.viewTreeObserver.addOnGlobalLayoutListener {
            adjustPlayerHeight()
        }

        // Media info + transport
        mediaInfoLabel = Ui.label(this, "No media loaded", 11f, UiColors.textLow).apply {
            setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 6f), 0, 0)
            letterSpacing = 0.06f
        }
        root.addView(mediaInfoLabel)

        transportRow = buildTransportRow()
        root.addView(transportRow)

        // Tabs
        val tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 8f),
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 8f))
        }
        val tabNames = listOf("Lens", "Geometry", "Flares", "Bokeh", "Optics", "Colour")
        val tabKeys = listOf("lens", "geometry", "flares", "bokeh", "optics", "colour")
        for ((name, key) in tabNames.zip(tabKeys)) {
            val pill = Ui.pill(this, name) { selectTab(key) }
            pill.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = Ui.dp(this@MainActivity, 8f) }
            tabPills[key] = pill
            tabsRow.addView(pill)
        }
        tabsScroll.addView(tabsRow)
        root.addView(tabsScroll)

        // Panels in a scroll area
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setBackgroundColor(UiColors.ink)
        }
        val scrollContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 2f),
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 24f)
            )
        }
        buildLensPanel(scrollContent)
        buildGroupPanel(scrollContent, ParamSpecs.GROUP_GEOMETRY, "geometry",
            "Cylindrical glass is never uniform: the squeeze changes toward the edges and with focus distance (mumps), and wide anamorphics bow straight lines.")
        buildFlaresPanel(scrollContent)
        buildGroupPanel(scrollContent, ParamSpecs.GROUP_BOKEH, "bokeh",
            "Simulated from the image itself (no depth data): bright out-of-focus areas spread into vertical ovals, like real front-element anamorphic glass.")
        buildGroupPanel(scrollContent, ParamSpecs.GROUP_OPTICS, "optics", null)
        buildColourPanel(scrollContent)
        scroll.addView(scrollContent)
        root.addView(scroll)

        // Bottom bar
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 12f)
            )
            background = Ui.glassBg(UiColors.panel, null, 0f, this@MainActivity)
        }
        val beforeBtn = Ui.pill(this, "Before · hold") { }.apply {
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        compareHeld = true
                        preview?.setBypass(true)
                    }
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        compareHeld = false
                        preview?.setBypass(false)
                    }
                }
                true
            }
        }
        bottom.addView(beforeBtn)
        val beforeGap = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 8f), 1)
        }
        bottom.addView(beforeGap)
        guidesBtn = Ui.ghostButton(this, "Guides") { toggleGuides() }
        bottom.addView(guidesBtn)
        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        bottom.addView(spacer)
        bottom.addView(Ui.primaryButton(this, "EXPORT") { showExportDialog() })
        root.addView(bottom)

        selectTab("lens", fire = false)
        return root
    }

    private fun buildEmptyOverlay(): LinearLayout {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 12f))
        }
        col.addView(LensMarkView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                Ui.dp(this@MainActivity, 88f), Ui.dp(this@MainActivity, 68f)
            ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        })
        col.addView(Ui.label(this, "Import a video or photo", 16f, UiColors.textHi, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@MainActivity, 4f), 0, 0)
        })
        col.addView(
            Ui.label(
                this,
                "Squeezed anamorphic footage plays back de-squeezed. " +
                    "Any footage can also be given the full lens look.",
                12f, UiColors.textMid
            ).apply {
                gravity = Gravity.CENTER
                setPadding(Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 4f),
                    Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 10f))
            }
        )
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        row.addView(Ui.primaryButton(this, "Import media") { showImportChooser() })
        val gap = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 10f), 1)
        }
        row.addView(gap)
        row.addView(Ui.ghostButton(this, "Test chart") { loadTestPattern() })
        col.addView(row)
        return col
    }

    private fun buildTransportRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 2f),
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 4f)
            )
        }
        playPauseBtn = Ui.ghostButton(this, "Play") { togglePlay() }
        row.addView(playPauseBtn)
        row.addView(Ui.ghostButton(this, "−1f") {
            val fm = frameMs()
            preview?.stepFrame(-fm)
            updateTransport()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(this@MainActivity, 6f) }
        })
        row.addView(Ui.ghostButton(this, "+1f") {
            val fm = frameMs()
            preview?.stepFrame(fm)
            updateTransport()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(this@MainActivity, 6f) }
        })
        seekTransport = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(UiColors.accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(UiColors.accent)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = Ui.dp(this@MainActivity, 8f) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) { scrubbing = true }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    scrubbing = false
                    val dur = preview?.durationMs() ?: 0L
                    if (dur > 0) {
                        preview?.seekTo((seekBar?.progress ?: 0) * dur / 1000L)
                    }
                }
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            })
        }
        row.addView(seekTransport)
        timeLabel = Ui.label(this, "00:00 / 00:00", 11f, UiColors.textMid).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(this@MainActivity, 8f) }
        }
        row.addView(timeLabel)
        return row
    }

    // ---------------------------------------------------------------- panels
    /** Rounded settings card used across panels (studio-grade grouping). */
    private fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.glassBg(UiColors.panel, UiColors.stroke, 16f, this@MainActivity)
            setPadding(
                Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 8f),
                Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 12f)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 10f) }
        }
        parent.addView(c)
        return c
    }

    private fun divider(parent: LinearLayout) {
        parent.addView(View(this).apply {
            setBackgroundColor(UiColors.stroke)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 1f)
            ).apply {
                topMargin = Ui.dp(this@MainActivity, 2f)
                bottomMargin = Ui.dp(this@MainActivity, 2f)
            }
        })
    }

    private fun buildLensPanel(parent: LinearLayout) {
        val panel = panel(parent, "lens")

        // Presets card
        val presetCard = card(panel)
        presetCard.addView(Ui.sectionTitle(this, "Virtual glass — presets"))
        presetNameLabel = Ui.label(this, "Custom", 12f, UiColors.amber, bold = true)
        presetCard.addView(presetNameLabel)
        presetGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        presetCard.addView(presetGrid)
        rebuildPresetGrid()

        // Squeeze card
        val squeezeCard = card(panel)
        squeezeCard.addView(Ui.sectionTitle(this, "Squeeze"))
        val squeezeSpec = ParamSpec(
            "squeeze", "Squeeze factor", ParamSpecs.GROUP_GEOMETRY, 1.0f, 2.2f,
            "1.00× = original aspect (no stretch). Real anamorphics: 1.33× · 1.5× · 1.6× · 1.8× · 2×. Only raise for genuinely squeezed footage or a deliberate look — for reframing use Crop."
        ) { "%.2f×".format(it) }
        squeezeRow = SliderRow(this, squeezeSpec, params.squeeze) { v ->
            onParamChanged("squeeze", v)
        }
        squeezeCard.addView(squeezeRow!!)
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 2f), 0, Ui.dp(this@MainActivity, 8f))
        }
        squeezeChips = HashMap()
        for (v in listOf(1.33f, 1.5f, 1.6f, 1.8f, 2.0f)) {
            val chip = Ui.pill(this, "%.2f×".format(v)) {
                applyParams(params.with("squeeze", v), refreshControls = true)
                selectedPresetName = null
                refreshPresetChips()
            }
            chip.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = Ui.dp(this@MainActivity, 6f) }
            squeezeChips[chip] = v
            chipRow.addView(chip)
        }
        squeezeCard.addView(chipRow)
        squeezeCard.addView(Ui.hintText(this, "Lens direction"))
        modeSeg = SegControl(this, listOf("De-squeeze · widen", "Squeeze · narrow")) { idx ->
            params = params.copy(squeezeMode = idx).validated()
            preview?.params = params
            savePrefs()
            updateGuides()
            adjustPlayerHeight()
            presetNameLabel.text = "Custom"
        }
        squeezeCard.addView(modeSeg!!)

        // Framing card
        val framingCard = card(panel)
        framingCard.addView(Ui.sectionTitle(this, "Framing"))
        val targetOptions = listOf(
            "Auto" to 0f, "Scope 2.39" to 2.39f, "Ultra 2.76" to 2.76f,
            "1.85" to 1.85f, "16:9" to 1.7778f
        )
        val targetScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val targetRowView = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, aspect) in targetOptions) {
            val chip = Ui.pill(this, label) {
                applyParams(params.with("targetAspect", aspect), refreshControls = true)
                selectedPresetName = null
                refreshPresetChips()
            }
            chip.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = Ui.dp(this@MainActivity, 6f) }
            targetChips[label] = chip
            chip.tag = aspect
            targetRowView.addView(chip)
        }
        targetScroll.addView(targetRowView)
        framingCard.addView(targetScroll)

        val targetSpec = ParamSpec(
            "targetAspect", "Custom framing", ParamSpecs.GROUP_GEOMETRY, 1.0f, 3.2f,
            "Frame the de-squeezed image to this aspect (covers/crops)"
        ) { "%.2f:1".format(it) }
        targetRow = SliderRow(
            this, targetSpec, if (params.targetAspect > 0f) params.targetAspect else 2.39f
        ) { v ->
            onParamChanged("targetAspect", v)
        }
        framingCard.addView(targetRow!!)

        // Crop card (photo-editor style, WYSIWYG via the shader)
        val cropCard = card(panel)
        cropCard.addView(Ui.sectionTitle(this, "Crop — reframe without stretching"))
        cropCard.addView(Ui.hintText(
            this,
            "Drag the corners or the picture in the player. Crop never distorts: " +
                "it selects pixels. (Squeeze, by contrast, stretches — use it only " +
                "for genuinely squeezed footage.)"
        ))
        val cropRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cropToggleBtn = Ui.pill(this, "✂ Crop") { toggleCropMode() }
        cropRow.addView(cropToggleBtn)
        cropRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 8f), 1)
        })
        cropRow.addView(Ui.pill(this, "Reset full") { resetCrop() })
        cropCard.addView(cropRow)
        val cropAspectRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val aspects = listOf(
            "2.39" to 2.39f, "2.00" to 2.0f, "1.85" to 1.85f,
            "16:9" to 1.7778f, "4:3" to 1.3333f
        )
        for ((label, ar) in aspects) {
            cropAspectRow.addView(Ui.pill(this, label) {
                cropOverlay.sourceWidth = currentDisplayDims().first
                cropOverlay.sourceHeight = currentDisplayDims().second
                cropOverlay.setAspect(ar)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Ui.dp(this@MainActivity, 6f) }
            })
        }
        cropCard.addView(cropAspectRow)

        // Media rotation card
        val mediaCard = card(panel)
        mediaCard.addView(Ui.sectionTitle(this, "Media rotation & flip"))
        mediaCard.addView(Ui.hintText(
            this,
            "Rotate the source media 90° at a time or mirror it. Preview, " +
                "guides and the exported file all follow (flip needs the " +
                "Rendered export — the lossless copy is a pixel clone)."
        ))
        val rotRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rotRow.addView(Ui.pill(this, "↺ 90° left") { rotateMedia(-90) })
        rotRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 8f), 1)
        })
        rotRow.addView(Ui.pill(this, "↻ 90° right") { rotateMedia(90) })
        mediaCard.addView(rotRow)
        val flipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 6f), 0, 0)
        }
        flipHBtn = Ui.pill(this, "Flip H") { toggleFlip(true) }
        flipRow.addView(flipHBtn)
        flipRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 8f), 1)
        })
        flipVBtn = Ui.pill(this, "Flip V") { toggleFlip(false) }
        flipRow.addView(flipVBtn)
        mediaCard.addView(flipRow)

        // Actions
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 14f), 0, Ui.dp(this@MainActivity, 4f))
        }
        actions.addView(Ui.ghostButton(this, "Save as preset") { promptSavePreset() })
        val gap = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 8f), 1)
        }
        actions.addView(gap)
        actions.addView(Ui.ghostButton(this, "Reset lens") {
            selectedPresetName = null
            applyParams(LensParams(), refreshControls = true)
            refreshPresetChips()
            toast("Lens reset to defaults")
        })
        panel.addView(actions)

        val engineInfo = Ui.hintText(
            this,
            "Engine: OpenGL ES shader (shared by preview + export) · " +
                "C++17/NDK core (${NativeBridge.version()}) · Hardware MediaCodec"
        ).apply { setPadding(0, Ui.dp(this@MainActivity, 10f), 0, 0) }
        panel.addView(engineInfo)

        panel.addView(Ui.ghostButton(this, "Share diagnostics") { shareDiagnostics() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 10f) }
        })
    }

    private fun buildGroupPanel(
        parent: LinearLayout, group: String, key: String, note: String?
    ) {
        val panel = panel(parent, key)
        panel.addView(Ui.sectionTitle(this, group))
        if (note != null) panel.addView(Ui.hintText(this, note))
        val groupCard = card(panel)
        val specs = ParamSpecs.byGroup(group)
        specs.forEachIndexed { idx, spec ->
            val row = SliderRow(this, spec, params.get(spec.key)) { v ->
                onParamChanged(spec.key, v)
            }
            sliderRows[spec.key] = row
            groupCard.addView(row)
            if (idx < specs.size - 1) divider(groupCard)
        }
    }

    private fun buildFlaresPanel(parent: LinearLayout) {
        buildGroupPanel(parent, ParamSpecs.GROUP_FLARES, "flares", null)
        val panel = tabPanels["flares"] as LinearLayout
        panel.addView(Ui.sectionTitle(this, "Flare character"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = listOf(
            Triple("Classic blue", 215f, 0.85f),
            Triple("Amber", 35f, 0.80f),
            Triple("Silver white", 215f, 0.0f)
        )
        for ((label, hue, sat) in chips) {
            row.addView(Ui.pill(this, label) {
                params = params.copy(flareHue = hue, flareSaturation = sat).validated()
                preview?.params = params
                savePrefs()
                sliderRows["flareHue"]?.setValue(hue)
                sliderRows["flareSaturation"]?.setValue(sat)
                selectedPresetName = null
                refreshPresetChips()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Ui.dp(this@MainActivity, 6f) }
            })
        }
        panel.addView(row)
        panel.addView(
            Ui.hintText(
                this,
                "Streaks form only on sources brighter than the threshold — point the lens at practicals, headlights or the sun."
            )
        )
    }

    private fun buildColourPanel(parent: LinearLayout) {
        buildGroupPanel(parent, ParamSpecs.GROUP_COLOR, "colour", null)
        val panel = tabPanels["colour"] as LinearLayout
        panel.addView(Ui.sectionTitle(this, "Coating character"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = listOf(
            Triple("Blue coating", 220f, 0.30f),
            Triple("Amber coating", 35f, 0.45f),
            Triple("Neutral", 220f, 0.0f)
        )
        for ((label, hue, amt) in chips) {
            row.addView(Ui.pill(this, label) {
                params = params.copy(tintHue = hue, coatingTint = amt).validated()
                preview?.params = params
                savePrefs()
                sliderRows["tintHue"]?.setValue(hue)
                sliderRows["coatingTint"]?.setValue(amt)
                selectedPresetName = null
                refreshPresetChips()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Ui.dp(this@MainActivity, 6f) }
            })
        }
        panel.addView(row)
    }

    private fun panel(parent: LinearLayout, key: String): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        parent.addView(p)
        tabPanels[key] = p
        return p
    }

    private fun selectTab(key: String, fire: Boolean = true) {
        for ((k, v) in tabPanels) v.visibility = if (k == key) View.VISIBLE else View.GONE
        for ((k, pill) in tabPills) Ui.stylePill(pill, k == key, this)
        if (fire) {
            tabPanels[key]?.let { PanelMotion.animateIn(it) }
            glView.requestRender()
        }
    }

    // ---------------------------------------------------------------- presets
    private fun rebuildPresetGrid() {
        presetGrid.removeAllViews()
        presetChips.clear()
        val all = Presets.builtIns + customPresets
        for (chunk in all.chunked(2)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, Ui.dp(this@MainActivity, 3f), 0, Ui.dp(this@MainActivity, 3f))
            }
            for (preset in chunk) {
                val chip = Ui.pill(this, preset.name) { applyPreset(preset) }
                chip.layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginEnd = Ui.dp(this@MainActivity, 6f) }
                chip.maxLines = 1
                chip.ellipsize = android.text.TextUtils.TruncateAt.END
                if (customPresets.any { it.name == preset.name }) {
                    chip.setOnLongClickListener {
                        confirmDeletePreset(preset.name)
                        true
                    }
                }
                presetChips[preset.name] = chip
                row.addView(chip)
            }
            if (chunk.size == 1) {
                row.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                })
            }
            presetGrid.addView(row)
        }
        refreshPresetChips()
    }

    private fun refreshPresetChips() {
        for ((name, chip) in presetChips) {
            Ui.stylePill(chip, name == selectedPresetName, this)
        }
        presetNameLabel.text = selectedPresetName ?: "Custom"
        // Squeeze quick chips reflect the current squeeze value.
        for ((chip, v) in squeezeChips) {
            Ui.stylePill(chip, abs(params.squeeze - v) < 0.005f, this)
        }
        refreshTargetChips()
    }

    private fun refreshTargetChips() {
        for ((_, chip) in targetChips) {
            val aspect = chip.tag as? Float ?: 0f
            val sel = if (aspect == 0f) params.targetAspect == 0f
            else abs(params.targetAspect - aspect) < 0.005f
            Ui.stylePill(chip, sel, this)
        }
    }

    private fun applyPreset(preset: LensPreset) {
        selectedPresetName = preset.name
        applyParams(preset.params, refreshControls = true)
        refreshPresetChips()
        toast("${preset.name} — ${preset.tagline}")
    }

    private fun confirmDeletePreset(name: String) {
        AlertDialog.Builder(this)
            .setTitle("Delete preset?")
            .setMessage("\"$name\" will be removed from this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                customPresets.removeAll { it.name == name }
                if (selectedPresetName == name) selectedPresetName = null
                saveCustomPresets()
                rebuildPresetGrid()
                toast("Preset deleted")
            }
            .show()
    }

    private fun promptSavePreset() {
        val input = EditText(this).apply {
            hint = "Preset name"
            isSingleLine = true
            setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 12f),
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 12f))
        }
        AlertDialog.Builder(this)
            .setTitle("Save current lens as preset")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    toast("Give the preset a name first")
                    return@setPositiveButton
                }
                customPresets.removeAll { it.name == name }
                customPresets.add(LensPreset(name, "Custom", params))
                selectedPresetName = name
                saveCustomPresets()
                rebuildPresetGrid()
                toast("Saved \"$name\"")
            }
            .show()
    }

    // ------------------------------------------------------------- params flow
    private fun onParamChanged(key: String, value: Float) {
        params = params.with(key, value)
        preview?.params = params
        savePrefs()
        selectedPresetName = null
        refreshPresetChips()
        updateGuides()
        if (key == "targetAspect" || key == "squeeze") adjustPlayerHeight()
        preview?.requestRedraw()
    }

    private fun applyParams(newParams: LensParams, refreshControls: Boolean) {
        params = newParams.validated()
        preview?.params = params
        savePrefs()
        if (refreshControls) {
            for ((key, row) in sliderRows) row.setValue(params.get(key))
            squeezeRow?.setValue(params.squeeze)
            modeSeg?.select(params.squeezeMode, fire = false)
            targetRow?.setValue(if (params.targetAspect > 0f) params.targetAspect else 2.39f)
            refreshTargetChips()
        }
        updateGuides()
        adjustPlayerHeight()
        preview?.requestRedraw()
    }

    private fun currentDisplayDims(): Pair<Int, Int> {
        val user = preview?.userRotationDeg() ?: 0
        val swapped = user == 90 || user == 270
        val cw = if (cropMode) 1f else cropRect[2].coerceIn(0.05f, 1f)
        val ch = if (cropMode) 1f else cropRect[3].coerceIn(0.05f, 1f)
        return when (val c = current) {
            is CurrentMedia.Video -> {
                val base = Pair(
                    Math.round(c.info.displayWidth * cw).toInt().coerceAtLeast(2),
                    Math.round(c.info.displayHeight * ch).toInt().coerceAtLeast(2)
                )
                if (swapped) base.second to base.first else base
            }
            is CurrentMedia.Image -> {
                val base = Pair(
                    Math.round(c.info.displayWidth * cw).toInt().coerceAtLeast(2),
                    Math.round(c.info.displayHeight * ch).toInt().coerceAtLeast(2)
                )
                if (swapped) base.second to base.first else base
            }
            else -> 16 to 9
        }
    }

    private fun toggleCropMode() {
        cropMode = !cropMode
        cropOverlay.visibility = if (cropMode) View.VISIBLE else View.GONE
        touchView.visibility = if (cropMode) View.GONE else View.VISIBLE
        guidesView.visibility = if (guidesOn && !cropMode) View.VISIBLE else View.GONE
        cropToggleBtn.text = if (cropMode) "✓ Done" else "✂ Crop"
        cropOverlay.sourceWidth = currentDisplayDims().first
        cropOverlay.sourceHeight = currentDisplayDims().second
        // While EDITING: render the full frame (identity crop) and keep the
        // player at the full aspect — the box sits on an undistorted image,
        // exactly like mainstream photo editors. On Done the preview refits
        // to the cropped region — pixel-exact WYSIWYG, never stretched.
        preview?.setCropEditing(cropMode)
        updateGuides()
        adjustPlayerHeight()
        glView.requestRender()
    }

    private fun resetCrop() {
        cropOverlay.reset()
        cropRect[0] = 0f; cropRect[1] = 0f; cropRect[2] = 1f; cropRect[3] = 1f
        preview?.setCrop(cropRect)
        updateGuides()
        adjustPlayerHeight()
        toast("Crop reset to full frame")
    }

    private fun syncCrop() {
        val r = cropOverlay.rect
        cropRect[0] = r.left.coerceIn(0f, 1f)
        cropRect[1] = r.top.coerceIn(0f, 1f)
        cropRect[2] = r.width().coerceIn(0.05f, 1f)
        cropRect[3] = r.height().coerceIn(0.05f, 1f)
        if (!cropMode) preview?.setCrop(cropRect)  // committed live after Done
    }

    private fun rotateMedia(deg: Int) {
        preview?.rotateBy(deg)
        cropOverlay.reset()
        cropRect[0] = 0f; cropRect[1] = 0f; cropRect[2] = 1f; cropRect[3] = 1f
        preview?.setCrop(cropRect)
        updateGuides()
        adjustPlayerHeight()
        val total = preview?.userRotationDeg() ?: 0
        toast("Rotated — total ${total}°")
    }

    private fun clampPan() {
        val limitX = 0.5f * (1f - 1f / zoomF)
        val limitY = 0.5f * (1f - 1f / zoomF)
        panX = panX.coerceIn(-limitX, limitX)
        panY = panY.coerceIn(-limitY, limitY)
    }

    private fun toggleFlip(h: Boolean) {
        if (h) flipH = !flipH else flipV = !flipV
        preview?.setFlip(flipH, flipV)
        flipHBtn?.text = if (flipH) "Flip H ✓" else "Flip H"
        flipVBtn?.text = if (flipV) "Flip V ✓" else "Flip V"
        val what = if (h) "horizontal" else "vertical"
        toast("Flipped ${what}" + if (flipH || flipV) " — baked into rendered exports" else "")
    }

    private fun updateGuides() {
        if (!::guidesView.isInitialized) return
        val (w, h) = currentDisplayDims()
        guidesView.displayAR = LensParams.displayAspect(w, h, params)
    }

    private fun adjustPlayerHeight() {
        if (!::playerBox.isInitialized) return
        val boxW = playerBox.width
        if (boxW <= 0) return
        val (w, h) = currentDisplayDims()
        // WIDE clamp (0.55–3.2): portrait crops/photos now display unstretched.
        val ar = LensParams.displayAspect(w, h, params).coerceIn(0.55f, 3.2f)
        val target = (boxW / ar).toInt().coerceIn(
            Ui.dp(this, 130f), Ui.dp(this, 460f)
        )
        val lp = playerBox.layoutParams
        if (abs(lp.height - target) <= 1) return  // settled — no layout churn
        if (lp.height <= 0) {
            lp.height = target
            playerBox.layoutParams = lp
            return
        }
        // Critically-damped layout spring: buttery height morphs, no overshoot.
        val spring = heightSpring ?: SpringValue(lp.height.toFloat()) { v ->
            val newH = v.toInt().coerceAtLeast(1)
            val p = playerBox.layoutParams
            if (p.height != newH) {  // only touch layout when it actually changes
                p.height = newH
                playerBox.layoutParams = p
            }
        }.also { heightSpring = it }
        spring.animateTo(target.toFloat(), response = 0.45f, damping = 0.88f)
    }

    private fun toggleGuides() {
        guidesOn = !guidesOn
        if (guidesOn && !cropMode) {
            guidesView.visibility = View.VISIBLE
            guidesView.alpha = 0f
            SpringValue(0f) { guidesView.alpha = it }
                .animateTo(1f, response = 0.35f, damping = 0.85f)
        } else {
            guidesView.visibility = View.GONE
            guidesView.alpha = 1f
        }
        guidesBtn.text = if (guidesOn) "Guides" else "Guides off"
        glView.requestRender()
    }

    // -------------------------------------------------------------- transport
    private fun frameMs(): Long {
        val info = (current as? CurrentMedia.Video)?.info
        val fps = info?.frameRate?.takeIf { it > 0 } ?: 30f
        return max(1L, (1000f / fps).toLong())
    }

    private fun togglePlay() {
        val p = preview ?: return
        if (p.isPlaying()) p.pause() else p.play()
        updateTransport()
    }

    private fun updateTransport() {
        val p = preview ?: return
        val isVideo = current is CurrentMedia.Video
        transportRow.visibility = if (isVideo) View.VISIBLE else View.GONE
        if (!isVideo) return
        val dur = p.durationMs().takeIf { it > 0 }
            ?: (current as CurrentMedia.Video).info.durationMs
        val pos = p.currentPositionMs()
        if (!scrubbing && dur > 0) {
            seekTransport.progress = (pos * 1000 / dur).toInt().coerceIn(0, 1000)
        }
        timeLabel.text = "${FormatUtils.formatTime(pos)} / ${FormatUtils.formatTime(dur)}"
        val playing = p.isPlaying()
        playPauseBtn.text = if (playing) "‖  Pause" else "▶  Play"
        if (playStyledPlaying != playing) {
            playStyledPlaying = playing
            playPauseBtn.background = Ui.glassBg(
                if (playing) UiColors.panelLight else UiColors.accent,
                if (playing) UiColors.stroke else null, 12f, this
            )
            playPauseBtn.setTextColor(
                if (playing) UiColors.textHi else android.graphics.Color.rgb(6, 12, 20)
            )
        }
    }

    // ----------------------------------------------------------------- import
    private fun showImportChooser() {
        AlertDialog.Builder(this)
            .setTitle("Import media")
            .setItems(arrayOf("Video  (mp4 · mov · webm · mkv …)", "Photo  (jpg · png · heif …)", "Built-in test chart")) { _, which ->
                when (which) {
                    0 -> videoPicker.launch("video/*")
                    1 -> imagePicker.launch("image/*")
                    else -> loadTestPattern()
                }
            }
            .show()
    }

    private fun importVideo(uri: Uri) {
        showLoading("Importing video…\n(copied losslessly, original untouched)")
        executor.execute {
            try {
                val info = MediaProbe.probe(this, uri)
                require(info.isVideo) { "That file is not a readable video." }
                val ext = extensionOf(info.displayName, "mp4")
                val file = File(cacheDir, "import_video_${System.currentTimeMillis()}.$ext")
                FilePublish.copyUriToFile(this, uri, file)
                mainHandler.post {
                    hideLoading()
                    current = CurrentMedia.Video(file, info)
                    onMediaLoaded(info)
                    preview?.loadVideo(file, info.rotation, info.displayWidth, info.displayHeight)
                    toast("Video loaded — playing")
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    hideLoading()
                    toast("Import failed: ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    private fun importImage(uri: Uri) {
        showLoading("Importing photo…")
        executor.execute {
            try {
                val info = MediaProbe.probe(this, uri)
                require(!info.isVideo) { "That file is a video — use Import video." }
                val ext = extensionOf(info.displayName, "jpg")
                val file = File(cacheDir, "import_image_${System.currentTimeMillis()}.$ext")
                FilePublish.copyUriToFile(this, uri, file)
                val isRaw = isRawFile(file)
                if (isRaw) {
                    mainHandler.post {
                        showLoading("RAW decode · studio quality (LibRaw)…")
                    }
                }
                var raw16: ByteArray? = null
                var rawW = 0
                var rawH = 0
                if (isRaw) {
                    val decoded = NativeBridge.decodeRaw(file.absolutePath)
                    if (decoded != null) {
                        raw16 = decoded.first
                        rawW = decoded.second
                        rawH = decoded.third
                    }
                }
                val bmp = decodePreviewBitmap(file, raw16, rawW, rawH)
                mainHandler.post {
                    hideLoading()
                    current = CurrentMedia.Image(file, info, raw16 = raw16, rawW = rawW, rawH = rawH)
                    onMediaLoaded(info)
                    preview?.loadImage(bmp)
                    if (raw16 != null) {
                        toast("RAW decoded at studio quality (16-bit)")
                    } else if (isRaw) {
                        toast("RAW fell back to the device decoder")
                    } else {
                        toast("Photo loaded")
                    }
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    hideLoading()
                    toast("Import failed: ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    private fun loadTestPattern() {
        showLoading("Building test chart…")
        executor.execute {
            val bmp = TestPattern.create()
            val info = MediaProbeInfo(
                isVideo = false, mime = "image/png",
                storedWidth = bmp.width, storedHeight = bmp.height,
                displayWidth = bmp.width, displayHeight = bmp.height,
                rotation = 0, durationMs = 0, bitRateBps = 0,
                frameRate = 0f, fileSizeBytes = 0, displayName = "Unanamorphic test chart"
            )
            mainHandler.post {
                hideLoading()
                current = CurrentMedia.Image(null, info, pattern = bmp)
                onMediaLoaded(info)
                preview?.loadImage(bmp)
            }
        }
    }

    private fun onMediaLoaded(info: MediaProbeInfo) {
        emptyOverlay.visibility = View.GONE
        touchView.visibility = View.VISIBLE
        cropOverlay.reset()
        cropRect[0] = 0f; cropRect[1] = 0f; cropRect[2] = 1f; cropRect[3] = 1f
        preview?.setCrop(cropRect)
        flipH = false
        flipV = false
        flipHBtn?.text = "Flip H"
        flipVBtn?.text = "Flip V"
        zoomF = 1f
        panX = 0f
        panY = 0f
        val kind = if (info.isVideo) "VIDEO" else "PHOTO"
        mediaInfoLabel.text = buildString {
            append("$kind · ${info.displayName}\n")
            append("${info.displayWidth}×${info.displayHeight}")
            if (info.rotation != 0) append(" · rot ${info.rotation}°")
            if (info.isVideo) {
                append(" · ${FormatUtils.formatTime(info.durationMs)}")
                append(" · ${"%.0f".format(info.frameRate)} fps")
                append(" · ${FormatUtils.formatBitrate(info.bitRateBps)}")
            }
            append(" · ${FormatUtils.formatBytes(info.fileSizeBytes)}")
        }
        updateGuides()
        adjustPlayerHeight()
    }

    private fun extensionOf(name: String, fallback: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
            .filter { it.isLetterOrDigit() }.take(5)
        return ext.ifEmpty { fallback }
    }

    private fun isRawFile(file: File): Boolean {
        return file.extension.lowercase() in
            setOf("dng", "raw", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf")
    }

    /**
     * Preview decode at MAXIMUM quality (full-res texture = sharp pinch-zoom).
     * RAW sources decoded by LibRaw skip the platform decoder entirely.
     */
    private fun decodePreviewBitmap(
        file: File,
        raw16: ByteArray? = null,
        rawW: Int = 0,
        rawH: Int = 0
    ): Bitmap {
        if (raw16 != null && rawW > 0 && rawH > 0) {
            return bitmapFromRaw16(raw16, rawW, rawH, 4096)
        }
        val bmp = decodeBitmapWithFallback(file, 4096)
            ?: throw IllegalStateException(decodeErrorMessage(file))
        return applyExifRotation(bmp, file)
    }

    private fun decodeFullBitmap(file: File): Bitmap {
        val media = current as? CurrentMedia.Image
        if (media != null && media.raw16 != null && media.rawW > 0 && media.rawH > 0) {
            return bitmapFromRaw16(media.raw16, media.rawW, media.rawH, 8192)
        }
        val bmp = decodeBitmapWithFallback(file, 8192)
            ?: throw IllegalStateException(decodeErrorMessage(file))
        return applyExifRotation(bmp, file)
    }

    /** 16-bit RGB -> 8-bit ARGB Bitmap, downscaled to fit maxEdge. */
    private fun bitmapFromRaw16(raw16: ByteArray, w: Int, h: Int, maxEdge: Int): Bitmap {
        var sample = 1
        while (max(w, h) / sample > maxEdge) sample *= 2
        val outW = (w + sample - 1) / sample
        val outH = (h + sample - 1) / sample
        val pixels = IntArray(outW * outH)
        for (y in 0 until outH) {
            for (x in 0 until outW) {
                val sx = (x * sample).coerceAtMost(w - 1)
                val sy = (y * sample).coerceAtMost(h - 1)
                val i = (sy * w + sx) * 6
                // LibRaw outputs native-endian 16-bit pairs as raw bytes.
                val r = ((raw16[i].toInt() and 0xFF) or
                    ((raw16[i + 1].toInt() and 0xFF) shl 8)) shr 8
                val g = ((raw16[i + 2].toInt() and 0xFF) or
                    ((raw16[i + 3].toInt() and 0xFF) shl 8)) shr 8
                val b = ((raw16[i + 4].toInt() and 0xFF) or
                    ((raw16[i + 5].toInt() and 0xFF) shl 8)) shr 8
                pixels[y * outW + x] = 0xFF000000.toInt() or
                    ((r.coerceIn(0, 255)) shl 16) or
                    ((g.coerceIn(0, 255)) shl 8) or
                    (b.coerceIn(0, 255))
            }
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    /** BitmapFactory first, then ImageDecoder (API 28+) for exotic formats. */
    private fun decodeBitmapWithFallback(file: File, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            FileInputStream(file).use { BitmapFactory.decodeStream(it, null, bounds) }
        }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val direct = runCatching {
            FileInputStream(file).use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
        if (direct != null) return direct
        if (Build.VERSION.SDK_INT >= 28) {
            return runCatching {
                val src = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    if (maxOf(info.size.width, info.size.height) > maxEdge) {
                        decoder.setTargetSize(
                            info.size.width / sample,
                            info.size.height / sample
                        )
                    }
                }
            }.getOrNull()
        }
        return null
    }

    private fun decodeErrorMessage(file: File): String {
        val ext = file.extension.lowercase()
        val rawExts = setOf("dng", "raw", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf")
        return if (ext in rawExts) {
            "This $ext RAW couldn't be decoded on this device. In-camera RAW " +
                "support varies by vendor — convert to JPEG, or keep shooting DNG " +
                "with embedded JPEG if your camera allows."
        } else {
            "Could not decode this image on this device."
        }
    }

    private fun applyExifRotation(bmp: Bitmap, file: File): Bitmap {
        // FIELD-PROVEN BUG: mirror orientations (2/4/5/7) were ignored, so
        // mirrored captures stayed mirrored in the app while Gallery showed
        // them correctly — the reported "photo is flipped" bug.
        val orientation = try {
            val exif = ExifInterface(FileInputStream(file))
            exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
        } catch (t: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return bmp
        }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (rotated !== bmp) bmp.recycle()
        return rotated
    }

    // ----------------------------------------------------------------- export
    private fun showExportDialog() {
        val media = current
        if (media is CurrentMedia.None) {
            toast("Import a video or a photo first")
            return
        }
        val isVideo = media is CurrentMedia.Video
        val info = when (media) {
            is CurrentMedia.Video -> media.info
            is CurrentMedia.Image -> media.info
            else -> return
        }

        var modeRendered = true
        var quality = ExportQuality.HIGH
        var codec = CodecPreference.H264
        var imageFormat = ImageFormat.PNG
        val hasHevc = hasHevcEncoder()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 8f),
                Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 4f)
            )
        }
        col.addView(Ui.label(this, "Export", 18f, UiColors.textHi, bold = true))
        lastExportError?.let {
            col.addView(Ui.hintText(this, "Previous attempt failed: $it").apply {
                setTextColor(0xFFFFC24B.toInt())
            })
        }
        col.addView(
            Ui.hintText(
                this,
                "${if (isVideo) "Video" else "Photo"} · ${info.displayName}\n" +
                    "${info.displayWidth}×${info.displayHeight}" +
                    if (isVideo) " · ${FormatUtils.formatTime(info.durationMs)} · source ${FormatUtils.formatBitrate(info.bitRateBps)}" else ""
            )
        )

        val renderedOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val qualityRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val codecRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val formatRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        fun pillRow(
            parent: LinearLayout, labels: List<String>, initial: Int,
            onPick: (Int) -> Unit
        ): MutableList<TextView> {
            val chips = mutableListOf<TextView>()
            labels.forEachIndexed { idx, label ->
                val chip = Ui.pill(this@MainActivity, label) {
                    chips.forEachIndexed { j, c -> Ui.stylePill(c, j == idx, this@MainActivity) }
                    onPick(idx)
                }
                chip.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Ui.dp(this@MainActivity, 6f) }
                chips.add(chip)
                parent.addView(chip)
            }
            chips.forEachIndexed { j, c -> Ui.stylePill(c, j == initial, this@MainActivity) }
            return chips
        }

        val outputLabel = Ui.label(this, "", 12f, UiColors.accent, bold = true).apply {
            setPadding(0, Ui.dp(this@MainActivity, 12f), 0, 0)
        }
        col.addView(outputLabel)
        val noteLabel = Ui.hintText(this, "")
        col.addView(noteLabel)

        fun refreshOutput() {
            if (isVideo) {
                if (modeRendered) {
                    val cap = if (codec == CodecPreference.HEVC) 7680 else 4096
                    val (ow, oh) = NativeBridge.computeOutputSize(
                        info.displayWidth, info.displayHeight, params, cap, cap
                    )
                    val ratio = (ow.toDouble() * oh) /
                        (info.displayWidth.toDouble() * info.displayHeight).coerceAtLeast(1.0)
                    val scaled = NativeBridge.scaledBitrate(info.bitRateBps, ratio, quality.factor)
                    val floor = (ow.toDouble() * oh * info.frameRate.coerceAtLeast(1f) *
                        quality.bitsPerPixelFloor).toLong()
                    val bitrate = max(scaled, floor).coerceIn(512_000L, 120_000_000L)
                    val sizeEst = bitrate * info.durationMs / 8000L
                    outputLabel.text = "→ ${ow}×${oh} · ${"%.0f".format(info.frameRate)} fps · " +
                        "${FormatUtils.formatBitrate(bitrate)} · ≈${FormatUtils.formatBytes(sizeEst)}"
                    noteLabel.text = "Lens pixels are rendered, then hardware-encoded. " +
                        "Audio is copied untouched when it's AAC."
                } else {
                    outputLabel.text = "→ ${info.storedWidth}×${info.storedHeight} · bit-exact stream copy"
                    noteLabel.text = "This mode NEVER changes pixels: original streams are copied " +
                        "1:1 (zero quality loss, no re-encode) and NO lens effects are baked in. " +
                        "For the anamorphic look choose \"Rendered\"."
                }
            } else {
                val (dw, dh) = currentDisplayDims()
                val (ow, oh) = NativeBridge.computeOutputSize(dw, dh, params)
                outputLabel.text = "→ ${ow}×${oh} · ${imageFormat.label}"
                noteLabel.text = when (imageFormat) {
                    ImageFormat.PNG -> "PNG stores every pixel losslessly (8-bit)."
                    ImageFormat.PNG16 ->
                        "STUDIO 16-bit: float processing in the C++ core, TRUE " +
                        "16-bit PNG. RAW sources stay 16-bit end-to-end; 8-bit " +
                        "sources are upscaled into the 16-bit container."
                    else -> "JPEG at quality 100 (visually lossless, much smaller than PNG)."
                }
            }
        }

        if (isVideo) {
            col.addView(Ui.sectionTitle(this, "Mode"))
            val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            col.addView(modeRow)
            lateinit var modeChips: MutableList<TextView>
            modeChips = pillRow(
                modeRow,
                listOf("Rendered · bake lens look", "Pass-through copy · NO lens"),
                0
            ) { idx ->
                modeRendered = idx == 0
                renderedOptions.visibility = if (modeRendered) View.VISIBLE else View.GONE
                refreshOutput()
            }

            renderedOptions.addView(Ui.sectionTitle(this, "Quality"))
            pillRow(
                qualityRow,
                ExportQuality.values().map { it.label },
                ExportQuality.values().indexOf(quality)
            ) { idx ->
                quality = ExportQuality.values()[idx]
                refreshOutput()
            }
            renderedOptions.addView(qualityRow)
            renderedOptions.addView(Ui.sectionTitle(this, "Codec"))
            val codecLabels = listOf(
                CodecPreference.H264.label,
                if (hasHevc) CodecPreference.HEVC.label else "HEVC · not on this device"
            )
            pillRow(codecRow, codecLabels, 0) { idx ->
                if (idx == 1 && !hasHevc) {
                    toast("No HEVC encoder was found on this device")
                    return@pillRow
                }
                codec = CodecPreference.values()[idx]
                refreshOutput()
            }
            renderedOptions.addView(codecRow)
            col.addView(renderedOptions)
        } else {
            renderedOptions.addView(Ui.sectionTitle(this, "Format"))
            pillRow(
                formatRow,
                ImageFormat.values().map { it.label }, 0
            ) { idx ->
                imageFormat = ImageFormat.values()[idx]
                refreshOutput()
            }
            renderedOptions.addView(formatRow)
            col.addView(renderedOptions)
        }

        refreshOutput()

        lateinit var dialog: AlertDialog
        val cancelBtn = Ui.ghostButton(this, "Cancel") { dialog.dismiss() }
        val exportBtn = Ui.primaryButton(this, "Export") {
            dialog.dismiss()
            startExport(
                isVideo = isVideo,
                modeRendered = modeRendered,
                quality = quality,
                codec = codec,
                imageFormat = imageFormat
            )
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, Ui.dp(this@MainActivity, 14f), 0, Ui.dp(this@MainActivity, 8f))
        }
        btnRow.addView(cancelBtn)
        val gap = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 8f), 1)
        }
        btnRow.addView(gap)
        btnRow.addView(exportBtn)
        col.addView(btnRow)

        dialog = AlertDialog.Builder(this)
            .setView(col)
            .setCancelable(true)
            .create()
        dialog.show()
    }

    private fun hasHevcEncoder(): Boolean = runCatching {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        list.codecInfos.any { mi ->
            mi.isEncoder && mi.supportedTypes.any {
                it.equals(android.media.MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)
            }
        }
    }.getOrDefault(false)

    private fun startExport(
        isVideo: Boolean,
        modeRendered: Boolean,
        quality: ExportQuality,
        codec: CodecPreference,
        imageFormat: ImageFormat
    ) {
        val media = current
        val snapshot = params
        exportCancelled.set(false)
        acquireWakeLock()
        // Rendered video export needs the hardware ENCODER; on several
        // Qualcomm OMX chips encoder init fails with NO_MEMORY while ExoPlayer
        // still holds a decoder instance — so free it for the export and
        // resume playback at the same position afterwards.
        var resumePos = 0L
        if (isVideo && modeRendered) {
            resumePos = preview?.releasePlayerForExport() ?: 0L
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 16f),
                Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 16f)
            )
        }
        val title = Ui.label(this, "Exporting…", 16f, UiColors.textHi, bold = true)
        col.addView(title)
        val pct = Ui.label(this, "0%", 13f, UiColors.accent, bold = true)
        col.addView(pct)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(UiColors.accent)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Ui.dp(this@MainActivity, 8f)
            ).apply { topMargin = Ui.dp(this@MainActivity, 10f) }
        }
        col.addView(bar)
        col.addView(
            Ui.hintText(this, "Keep the app open while exporting. Large files can take a while.")
                .apply { setPadding(0, Ui.dp(this@MainActivity, 10f), 0, 0) }
        )
        val cancelBtn = Ui.ghostButton(this, "Cancel export") { exportCancelled.set(true) }
        col.addView(cancelBtn.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 12f) }
        })

        val dialog = AlertDialog.Builder(this)
            .setView(col)
            .setCancelable(false)
            .create()
        dialog.show()

        fun onProgress(f: Float) {
            mainHandler.post {
                val v = (f.coerceIn(0f, 1f) * 1000).toInt()
                bar.progress = v
                pct.text = "${v / 10}%"
                title.text = if (exportCancelled.get()) "Cancelling…" else "Exporting…"
            }
        }

        executor.execute {
            try {
                if (isVideo && media is CurrentMedia.Video) {
                    if (modeRendered) {
                        val result = VideoExporter.exportRendered(
                            media.file, media.info, snapshot, quality, codec,
                            extraRotation = preview?.userRotationDeg() ?: 0,
                            crop = cropRect.copyOf(),
                            flipH = flipH,
                            flipV = flipV,
                            isCancelled = { exportCancelled.get() },
                            onProgress = ::onProgress
                        )
                        check(result.success && result.outputFile != null) { result.message }
                        val name = FilePublish.exportFileName("mp4")
                        val uri = FilePublish.publish(this, result.outputFile!!, name, true)
                        result.outputFile!!.delete()
                        mainHandler.post {
                            dialog.dismiss()
                            showExportSuccess(
                                title = "Video exported",
                                lines = listOf(
                                    name,
                                    "${result.modeLabel} · ${result.codecLabel}",
                                    "${result.width}×${result.height} · ${FormatUtils.formatBitrate(result.bitrateBps)}",
                                    if (result.audioIncluded) "Audio included (original where possible)"
                                    else "No audio track in output",
                                    result.message,
                                    "Saved to Movies/Unanamorphic · original untouched"
                                ),
                                shareUri = uri, mime = "video/mp4"
                            )
                        }
                    } else {
                        val result = VideoExporter.exportRemux(
                            media.file, media.info,
                            extraRotation = preview?.userRotationDeg() ?: 0,
                            isCancelled = { exportCancelled.get() },
                            onProgress = ::onProgress
                        )
                        check(result.success && result.outputFile != null) { result.message }
                        val name = FilePublish.exportFileName("mp4")
                        val uri = FilePublish.publish(this, result.outputFile!!, name, true)
                        result.outputFile!!.delete()
                        mainHandler.post {
                            dialog.dismiss()
                            showExportSuccess(
                                title = "Lossless copy complete",
                                lines = listOf(
                                    name,
                                    "Bit-identical stream copy — zero quality loss",
                                    "${result.width}×${result.height} · original codec",
                                    "Saved to Movies/Unanamorphic · original untouched"
                                ),
                                shareUri = uri, mime = "video/mp4"
                            )
                        }
                    }
                } else if (media is CurrentMedia.Image) {
                    val bmp = media.pattern ?: decodeFullBitmap(media.file!!)
                    val name = FilePublish.exportFileName(imageFormat.extension)
                    val temp = File(File(cacheDir, "exports").apply { mkdirs() }, name)
                    val result = if (imageFormat == ImageFormat.PNG16) {
                        ImageExporter.exportStudio16(
                            media.raw16, media.rawW, media.rawH, bmp, snapshot,
                            cropRect.copyOf(), preview?.userRotationDeg() ?: 0,
                            flipH, flipV, temp, ::onProgress
                        )
                    } else {
                        ImageExporter.exportImage(
                            bmp, snapshot, imageFormat, temp, ::onProgress,
                            extraRotation = preview?.userRotationDeg() ?: 0,
                            crop = cropRect.copyOf(),
                            flipH = flipH,
                            flipV = flipV
                        )
                    }
                    check(result.success && result.outputFile != null) { result.message }
                    val uri = FilePublish.publish(this, temp, name, false)
                    temp.delete()
                    if (media.pattern == null) bmp.recycle()
                    mainHandler.post {
                        dialog.dismiss()
                        showExportSuccess(
                            title = "Photo exported",
                            lines = listOf(
                                name,
                                "${result.width}×${result.height} · ${imageFormat.label}",
                                result.message,
                                "Saved to Pictures/Unanamorphic · original untouched"
                            ),
                            shareUri = uri,
                            mime = if (imageFormat == ImageFormat.JPEG) "image/jpeg" else "image/png"
                        )
                    }
                }
            } catch (c: VideoExporter.ExportCancelled) {
                mainHandler.post {
                    dialog.dismiss()
                    toast("Export cancelled")
                }
            } catch (t: Throwable) {
                android.util.Log.e("Export", "failed", t)
                lastExportError = (t.message ?: t.javaClass.simpleName)
                    .take(300) + " · " + t.javaClass.simpleName
                mainHandler.post {
                    dialog.dismiss()
                    showMessageDialog(
                        "Export failed",
                        (t.message ?: t.javaClass.simpleName) +
                            "\n\nTip: try H.264, the Bypass preset, or a shorter/smaller file."
                    )
                }
            } finally {
                releaseWakeLock()
                if (isVideo && modeRendered) {
                    mainHandler.post { preview?.rebindAfterExport(resumePos) }
                }
            }
        }
    }

    private fun showExportSuccess(title: String, lines: List<String>, shareUri: Uri, mime: String) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 12f),
                Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 4f)
            )
        }
        col.addView(Ui.label(this, title, 17f, UiColors.textHi, bold = true))
        for (line in lines) {
            col.addView(Ui.label(this, line, 13f, UiColors.textMid).apply {
                setPadding(0, Ui.dp(this@MainActivity, 3f), 0, 0)
            })
        }
        lateinit var dialog: AlertDialog
        val doneBtn = Ui.ghostButton(this, "Done") { dialog.dismiss() }
        val shareBtn = Ui.primaryButton(this, "Share") {
            shareUri(shareUri, mime)
            dialog.dismiss()
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, Ui.dp(this@MainActivity, 14f), 0, Ui.dp(this@MainActivity, 10f))
        }
        row.addView(doneBtn)
        val gap = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 8f), 1)
        }
        row.addView(gap)
        row.addView(shareBtn)
        col.addView(row)
        dialog = AlertDialog.Builder(this).setView(col).setCancelable(true).create()
        dialog.show()
    }

    // ------------------------------------------------- crash resilience
    /**
     * Records the last crash (if any) to a readable file and keeps the
     * previous handler in charge of the actual crash dialog. The report is
     * attached when the user taps "Share diagnostics" in the Lens tab —
     * this is how field crashes get fixed without a debugger attached.
     */
    private fun installCrashReporter() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val text = crashReportText(throwable)
                val dir = File(getExternalFilesDir(null) ?: filesDir, "crashes")
                    .apply { mkdirs() }
                File(dir, "last_crash.txt").writeText(text)
                runCatching { File(cacheDir, "last_crash.txt").writeText(text) }
                android.util.Log.e("CrashReporter", text)
            } catch (_: Throwable) {
                // Never throw from inside the crash handler itself.
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun crashReportText(throwable: Throwable): String = buildString {
        append("Unanamorphic crash report\n")
        append("Time: ${java.util.Date()}\n")
        append("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · API ${android.os.Build.VERSION.SDK_INT}\n")
        append("Native core: available=${NativeBridge.isAvailable} (${NativeBridge.version()})\n")
        append("--- stack trace ---\n")
        append(throwable.stackTraceToString())
    }

    private fun lastCrashFile(): File? {
        val external = getExternalFilesDir(null)?.let { File(it, "crashes/last_crash.txt") }
        if (external != null && external.exists()) return external
        val cached = File(cacheDir, "last_crash.txt")
        return if (cached.exists()) cached else null
    }

    private fun shareDiagnostics() {
        val crash = lastCrashFile()?.let { runCatching { it.readText() }.getOrNull() }
        val (dw, dh) = currentDisplayDims()
        val text = buildString {
            append("Unanamorphic diagnostics\n")
            append("Version: 1.2.0\n")
            append("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android API ${android.os.Build.VERSION.SDK_INT}\n")
            append("GPU renderer: ${preview?.glRenderer ?: "n/a"}\n")
            append("Render engine: ${preview?.statusText ?: "n/a"}\n")
            append("Native C++ core: available=${NativeBridge.isAvailable} (${NativeBridge.version()})\n")
            append("Loaded media: $current · display ${dw}x$dh\n")
            append("Lens: squeeze=${params.squeeze} mode=${params.squeezeMode} target=${params.targetAspect}\n")
            append("Last export error: ${lastExportError ?: "none"}\n")
            if (crash.isNullOrBlank()) {
                append("\nNo crash has been recorded on this device.\n")
            } else {
                append("\n--- LAST CRASH ---\n")
                append(crash.take(6000))
            }
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Unanamorphic diagnostics")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(intent, "Share diagnostics")) }
            .onFailure { toast("No app available to share to") }
    }

    private fun shareUri(uri: Uri, mime: String) {
        val shareable: Uri = if (uri.scheme == "file") {
            val f = File(uri.path ?: "")
            runCatching {
                FileProvider.getUriForFile(this, "$packageName.provider", f)
            }.getOrDefault(uri)
        } else {
            uri
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, shareable)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, "Share export")) }
            .onFailure { toast("No app available to share to") }
    }

    private fun showMessageDialog(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    // -------------------------------------------------------------- utilities
    private fun showLoading(text: String) {
        loadingLabel.text = text
        loadingOverlay.visibility = View.VISIBLE
    }

    private fun hideLoading() {
        loadingOverlay.visibility = View.GONE
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "Unanamorphic:Export"
            ).apply { acquire(30 * 60 * 1000L) }
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun prefs() = getSharedPreferences("unanamorphic", MODE_PRIVATE)

    private fun loadPrefs() {
        val p = prefs()
        // v2 key: v1.5 changed the DEFAULTS (squeeze 1.0 = no stretch, softer
        // look, denoise on). Stale v1 strings carried the old squeezed/washed
        // defaults, so they are deliberately not migrated.
        params = LensParams.fromStorageString(p.getString("params_v2", null))
        try {
            val arr = JSONArray(p.getString("custom_presets_v1", "[]") ?: "[]")
            customPresets.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                if (name.isEmpty()) continue
                customPresets.add(
                    LensPreset(name, "Custom",
                        LensParams.fromStorageString(o.optString("params", "")))
                )
            }
        } catch (t: Throwable) {
            customPresets.clear()
        }
    }

    private fun savePrefs() {
        prefs().edit().putString("params_v2", params.toStorageString()).apply()
    }

    private fun saveCustomPresets() {
        val arr = JSONArray()
        for (preset in customPresets) {
            arr.put(
                JSONObject()
                    .put("name", preset.name)
                    .put("params", preset.params.toStorageString())
            )
        }
        prefs().edit().putString("custom_presets_v1", arr.toString()).apply()
    }
}

/** Two/three-option segmented control used for lens direction. */
private class SegControl(
    context: android.content.Context,
    labels: List<String>,
    private val onSelect: (Int) -> Unit
) : LinearLayout(context) {

    private val buttons = mutableListOf<TextView>()
    var selected: Int = 0
        private set

    init {
        orientation = HORIZONTAL
        background = Ui.glassBg(UiColors.panelLight, UiColors.stroke, 10f, context)
        setPadding(Ui.dp(context, 4f), Ui.dp(context, 4f), Ui.dp(context, 4f), Ui.dp(context, 4f))
        labels.forEachIndexed { idx, label ->
            val btn = TextView(context).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(
                    Ui.dp(context, 10f), Ui.dp(context, 8f),
                    Ui.dp(context, 10f), Ui.dp(context, 8f)
                )
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { select(idx, fire = true) }
            }
            buttons.add(btn)
            addView(btn)
        }
        select(0, fire = false)
    }

    fun select(idx: Int, fire: Boolean = true) {
        selected = idx
        buttons.forEachIndexed { j, btn ->
            val sel = j == idx
            btn.background = if (sel) {
                Ui.glassBg(UiColors.accent, null, 7f, context)
            } else {
                Ui.glassBg(UiColors.panelLight, null, 7f, context)
            }
            btn.setTextColor(
                if (sel) android.graphics.Color.rgb(6, 12, 20) else UiColors.textMid
            )
        }
        if (fire) onSelect(idx)
    }
}
