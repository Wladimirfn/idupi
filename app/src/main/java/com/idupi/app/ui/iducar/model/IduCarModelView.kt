package com.idupi.app.ui.iducar.model

import android.app.ActivityManager
import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.TransformManager
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.idupi.app.data.vehicle.IduCarCarHealth
import com.idupi.app.data.vehicle.IduCarCarSeverity
import com.idupi.app.data.vehicle.IduCarCarZone
import com.idupi.app.data.vehicle.IduCarGlbValidation
import com.idupi.app.data.vehicle.IduCarGlbValidator
import com.idupi.app.data.vehicle.IduCarPaint
import com.idupi.app.ui.iducar.CockpitPalette
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface IduCarModelState {
    data object Loading : IduCarModelState
    data object Ready : IduCarModelState
    data object Failed : IduCarModelState
}

data class IduCarProjectedAnchor(
    val zone: IduCarCarZone,
    val point: IduCarScreenPoint,
)

/** R8b: the parked-car drag a stage-level gesture forwards to the renderer. */
internal interface IduCarModelDragTarget {
    fun onModelDragStart()
    fun onModelDrag(deltaXPx: Float)
    fun onModelDragEnd()
}

/**
 * R8b: the bridge between the stage that owns the drag gesture and the
 * controller that turns the car. The stage sets [target] while the model view
 * is composed; the gesture reads it when a touch starts.
 */
internal class IduCarStageDrag {
    @Volatile
    var target: IduCarModelDragTarget? = null
}

/**
 * R8b: one horizontal drag detector for the parked car, attached to the stage
 * Box that wraps the model surface and its overlays.
 *
 * R8 put the detector on the AndroidView node itself. In projection the model
 * is a TextureView inside the interop host: that host dispatches the touch
 * stream on its own, and a Compose detector on the same node never qualified
 * the slop, so `onModelDragStart` did not run on the DHU. An ancestor gesture
 * claiming in [PointerEventPass.Initial] sees every event on the way down,
 * before the interop host and before any child.
 *
 * It claims only after the horizontal touch slop, so taps on the chips, the
 * markers and the voice dock still reach them, and it yields the dock band
 * ([dockTopPx]) so the dock keeps its swipe-to-cancel gesture.
 */
internal fun Modifier.iduCarStageDrag(
    drag: IduCarStageDrag,
    dockTopPx: () -> Float,
): Modifier = pointerInput(drag) {
    awaitEachGesture {
        val down = awaitFirstDown(
            requireUnconsumed = false,
            pass = PointerEventPass.Initial,
        )
        val target = drag.target ?: return@awaitEachGesture
        if (down.position.y >= dockTopPx()) return@awaitEachGesture
        var dragging = false
        var lastX = down.position.x
        // A cancelled gesture must still end the drag, or the pacer would stay
        // at the 30 fps drag pace for good.
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (!dragging) {
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (abs(dx) > viewConfiguration.touchSlop && abs(dx) > abs(dy)) {
                        dragging = true
                        target.onModelDragStart()
                        target.onModelDrag(dx)
                        lastX = change.position.x
                        change.consume()
                    }
                } else {
                    val step = change.position.x - lastX
                    lastX = change.position.x
                    if (step != 0f) {
                        target.onModelDrag(step)
                        change.consume()
                    }
                }
            }
        } finally {
            if (dragging) target.onModelDragEnd()
        }
    }
}

/**
 * A5 model surface. It hosts a TextureView in projection and a SurfaceView on
 * the phone; [IduCarModelController] owns Filament on one render thread. While
 * loading, or on any failure, [fallback] (the A3 Canvas car) stays visible.
 */
@Composable
internal fun IduCarModelView(
    modelPath: String,
    modelVersion: Long = 0L,
    projectedCarDisplay: Boolean,
    nightMode: Boolean,
    speedKmh: Float?,
    health: IduCarCarHealth,
    palette: CockpitPalette,
    modifier: Modifier = Modifier,
    paint: IduCarPaint = IduCarPaint.SILVER,
    loadingText: String? = null,
    failedText: String? = null,
    /** R8b: when the cockpit stage owns the drag gesture, it passes its bridge here. */
    modelDragTarget: IduCarStageDrag? = null,
    fallback: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val container = remember(modelPath, modelVersion, projectedCarDisplay) { FrameLayout(context) }
    val controller = remember(modelPath, modelVersion, projectedCarDisplay) {
        IduCarModelController(
            context = context,
            container = container,
            modelPath = modelPath,
            projected = projectedCarDisplay,
            background = palette.surface,
        )
    }
    val state by controller.state.collectAsState()
    val anchors by controller.anchors.collectAsState()
    // The settings preview has no cockpit stage, so it keeps its own stage drag.
    val stageDrag = modelDragTarget ?: remember { IduCarStageDrag() }

    DisposableEffect(controller, stageDrag) {
        controller.start()
        stageDrag.target = controller
        onDispose {
            if (stageDrag.target === controller) stageDrag.target = null
            controller.dispose()
        }
    }
    LaunchedEffect(controller, nightMode) { controller.nightMode = nightMode }
    LaunchedEffect(controller, speedKmh) { controller.speedKmh = speedKmh }
    LaunchedEffect(controller, health) { controller.health = health }
    LaunchedEffect(controller, paint) { controller.paint = paint }

    Box(
        modifier = if (modelDragTarget == null) {
            modifier.iduCarStageDrag(stageDrag) { Float.MAX_VALUE }
        } else {
            modifier
        },
    ) {
        AndroidView(
            factory = { container },
            modifier = Modifier
                .fillMaxSize()
                .alpha(if (state is IduCarModelState.Ready) 1f else 0f),
        )
        when (val current = state) {
            IduCarModelState.Ready -> IduCarAlertMarkers(
                anchors = anchors,
                health = health,
                palette = palette,
                modifier = Modifier.fillMaxSize(),
            )
            IduCarModelState.Loading -> {
                val text = loadingText
                if (text != null) {
                    ModelStatusText(text, palette)
                } else {
                    fallback()
                }
            }
            IduCarModelState.Failed -> {
                val text = failedText
                if (text != null) {
                    ModelStatusText(text, palette)
                } else {
                    fallback()
                }
            }
        }
    }
}

/** Opaque enough to cover the SurfaceView hole while there is no frame yet. */
@Composable
private fun ModelStatusText(text: String, palette: CockpitPalette) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.surface),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = palette.textSecondary,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@Composable
private fun IduCarAlertMarkers(
    anchors: List<IduCarProjectedAnchor>,
    health: IduCarCarHealth,
    palette: CockpitPalette,
    modifier: Modifier = Modifier,
) {
    // R8: the alert halo is static. The old infinite pulse kept Compose
    // recomposing every frame while the car was parked, which is exactly the
    // idle cost this task removes; the ring and the radial glow still read at
    // a glance.
    Canvas(modifier = modifier) {
        anchors.forEach { anchor ->
            val severity = health.severity(anchor.zone)
            if (severity == IduCarCarSeverity.OK) return@forEach
            val color = if (severity == IduCarCarSeverity.DANGER) palette.danger else palette.warning
            val center = Offset(anchor.point.x, anchor.point.y)
            val radius = 13.dp.toPx()
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = 0.40f), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
            drawCircle(
                color = color.copy(alpha = 0.9f),
                radius = 2.5.dp.toPx(),
                center = center,
            )
            drawCircle(
                color = color.copy(alpha = 0.55f),
                radius = radius * 0.55f,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

/**
 * Filament lives entirely on [renderThread]. The controller is created on the
 * UI thread but never touches Filament there; surface and size events are
 * posted to the render thread.
 */
internal class IduCarModelController(
    private val context: Context,
    private val container: FrameLayout,
    private val modelPath: String,
    private val projected: Boolean,
    private val background: Color,
) : IduCarModelDragTarget {
    private val _state = MutableStateFlow<IduCarModelState>(IduCarModelState.Loading)
    val state: StateFlow<IduCarModelState> = _state.asStateFlow()
    private val _anchors = MutableStateFlow<List<IduCarProjectedAnchor>>(emptyList())
    val anchors: StateFlow<List<IduCarProjectedAnchor>> = _anchors.asStateFlow()

    @Volatile
    var speedKmh: Float? = null
        set(value) {
            field = value
            invalidate()
        }

    @Volatile
    var nightMode: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** Health only feeds the Compose alert markers, so it does not dirty the 3D scene. */
    @Volatile
    var health: IduCarCarHealth = IduCarCarHealth()

    @Volatile
    var paint: IduCarPaint = IduCarPaint.SILVER
        set(value) {
            field = value
            invalidate()
        }

    /** Debug-only speed override; always null in release builds. */
    @Volatile
    private var driveDebugKmh: Float? = null

    private val driveDebugHook = IduCarDriveDebugHook(context) { speed ->
        driveDebugKmh = speed
        invalidate()
    }

    private var surfaceView: SurfaceView? = null
    private var textureView: TextureView? = null
    private var renderThread: HandlerThread? = null
    private var handler: Handler? = null
    private var disposed = false
    private var started = false

    private val loadExecutor = Executors.newSingleThreadExecutor()

    fun start() {
        if (started) return
        started = true
        driveDebugHook.start()
        if (!supportsGles3(context)) {
            Log.w(TAG, "GLES3 is not advertised; using the Canvas fallback")
            setState(IduCarModelState.Failed)
            return
        }
        val view = if (projected) {
            TextureView(context).apply {
                isOpaque = false
                surfaceTextureListener = textureListener
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            }.also { textureView = it }
        } else {
            SurfaceView(context).apply {
                holder.addCallback(surfaceHolderCallback)
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            }.also { surfaceView = it }
        }
        container.addView(view)

        renderThread = HandlerThread("IduCarModel").also { it.start() }
        handler = Handler(renderThread!!.looper)
        handler!!.post { initEngine() }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        driveDebugHook.stop()
        handler?.post { releaseAll() }
        renderThread?.quitSafely()
        container.removeAllViews()
        loadExecutor.shutdown()
    }

    private val textureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            val wrapper = Surface(surface)
            handler?.post { attachSurface(wrapper, width, height, releaseSurface = true) }
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            handler?.post { resizeSurface(width, height) }
        }

        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            handler?.post { detachSurface() }
            return true
        }

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    }

    private val surfaceHolderCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            val surface = holder.surface
            val view = surfaceView ?: return
            handler?.post { attachSurface(surface, view.width, view.height, releaseSurface = false) }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            handler?.post { resizeSurface(width, height) }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            handler?.post { detachSurface() }
        }
    }

    // --- render thread only -------------------------------------------------

    private var engine: Engine? = null
    private var renderer: Renderer? = null
    private var scene: Scene? = null
    private var view: View? = null
    private var camera: Camera? = null
    private var swapChain: SwapChain? = null
    private var indirectLight: IndirectLight? = null
    private var sunEntity: Int = 0
    private var materialProvider: UbershaderProvider? = null
    private var assetLoader: AssetLoader? = null
    private var resourceLoader: ResourceLoader? = null
    private var asset: FilamentAsset? = null
    private var widthPx = 1
    private var heightPx = 1
    private var assetLoaded = false
    private var firstFrameRendered = false
    private var sourceReleased = false
    private var loadStartedNanos = 0L
    private var failed = false
    private var ownedSurface: Surface? = null
    private var lastFrameNanos = 0L
    private var turntableAngle = 0f
    private var wheelAngle = 0f
    private var driveMode = IduCarDriveScene.Mode.PARKED
    private var driveBlend = 0f
    private var dashScroll = 0f
    private var roadRenderer: IduCarRoadRenderer? = null
    private var chaseAzimuth = 180f
    private var parkedFraming = IduCarDriveScene.parkedFraming(1f, 1f)
    private var sceneLength = TARGET_LENGTH
    private var sceneHeight = TARGET_LENGTH * 0.42f
    private var driveFlipped = false
    private var emissiveNight = false
    private var appliedPaint: IduCarPaint? = null
    private val paintInstances = mutableListOf<MaterialInstance>()
    private var spinEntities: List<Int> = emptyList()
    private val spinBaseMatrices = mutableMapOf<Int, FloatArray>()
    private val lightInstances = mutableMapOf<IduCarLampGlow, MutableList<MaterialInstance>>()
    private val baseAnchors = mutableListOf<Pair<IduCarCarZone, FloatArray>>()
    private var pivotScale = 1f
    private var pivotCenter = floatArrayOf(0f, 0f, 0f)
    private var pivotMatrix = identityMatrix()
    private var lastAnchorPublishNanos = 0L
    private var choreographer: Choreographer? = null

    // R8 pacing. [dirty] is written from the UI thread when a state changes and
    // consumed by the render thread when it paints; the rest is render-thread
    // only. Drag events arrive on the UI thread and are posted to [handler].
    @Volatile
    private var dirty = true
    private var framesRendered = 0L
    private var framesSkipped = 0L
    private var lastPacingLogNanos = 0L
    private var dragActive = false
    private var pendingDragPx = 0f
    private var inertiaVelocity = 0f
    private var lastDragNanos = 0L
    private var dragVelocityDps = 0f

    private fun initEngine() {
        try {
            // Without filament-utils nothing loads the JNI libraries for us;
            // Engine.create() otherwise fails with "No implementation found".
            com.google.android.filament.Filament.init()
            com.google.android.filament.gltfio.Gltfio.init()
            // GLES is the best-tested backend for this renderer; fall back to
            // Filament's default only if OpenGL is unavailable.
            val created = runCatching {
                Engine.create(Engine.Backend.OPENGL)
            }.getOrElse {
                Log.w(TAG, "OpenGL backend unavailable; trying the default", it)
                Engine.create()
            }
            engine = created
            renderer = created.createRenderer()
            val scene = created.createScene()
            this.scene = scene
            val view = created.createView()
            this.view = view
            view.scene = scene
            val cameraEntity = EntityManager.get().create()
            val camera = created.createCamera(cameraEntity)
            this.camera = camera
            // Filament's physical default ("sunny 16"); every light below is
            // sized against it, so both screens share one exposure.
            camera.setExposure(16f, 1f / 125f, 100f)
            view.camera = camera
            view.antiAliasing = View.AntiAliasing.FXAA
            // No bloom: it turned chrome highlights into neon halos.
            view.bloomOptions = View.BloomOptions().apply { enabled = false }
            view.colorGrading = ColorGrading.Builder()
                .toneMapper(ToneMapper.PBRNeutral())
                .build(created)
            view.renderQuality = View.RenderQuality().apply {
                hdrColorBuffer = View.QualityLevel.LOW
            }

            // Studio lighting: soft boxes overhead and on both sides come from
            // the environment; one weak key light from above adds shape.
            indirectLight = IduCarStudioEnvironment.create(created, STUDIO_INTENSITY)
            scene.indirectLight = indirectLight
            sunEntity = EntityManager.get().create()
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(1f, 0.98f, 0.95f)
                .intensity(KEY_LIGHT_LUX)
                .direction(-0.2f, -1f, -0.25f)
                .castShadows(false)
                .build(created, sunEntity)
            scene.addEntity(sunEntity)

            materialProvider = UbershaderProvider(created)
            assetLoader = AssetLoader(created, materialProvider!!, EntityManager.get())
            resourceLoader = ResourceLoader(created)
            choreographer = Choreographer.getInstance()
            lastFrameNanos = System.nanoTime()
            lastPacingLogNanos = lastFrameNanos
            choreographer?.postFrameCallback(frameCallback)

            loadExecutor.execute {
                val bytes = runCatching { File(modelPath).readBytes() }.getOrNull()
                handler?.post {
                    if (bytes == null) {
                        fail("model file is missing")
                    } else {
                        loadAsset(bytes)
                    }
                }
            }
        } catch (error: Throwable) {
            fail("engine init failed: ${error.message}")
        }
    }

    private fun loadAsset(bytes: ByteArray) {
        try {
            val engine = engine ?: return
            val loader = assetLoader ?: return
            // gltfio parses through JNI: the buffer must be direct.
            val direct = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            direct.put(bytes)
            direct.rewind()
            val asset = loader.createAsset(direct)
                ?: return fail("gltfio could not parse the model (null asset)")
            this.asset = asset
            val scene = scene ?: return
            scene.addEntities(asset.entities)
            loadStartedNanos = System.nanoTime()
            resourceLoader?.asyncBeginLoad(asset)

            val box = asset.boundingBox
            if (box.isEmpty) return fail("model has an empty bounding box")
            pivotScale = TARGET_LENGTH / max(0.0001f, box.halfExtentZ * 2f)
            pivotCenter = floatArrayOf(box.centerX, box.centerY - box.halfExtentY, box.centerZ)
            // Which way the nose points is read in the asset's own space, before
            // [applyPivot] rewrites the root with the scale and re-centring. The
            // bounding box and every entity transform are in that space, so the
            // lamp and the car centre are comparable there.
            val forward = IduCarDriveScene.forwardSign(
                box.centerZ,
                listOf(noseZ(asset, engine, box.centerZ)),
            )
            // R8: the car rests in the side profile that shows the driver-side
            // flank, or wherever the owner last dragged it this session. No
            // turntable spin: the pivot only moves when a drag or the driving
            // blend changes it.
            turntableAngle = rememberedAngle() ?: IduCarDriveScene.parkedCarAngle(forward)
            applyPivot(turntableAngle)
            frameCamera(box, pivotScale)
            configureDriveScene(box, forward)

            fun addAnchor(zone: IduCarCarZone, x: Float, y: Float, z: Float) {
                baseAnchors += zone to floatArrayOf(x, y, z)
            }
            addAnchor(
                IduCarCarZone.ENGINE,
                box.centerX,
                box.centerY + box.halfExtentY * 0.25f,
                box.centerZ + box.halfExtentZ,
            )
            addAnchor(
                IduCarCarZone.BATTERY,
                box.centerX + box.halfExtentX * 0.65f,
                box.centerY,
                box.centerZ + box.halfExtentZ,
            )
            addAnchor(
                IduCarCarZone.COOLANT,
                box.centerX - box.halfExtentX * 0.65f,
                box.centerY,
                box.centerZ + box.halfExtentZ,
            )
            val tm = engine.transformManager
            listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr").forEach { name ->
                val entity = asset.getFirstEntityByName(name)
                if (entity != 0) {
                    val instance = tm.getInstance(entity)
                    if (instance != 0) {
                        val world = tm.getWorldTransform(instance, FloatArray(16))
                        addAnchor(IduCarCarZone.TYRES, world[12], world[13], world[14])
                    }
                }
            }

            // Keep entities, not transform instances: Filament may reorder its
            // transform components, so a cached instance can later point at
            // another node (a mirror or the antenna then jumps to a wheel hub).
            spinEntities = listOf("spin_fl", "spin_fr", "spin_rl", "spin_rr")
                .map { name -> asset.getFirstEntityByName(name) }
                .filter { entity -> entity != 0 && tm.getInstance(entity) != 0 }
            spinBaseMatrices.clear()
            spinEntities.forEach { entity ->
                spinBaseMatrices[entity] = tm.getTransform(tm.getInstance(entity), FloatArray(16))
            }

            buildLightInstances(asset, engine)
            clearBodyEmissive(asset, engine)
            buildPaintInstances(asset, engine)
            applyPaint(paint)
            val hidden = hideNonModelRenderables(asset, engine)
            assetLoaded = true
            applyEmissive(nightMode)
            // The first ready frame still has to render, even from the idle pace.
            invalidate()
            val triangles = runCatching {
                (IduCarGlbValidator.inspect(bytes) as? IduCarGlbValidation.Valid)?.triangles
            }.getOrNull()
            Log.i(
                TAG,
                "model ready: tris=$triangles hidden=$hidden bbox=${box.halfExtentX * 2f}x" +
                    "${box.halfExtentY * 2f}x${box.halfExtentZ * 2f} scale=$pivotScale",
            )
        } catch (error: Throwable) {
            fail("asset load failed: ${error.message}")
        }
    }

    /**
     * Hides baked decal/shadow sheets and showroom planes that some imported
     * GLBs ship inside the car. The rules are geometric, so they also clean
     * models imported before the pipeline learned to drop these primitives:
     *  - a flat renderable whose longest axis spans >=96% of the car length;
     *  - a flat renderable at least 6x larger than the median car part;
     *  - a flat renderable lying entirely below the body, under the wheels.
     */
    private fun hideNonModelRenderables(asset: FilamentAsset, engine: Engine): Int {
        val rm = engine.renderableManager
        val tm = engine.transformManager
        val world = FloatArray(16)
        val corners = arrayOf(
            floatArrayOf(-1f, -1f, -1f),
            floatArrayOf(1f, -1f, -1f),
            floatArrayOf(-1f, 1f, -1f),
            floatArrayOf(1f, 1f, -1f),
            floatArrayOf(-1f, -1f, 1f),
            floatArrayOf(1f, -1f, 1f),
            floatArrayOf(-1f, 1f, 1f),
            floatArrayOf(1f, 1f, 1f),
        )
        var carMinX = Float.MAX_VALUE
        var carMinY = Float.MAX_VALUE
        var carMinZ = Float.MAX_VALUE
        var carMaxX = -Float.MAX_VALUE
        var carMaxY = -Float.MAX_VALUE
        var carMaxZ = -Float.MAX_VALUE
        val boxes = mutableListOf<Pair<Int, FloatArray>>()
        val nameByRenderable = mutableMapOf<Int, String>()
        asset.renderableEntities.forEach { entity ->
            val ri = rm.getInstance(entity)
            if (ri == 0) return@forEach
            val instance = tm.getInstance(entity)
            if (instance == 0) return@forEach
            tm.getWorldTransform(instance, world)
            val box = rm.getAxisAlignedBoundingBox(ri)
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            for (corner in corners) {
                val x = box.centerX + corner[0] * box.halfExtentX
                val y = box.centerY + corner[1] * box.halfExtentY
                val z = box.centerZ + corner[2] * box.halfExtentZ
                val wx = world[0] * x + world[4] * y + world[8] * z + world[12]
                val wy = world[1] * x + world[5] * y + world[9] * z + world[13]
                val wz = world[2] * x + world[6] * y + world[10] * z + world[14]
                minX = min(minX, wx)
                minY = min(minY, wy)
                minZ = min(minZ, wz)
                maxX = max(maxX, wx)
                maxY = max(maxY, wy)
                maxZ = max(maxZ, wz)
            }
            val bounds = floatArrayOf(minX, minY, minZ, maxX, maxY, maxZ)
            boxes += ri to bounds
            nameByRenderable[ri] = asset.getName(entity)
            carMinX = min(carMinX, minX)
            carMinY = min(carMinY, minY)
            carMinZ = min(carMinZ, minZ)
            carMaxX = max(carMaxX, maxX)
            carMaxY = max(carMaxY, maxY)
            carMaxZ = max(carMaxZ, maxZ)
        }
        if (boxes.isEmpty()) return 0

        val dims = boxes.map { b ->
            floatArrayOf(b.second[3] - b.second[0], b.second[4] - b.second[1], b.second[5] - b.second[2])
        }
        val maxDims = dims.map { d -> max(d[0], max(d[1], d[2])) }
        val carMaxDim = max(carMaxX - carMinX, max(carMaxY - carMinY, carMaxZ - carMinZ))
        val median = run {
            val sorted = maxDims.sorted()
            sorted[sorted.size / 2]
        }
        // Body bbox: only non-flat renderables, so sheets do not define it.
        var bodyMinY = Float.MAX_VALUE
        var bodyMaxY = -Float.MAX_VALUE
        val nonFlat = boxes.indices.filter { i ->
            val d = dims[i]
            min(d[0], min(d[1], d[2])) > maxDims[i] * 0.05f
        }
        if (nonFlat.isEmpty()) {
            bodyMinY = carMinY
            bodyMaxY = carMaxY
        } else {
            nonFlat.forEach { i ->
                bodyMinY = min(bodyMinY, boxes[i].second[1])
                bodyMaxY = max(bodyMaxY, boxes[i].second[4])
            }
        }
        val bodyHeight = max(0.001f, bodyMaxY - bodyMinY)

        var hidden = 0
        boxes.forEach { (ri, b) ->
            val dx = b[3] - b[0]
            val dy = b[4] - b[1]
            val dz = b[5] - b[2]
            val maxD = max(dx, max(dy, dz))
            val minD = min(dx, min(dy, dz))
            val flat = minD <= maxD * 0.05f
            if (!flat) return@forEach
            // Lenses and bulbs can be long and thin but are real car parts.
            if (nameByRenderable[ri]?.startsWith("light_") == true) return@forEach
            val spansCar = maxD >= carMaxDim * 0.96f
            val huge = maxD >= median * 6f
            val belowBody = b[4] <= bodyMinY + bodyHeight * 0.02f
            if (spansCar || huge || belowBody) {
                rm.setLayerMask(ri, 0xFF, 0)
                hidden++
            }
        }
        return hidden
    }

    private fun buildLightInstances(asset: FilamentAsset, engine: Engine) {
        val renderables = engine.renderableManager
        val prefixes = listOf("light_head_", "light_fog_", "light_brake_")
        // gltfio shares one MaterialInstance per glTF material, so a lens
        // material may also be used by body parts. Only instances used
        // exclusively by light_* renderables may glow; otherwise turning the
        // headlights on would light up every chrome rim and window frame.
        val usedOutsideLights = mutableSetOf<Long>()
        asset.renderableEntities.forEach { entity ->
            if (asset.getName(entity).orEmpty().startsWith("light_")) return@forEach
            val instance = renderables.getInstance(entity)
            if (instance == 0) return@forEach
            for (primitive in 0 until renderables.getPrimitiveCount(instance)) {
                usedOutsideLights += renderables.getMaterialInstanceAt(instance, primitive).nativeObject
            }
        }
        val assigned = mutableSetOf<Long>()
        prefixes.forEach { prefix ->
            val group = prefix.removePrefix("light_").removeSuffix("_")
            asset.getEntitiesByPrefix(prefix).forEach { entity ->
                // Only the lens/bulb pieces glow; the chrome/metal housing stays.
                // Match on the part of the name after the prefix: the prefix
                // itself contains "light" and would match every piece.
                val name = asset.getName(entity).orEmpty().lowercase().removePrefix(prefix)
                val emissivePart = LENS_KEYWORDS.any { name.contains(it) }
                if (!emissivePart) return@forEach
                val instance = renderables.getInstance(entity)
                if (instance == 0) return@forEach
                for (primitive in 0 until renderables.getPrimitiveCount(instance)) {
                    val material = renderables.getMaterialInstanceAt(instance, primitive)
                    if (material.nativeObject in usedOutsideLights) continue
                    // One glTF material is one shared instance: classify it once.
                    if (!assigned.add(material.nativeObject)) continue
                    val materialName = runCatching { material.name }.getOrNull().orEmpty()
                    val glow = IduCarLampPolicy.glow(group, materialName)
                    if (glow == IduCarLampGlow.OFF) continue
                    lightInstances.getOrPut(glow) { mutableListOf() }.add(material)
                }
            }
        }
        Log.i(TAG, "lamps: " + lightInstances.entries.joinToString { (glow, list) -> "$glow=${list.size}" })
    }

    /** Material instances of the body paint: every material named "*paint*". */
    private fun buildPaintInstances(asset: FilamentAsset, engine: Engine) {
        val renderables = engine.renderableManager
        val seen = mutableSetOf<Long>()
        paintInstances.clear()
        asset.renderableEntities.forEach { entity ->
            val instance = renderables.getInstance(entity)
            if (instance == 0) return@forEach
            for (primitive in 0 until renderables.getPrimitiveCount(instance)) {
                val material = renderables.getMaterialInstanceAt(instance, primitive)
                val name = runCatching { material.name }.getOrNull().orEmpty()
                if (!name.contains("paint", ignoreCase = true)) continue
                if (seen.add(material.nativeObject)) paintInstances += material
            }
        }
        Log.i(TAG, "paint materials: ${paintInstances.size}")
    }

    private fun applyPaint(paint: IduCarPaint) {
        appliedPaint = paint
        val color = paint.baseColor
        paintInstances.forEach { instance ->
            runCatching {
                val material = instance.material
                if (material.hasParameter("baseColorFactor")) {
                    instance.setParameter("baseColorFactor", color[0], color[1], color[2], 1f)
                }
                if (material.hasParameter("metallicFactor")) {
                    instance.setParameter("metallicFactor", paint.metallic)
                }
                if (material.hasParameter("roughnessFactor")) {
                    instance.setParameter("roughnessFactor", paint.roughness)
                }
            }
        }
    }

    /**
     * Car paint, trim and decals must never glow: some exports ship decal
     * atlases with a white emissive factor, which reads as neon in Filament.
     * Lights are handled separately by [applyEmissive].
     */
    private fun clearBodyEmissive(asset: FilamentAsset, engine: Engine) {
        val renderables = engine.renderableManager
        val lightMaterials = lightInstances.values.flatten().map { it.nativeObject }.toSet()
        asset.renderableEntities.forEach { entity ->
            val instance = renderables.getInstance(entity)
            if (instance == 0) return@forEach
            for (primitive in 0 until renderables.getPrimitiveCount(instance)) {
                val material = renderables.getMaterialInstanceAt(instance, primitive)
                if (material.nativeObject in lightMaterials) continue
                runCatching {
                    if (material.material.hasParameter("emissiveFactor")) {
                        material.setParameter("emissiveFactor", 0f, 0f, 0f)
                    }
                }
            }
        }
    }

    private fun applyEmissive(night: Boolean) {
        emissiveNight = night
        lightInstances.keys.forEach { glow ->
            applyEmissiveFor(glow, IduCarLampPolicy.emissive(glow, lightsOn = night))
        }
    }

    private fun applyEmissiveFor(glow: IduCarLampGlow, factor: FloatArray) {
        lightInstances[glow]?.forEach { instance ->
            runCatching {
                val material: Material = instance.material
                if (material.hasParameter("emissiveFactor")) {
                    instance.setParameter("emissiveFactor", factor[0], factor[1], factor[2])
                }
                if (material.hasParameter("emissiveStrength")) {
                    instance.setParameter("emissiveStrength", if (factor.any { it > 0f }) 2.5f else 0f)
                }
            }
        }
    }

    private fun frameCamera(box: Box, scale: Float) {
        val camera = camera ?: return
        val length = box.halfExtentZ * 2f * scale
        val height = box.halfExtentY * 2f * scale
        // Aim below the car so it sits high in the frame: the stage's bottom
        // controls overlap the lower part of the view.
        val eye = doubleArrayOf(
            length * 0.66,
            height * 0.75 + length * 0.23,
            length * 1.24,
        )
        camera.lookAt(
            eye[0], eye[1], eye[2],
            0.0, -height * 0.12, 0.0,
            0.0, 1.0, 0.0,
        )
        camera.setProjection(
            40.0,
            widthPx.toDouble() / max(1, heightPx).toDouble(),
            0.05,
            length * 12.0,
            Camera.Fov.VERTICAL,
        )
    }

    /** Places the camera on the blend between the turntable and chase views. */
    private fun frameDriveScene(blend: Float) {
        val camera = camera ?: return
        // [IduCarDriveScene.framing] eases the raw blend itself, so it must get
        // the raw blend and not the eased one (which would smooth it twice).
        val framing = if (blend <= 0f) {
            parkedFraming
        } else {
            IduCarDriveScene.framing(blend, sceneLength, sceneHeight, chaseAzimuth)
        }
        camera.lookAt(
            framing.eyeX.toDouble(), framing.eyeY.toDouble(), framing.eyeZ.toDouble(),
            framing.targetX.toDouble(), framing.targetY.toDouble(), framing.targetZ.toDouble(),
            0.0, 1.0, 0.0,
        )
    }

    /**
     * Prepares the two framings the driving scene blends between, from the
     * model's [forward] sign along Z (+1 when the nose is at +Z). The road and
     * the chase camera are both authored in chase space, so a model facing -Z
     * gets the road turned around to keep it running away from the camera.
     */
    private fun configureDriveScene(box: Box, forward: Float) {
        val engine = engine ?: return
        sceneLength = box.halfExtentZ * 2f * pivotScale
        sceneHeight = box.halfExtentY * 2f * pivotScale
        chaseAzimuth = IduCarDriveScene.chaseAzimuth(forward)
        driveFlipped = forward < 0f
        parkedFraming = IduCarDriveScene.parkedFraming(sceneLength, sceneHeight)
        buildRoad(engine)
        Log.i(
            TAG,
            "drive scene: forward=$forward azimuth=$chaseAzimuth flipped=$driveFlipped",
        )
    }

    /** Builds the procedural road; a provider without an unlit variant leaves it off. */
    private fun buildRoad(engine: Engine) {
        if (roadRenderer != null) return
        val provider = materialProvider ?: return
        val scene = scene ?: return
        val renderer = IduCarRoadRenderer(engine, provider, scene)
        if (renderer.create()) {
            // Parked is the default mode, so the road starts fully transparent:
            // the turntable stage must look exactly as it did before R5.
            renderer.hide()
            roadRenderer = renderer
            Log.i(TAG, "road ready: ${IduCarRoadGeometry.asphaltQuads().size} quads + " +
                "${IduCarRoadGeometry.DASH_COUNT * 2} dashes")
        } else {
            Log.w(TAG, "road material unavailable; driving scene without a road")
            renderer.destroy()
        }
    }

    /** World-space Z of the model's front feature, or the box centre. */
    private fun noseZ(asset: FilamentAsset, engine: Engine, centerZ: Float): Float {
        val rm = engine.renderableManager
        val tm = engine.transformManager
        val world = FloatArray(16)
        fun featureZ(entity: Int): Float? {
            val ri = rm.getInstance(entity)
            if (ri == 0) return null
            val instance = tm.getInstance(entity)
            if (instance == 0) return null
            tm.getWorldTransform(instance, world)
            val local = rm.getAxisAlignedBoundingBox(ri)
            val x = local.centerX
            val y = local.centerY
            val z = local.centerZ
            return world[2] * x + world[6] * y + world[10] * z + world[14]
        }
        // Fog lamps sit only at the front and the high brake light only at the
        // rear. The "light_head_" group is no use here: the Celerio export
        // keeps the tail lamps in it too, and its first piece can be a rear one.
        asset.getEntitiesByPrefix("light_fog_").forEach { entity ->
            featureZ(entity)?.let { return it }
        }
        asset.getEntitiesByPrefix("light_brake_").forEach { entity ->
            // Mirror the rear lamp through the centre to get the nose side.
            featureZ(entity)?.let { return 2f * centerZ - it }
        }
        listOf("wheel_fl", "wheel_fr").forEach { name ->
            val entity = asset.getFirstEntityByName(name)
            if (entity != 0) featureZ(entity)?.let { return it }
        }
        return centerZ
    }



    private fun pivotTransform(angleDegrees: Float): FloatArray {
        val angle = Math.toRadians(angleDegrees.toDouble())
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        val rotation = floatArrayOf(
            c, 0f, -s, 0f,
            0f, 1f, 0f, 0f,
            s, 0f, c, 0f,
            0f, 0f, 0f, 1f,
        )
        // Offset so the car is centred in X/Z and its wheels rest on y=0.
        val scx = pivotCenter[0] * pivotScale
        val scy = pivotCenter[1] * pivotScale
        val scz = pivotCenter[2] * pivotScale
        val rx = rotation[0] * scx + rotation[8] * scz
        val rz = rotation[2] * scx + rotation[10] * scz
        val offset = floatArrayOf(-rx, -scy, -rz)
        val matrix = rotation.copyOf()
        matrix[0] *= pivotScale
        matrix[1] *= pivotScale
        matrix[2] *= pivotScale
        matrix[4] *= pivotScale
        matrix[5] *= pivotScale
        matrix[6] *= pivotScale
        matrix[8] *= pivotScale
        matrix[9] *= pivotScale
        matrix[10] *= pivotScale
        matrix[12] = offset[0]
        matrix[13] = offset[1]
        matrix[14] = offset[2]
        return matrix
    }

    /** Inverse of a column-major affine 4x4 with an invertible 3x3 part. */

    private fun applyPivot(angleDegrees: Float) {
        val engine = engine ?: return
        val asset = asset ?: return
        val tm = engine.transformManager
        // Use the asset root as the pivot target. Creating a separate pivot
        // entity can collide with a gltfio entity id (the FL black rim got the
        // same transform instance as the pivot, so the pivot matrix was written
        // into the rim's local transform and it rendered 97x too large).
        val root = asset.root
        if (tm.getInstance(root) == 0) tm.create(root)
        val rootInstance = tm.getInstance(root)
        if (rootInstance == 0) {
            Log.e(TAG, "asset root has no transform component; pivot cannot reach it")
            return
        }
        val matrix = pivotTransform(angleDegrees)
        pivotMatrix = matrix
        tm.setTransform(rootInstance, matrix)
    }

    private fun attachSurface(
        surface: Surface,
        width: Int,
        height: Int,
        releaseSurface: Boolean,
    ) {
        val engine = engine ?: return
        try {
            swapChain?.let { engine.destroySwapChain(it) }
            if (releaseSurface) {
                ownedSurface?.release()
                ownedSurface = surface
            } else {
                ownedSurface = null
            }
            swapChain = engine.createSwapChain(
                surface,
                if (projected) SwapChain.CONFIG_TRANSPARENT else 0L,
            )
            widthPx = max(1, width)
            heightPx = max(1, height)
            view?.viewport = Viewport(0, 0, widthPx, heightPx)
            camera?.let { camera ->
                val length = TARGET_LENGTH
                camera.setProjection(
                    40.0,
                    widthPx.toDouble() / heightPx.toDouble(),
                    0.05,
                    length * 12.0,
                    Camera.Fov.VERTICAL,
                )
            }
            val clear = Renderer.ClearOptions()
            clear.clear = true
            clear.setClearColor(
                background.red.toDouble(),
                background.green.toDouble(),
                background.blue.toDouble(),
                if (projected) 0.0 else 1.0,
            )
            renderer?.clearOptions = clear
            if (releaseSurface) {
                // The Surface wrapper is kept alive by the swap chain until detach.
            }
            // A new surface needs one frame even from the idle pace.
            invalidate()
        } catch (error: Throwable) {
            fail("surface attach failed: ${error.message}")
        }
    }

    private fun resizeSurface(width: Int, height: Int) {
        widthPx = max(1, width)
        heightPx = max(1, height)
        view?.viewport = Viewport(0, 0, widthPx, heightPx)
        camera?.setProjection(
            40.0,
            widthPx.toDouble() / heightPx.toDouble(),
            0.05,
            TARGET_LENGTH * 12.0,
            Camera.Fov.VERTICAL,
        )
        invalidate()
    }

    private fun detachSurface() {
        swapChain?.let { engine?.destroySwapChain(it) }
        swapChain = null
        ownedSurface?.release()
        ownedSurface = null
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (disposed || failed) return
            val now = System.nanoTime()
            val sinceLastFrame = (now - lastFrameNanos).coerceAtLeast(0L)
            val input = IduCarFramePacer.Input(
                mode = driveMode,
                dragging = dragActive || inertiaVelocity != 0f,
                blending = driveBlend != IduCarDriveScene.blendTarget(driveMode),
                // Keep the 30 fps active pace while the asset loads and while
                // its textures stream in, but never longer than the streaming
                // window: a loader that stops reporting progress must not pin
                // the surface at 30 fps forever.
                loading = !assetLoaded || (
                    !sourceReleased &&
                        now - loadStartedNanos < LOAD_STREAMING_WINDOW_NANOS
                    ),
                dirty = dirty,
                sinceLastFrameNanos = sinceLastFrame,
            )
            if (IduCarFramePacer.shouldRender(input)) {
                if (renderFrame(now, sinceLastFrame)) {
                    framesRendered++
                } else {
                    framesSkipped++
                }
            } else {
                framesSkipped++
            }
            logFramePacing(now)
            choreographer?.postFrameCallback(this)
        }
    }

    /**
     * Renders one frame. [sinceLastFrameNanos] is the time since the last
     * rendered frame, not since the last vsync, so skipped frames accumulate
     * into dt and the scene does not jump when it wakes up.
     *
     * Returns true only when the swap chain actually presented a frame.
     */
    private fun renderFrame(now: Long, sinceLastFrameNanos: Long): Boolean {
        val dt = (sinceLastFrameNanos / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
        lastFrameNanos = now
        // Clear before the update, so a state change that lands during this
        // frame keeps its own dirty flag for the next vsync.
        dirty = false
        val renderer = renderer ?: return false
        val view = view ?: return false
        val swapChain = swapChain ?: return false
        if (assetLoaded) {
            val kmh = IduCarDriveScene.sanitizeSpeed(driveDebugKmh ?: speedKmh ?: 0f)
            driveMode = IduCarDriveScene.mode(driveMode, kmh)
            driveBlend = IduCarDriveScene.advanceBlend(
                driveBlend,
                IduCarDriveScene.blendTarget(driveMode),
                dt,
            )
            val eased = IduCarDriveScene.ease(driveBlend)
            if (driveMode == IduCarDriveScene.Mode.PARKED) {
                applyParkedDrag(dt)
            } else {
                // A drag started while the car moved must not turn it later.
                pendingDragPx = 0f
                inertiaVelocity = 0f
            }
            applyPivot(IduCarDriveScene.turntableCarAngle(turntableAngle, eased))
            val revolutions = (kmh.coerceIn(0f, 240f) / 3.6f) / (2f * Math.PI.toFloat() * 0.29f)
            wheelAngle = (wheelAngle + revolutions * 360f * dt) % 360f
            val wheelMatrix = rotationXMatrix(wheelAngle)
            val tm = engine?.transformManager
            spinEntities.forEach { entity ->
                val base = spinBaseMatrices[entity] ?: return@forEach
                val instance = tm?.getInstance(entity) ?: 0
                if (instance == 0) return@forEach
                tm?.setTransform(instance, IduCarModelProjection.multiply(base, wheelMatrix))
            }
            dashScroll = IduCarDriveScene.dashOffset(
                dashScroll,
                kmh,
                dt,
                IduCarRoadGeometry.DASH_PERIOD,
            )
            roadRenderer?.update(eased, dashScroll, driveFlipped)
            frameDriveScene(driveBlend)
            if (nightMode != emissiveNight) applyEmissive(nightMode)
            if (paint != appliedPaint) applyPaint(paint)
            resourceLoader?.asyncUpdateLoad()
            if (!sourceReleased && (resourceLoader?.asyncGetLoadProgress() ?: 0f) >= 1f) {
                sourceReleased = true
                runCatching { asset?.releaseSourceData() }
            }
            publishAnchors(now)
        } else {
            // A drag on an invisible loading surface must not spin the car
            // once it appears.
            pendingDragPx = 0f
            inertiaVelocity = 0f
        }

        val began = runCatching { renderer.beginFrame(swapChain) }.getOrDefault(false)
        if (began) {
            renderer.render(view)
            renderer.endFrame()
            if (assetLoaded && !firstFrameRendered) {
                firstFrameRendered = true
                setState(IduCarModelState.Ready)
            }
        }
        return began
    }

    /** Drag / inertia step for the parked car, on the render thread. */
    private fun applyParkedDrag(dt: Float) {
        var turned = false
        val delta = pendingDragPx
        if (delta != 0f) {
            pendingDragPx = 0f
            turntableAngle = IduCarParkedPose.drag(turntableAngle, delta)
            rememberAngle()
            turned = true
        }
        if (inertiaVelocity != 0f) {
            val spin = IduCarParkedPose.advance(turntableAngle, inertiaVelocity, dt)
            turntableAngle = spin.angleDegrees
            inertiaVelocity = spin.velocityDps
            rememberAngle()
            turned = true
        }
        // A turned car moves its alert anchors: never leave them on the old
        // angle until the next heartbeat.
        if (turned) lastAnchorPublishNanos = 0L
    }

    /**
     * A dirty flag the next vsync cannot miss: paint, night mode, speed, the
     * debug speed override, a resize, a new surface or a finished asset load.
     */
    private fun invalidate() {
        dirty = true
    }

    // --- drag, from the UI thread ------------------------------------------

    /** Horizontal drag started on the model surface; only parked turns the car. */
    override fun onModelDragStart() {
        // R8b debug line for the parent: proves the stage gesture reached the
        // renderer on the DHU. No data.
        Log.d(RENDER_TAG, "drag start")
        lastDragNanos = 0L
        dragVelocityDps = 0f
        handler?.post {
            dragActive = true
            inertiaVelocity = 0f
        }
    }

    /** Horizontal drag delta in pixels, about 0.4 degrees of car per pixel. */
    override fun onModelDrag(deltaXPx: Float) {
        if (!deltaXPx.isFinite()) return
        val now = System.nanoTime()
        if (lastDragNanos != 0L) {
            val dt = ((now - lastDragNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.1f)
            val instant = deltaXPx * IduCarParkedPose.DEGREES_PER_PIXEL / dt
            dragVelocityDps = dragVelocityDps * 0.4f + instant * 0.6f
        }
        lastDragNanos = now
        handler?.post { pendingDragPx += deltaXPx }
    }

    /** Drag released: keep a short inertia and paint the last delta. */
    override fun onModelDragEnd() {
        Log.d(RENDER_TAG, "drag end")
        val inertia = IduCarParkedPose.inertia(dragVelocityDps)
        dragVelocityDps = 0f
        lastDragNanos = 0L
        handler?.post {
            dragActive = false
            inertiaVelocity = inertia
            // Even without inertia the last delta needs its frame.
            invalidate()
        }
    }

    private fun logFramePacing(now: Long) {
        if (lastPacingLogNanos == 0L) {
            lastPacingLogNanos = now
            return
        }
        val window = now - lastPacingLogNanos
        if (window < PACING_LOG_INTERVAL_NANOS) return
        val windowMs = window / 1_000_000L
        val fpsX10 = if (windowMs > 0L) framesRendered * 10_000L / windowMs else 0L
        // R8 debug line for the parent: rendered vs skipped frames. No personal data.
        Log.d(
            RENDER_TAG,
            "pacing: rendered=$framesRendered skipped=$framesSkipped windowMs=$windowMs " +
                "fps=${fpsX10 / 10}.${fpsX10 % 10} mode=$driveMode",
        )
        framesRendered = 0L
        framesSkipped = 0L
        lastPacingLogNanos = now
    }

    private fun publishAnchors(now: Long) {
        if (now - lastAnchorPublishNanos < ANCHOR_INTERVAL_NANOS) return
        lastAnchorPublishNanos = now
        val camera = camera ?: return
        if (widthPx <= 1 || heightPx <= 1) return
        val projection = toFloatArray(camera.getProjectionMatrix(DoubleArray(16)))
        val viewMatrix = toFloatArray(camera.getViewMatrix(DoubleArray(16)))
        val vp = IduCarModelProjection.multiply(projection, viewMatrix)
        val out = baseAnchors.mapNotNull { (zone, base) ->
            val world = multiplyPoint(pivotMatrix, base)
            val point = IduCarModelProjection.project(
                vp,
                world[0],
                world[1],
                world[2],
                widthPx,
                heightPx,
            ) ?: return@mapNotNull null
            IduCarProjectedAnchor(zone, point)
        }
        _anchors.value = out
    }

    private fun rememberedAngle(): Float? = synchronized(sessionAngles) {
        sessionAngles[modelPath]
    }

    private fun rememberAngle() {
        synchronized(sessionAngles) {
            sessionAngles[modelPath] = turntableAngle
        }
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        failed = true
        setState(IduCarModelState.Failed)
    }

    private fun setState(next: IduCarModelState) {
        if (_state.value == next) return
        _state.value = next
    }

    private fun releaseAll() {
        runCatching { roadRenderer?.destroy() }
        roadRenderer = null
        runCatching { swapChain?.let { engine?.destroySwapChain(it) } }
        swapChain = null
        runCatching { ownedSurface?.release() }
        ownedSurface = null
        runCatching { asset?.let { assetLoader?.destroyAsset(it) } }
        asset = null
        runCatching { resourceLoader?.destroy() }
        resourceLoader = null
        runCatching { assetLoader?.destroy() }
        assetLoader = null
        runCatching { materialProvider?.destroy() }
        materialProvider = null
        runCatching { engine?.destroy() }
        engine = null
        renderer = null
        scene = null
        view = null
        camera = null
        indirectLight = null
    }

    private fun toFloatArray(values: DoubleArray): FloatArray =
        FloatArray(values.size) { values[it].toFloat() }

    private fun identityMatrix() = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun rotationXMatrix(degrees: Float): FloatArray {
        val r = Math.toRadians(degrees.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        return floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, c, s, 0f,
            0f, -s, c, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    private fun multiplyPoint(matrix: FloatArray, point: FloatArray): FloatArray {
        val x = point[0]
        val y = point[1]
        val z = point[2]
        return floatArrayOf(
            matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12],
            matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13],
            matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14],
        )
    }

    private fun supportsGles3(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        return manager.deviceConfigurationInfo.reqGlEsVersion >= 0x30000
    }

    private companion object {
        private const val TAG = "IduCarModel"

        /** R8: rendered/skipped debug line the parent reads on the device. */
        private const val RENDER_TAG = "IduCarRender"
        private const val PACING_LOG_INTERVAL_NANOS = 10_000_000_000L
        /** How long the active pace may wait for texture streaming. */
        private const val LOAD_STREAMING_WINDOW_NANOS = 5_000_000_000L
        private const val TARGET_LENGTH = 3.6f
        private const val ANCHOR_INTERVAL_NANOS = 100_000_000L
        /** Scale of the studio environment, in Filament's physical units. */
        private const val STUDIO_INTENSITY = 50_000f
        /** A weak key light from above; the soft boxes do most of the work. */
        private const val KEY_LIGHT_LUX = 30_000f
        /** Name fragments of lens and bulb parts inside a light_* group. */
        private val LENS_KEYWORDS = listOf("glass", "bulb", "reflector", "orange", "glow", "red")

        /**
         * Last parked angle per model, in memory for the app session only.
         * R8: the owner's drag survives leaving and re-entering the cockpit.
         */
        private val sessionAngles = HashMap<String, Float>()
    }
}
