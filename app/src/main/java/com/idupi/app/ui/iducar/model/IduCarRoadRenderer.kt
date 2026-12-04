package com.idupi.app.ui.iducar.model

import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.VertexBuffer
import com.google.android.filament.gltfio.MaterialProvider
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer

/**
 * Draws the R5 road: one asphalt strip with soft shoulders and a handful of
 * lane dashes that the caller scrolls.
 *
 * The material comes from the gltfio [UbershaderProvider] already in the app
 * (an unlit, fade-blended variant), so no new dependency and no `matc` at
 * runtime. Everything is built from [IduCarRoadGeometry]'s plain arrays.
 *
 * The road lives in chase space (see [IduCarRoadGeometry]); [update] takes the
 * blend that fades it in with the camera and the scroll in metres. When the
 * imported model's nose points the other way, [flipped] turns the whole strip
 * 180° about Y so it still runs away from the camera.
 */
internal class IduCarRoadRenderer(
    private val engine: Engine,
    private val provider: UbershaderProvider,
    private val scene: Scene,
) {

    private var asphaltVertexBuffer: VertexBuffer? = null
    private var asphaltIndexBuffer: IndexBuffer? = null
    private var asphaltEntity = 0
    private var asphaltMaterial: MaterialInstance? = null

    private var dashVertexBuffer: VertexBuffer? = null
    private var dashIndexBuffer: IndexBuffer? = null
    private val dashEntities = IntArray(DASHES)
    private val dashMaterials = arrayOfNulls<MaterialInstance>(DASHES)

    private var ready = false

    /** Number of dash entities: one per lane line per slot. */
    private val dashCount = IduCarRoadGeometry.DASH_COUNT * 2

    /**
     * Builds the buffers, renderables and materials. Returns false when the
     * ubershader archive has no unlit/fade variant, in which case the scene
     * simply has no road.
     */
    fun create(): Boolean {
        if (ready) return true
        if (dashCount > DASHES) return false
        return runCatching {
            val asphalt = IduCarRoadGeometry.buildMesh(
                IduCarRoadGeometry.asphaltQuads(),
                y = 0f,
                baseColor = ASPHALT_COLOR,
                edgeFade = true,
            )
            val asphaltMaterial = createMaterial()
                ?: return@runCatching false
            val asphaltVertexBuffer = createVertexBuffer(asphalt)
            val asphaltIndexBuffer = createIndexBuffer(asphalt)
            val asphaltEntity = createRenderable(
                asphaltVertexBuffer,
                asphaltIndexBuffer,
                asphaltMaterial,
                Box(
                    0f,
                    0f,
                    (IduCarRoadGeometry.NEAR_Z + IduCarRoadGeometry.FAR_Z) / 2f,
                    IduCarRoadGeometry.HALF_WIDTH + IduCarRoadGeometry.SHOULDER_WIDTH,
                    0.01f,
                    IduCarRoadGeometry.SPAN / 2f,
                ),
            )
            this.asphaltVertexBuffer = asphaltVertexBuffer
            this.asphaltIndexBuffer = asphaltIndexBuffer
            this.asphaltEntity = asphaltEntity
            this.asphaltMaterial = asphaltMaterial

            val dash = IduCarRoadGeometry.buildMesh(
                listOf(IduCarRoadGeometry.dashQuad()),
                y = 0f,
                baseColor = DASH_COLOR,
                edgeFade = false,
            )
            dashVertexBuffer = createVertexBuffer(dash)
            dashIndexBuffer = createIndexBuffer(dash)
            for (index in 0 until dashCount) {
                val material = createMaterial() ?: return@runCatching false
                dashMaterials[index] = material
                dashEntities[index] = createRenderable(
                    dashVertexBuffer!!,
                    dashIndexBuffer!!,
                    material,
                    Box(0f, 0f, 0f, IduCarRoadGeometry.DASH_HALF_WIDTH, 0.01f, IduCarRoadGeometry.DASH_LENGTH / 2f),
                )
            }
            ready = true
            true
        }.getOrDefault(false)
    }

    /**
     * Places the dashes and sets the alphas. [blend] is the eased 0..1 camera
     * blend: at 0 the road is fully transparent, at 1 it is as solid as its
     * own distance fade allows.
     */
    fun update(blend: Float, scroll: Float, flipped: Boolean) {
        if (!ready) return
        val alpha = blend.coerceIn(0f, 1f)
        asphaltMaterial?.let { material ->
            setAlpha(material, alpha)
            entityTransform(asphaltEntity, 0f, 0f, 0f, flipped)
        }
        val centers = IduCarRoadGeometry.dashCenters(scroll)
        val transforms = engine.transformManager
        for (index in 0 until dashCount) {
            val (x, z) = centers[index]
            val material = dashMaterials[index] ?: continue
            setAlpha(material, alpha * IduCarRoadGeometry.fadeAlpha(z))
            val instance = transforms.getInstance(dashEntities[index])
            if (instance == 0) continue
            transforms.setTransform(
                instance,
                transform(x, IduCarRoadGeometry.DASH_LIFT, z, flipped),
            )
        }
    }

    /** Hides the road without tearing it down. */
    fun hide() {
        if (!ready) return
        asphaltMaterial?.let { setAlpha(it, 0f) }
        dashMaterials.forEach { material -> material?.let { setAlpha(it, 0f) } }
    }

    fun destroy() {
        if (asphaltEntity != 0) {
            scene.remove(asphaltEntity)
            EntityManager.get().destroy(asphaltEntity)
            asphaltEntity = 0
        }
        for (index in 0 until dashCount) {
            val entity = dashEntities[index]
            if (entity != 0) {
                scene.remove(entity)
                EntityManager.get().destroy(entity)
                dashEntities[index] = 0
            }
            dashMaterials[index]?.let { runCatching { engine.destroyMaterialInstance(it) } }
            dashMaterials[index] = null
        }
        asphaltMaterial?.let { runCatching { engine.destroyMaterialInstance(it) } }
        asphaltMaterial = null
        asphaltVertexBuffer?.let { runCatching { engine.destroyVertexBuffer(it) } }
        asphaltVertexBuffer = null
        asphaltIndexBuffer?.let { runCatching { engine.destroyIndexBuffer(it) } }
        asphaltIndexBuffer = null
        dashVertexBuffer?.let { runCatching { engine.destroyVertexBuffer(it) } }
        dashVertexBuffer = null
        dashIndexBuffer?.let { runCatching { engine.destroyIndexBuffer(it) } }
        dashIndexBuffer = null
        ready = false
    }

    private fun entityTransform(entity: Int, x: Float, y: Float, z: Float, flipped: Boolean) {
        if (entity == 0) return
        val instance = engine.transformManager.getInstance(entity)
        if (instance == 0) return
        engine.transformManager.setTransform(instance, transform(x, y, z, flipped))
    }

    // --- creation helpers ---------------------------------------------------

    private fun createMaterial(): MaterialInstance? {
        val key = MaterialProvider.MaterialKey().apply {
            unlit = true
            alphaMode = BLEND
            hasVertexColors = true
            doubleSided = false
            enableDiagnostics = false
        }
        val uvmap = IntArray(8)
        val material = runCatching {
            provider.createMaterialInstance(key, uvmap, "iducar_road", null)
        }.getOrNull() ?: return null
        if (!material.material.hasParameter("baseColorFactor")) {
            engine.destroyMaterialInstance(material)
            return null
        }
        runCatching { material.setDoubleSided(false) }
        runCatching { material.setCullingMode(com.google.android.filament.Material.CullingMode.NONE) }
        return material
    }

    /**
     * The vertex colour already carries the road's RGB and its edge/far fade
     * (see [IduCarRoadGeometry.buildMesh]); the ubershader multiplies
     * `baseColorFactor` by it, so this only scales the alpha. Passing the RGB
     * here too would square it.
     */
    private fun setAlpha(material: MaterialInstance, alpha: Float) {
        runCatching {
            material.setParameter("baseColorFactor", 1f, 1f, 1f, alpha.coerceIn(0f, 1f))
        }
    }

    private fun createVertexBuffer(mesh: IduCarRoadGeometry.Mesh): VertexBuffer {
        val vertexBuffer = VertexBuffer.Builder()
            .vertexCount(mesh.vertexCount)
            .bufferCount(4)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
            .attribute(VertexBuffer.VertexAttribute.UV0, 1, VertexBuffer.AttributeType.FLOAT2, 0, 8)
            .attribute(VertexBuffer.VertexAttribute.UV1, 2, VertexBuffer.AttributeType.FLOAT2, 0, 8)
            .attribute(VertexBuffer.VertexAttribute.COLOR, 3, VertexBuffer.AttributeType.FLOAT4, 0, 16)
            .build(engine)
        vertexBuffer.setBufferAt(engine, 0, floatBuffer(mesh.positions))
        vertexBuffer.setBufferAt(engine, 1, floatBuffer(mesh.uvs))
        vertexBuffer.setBufferAt(engine, 2, floatBuffer(mesh.uvs))
        vertexBuffer.setBufferAt(engine, 3, floatBuffer(mesh.colors))
        return vertexBuffer
    }

    private fun createIndexBuffer(mesh: IduCarRoadGeometry.Mesh): IndexBuffer {
        val indexBuffer = IndexBuffer.Builder()
            .indexCount(mesh.indices.size)
            .bufferType(IndexBuffer.Builder.IndexType.USHORT)
            .build(engine)
        indexBuffer.setBuffer(engine, shortBuffer(mesh.indices))
        return indexBuffer
    }

    private fun createRenderable(
        vertexBuffer: VertexBuffer,
        indexBuffer: IndexBuffer,
        material: MaterialInstance,
        box: Box,
    ): Int {
        val entity = EntityManager.get().create()
        engine.transformManager.create(entity)
        RenderableManager.Builder(1)
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vertexBuffer, indexBuffer)
            .material(0, material)
            .boundingBox(box)
            .culling(false)
            .castShadows(false)
            .receiveShadows(false)
            .build(engine, entity)
        scene.addEntity(entity)
        return entity
    }

    private fun transform(x: Float, y: Float, z: Float, flipped: Boolean): FloatArray {
        // A 180° turn about Y maps (x, z) to (-x, -z); the translation is
        // applied after the rotation, so it is mapped the same way.
        val sx = if (flipped) -1f else 1f
        val sz = if (flipped) -1f else 1f
        return floatArrayOf(
            sx, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, sz, 0f,
            sx * x, y, sz * z, 1f,
        )
    }

    private fun floatBuffer(values: FloatArray): FloatBuffer {
        val buffer = ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buffer.put(values)
        buffer.flip()
        return buffer
    }

    private fun shortBuffer(values: ShortArray): ShortBuffer {
        val buffer = ByteBuffer.allocateDirect(values.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        buffer.put(values)
        buffer.flip()
        return buffer
    }

    private companion object {
        /** Number of dash entities the arrays are sized for. */
        private const val DASHES = 32

        /** glTF alpha mode 2: blend (Filament's FADE). */
        private const val BLEND = 2

        /** Linear RGB of the asphalt and its alpha base. */
        private val ASPHALT_COLOR = floatArrayOf(0.055f, 0.060f, 0.072f, 1f)

        /** Linear RGB of the lane paint. */
        private val DASH_COLOR = floatArrayOf(0.86f, 0.88f, 0.92f, 1f)
    }
}
