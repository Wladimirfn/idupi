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
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.filament.Box
import com.google.android.filament.Camera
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
import com.google.android.filament.Texture
import com.google.android.filament.TransformManager
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.idupi.app.data.vehicle.IduCarCarHealth
import com.idupi.app.data.vehicle.IduCarCarSeverity
import com.idupi.app.data.vehicle.IduCarCarZone
import com.idupi.app.ui.iducar.CockpitPalette
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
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

    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.dispose() }
    }
    LaunchedEffect(controller, nightMode) { controller.nightMode = nightMode }
    LaunchedEffect(controller, speedKmh) { controller.speedKmh = speedKmh }
    LaunchedEffect(controller, health) { controller.health = health }

    Box(modifier = modifier) {
        AndroidView(
            factory = { container },
            modifier = Modifier
                .fillMaxSize()
                .alpha(if (state is IduCarModelState.Ready) 1f else 0f),
        )
        if (state !is IduCarModelState.Ready) {
            fallback()
        } else {
            IduCarAlertMarkers(
                anchors = anchors,
                health = health,
                palette = palette,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun IduCarAlertMarkers(
    anchors: List<IduCarProjectedAnchor>,
    health: IduCarCarHealth,
    palette: CockpitPalette,
    modifier: Modifier = Modifier,
) {
    val pulse = rememberMarkerPulse()
    Canvas(modifier = modifier) {
        anchors.forEach { anchor ->
            val severity = health.severity(anchor.zone)
            if (severity == IduCarCarSeverity.OK) return@forEach
            val color = if (severity == IduCarCarSeverity.DANGER) palette.danger else palette.warning
            val center = Offset(anchor.point.x, anchor.point.y)
            val radius = 13.dp.toPx() * pulse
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

@Composable
private fun rememberMarkerPulse(): Float {
    val transition = rememberInfiniteTransition(label = "model_markers")
    val pulse by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "model_marker_pulse",
    )
    return pulse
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
) {
    private val _state = MutableStateFlow<IduCarModelState>(IduCarModelState.Loading)
    val state: StateFlow<IduCarModelState> = _state.asStateFlow()
    private val _anchors = MutableStateFlow<List<IduCarProjectedAnchor>>(emptyList())
    val anchors: StateFlow<List<IduCarProjectedAnchor>> = _anchors.asStateFlow()

    @Volatile
    var speedKmh: Float? = null

    @Volatile
    var nightMode: Boolean = false

    @Volatile
    var health: IduCarCarHealth = IduCarCarHealth()

    private var surfaceView: SurfaceView? = null
    private var textureView: TextureView? = null
    private var renderThread: HandlerThread? = null
    private var handler: Handler? = null
    private var disposed = false
    private var started = false

    private val loadExecutor = Executors.newSingleThreadExecutor()
    private val retainedBuffers = mutableListOf<ByteBuffer>()

    fun start() {
        if (started) return
        started = true
        if (!supportsGles3(context)) {
            Log.w(TAG, "GLES3 is not advertised; using the Canvas fallback")
            _state.value = IduCarModelState.Failed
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
    private var pivotEntity: Int = 0
    private var pivotInstance = 0
    private var widthPx = 1
    private var heightPx = 1
    private var assetLoaded = false
    private var firstFrameRendered = false
    private var sourceReleased = false
    private var failed = false
    private var ownedSurface: Surface? = null
    private var lastFrameNanos = 0L
    private var turntableAngle = 0f
    private var wheelAngle = 0f
    private var emissiveNight = false
    private var spinInstances: List<Int> = emptyList()
    private val lightInstances = mutableMapOf<LightKind, MutableList<MaterialInstance>>()
    private val baseAnchors = mutableListOf<Pair<IduCarCarZone, FloatArray>>()
    private var pivotScale = 1f
    private var pivotCenter = floatArrayOf(0f, 0f, 0f)
    private var pivotMatrix = identityMatrix()
    private val frameTimes = ArrayList<Long>(900)
    private var lastStatsNanos = 0L
    private var lastAnchorPublishNanos = 0L
    private var choreographer: Choreographer? = null

    private enum class LightKind { HEAD, FOG, BRAKE }

    private fun initEngine() {
        try {
            // Without filament-utils nothing loads the JNI libraries for us;
            // Engine.create() otherwise fails with "No implementation found".
            com.google.android.filament.Filament.init()
            com.google.android.filament.gltfio.Gltfio.init()
            val created = Engine.create()
            engine = created
            renderer = created.createRenderer()
            val scene = created.createScene()
            this.scene = scene
            val view = created.createView()
            this.view = view
            val cameraEntity = EntityManager.get().create()
            val camera = created.createCamera(cameraEntity)
            this.camera = camera
            camera.setExposure(16f, 1f / 125f, 100f)
            view.camera = camera
            view.antiAliasing = View.AntiAliasing.FXAA
            val bloom = View.BloomOptions()
            bloom.enabled = true
            bloom.strength = 0.15f
            bloom.threshold = true
            view.bloomOptions = bloom
            view.renderQuality = View.RenderQuality().apply {
                hdrColorBuffer = View.QualityLevel.LOW
            }

            indirectLight = createNeutralIbl(created)
            scene.indirectLight = indirectLight
            sunEntity = EntityManager.get().create()
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(1f, 0.97f, 0.92f)
                .intensity(90_000f)
                .direction(-0.35f, -1f, -0.45f)
                .castShadows(false)
                .build(created, sunEntity)
            scene.addEntity(sunEntity)

            materialProvider = UbershaderProvider(created)
            assetLoader = AssetLoader(created, materialProvider!!, EntityManager.get())
            resourceLoader = ResourceLoader(created)
            choreographer = Choreographer.getInstance()
            lastFrameNanos = System.nanoTime()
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

    private fun createNeutralIbl(engine: Engine): IndirectLight {
        val cube = Texture.Builder()
            .width(1)
            .height(1)
            .levels(1)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
            .format(Texture.InternalFormat.RGBA8)
            .build(engine)
        val faces = 6
        repeat(faces) {
            val pixel = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
            pixel.put(0x7A.toByte()).put(0x7E.toByte()).put(0x86.toByte()).put(0xFF.toByte())
            pixel.rewind()
            retainedBuffers += pixel
            cube.setImage(
                engine,
                0,
                0,
                0,
                it,
                1,
                1,
                1,
                Texture.PixelBufferDescriptor(pixel, Texture.Format.RGBA, Texture.Type.UBYTE),
            )
        }
        val sh = floatArrayOf(0.42f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        return IndirectLight.Builder()
            .reflections(cube)
            .irradiance(3, sh)
            .intensity(20_000f)
            .build(engine)
    }

    private fun loadAsset(bytes: ByteArray) {
        try {
            val engine = engine ?: return
            val loader = assetLoader ?: return
            val asset = loader.createAsset(ByteBuffer.wrap(bytes))
                ?: return fail("gltfio could not parse the model")
            this.asset = asset
            val scene = scene ?: return
            scene.addEntities(asset.entities)
            resourceLoader?.asyncBeginLoad(asset)

            val box = asset.boundingBox
            if (box.isEmpty) return fail("model has an empty bounding box")
            pivotScale = TARGET_LENGTH / max(0.0001f, box.halfExtentZ * 2f)
            pivotCenter = floatArrayOf(box.centerX, box.centerY - box.halfExtentY, box.centerZ)
            applyPivot(0f)
            frameCamera(box, pivotScale)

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

            spinInstances = listOf("spin_fl", "spin_fr", "spin_rl", "spin_rr").mapNotNull { name ->
                val entity = asset.getFirstEntityByName(name)
                if (entity == 0) return@mapNotNull null
                tm.getInstance(entity).takeIf { it != 0 }
            }

            buildLightInstances(asset, engine)
            assetLoaded = true
            applyEmissive(nightMode)
        } catch (error: Throwable) {
            fail("asset load failed: ${error.message}")
        }
    }

    private fun buildLightInstances(asset: FilamentAsset, engine: Engine) {
        val renderables = engine.renderableManager
        val prefixes = mapOf(
            "light_head_" to LightKind.HEAD,
            "light_fog_" to LightKind.FOG,
            "light_brake_" to LightKind.BRAKE,
        )
        prefixes.forEach { (prefix, kind) ->
            asset.getEntitiesByPrefix(prefix).forEach { entity ->
                // Only the lens/bulb pieces glow; the chrome/metal housing stays.
                val name = asset.getName(entity).lowercase()
                val emissivePart = listOf(
                    "glass", "bulb", "reflector", "orange", "glow", "light", "red",
                ).any { name.contains(it) }
                if (!emissivePart) return@forEach
                val instance = renderables.getInstance(entity)
                if (instance == 0) return@forEach
                for (primitive in 0 until renderables.getPrimitiveCount(instance)) {
                    lightInstances.getOrPut(kind) { mutableListOf() }
                        .add(renderables.getMaterialInstanceAt(instance, primitive))
                }
            }
        }
    }

    private fun applyEmissive(night: Boolean) {
        emissiveNight = night
        applyEmissiveFor(LightKind.HEAD, if (night) floatArrayOf(1.0f, 0.93f, 0.78f) else floatArrayOf(0f, 0f, 0f))
        applyEmissiveFor(LightKind.FOG, if (night) floatArrayOf(0.55f, 0.62f, 0.72f) else floatArrayOf(0f, 0f, 0f))
        applyEmissiveFor(LightKind.BRAKE, if (night) floatArrayOf(0.65f, 0.04f, 0.03f) else floatArrayOf(0f, 0f, 0f))
    }

    private fun applyEmissiveFor(kind: LightKind, factor: FloatArray) {
        lightInstances[kind]?.forEach { instance ->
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
        val eye = doubleArrayOf(
            length * 0.55,
            height * 0.9 + length * 0.28,
            length * 1.05,
        )
        camera.lookAt(
            eye[0], eye[1], eye[2],
            0.0, height * 0.45, 0.0,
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

    private fun applyPivot(angleDegrees: Float) {
        val engine = engine ?: return
        val asset = asset ?: return
        val tm = engine.transformManager
        if (pivotEntity == 0) {
            pivotEntity = EntityManager.get().create()
            tm.create(pivotEntity)
            scene?.addEntity(pivotEntity)
        }
        if (pivotInstance == 0) {
            pivotInstance = tm.getInstance(pivotEntity)
            if (pivotInstance == 0) tm.create(pivotEntity)
            pivotInstance = tm.getInstance(pivotEntity)
            val root = asset.root
            val rootInstance = tm.getInstance(root)
            if (rootInstance != 0) tm.setParent(rootInstance, pivotInstance)
        }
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
        pivotMatrix = matrix
        tm.setTransform(pivotInstance, matrix)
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
            renderFrame(frameTimeNanos)
            choreographer?.postFrameCallback(this)
        }
    }

    private fun renderFrame(frameTimeNanos: Long) {
        val now = System.nanoTime()
        val durationNanos = (now - lastFrameNanos).coerceAtLeast(0L)
        val dt = (durationNanos / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
        lastFrameNanos = now
        val renderer = renderer ?: return
        val view = view ?: return
        val swapChain = swapChain ?: return
        if (assetLoaded) {
            val kmh = (speedKmh ?: 0f).takeIf { !it.isNaN() } ?: 0f
            val moving = kmh > 1f
            turntableAngle = if (moving) {
                turntableAngle - (turntableAngle * 4f * dt).coerceIn(0f, 360f)
            } else {
                (turntableAngle + 360f * dt / 20f) % 360f
            }
            applyPivot(turntableAngle)
            val revolutions = (kmh.coerceIn(0f, 240f) / 3.6f) / (2f * Math.PI.toFloat() * 0.29f)
            wheelAngle = (wheelAngle + revolutions * 360f * dt) % 360f
            val wheelMatrix = rotationXMatrix(wheelAngle)
            spinInstances.forEach { instance ->
                engine?.transformManager?.setTransform(instance, wheelMatrix)
            }
            if (nightMode != emissiveNight) applyEmissive(nightMode)
            resourceLoader?.asyncUpdateLoad()
            if (!sourceReleased && (resourceLoader?.asyncGetLoadProgress() ?: 0f) >= 1f) {
                sourceReleased = true
                runCatching { asset?.releaseSourceData() }
            }
            publishAnchors(now)
        }

        val began = runCatching { renderer.beginFrame(swapChain) }.getOrDefault(false)
        if (began) {
            renderer.render(view)
            renderer.endFrame()
            if (assetLoaded && !firstFrameRendered) {
                firstFrameRendered = true
                _state.value = IduCarModelState.Ready
            }
        }
        recordFrame(durationNanos)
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

    private fun recordFrame(durationNanos: Long) {
        val now = System.nanoTime()
        frameTimes += durationNanos
        if (frameTimes.size > 900) frameTimes.removeAt(0)
        if (lastStatsNanos == 0L) lastStatsNanos = now
        if (now - lastStatsNanos >= 10_000_000_000L) {
            val sorted = frameTimes.sorted()
            if (sorted.size > 10) {
                val p50 = sorted[sorted.size / 2] / 1_000_000.0
                val p95 = sorted[(sorted.size * 95) / 100] / 1_000_000.0
                Log.i(TAG, "frames p50=%.1fms p95=%.1fms samples=%d".format(p50, p95, sorted.size))
            }
            frameTimes.clear()
            lastStatsNanos = now
        }
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        failed = true
        _state.value = IduCarModelState.Failed
    }

    private fun releaseAll() {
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
        retainedBuffers.clear()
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
        private const val TARGET_LENGTH = 3.6f
        private const val ANCHOR_INTERVAL_NANOS = 100_000_000L
    }
}
