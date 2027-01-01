package dev.gdk.bumblebee.video

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Draws one frame of a ride video with OpenGL ES 3.0: sky, terrain, the route ribbon, the comet
 * marker and moment pins, then the overlay bitmap. Renders into a 4× multisampled framebuffer and
 * resolves into whatever is bound as the default framebuffer (the encoder's surface).
 *
 * Must be created, used and released on the thread that owns the GL context.
 */
class TerrainRenderer(
    private val plan: RideVideoPlan,
    baseLook: VideoLook,
    val width: Int,
    val height: Int,
    /** The rider's bike paint (RGB), for the 3D bike. */
    var bikePaint: Int = VideoAssets.DEFAULT_PAINT,
) {
    private val terrainProg = Program(TERRAIN_VS, TERRAIN_FS)
    private val skyProg = Program(SKY_VS, SKY_FS)
    private val ribbonProg = Program(RIBBON_VS, RIBBON_FS)
    private val spriteProg = Program(SPRITE_VS, SPRITE_FS)
    private val overlayProg = Program(SKY_VS, OVERLAY_FS)
    private val copyProg = Program(SKY_VS, COPY_FS)

    /** The colours for the frame being drawn; follows the sun through the ride. */
    private var look: VideoLook = baseLook

    private class MeshBuffers(val vbo: Int, val nbo: Int, val wbo: Int, val ibo: Int, val count: Int)
    private val meshes = mutableListOf<MeshBuffers>()
    private class BuildingBuffers(val vbo: Int, val ibo: Int, val count: Int)

    /** Uploaded in init when the plan has buildings. */
    private var buildings: BuildingBuffers? = null

    private class RoadBuffers(val vbo: Int, val ibo: Int, val count: Int)

    /** Uploaded in init when the plan has a ground map. */
    private var roads: RoadBuffers? = null

    /** Uploaded in init when the plan has trees. */
    private var trees: RoadBuffers? = null

    /** The ground map's areas as an image over [groundArea], or 0; set in init. */
    private var groundTex: Int = 0
    private var groundArea = FloatArray(4)

    private class ShadowMap(val fbo: Int, val tex: Int)

    /** Made in init when shadows are on. */
    private var shadow: ShadowMap? = null
    private val lightVP = FloatArray(16)
    private var shadowOrigin = Vec3(0.0, 0.0, 0.0)
    private var shadowOn = false

    private val fbo: Int
    private val resolveFbo: Int
    private val resolveTex: Int
    private val colorRb: Int
    private val depthRb: Int
    private val overlayTex: Int
    private val ribbonVbo: Int
    private val spriteVbo: Int

    private val hMin = plan.land.minHeight
    private val hMax = max(plan.land.maxHeight, hMin + 1)
    private val cfg = plan.config
    private val fogDist = max(plan.land.base.width, plan.land.base.height) * 0.9 / cfg.haze

    init {
        val land = plan.land
        val ex = plan.exaggeration
        val water = plan.water?.let { w -> { x: Double, y: Double -> w.at(x, y) } }
        val base = TerrainMesh.build(land.base, ex, surface = land, sink = { x, y -> if (land.detailWeight(x, y) >= 1.0) 25.0 else 0.0 }, water = water)
        upload(base)
        land.detail?.let { upload(TerrainMesh.build(it, ex, surface = land, water = water)) }
        buildings = plan.buildings?.let { uploadBuildings(BuildingMesh.build(it, land, ex)) }
        plan.ground?.takeIf { cfg.streets }?.let { g ->
            roads = uploadRoads(RoadMesh.build(g, land, ex))
            groundTex = uploadGround(g, land.detail ?: land.base)
        }
        plan.trees?.let { t ->
            val mesh = TreeMesh.build(t, land, ex)
            trees = uploadMesh(mesh.vertices, mesh.indices)
        }
        if (cfg.shadows) shadow = makeShadowMap()

        val ids = IntArray(2)
        GLES30.glGenRenderbuffers(2, ids, 0)
        colorRb = ids[0]
        depthRb = ids[1]
        val samples = IntArray(1).also { GLES30.glGetIntegerv(GLES30.GL_MAX_SAMPLES, it, 0) }[0].coerceIn(0, 4)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, colorRb)
        GLES30.glRenderbufferStorageMultisample(GLES30.GL_RENDERBUFFER, samples, GLES30.GL_RGBA8, width, height)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, depthRb)
        GLES30.glRenderbufferStorageMultisample(GLES30.GL_RENDERBUFFER, samples, GLES30.GL_DEPTH_COMPONENT24, width, height)
        val f = IntArray(1)
        GLES30.glGenFramebuffers(1, f, 0)
        fbo = f[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, colorRb)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, depthRb)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Framebuffer incomplete: $status" }
        // A plain texture to resolve the multisampled image into, then drawn to the output.
        val rt = IntArray(1)
        GLES30.glGenTextures(1, rt, 0)
        resolveTex = rt[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, resolveTex)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glGenFramebuffers(1, f, 0)
        resolveFbo = f[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, resolveFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, resolveTex, 0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Resolve framebuffer incomplete" }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        overlayTex = t[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val b = IntArray(2)
        GLES30.glGenBuffers(2, b, 0)
        ribbonVbo = b[0]
        spriteVbo = b[1]
        checkGl("init")
    }

    private var overlayAllocated = false

    /**
     * Renders the frame at video time [t] with [overlay] (premultiplied ARGB, same size as the
     * video, or null) on top, ending with the result in the default framebuffer.
     */
    fun draw(t: Double, overlay: Bitmap?) {
        look = plan.lookAt(t, look.accentArgb)
        time = t.toFloat()
        val cue = plan.timeline.cue(t)
        val pose = plan.camera(t)
        val dist = (pose.target - pose.eye).length
        val vm = ViewMath(pose, width.toDouble() / height, near = max(2.0, dist * 0.004), far = fogDist * 4)
        drawShadowMap(pose.target, dist, max(buildingGrow(vm), if (trees != null) treeGrow(vm) else 0f))

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        drawSky(vm)
        drawTerrain(vm)
        drawRoads(vm)
        drawBuildings(vm)
        drawTrees(vm)
        drawClouds(vm)
        val (upTo, fade) = trailAt(cue)
        if (bikeShown(cue)) drawBike(vm, upTo)
        drawRibbons(vm, upTo, fade)
        drawSprites(vm, upTo, cue)
        drawPost()

        // Resolve multisampling into a texture, then draw that and the overlay to the output.
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, resolveFbo)
        GLES30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, resolveTex)
        copyProg.use()
        GLES30.glUniform1i(copyProg.loc("uTex"), 0)
        GLES30.glUniform1f(copyProg.loc("uBlur"), speedBlur(cue))
        GLES30.glUniform1f(copyProg.loc("uAspect"), width.toFloat() / height)
        fullScreen(copyProg)
        if (overlay != null) drawOverlay(overlay)
        checkGl("draw")
    }

    private fun lookUniforms(p: Program) {
        val l = look.lightDir
        GLES30.glUniform3f(p.loc("uLight"), l.x.toFloat(), l.y.toFloat(), l.z.toFloat())
        GLES30.glUniform3fv(p.loc("uSun"), 1, look.sunColor.floats(), 0)
        GLES30.glUniform3fv(p.loc("uAmbient"), 1, look.ambient.floats(), 0)
        GLES30.glUniform3fv(p.loc("uZenith"), 1, look.zenith.floats(), 0)
        GLES30.glUniform3fv(p.loc("uHorizon"), 1, look.horizon.floats(), 0)
        GLES30.glUniform3fv(p.loc("uGlow"), 1, look.glow.floats(), 0)
        GLES30.glUniform3fv(p.loc("uHaze"), 1, look.haze.floats(), 0)
        GLES30.glUniform1f(p.loc("uNight"), look.nightness.toFloat())
        GLES30.glUniform1f(p.loc("uTime"), time)
        GLES30.glUniform1f(p.loc("uCloud"), cfg.clouds.toFloat())
        GLES30.glUniform1f(p.loc("uCloudScale"), cloudScale)
        GLES30.glUniform1f(p.loc("uCloudAlt"), cloudAlt)
        GLES30.glUniform2f(p.loc("uWind"), 0.020f, 0.008f)
    }

    private var time = 0f

    /** Clouds sit well above the highest ground, at a scale that suits the area's size. */
    private val cloudAlt = (hMax * plan.exaggeration + max(800.0, plan.director.radius * 0.12)).toFloat()
    private val cloudScale = max(1_500.0, plan.director.radius * 0.35).toFloat()

    /**
     * A soft cloud layer over the whole area, drawn after the ground and before the trail. It
     * fades out when the camera is far above it, so the overview and map reveal stay clear; the
     * shadows on the ground stay.
     */
    private fun drawClouds(vm: ViewMath) {
        if (cfg.clouds <= 0.0) return
        val above = vm.eye.z - cloudAlt
        val r = plan.director.radius
        val fade = (1 - ((above - 0.3 * r) / (0.9 * r)).coerceIn(0.0, 1.0)).toFloat()
        if (fade <= 0f) return
        val p = cloudProg
        p.use()
        lookUniforms(p)
        GLES30.glUniformMatrix4fv(p.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glUniform3f(p.loc("uEye"), vm.eye.x.toFloat(), vm.eye.y.toFloat(), vm.eye.z.toFloat())
        GLES30.glUniform1f(p.loc("uFogDist"), fogDist.toFloat())
        GLES30.glUniform1f(p.loc("uFade"), fade)
        val b = plan.land.base
        GLES30.glUniform4f(p.loc("uArea"), b.x0.toFloat(), b.y0.toFloat(), b.width.toFloat(), b.height.toFloat())
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cloudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private val cloudProg = Program(CLOUD_VS, CLOUD_FS)
    private val cloudVbo: Int = run {
        val b = plan.land.base
        val z = cloudAlt
        val x0 = b.x0.toFloat()
        val y0 = b.y0.toFloat()
        val x1 = (b.x0 + b.width).toFloat()
        val y1 = (b.y0 + b.height).toFloat()
        val quad = floatArrayOf(x0, y0, z, x1, y0, z, x1, y1, z, x0, y0, z, x1, y1, z, x0, y1, z)
        val id = IntArray(1)
        GLES30.glGenBuffers(1, id, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, floatBuffer(quad), GLES30.GL_STATIC_DRAW)
        id[0]
    }

    private fun cameraUniforms(p: Program, vm: ViewMath) {
        GLES30.glUniform3f(p.loc("uRight"), vm.right.x.toFloat(), vm.right.y.toFloat(), vm.right.z.toFloat())
        GLES30.glUniform3f(p.loc("uUp"), vm.up.x.toFloat(), vm.up.y.toFloat(), vm.up.z.toFloat())
        GLES30.glUniform3f(p.loc("uForward"), vm.forward.x.toFloat(), vm.forward.y.toFloat(), vm.forward.z.toFloat())
        GLES30.glUniform2f(p.loc("uTan"), (vm.tanHalfFov * vm.aspect).toFloat(), vm.tanHalfFov.toFloat())
    }

    private fun drawSky(vm: ViewMath) {
        skyProg.use()
        lookUniforms(skyProg)
        cameraUniforms(skyProg, vm)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        fullScreen(skyProg)
        GLES30.glDepthMask(true)
    }

    private fun drawTerrain(vm: ViewMath) {
        val p = terrainProg
        p.use()
        lookUniforms(p)
        GLES30.glUniformMatrix4fv(p.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glUniform3f(p.loc("uEye"), vm.eye.x.toFloat(), vm.eye.y.toFloat(), vm.eye.z.toFloat())
        GLES30.glUniform1f(p.loc("uExag"), plan.exaggeration.toFloat())
        GLES30.glUniform2f(p.loc("uHeights"), hMin.toFloat(), hMax.toFloat())
        GLES30.glUniform1f(p.loc("uFogDist"), fogDist.toFloat())
        GLES30.glUniform1f(p.loc("uContours"), if (cfg.contours) 1f else 0f)
        val b = plan.land.base
        GLES30.glUniform4f(p.loc("uArea"), b.x0.toFloat(), b.y0.toFloat(), b.width.toFloat(), b.height.toFloat())
        val stops = look.groundStops
        GLES30.glUniform1fv(p.loc("uStopT"), stops.size, FloatArray(stops.size) { stops[it].first.toFloat() }, 0)
        GLES30.glUniform3fv(p.loc("uStopC"), stops.size, stops.flatMap { it.second.floats().toList() }.toFloatArray(), 0)
        GLES30.glUniform3fv(p.loc("uRock"), 1, look.rock.floats(), 0)
        GLES30.glUniform3fv(p.loc("uWater"), 1, look.water.floats(), 0)
        groundUniforms(p)
        shadowUniforms(p)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        for (m in meshes) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.vbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.nbo)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.wbo)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, 4, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.ibo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.count, GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
    }

    private val buildingProg = Program(BUILDING_VS, BUILDING_FS)

    private fun uploadBuildings(mesh: BuildingMesh): BuildingBuffers? {
        if (mesh.indices.isEmpty()) return null
        val b = IntArray(2)
        GLES30.glGenBuffers(2, b, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.vertices.size * 4, floatBuffer(mesh.vertices), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b[1])
        val ib = ByteBuffer.allocateDirect(mesh.indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        ib.put(mesh.indices).position(0)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, ib, GLES30.GL_STATIC_DRAW)
        return BuildingBuffers(b[0], b[1], mesh.indices.size)
    }

    /**
     * Buildings along the route, lit like the ground. They sink into it as the camera climbs to
     * the overview and the map reveal, where they'd only be specks, and rise again on the way down.
     */
    private fun drawBuildings(vm: ViewMath) {
        val m = buildings ?: return
        val g = buildingGrow(vm)
        if (g <= 0.01f) return
        val p = buildingProg
        p.use()
        lookUniforms(p)
        shadowUniforms(p)
        GLES30.glUniformMatrix4fv(p.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glUniform3f(p.loc("uEye"), vm.eye.x.toFloat(), vm.eye.y.toFloat(), vm.eye.z.toFloat())
        GLES30.glUniform1f(p.loc("uFogDist"), fogDist.toFloat())
        GLES30.glUniform1f(p.loc("uGrow"), g)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.vbo)
        val stride = BuildingMesh.FLOATS * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 20)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.ibo)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.count, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
    }

    /** How far buildings have risen, 0..1: whole near the ground, sunk away high above it. */
    private fun buildingGrow(vm: ViewMath): Float {
        if (buildings == null) return 0f
        val above = vm.eye.z - plan.land.heightAt(vm.eye.x, vm.eye.y) * plan.exaggeration
        val grow = 1.0 - ((above - BUILDINGS_FULL_M) / (BUILDINGS_GONE_M - BUILDINGS_FULL_M)).coerceIn(0.0, 1.0)
        return (grow * grow * (3 - 2 * grow)).toFloat()
    }

    private fun uploadRoads(mesh: RoadMesh): RoadBuffers? = uploadMesh(mesh.vertices, mesh.indices)

    private fun uploadMesh(vertices: FloatArray, indices: IntArray): RoadBuffers? {
        if (indices.isEmpty()) return null
        val b = IntArray(2)
        GLES30.glGenBuffers(2, b, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.size * 4, floatBuffer(vertices), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b[1])
        val ib = ByteBuffer.allocateDirect(indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        ib.put(indices).position(0)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, ib, GLES30.GL_STATIC_DRAW)
        return RoadBuffers(b[0], b[1], indices.size)
    }

    /** Paints the ground map's areas into a mipmapped image covering [grid]. */
    private fun uploadGround(g: GroundMap, grid: ElevationGrid): Int {
        val size = ceil(max(grid.width, grid.height) / GROUND_M_PER_PX).toInt().coerceIn(256, GROUND_MAX_PX)
        val px = Ground.raster(g, grid.x0, grid.y0, grid.width, grid.height, size)
        groundArea = floatArrayOf(grid.x0.toFloat(), grid.y0.toFloat(), grid.width.toFloat(), grid.height.toFloat())
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, size, size, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(px.size).put(px).position(0))
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun groundUniforms(p: Program) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, groundTex)
        GLES30.glUniform1i(p.loc("uGround"), 1)
        GLES30.glUniform1f(p.loc("uGroundOn"), if (groundTex != 0) 1f else 0f)
        GLES30.glUniform4fv(p.loc("uGroundArea"), 1, groundArea, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun makeShadowMap(): ShadowMap {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_DEPTH_COMPONENT24, SHADOW_PX, SHADOW_PX)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES30.GL_LEQUAL)
        val f = IntArray(1)
        GLES30.glGenFramebuffers(1, f, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, t[0], 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Shadow framebuffer incomplete" }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return ShadowMap(f[0], t[0])
    }

    /**
     * The sun's view of the ground and buildings around [center], as depth, for this frame's
     * shadows. The box follows the camera and grows with its distance, so near shadows stay sharp.
     * Off when the sun is low or down, where shadows would only smear.
     */
    private fun drawShadowMap(center: Vec3, dist: Double, grow: Float) {
        val sm = shadow
        val l = look.lightDir
        shadowOn = sm != null && l.z > 0.12 && look.nightness < 0.5
        if (!shadowOn || sm == null) return
        val half = (dist * 1.4).coerceIn(300.0, 6_000.0)
        val relief = (hMax - hMin) * plan.exaggeration + 300.0
        val back = half + relief
        shadowOrigin = center
        val light = l.normalized()
        val eye = light * back
        val fwd = light * -1.0
        val ref = if (abs(fwd.z) > 0.95) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 0.0, 1.0)
        val right = fwd.cross(ref).normalized()
        val up = right.cross(fwd).normalized()
        val view = floatArrayOf(
            right.x.toFloat(), up.x.toFloat(), -fwd.x.toFloat(), 0f,
            right.y.toFloat(), up.y.toFloat(), -fwd.y.toFloat(), 0f,
            right.z.toFloat(), up.z.toFloat(), -fwd.z.toFloat(), 0f,
            (-right.dot(eye)).toFloat(), (-up.dot(eye)).toFloat(), fwd.dot(eye).toFloat(), 1f,
        )
        val near = 1.0
        val far = back * 2 + relief
        val proj = FloatArray(16)
        android.opengl.Matrix.orthoM(proj, 0, (-half).toFloat(), half.toFloat(), (-half).toFloat(), half.toFloat(), near.toFloat(), far.toFloat())
        android.opengl.Matrix.multiplyMM(lightVP, 0, proj, 0, view, 0)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sm.fbo)
        GLES30.glViewport(0, 0, SHADOW_PX, SHADOW_PX)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(2f, 4f)
        val p = depthProg
        p.use()
        GLES30.glUniformMatrix4fv(p.loc("uLightVP"), 1, false, lightVP, 0)
        GLES30.glUniform3f(p.loc("uOrigin"), center.x.toFloat(), center.y.toFloat(), center.z.toFloat())
        GLES30.glUniform1f(p.loc("uGrow"), 1f)
        // Terrain: positions only; the lift attribute stays at zero.
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glVertexAttrib4f(2, 0f, 0f, 0f, 0f)
        for (m in meshes) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.vbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.ibo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.count, GLES30.GL_UNSIGNED_INT, 0)
        }
        val b = buildings
        if (b != null && grow > 0.01f) {
            GLES30.glUniform1f(p.loc("uGrow"), grow)
            val stride = BuildingMesh.FLOATS * 4
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b.vbo)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 20)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b.ibo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, b.count, GLES30.GL_UNSIGNED_INT, 0)
            GLES30.glDisableVertexAttribArray(2)
        }
        val tr = trees
        if (tr != null && grow > 0.01f) {
            GLES30.glUniform1f(p.loc("uGrow"), 1f)
            GLES30.glVertexAttrib4f(2, 0f, 0f, 0f, 0f)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, tr.vbo)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, TreeMesh.FLOATS * 4, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, tr.ibo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, tr.count, GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun shadowUniforms(p: Program) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadow?.tex ?: 0)
        GLES30.glUniform1i(p.loc("uShadowMap"), 2)
        GLES30.glUniform1f(p.loc("uShadowOn"), if (shadowOn) 1f else 0f)
        GLES30.glUniformMatrix4fv(p.loc("uLightVP"), 1, false, lightVP, 0)
        GLES30.glUniform3f(p.loc("uShadowOrigin"), shadowOrigin.x.toFloat(), shadowOrigin.y.toFloat(), shadowOrigin.z.toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private val depthProg = Program(DEPTH_VS, DEPTH_FS)
    private val treeProg = Program(TREE_VS, TREE_FS)

    /** Trees, risen from the ground as the camera comes down, like the buildings. */
    private fun drawTrees(vm: ViewMath) {
        val m = trees ?: return
        val g = treeGrow(vm)
        if (g <= 0.01f) return
        val p = treeProg
        p.use()
        lookUniforms(p)
        shadowUniforms(p)
        GLES30.glUniformMatrix4fv(p.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glUniform3f(p.loc("uEye"), vm.eye.x.toFloat(), vm.eye.y.toFloat(), vm.eye.z.toFloat())
        GLES30.glUniform1f(p.loc("uFogDist"), fogDist.toFloat())
        GLES30.glUniform1f(p.loc("uGrow"), g)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        val stride = TreeMesh.FLOATS * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 24)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.ibo)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.count, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
    }

    /** Like [buildingGrow], but for trees, which exist without buildings. */
    private fun treeGrow(vm: ViewMath): Float {
        val above = vm.eye.z - plan.land.heightAt(vm.eye.x, vm.eye.y) * plan.exaggeration
        val grow = 1.0 - ((above - BUILDINGS_FULL_M) / (BUILDINGS_GONE_M - BUILDINGS_FULL_M)).coerceIn(0.0, 1.0)
        return (grow * grow * (3 - 2 * grow)).toFloat()
    }

    /**
     * How strongly to blur the frame's edges for speed: none below 60 km/h, full at 120, only
     * while riding, and only with the speed feel on.
     */
    private fun speedBlur(cue: Cue): Float {
        if (!cfg.speedFeel || cue.shot != Shot.RIDE) return 0f
        val kmh = plan.speedAt(cue.distanceM).toDouble()
        val x = ((kmh - 60.0) / 60.0).coerceIn(0.0, 1.0)
        return (x * x * (3 - 2 * x)).toFloat()
    }
    private val roadProg = Program(ROAD_VS, ROAD_FS)

    /**
     * Roads as strips just above the ground, drawn after it without writing depth so buildings
     * still sit in front of them. Far roads fade out before they turn to shimmering threads.
     */
    private fun drawRoads(vm: ViewMath) {
        val m = roads ?: return
        val p = roadProg
        p.use()
        lookUniforms(p)
        shadowUniforms(p)
        GLES30.glUniformMatrix4fv(p.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glUniform3f(p.loc("uEye"), vm.eye.x.toFloat(), vm.eye.y.toFloat(), vm.eye.z.toFloat())
        GLES30.glUniform1f(p.loc("uFogDist"), fogDist.toFloat())
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(-2f, -8f)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        val stride = RoadMesh.FLOATS * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.ibo)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.count, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glDepthMask(true)
        GLES30.glDepthFunc(GLES30.GL_LESS)
    }

    /**
     * The route as camera-facing ribbons built each frame: a soft accent glow and a bright core
     * for the ridden part, a thin pale line for the rest. Widths are in pixels at any distance.
     */
    /**
     * How much of the route is lit, and how strongly. In the map-reveal finale the trail fades
     * out once the camera is up high, then a wave of light redraws the whole ride from the start.
     */
    private fun trailAt(cue: Cue): Pair<Double, Float> {
        val l = plan.path.length
        return when {
            cue.shot == Shot.INTRO -> 0.0 to 1f
            cue.shot == Shot.FINISH && cfg.mapReveal -> {
                val p = cue.progress
                when {
                    p < 0.40 -> l to 1f
                    p < 0.46 -> l to (1 - (p - 0.40) / 0.06).toFloat()
                    p < 0.78 -> l * smootherstep((p - 0.46) / 0.32) to 1f
                    else -> l to 1f
                }
            }
            else -> cue.distanceM to 1f
        }
    }

    private fun drawRibbons(vm: ViewMath, upTo: Double, fade: Float) {
        val path = plan.path
        val split = path.index(upTo)
        val pxToWorld = 2.0 * vm.tanHalfFov / height
        val scale = height / 1920.0 * cfg.pathWidth
        val p = ribbonProg
        p.use()
        GLES30.glUniformMatrix4fv(p.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        val accent = look.accent.floats()
        // Each beat of the music lifts the glow and swells the line a little.
        val beat = plan.beatPulse(time.toDouble())
        val glow = (look.pathGlow * cfg.glow * (1 + 0.9 * beat)).toFloat()
        val swell = 1 + 0.18 * beat
        // Still to ride.
        GLES30.glUniform1i(p.loc("uRamp"), 0)
        if (split < path.points.lastIndex) {
            strip(vm, split, path.points.lastIndex, 3.5 * scale, pxToWorld)?.let {
                drawStrip(it, floatArrayOf(1f, 1f, 1f), 0.38f, 1.4f)
            }
        }
        if (split > 0) {
            val ramp = rampStops
            if (ramp != null) {
                GLES30.glUniform1i(p.loc("uRamp"), 1)
                GLES30.glUniform3fv(p.loc("uStops"), ramp.size / 3, ramp, 0)
            }
            if (glow > 0f) strip(vm, 0, split, 34.0 * scale * swell, pxToWorld)?.let { drawStrip(it, accent, (0.30f * glow).coerceAtMost(0.9f) * fade, 3.0f, white = 0f) }
            strip(vm, 0, split, 13.0 * scale * swell, pxToWorld)?.let { drawStrip(it, accent, 0.85f * fade, 1.6f, white = 0f) }
            strip(vm, 0, split, 4.0 * scale, pxToWorld)?.let { drawStrip(it, floatArrayOf(1f, 0.98f, 0.88f), fade, 0.8f, white = 0.6f) }
            GLES30.glUniform1i(p.loc("uRamp"), 0)
        }
        GLES30.glDepthMask(true)
    }

    private class Strip(val buffer: FloatBuffer, val vertices: Int)

    /**
     * One buffer reused for every ribbon and sprite batch, grown when a frame needs more: each is
     * uploaded to the GPU straight away, so nothing needs its own, and no frame allocates.
     */
    private var scratch: FloatBuffer = floatBuffer(64 * 1024)

    private fun scratch(floats: Int): FloatBuffer {
        if (scratch.capacity() < floats) scratch = floatBuffer(maxOf(floats, scratch.capacity() * 2))
        return scratch.apply { clear() }
    }

    /** The trail's colour stops as sRGB floats for the shader, or null for the accent trail. */
    private val rampStops: FloatArray? = TrailRamp.stops(cfg.trailColor)?.takeIf { plan.trail != null }?.let { stops ->
        FloatArray(stops.size * 3) { i -> ((stops[i / 3] shr (16 - 8 * (i % 3))) and 255) / 255f }
    }
    private val trailValues: FloatArray? = plan.trail?.values

    /**
     * Vertices (x, y, z eye-relative; side -1..1; along metres; gap flag; trail colour value) for
     * points [from]..[to],
     * thinned to at most [MAX_RIBBON_POINTS] and lifted a little so they sit on the ground.
     */
    private fun strip(vm: ViewMath, from: Int, to: Int, widthPx: Double, pxToWorld: Double): Strip? {
        val path = plan.path
        val n = to - from + 1
        if (n < 2) return null
        val stride = max(1, ceil(n / MAX_RIBBON_POINTS.toDouble()).toInt())
        val idx = ArrayList<Int>(n / stride + 2)
        var i = from
        while (i < to) {
            idx += i
            i += stride
        }
        idx += to
        val buf = scratch(idx.size * 2 * 7)
        val values = trailValues
        var count = 0
        for ((k, pi) in idx.withIndex()) {
            val pt = path.points[pi]
            val prev = path.points[idx[max(0, k - 1)]]
            val next = path.points[idx[min(idx.lastIndex, k + 1)]]
            val tangent = (next - prev).let { if (it.length < 1e-6) Vec3(1.0, 0.0, 0.0) else it.normalized() }
            val rel = pt - vm.eye
            val toCam = (rel * -1.0).normalized()
            val side = tangent.cross(toCam).normalized()
            val depth = max(rel.dot(vm.forward), 1.0)
            val half = widthPx / 2 * pxToWorld * depth
            // Pull toward the camera so the ribbon wins against the ground it lies on.
            val lifted = rel + toCam * min(depth * 0.004, 40.0)
            val gap = if (path.gap[pi]) 1f else 0f
            for (s in listOf(-1.0, 1.0)) {
                val v = lifted + side * (half * s)
                buf.put(v.x.toFloat()).put(v.y.toFloat()).put(v.z.toFloat())
                buf.put(s.toFloat()).put(path.along[pi].toFloat()).put(gap)
                buf.put(values?.getOrNull(pi) ?: 0.5f)
                count++
            }
        }
        buf.position(0)
        return Strip(buf, count)
    }

    private fun drawStrip(s: Strip, color: FloatArray, alpha: Float, falloff: Float, white: Float = 0f) {
        val p = ribbonProg
        GLES30.glUniform1f(p.loc("uWhite"), white)
        GLES30.glUniform3fv(p.loc("uColor"), 1, color, 0)
        GLES30.glUniform1f(p.loc("uAlpha"), alpha)
        GLES30.glUniform1f(p.loc("uFalloff"), falloff)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ribbonVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, s.vertices * 7 * 4, s.buffer, GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 28, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 28, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, 28, 24)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, s.vertices)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
    }

    /** The comet head at the rider, and a small pin at each moment already passed or held. */
    /** When the 3D bike is in the scene: as the camera dives in, through the ride, until the climb-out. */
    private fun bikeShown(cue: Cue): Boolean = bikeMesh != null && when (cue.shot) {
        Shot.INTRO -> cue.progress > 0.55
        Shot.FINISH -> cue.progress < 0.40
        else -> true
    }

    /**
     * How big to draw the bike: real size up close, scaled up with distance so it keeps about
     * the same height on screen (about a tenth of the frame) when the camera is far behind.
     */
    private fun bikeScale(vm: ViewMath, at: Vec3): Double {
        val depth = (at - vm.eye).dot(vm.forward).coerceAtLeast(1.0)
        return (0.10 * 2 * depth * vm.tanHalfFov / 1.9 * cfg.markerSize).coerceAtLeast(1.0)
    }

    private class BikeBuffers(val vbo: Int, val nbo: Int, val mbo: Int, val count: Int, val shadow: Int)

    private val bikeMesh: BikeBuffers? = if (cfg.marker != MarkerStyle.BIKE) null else run {
        // The bike shader holds up to this many materials.
        check(BikeMaterial.entries.size <= 16) { "Too many bike materials for the shader" }
        val m = BikeModel.build(cfg.rider)
        val b = IntArray(4)
        GLES30.glGenBuffers(4, b, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.positions.size * 4, floatBuffer(m.positions), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[1])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.normals.size * 4, floatBuffer(m.normals), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[2])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.materials.size * 4, floatBuffer(m.materials), GLES30.GL_STATIC_DRAW)
        // A soft oval shadow on the ground under the bike: a fan, darkest in the middle.
        val fan = ArrayList<Float>()
        val seg = 24
        for (i in 0 until seg) {
            val a0 = 2 * Math.PI * i / seg
            val a1 = 2 * Math.PI * (i + 1) / seg
            fan += listOf(0f, 0f, 0.03f, 1f)
            fan += listOf((kotlin.math.cos(a0) * 1.3).toFloat(), (kotlin.math.sin(a0) * 0.55).toFloat(), 0.03f, 0f)
            fan += listOf((kotlin.math.cos(a1) * 1.3).toFloat(), (kotlin.math.sin(a1) * 0.55).toFloat(), 0.03f, 0f)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[3])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, fan.size * 4, floatBuffer(fan.toFloatArray()), GLES30.GL_STATIC_DRAW)
        BikeBuffers(b[0], b[1], b[2], m.vertexCount, b[3])
    }
    private val bikeProg = Program(BIKE_VS, BIKE_FS)
    private val shadowProg = Program(SHADOW_VS, SHADOW_FS)

    /** The rider's 3D bike at [d]: placed, pointed and leaned by the plan, lit by the scene's sun. */
    private fun drawBike(vm: ViewMath, d: Double) {
        val mesh = bikeMesh ?: return
        val frame = plan.bikeFrame(d)
        val (f, l, u) = frame.axes()
        val s = bikeScale(vm, frame.position)
        val rel = frame.position - vm.eye
        val model = floatArrayOf(
            (f.x * s).toFloat(), (f.y * s).toFloat(), (f.z * s).toFloat(),
            (l.x * s).toFloat(), (l.y * s).toFloat(), (l.z * s).toFloat(),
            (u.x * s).toFloat(), (u.y * s).toFloat(), (u.z * s).toFloat(),
        )
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        // Shadow first: flat on the ground plane under the bike (unleaned), blended, no depth write.
        val (_, flatLeft, _) = BikeFrame(frame.position, frame.forward, 0.0).axes()
        val flatUp = f.cross(flatLeft).normalized()
        val shadowModel = floatArrayOf(
            (f.x * s).toFloat(), (f.y * s).toFloat(), (f.z * s).toFloat(),
            (flatLeft.x * s).toFloat(), (flatLeft.y * s).toFloat(), (flatLeft.z * s).toFloat(),
            (flatUp.x * s).toFloat(), (flatUp.y * s).toFloat(), (flatUp.z * s).toFloat(),
        )
        shadowProg.use()
        GLES30.glUniformMatrix4fv(shadowProg.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glUniformMatrix3fv(shadowProg.loc("uModel"), 1, false, shadowModel, 0)
        GLES30.glUniform3f(shadowProg.loc("uPos"), rel.x.toFloat(), rel.y.toFloat(), rel.z.toFloat())
        GLES30.glUniform1f(shadowProg.loc("uAlpha"), (0.45 * (1 - look.nightness * 0.6)).toFloat())
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, mesh.shadow)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 24 * 3)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        // The bike.
        val p = bikeProg
        p.use()
        lookUniforms(p)
        GLES30.glUniformMatrix4fv(p.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glUniformMatrix3fv(p.loc("uModel"), 1, false, model, 0)
        GLES30.glUniform3f(p.loc("uPos"), rel.x.toFloat(), rel.y.toFloat(), rel.z.toFloat())
        GLES30.glUniform1f(p.loc("uFogDist"), fogDist.toFloat())
        val mats = BikeMaterial.entries
        val colors = FloatArray(mats.size * 3)
        mats.forEachIndexed { i, m ->
            val c = when (m) {
                BikeMaterial.PAINT -> Lin.hex(bikePaint and 0xFFFFFF)
                BikeMaterial.HELMET -> look.accent
                else -> Lin.hex(m.rgb)
            }
            colors[i * 3] = c.r.toFloat(); colors[i * 3 + 1] = c.g.toFloat(); colors[i * 3 + 2] = c.b.toFloat()
        }
        GLES30.glUniform3fv(p.loc("uMatColor"), mats.size, colors, 0)
        GLES30.glUniform1fv(p.loc("uMatShine"), mats.size, FloatArray(mats.size) { mats[it].shine }, 0)
        GLES30.glUniform1fv(p.loc("uMatGlow"), mats.size, FloatArray(mats.size) { mats[it].glow }, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, mesh.vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, mesh.nbo)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, mesh.mbo)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, 4, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, mesh.count)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
    }

    /**
     * At each milestone, a ring of sparks flies out from the rider and fades, around a quick
     * flash: accent and white, sized in pixels like the other sprites.
     */
    private fun milestoneBursts(vm: ViewMath, sprites: MutableList<FloatArray>, accent: FloatArray, scale: Double) {
        val t = time.toDouble()
        for ((k, tm) in plan.milestoneTimes.withIndex()) {
            val dt = t - tm
            if (dt < 0 || dt > BURST_S) continue
            val p = dt / BURST_S
            val ease = 1 - (1 - p) * (1 - p) * (1 - p)
            val centre = plan.path.at(plan.milestones[k].distanceM)
            val rel = centre - vm.eye
            val depth = max(rel.dot(vm.forward), 1.0)
            val pxToWorld = 2.0 * vm.tanHalfFov / height * depth
            if (p < 0.4) {
                val a = (1 - p / 0.4).toFloat()
                sprites += floatArrayOf(rel.x.toFloat(), rel.y.toFloat(), rel.z.toFloat(), (520 * scale).toFloat(), 1f, 1f, 1f, 0.8f * a)
            }
            val fadeOut = ((1 - p) * (1 - p)).toFloat()
            for (i in 0 until SPARKS) {
                val ang = 2 * Math.PI * i / SPARKS + k * 0.7
                val jitter = 0.75 + 0.25 * kotlin.math.sin(i * 12.9898 + k)
                val r = (40 + 380 * ease * jitter) * scale * pxToWorld
                val pos = rel + vm.right * (kotlin.math.cos(ang) * r) + vm.up * (kotlin.math.sin(ang) * r)
                val c = if (i % 3 == 0) floatArrayOf(1f, 1f, 1f) else accent
                sprites += floatArrayOf(pos.x.toFloat(), pos.y.toFloat(), pos.z.toFloat(), (34 * (1 - 0.5 * p) * scale).toFloat(), c[0], c[1], c[2], fadeOut)
            }
        }
    }

    private fun drawSprites(vm: ViewMath, upTo: Double, cue: Cue) {
        val scale = height / 1920.0
        val sprites = ArrayList<FloatArray>()
        val accent = look.accent.floats()
        for (m in plan.timeline.moments) {
            if (m.distanceM > upTo + 1) continue
            val pos = plan.path.at(m.distanceM) - vm.eye
            val active = cue.moment == m
            sprites += floatArrayOf(pos.x.toFloat(), pos.y.toFloat(), pos.z.toFloat(), (if (active) 46 else 26) * scale.toFloat(), accent[0], accent[1], accent[2], 0.9f)
        }
        val revealing = cue.shot == Shot.FINISH && cfg.mapReveal && cue.progress in 0.46..0.78
        val headShown = when (cue.shot) {
            Shot.INTRO -> cue.progress > 0.15
            Shot.FINISH -> !cfg.mapReveal || cue.progress < 0.40 || revealing
            else -> true
        }
        val beat = plan.beatPulse(time.toDouble())
        // On the beat, a soft flash of the accent under the bike.
        if (bikeShown(cue) && beat > 0.05) {
            val at = plan.bikeFrame(upTo).position - vm.eye
            sprites += floatArrayOf(at.x.toFloat(), at.y.toFloat(), at.z.toFloat(), (260 * scale * cfg.markerSize).toFloat(), accent[0], accent[1], accent[2], (0.55 * beat).toFloat())
        }
        milestoneBursts(vm, sprites, accent, scale)
        // The 3D bike's headlight glows as dusk falls.
        if (bikeShown(cue) && look.nightness > 0.15) {
            val frame = plan.bikeFrame(upTo)
            val (f, _, u) = frame.axes()
            val s = bikeScale(vm, frame.position)
            val lamp = frame.position + f * (0.76 * s) + u * (1.04 * s) - vm.eye
            sprites += floatArrayOf(lamp.x.toFloat(), lamp.y.toFloat(), lamp.z.toFloat(), (70 * scale * cfg.markerSize).toFloat(), 1f, 0.95f, 0.8f, look.nightness.toFloat())
        }
        if (headShown && !bikeShown(cue)) {
            val head = plan.path.at(upTo) - vm.eye
            val pulse = 1.0 + 0.08 * kotlin.math.sin(cue.progress * 40) + 0.35 * beat
            sprites += floatArrayOf(head.x.toFloat(), head.y.toFloat(), head.z.toFloat(), ((if (cfg.marker == MarkerStyle.BIKE_PHOTO) 55 else 110) * scale * pulse * look.pathGlow * (0.6 + 0.4 * cfg.glow) * cfg.pathWidth.coerceIn(0.8, 1.5)).toFloat(), accent[0], accent[1], accent[2], 1f)
        }
        if (sprites.isEmpty()) return
        val p = spriteProg
        p.use()
        GLES30.glUniformMatrix4fv(p.loc("uViewProj"), 1, false, vm.viewProj, 0)
        GLES30.glUniform2f(p.loc("uPixel"), 2f / width, 2f / height)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        // Sprites stay visible over nearby ground but hide behind ridges.
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        val buf = scratch(sprites.size * 6 * 10)
        val corners = listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to -1f, 1f to 1f, -1f to 1f)
        for (s in sprites) for ((cx, cy) in corners) {
            buf.put(s[0]).put(s[1]).put(s[2]).put(cx).put(cy).put(s[3]).put(s[4]).put(s[5]).put(s[6]).put(s[7])
        }
        buf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, spriteVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, sprites.size * 6 * 10 * 4, buf, GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 40, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 40, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, 40, 24)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, sprites.size * 6)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glDepthMask(true)
    }

    /** Vignette and a light film grain over the scene, before the overlay. */
    private var frameNo = 0
    private val postProg = Program(SKY_VS, POST_FS)

    private fun drawPost() {
        if (!cfg.vignette && !cfg.grain) return
        postProg.use()
        GLES30.glUniform1f(postProg.loc("uVignette"), if (cfg.vignette) 1f else 0f)
        GLES30.glUniform1f(postProg.loc("uGrain"), if (cfg.grain) 1f else 0f)
        GLES30.glUniform1f(postProg.loc("uSeed"), (frameNo++ % 97).toFloat())
        GLES30.glUniform2f(postProg.loc("uSize"), width.toFloat(), height.toFloat())
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        // Output is (grain, grain, grain, factor): colour × factor + grain.
        GLES30.glBlendFuncSeparate(GLES30.GL_ONE, GLES30.GL_SRC_ALPHA, GLES30.GL_ZERO, GLES30.GL_ONE)
        fullScreen(postProg)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun drawOverlay(bmp: Bitmap) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTex)
        if (!overlayAllocated) {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            overlayAllocated = true
        } else {
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
        }
        overlayProg.use()
        GLES30.glUniform1i(overlayProg.loc("uTex"), 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        // Android bitmaps are premultiplied.
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        fullScreen(overlayProg)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    /** A full-screen triangle; the vertex shader makes it from gl_VertexID. */
    private fun fullScreen(@Suppress("UNUSED_PARAMETER") p: Program) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun upload(mesh: TerrainMesh) {
        val b = IntArray(4)
        GLES30.glGenBuffers(4, b, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.positions.size * 4, floatBuffer(mesh.positions), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[1])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.normals.size * 4, floatBuffer(mesh.normals), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[3])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.water.size * 4, floatBuffer(mesh.water), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b[2])
        val ib = ByteBuffer.allocateDirect(mesh.indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        ib.put(mesh.indices).position(0)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, ib, GLES30.GL_STATIC_DRAW)
        meshes += MeshBuffers(b[0], b[1], b[3], b[2], mesh.indices.size)
    }

    /**
     * Terrain positions are absolute, but drawn relative to the eye: the vertex shader subtracts
     * uEye before projecting. Ribbons and sprites are built eye-relative on the CPU.
     */
    fun release() {
        meshes.forEach { GLES30.glDeleteBuffers(4, intArrayOf(it.vbo, it.nbo, it.wbo, it.ibo), 0) }
        buildings?.let { GLES30.glDeleteBuffers(2, intArrayOf(it.vbo, it.ibo), 0) }
        buildingProg.release()
        roads?.let { GLES30.glDeleteBuffers(2, intArrayOf(it.vbo, it.ibo), 0) }
        if (groundTex != 0) GLES30.glDeleteTextures(1, intArrayOf(groundTex), 0)
        shadow?.let {
            GLES30.glDeleteFramebuffers(1, intArrayOf(it.fbo), 0)
            GLES30.glDeleteTextures(1, intArrayOf(it.tex), 0)
        }
        depthProg.release()
        treeProg.release()
        trees?.let { GLES30.glDeleteBuffers(2, intArrayOf(it.vbo, it.ibo), 0) }
        roadProg.release()
        GLES30.glDeleteBuffers(1, intArrayOf(cloudVbo), 0)
        cloudProg.release()
        bikeMesh?.let { GLES30.glDeleteBuffers(4, intArrayOf(it.vbo, it.nbo, it.mbo, it.shadow), 0) }
        bikeProg.release()
        shadowProg.release()
        GLES30.glDeleteBuffers(2, intArrayOf(ribbonVbo, spriteVbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(overlayTex), 0)
        GLES30.glDeleteFramebuffers(2, intArrayOf(fbo, resolveFbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(resolveTex), 0)
        GLES30.glDeleteRenderbuffers(2, intArrayOf(colorRb, depthRb), 0)
        listOf(terrainProg, skyProg, ribbonProg, spriteProg, overlayProg, postProg, copyProg).forEach { it.release() }
    }

    private class Program(vs: String, fs: String) {
        val id: Int
        private val locs = HashMap<String, Int>()

        init {
            val v = compile(GLES30.GL_VERTEX_SHADER, vs)
            val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
            id = GLES30.glCreateProgram()
            GLES30.glAttachShader(id, v)
            GLES30.glAttachShader(id, f)
            GLES30.glLinkProgram(id)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "Link failed: " + GLES30.glGetProgramInfoLog(id) }
            GLES30.glDeleteShader(v)
            GLES30.glDeleteShader(f)
        }

        fun use() = GLES30.glUseProgram(id)
        fun loc(name: String): Int = locs.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
        fun release() = GLES30.glDeleteProgram(id)

        private fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader compile failed: " + GLES30.glGetShaderInfoLog(s) }
            return s
        }
    }

    companion object {
        private const val MAX_RIBBON_POINTS = 6000

        private fun floatBuffer(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        private fun floatBuffer(a: FloatArray): FloatBuffer = floatBuffer(a.size).also { it.put(a).position(0) }

        private fun checkGl(where: String) {
            val e = GLES30.glGetError()
            check(e == GLES30.GL_NO_ERROR) { "GL error 0x${Integer.toHexString(e)} in $where" }
        }

        private const val COMMON = """
            uniform vec3 uLight;
            uniform vec3 uSun;
            uniform vec3 uAmbient;
            uniform vec3 uZenith;
            uniform vec3 uHorizon;
            uniform vec3 uGlow;
            uniform vec3 uHaze;
            uniform float uNight;
            uniform float uTime;
            uniform float uCloud;
            uniform float uCloudScale;
            uniform float uCloudAlt;
            uniform vec2 uWind;
            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }
            float vnoise(vec2 p) {
                vec2 i = floor(p);
                vec2 f = fract(p);
                vec2 u = f * f * (3.0 - 2.0 * f);
                return mix(mix(hash12(i), hash12(i + vec2(1.0, 0.0)), u.x), mix(hash12(i + vec2(0.0, 1.0)), hash12(i + vec2(1.0, 1.0)), u.x), u.y);
            }
            float fbm(vec2 p) {
                float s = 0.0;
                float a = 0.5;
                for (int i = 0; i < 5; i++) {
                    s += a * vnoise(p);
                    p = p * 2.03 + vec2(17.1, 9.2);
                    a *= 0.5;
                }
                return s;
            }
            // Cloud cover at a point in the cloud layer: drifting noise, thinned to the chosen cover.
            float cloudDensity(vec2 xy) {
                if (uCloud <= 0.0) return 0.0;
                float v = fbm(xy / uCloudScale + uWind * uTime);
                float th = 1.0 - uCloud * 0.85;
                return smoothstep(th - 0.08, th + 0.18, v);
            }
            vec3 skyColor(vec3 ray) {
                float up = clamp(ray.z, -1.0, 1.0);
                vec3 c = mix(uZenith, uHorizon, exp(-max(up, 0.0) * 5.0));
                float toSun = max(dot(ray, uLight), 0.0);
                return c + uGlow * (0.55 * pow(toSun, 6.0) + 0.9 * pow(toSun, 80.0));
            }
            vec3 toSrgb(vec3 c) { return pow(clamp(c, 0.0, 1.0), vec3(1.0 / 2.2)); }
        """

        /** Shadow lookup shared by the lit shaders: 1 in sunlight, down to 0 in shadow. */
        const val SHADOW = """
            uniform highp sampler2DShadow uShadowMap;
            uniform mat4 uLightVP;
            uniform vec3 uShadowOrigin;
            uniform float uShadowOn;
            float sunLit(vec3 world, vec3 n) {
                if (uShadowOn < 0.5) return 1.0;
                vec4 p = uLightVP * vec4(world - uShadowOrigin, 1.0);
                vec3 s = p.xyz / p.w * 0.5 + 0.5;
                if (s.x <= 0.0 || s.y <= 0.0 || s.x >= 1.0 || s.y >= 1.0 || s.z >= 1.0) return 1.0;
                float bias = 0.0002 + 0.0006 * (1.0 - clamp(dot(n, uLight), 0.0, 1.0));
                float texel = 1.0 / 2048.0;
                float sum = 0.0;
                for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
                    sum += texture(uShadowMap, vec3(s.xy + vec2(float(i), float(j)) * texel, s.z - bias));
                }
                vec2 e = min(s.xy, 1.0 - s.xy);
                float fade = clamp(min(e.x, e.y) * 10.0, 0.0, 1.0);
                return mix(1.0, 0.25 + 0.75 * sum / 9.0, fade);
            }
        """

        // A triangle covering the screen, from gl_VertexID, with uv 0..1.
        const val SKY_VS = """#version 300 es
            out vec2 vUv;
            void main() {
                vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
                vUv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
        """

        const val SKY_FS = """#version 300 es
            precision highp float;
            in vec2 vUv;
            out vec4 outColor;
            uniform vec3 uRight;
            uniform vec3 uUp;
            uniform vec3 uForward;
            uniform vec2 uTan;
            $COMMON
            void main() {
                vec2 ndc = vUv * 2.0 - 1.0;
                vec3 ray = normalize(uForward + uRight * ndc.x * uTan.x + uUp * ndc.y * uTan.y);
                vec3 c = skyColor(ray);
                // Stars come out as night falls, fading toward the horizon haze.
                if (uNight > 0.0) {
                    vec2 sp = vec2(atan(ray.y, ray.x) * 140.0, ray.z * 220.0);
                    float star = step(0.9965, hash12(floor(sp))) * smoothstep(0.02, 0.25, ray.z);
                    c += vec3(0.9, 0.92, 1.0) * star * uNight;
                }
                outColor = vec4(toSrgb(c), 1.0);
            }
        """

        const val TERRAIN_VS = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in float aWater;
            uniform mat4 uViewProj;
            uniform vec3 uEye;
            out vec3 vWorld;
            out vec3 vRel;
            out vec3 vNormal;
            out float vWater;
            void main() {
                vec3 rel = aPos - uEye;
                vWorld = aPos;
                vRel = rel;
                vNormal = aNormal;
                vWater = aWater;
                gl_Position = uViewProj * vec4(rel, 1.0);
            }
        """

        const val TERRAIN_FS = """#version 300 es
            precision highp float;
            in vec3 vWorld;
            in vec3 vRel;
            in vec3 vNormal;
            in float vWater;
            out vec4 outColor;
            uniform vec3 uWater;
            uniform float uExag;
            uniform vec2 uHeights;
            uniform float uFogDist;
            uniform vec4 uArea;
            uniform float uStopT[6];
            uniform vec3 uStopC[6];
            uniform vec3 uRock;
            uniform float uContours;
            uniform sampler2D uGround;
            uniform float uGroundOn;
            uniform vec4 uGroundArea;
            $COMMON
            $SHADOW
            vec3 ground(float t, float slope) {
                vec3 c = uStopC[0];
                for (int i = 0; i < 5; i++) {
                    float a = uStopT[i];
                    float b = uStopT[i + 1];
                    if (t >= a) c = mix(uStopC[i], uStopC[i + 1], clamp((t - a) / (b - a), 0.0, 1.0));
                }
                return mix(c, uRock, clamp((slope - 0.40) * 1.6, 0.0, 0.6));
            }
            void main() {
                vec3 n = normalize(vNormal);
                float h = vWorld.z / uExag;
                float t = (h - uHeights.x) / (uHeights.y - uHeights.x);
                vec3 c = ground(t, 1.0 - n.z);
                // The map on the ground: green cover, built-up areas and water.
                vec4 gm = vec4(0.0);
                if (uGroundOn > 0.5) {
                    vec2 guv = (vWorld.xy - uGroundArea.xy) / uGroundArea.zw;
                    if (guv.x > 0.0 && guv.y > 0.0 && guv.x < 1.0 && guv.y < 1.0) gm = texture(uGround, guv);
                }
                c = mix(c, vec3(0.085, 0.17, 0.06), gm.r * 0.7);
                c = mix(c, vec3(0.36, 0.34, 0.31), gm.b * 0.55);
                float wet = max(vWater, gm.g);
                float ndl = dot(n, uLight);
                float diffuse = max(ndl, 0.0) * sunLit(vWorld, n);
                float wrap = max((ndl + 0.3) / 1.3, 0.0);
                c *= uAmbient * (0.6 + 0.4 * n.z) + uSun * (0.9 * diffuse + 0.15 * wrap);
                float dist = length(vRel);
                // Contours every 100 m, fading with distance.
                float f = fract(h / 100.0);
                float lineM = min(f, 1.0 - f) * 100.0;
                float widthM = 1.2 + dist / 2500.0;
                if (lineM < widthM) c *= 1.0 - 0.22 * uContours * (1.0 - wet) * (1.0 - lineM / widthM) * exp(-dist / 30000.0);
                vec3 ray = normalize(vRel);
                // Water: a rippled surface reflecting the sky, with the sun's glint on it.
                if (wet > 0.02) {
                    vec2 wp = vWorld.xy / 35.0 + vec2(uTime * 0.6, uTime * 0.4);
                    vec3 wn = normalize(vec3((vnoise(wp) - 0.5) * 0.25, (vnoise(wp + 31.7) - 0.5) * 0.25, 1.0));
                    vec3 refl = reflect(ray, wn);
                    float fres = 0.04 + 0.96 * pow(1.0 - max(dot(-ray, wn), 0.0), 5.0);
                    vec3 wc = mix(uWater * (uAmbient * 0.8 + uSun * 0.25 * max(uLight.z, 0.0)), skyColor(refl), fres);
                    wc += uSun * pow(max(dot(refl, uLight), 0.0), 120.0) * 1.5;
                    c = mix(c, wc, clamp(wet, 0.0, 1.0));
                }
                // Shadows of the clouds overhead, cast along the light.
                vec2 sxy = vWorld.xy + uLight.xy / max(uLight.z, 0.2) * (uCloudAlt - vWorld.z);
                c *= 1.0 - 0.5 * cloudDensity(sxy) * (1.0 - uNight);
                float valley = exp(-(h - uHeights.x) / 220.0) * 0.16 * (1.0 - exp(-dist / 5000.0));
                float fog = 1.0 - exp(-pow(dist / uFogDist, 1.6));
                c = mix(c, uHaze, clamp(fog * 0.9 + valley, 0.0, 0.95));
                // Melt the outer edge of the area into the sky.
                vec2 a = (vWorld.xy - uArea.xy) / uArea.zw;
                float edge = min(min(a.x, 1.0 - a.x), min(a.y, 1.0 - a.y));
                float e = clamp(1.0 - edge / 0.12, 0.0, 1.0);
                vec3 sky = mix(uHorizon, uHaze, 0.5) + uGlow * 0.4 * pow(max(dot(ray, uLight), 0.0), 6.0);
                c = mix(c, sky, e * e);
                outColor = vec4(toSrgb(c), 1.0);
            }
        """

        /** The ground map image: metres a pixel at best, and the largest side. */
        const val GROUND_M_PER_PX = 4.0
        const val GROUND_MAX_PX = 2048
        const val SHADOW_PX = 2048

        const val DEPTH_VS = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 2) in vec3 aInfo;
            uniform mat4 uLightVP;
            uniform vec3 uOrigin;
            uniform float uGrow;
            void main() {
                vec3 p = aPos;
                p.z -= aInfo.z * (1.0 - uGrow);
                gl_Position = uLightVP * vec4(p - uOrigin, 1.0);
            }
        """

        const val DEPTH_FS = """#version 300 es
            precision mediump float;
            void main() {}
        """

        // aInfo: x = across the road (-1..1), y = the road kind, z = metres along it.
        const val ROAD_VS = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aInfo;
            uniform mat4 uViewProj;
            uniform vec3 uEye;
            out vec3 vWorld;
            out vec3 vRel;
            out vec3 vInfo;
            void main() {
                vec3 rel = aPos - uEye;
                vWorld = aPos;
                vRel = rel;
                vInfo = aInfo;
                gl_Position = uViewProj * vec4(rel, 1.0);
            }
        """

        const val ROAD_FS = """#version 300 es
            precision highp float;
            in vec3 vWorld;
            in vec3 vRel;
            in vec3 vInfo;
            out vec4 outColor;
            uniform float uFogDist;
            $COMMON
            $SHADOW
            void main() {
                float kind = floor(vInfo.y + 0.5);
                bool major = kind < 3.5;
                float across = abs(vInfo.x);
                vec3 c = major ? vec3(0.17, 0.17, 0.18) : vec3(0.21, 0.205, 0.20);
                if (kind > 6.5) c = vec3(0.33, 0.26, 0.19); // tracks: packed earth
                // White edge lines and a dashed centre line on the big roads.
                if (major && across > 0.84 && across < 0.92) c = vec3(0.75);
                if (major && across < 0.04 && fract(vInfo.z / 14.0) < 0.5) c = vec3(0.78, 0.70, 0.40);
                vec3 n = vec3(0.0, 0.0, 1.0);
                float lit = max(uLight.z, 0.0) * sunLit(vWorld, n);
                c *= uAmbient * 0.95 + uSun * 0.9 * lit;
                // Street lights on the big roads after dark.
                if (major) c += vec3(1.0, 0.62, 0.30) * 0.10 * uNight * (1.0 - across * 0.6);
                vec2 sxy = vWorld.xy + uLight.xy / max(uLight.z, 0.2) * (uCloudAlt - vWorld.z);
                c *= 1.0 - 0.5 * cloudDensity(sxy) * (1.0 - uNight);
                float dist = length(vRel);
                float fog = 1.0 - exp(-pow(dist / uFogDist, 1.6));
                c = mix(c, uHaze, clamp(fog * 0.9, 0.0, 0.95));
                float a = (1.0 - smoothstep(2500.0, 7000.0, dist)) * smoothstep(1.0, 0.85, across);
                outColor = vec4(toSrgb(c), a);
            }
        """

        /** Camera height over the ground where buildings are whole, and where they've sunk away. */
        const val BUILDINGS_FULL_M = 1_400.0
        const val BUILDINGS_GONE_M = 3_200.0

        const val BUILDING_VS = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec2 aNormalXY;
            layout(location = 2) in vec3 aInfo;
            uniform mat4 uViewProj;
            uniform vec3 uEye;
            uniform float uGrow;
            out vec3 vWorld;
            out vec3 vRel;
            out vec3 vNormal;
            out vec3 vInfo;
            void main() {
                vec3 p = aPos;
                p.z -= aInfo.z * (1.0 - uGrow);
                vec3 rel = p - uEye;
                vWorld = p;
                vRel = rel;
                vNormal = vec3(aNormalXY, 1.0 - min(length(aNormalXY), 1.0));
                vInfo = vec3(aInfo.xy, aInfo.z * uGrow);
                gl_Position = uViewProj * vec4(rel, 1.0);
            }
        """

        // vInfo: x = metres along the walls (negative on roofs), y = the building's paint seed,
        // z = height above the building's base.
        const val BUILDING_FS = """#version 300 es
            precision highp float;
            in vec3 vWorld;
            in vec3 vRel;
            in vec3 vNormal;
            in vec3 vInfo;
            out vec4 outColor;
            uniform float uFogDist;
            $COMMON
            $SHADOW
            // Plastered walls: off-whites, sand, terracotta, pale grey-blue (linear light).
            vec3 paint(float s) {
                vec3 c0 = vec3(0.62, 0.58, 0.50);
                vec3 c1 = vec3(0.52, 0.52, 0.50);
                vec3 c2 = vec3(0.60, 0.45, 0.33);
                vec3 c3 = vec3(0.46, 0.52, 0.56);
                vec3 c4 = vec3(0.70, 0.66, 0.58);
                float k = fract(s * 5.0) * 5.0;
                vec3 c = k < 1.0 ? c0 : k < 2.0 ? c1 : k < 3.0 ? c2 : k < 4.0 ? c3 : c4;
                return c * (0.88 + 0.24 * fract(s * 37.0));
            }
            void main() {
                vec3 n = normalize(vNormal);
                bool roof = vInfo.x < 0.0;
                vec3 base = paint(vInfo.y);
                if (roof) base = mix(base, vec3(0.38, 0.37, 0.36), 0.5);
                float ndl = dot(n, uLight);
                float wrap = max((ndl + 0.3) / 1.3, 0.0);
                vec3 c = base * (uAmbient * (0.75 + 0.35 * n.z) + uSun * (0.85 * max(ndl, 0.0) * sunLit(vWorld, n) + 0.12 * wrap));
                if (!roof) {
                    float lift = vInfo.z;
                    // Darker where the wall meets the ground.
                    c *= 0.7 + 0.3 * smoothstep(0.0, 4.0, lift);
                    // A grid of windows: glass by day, some lit after dark.
                    float fl = fract(lift / 3.2);
                    float col = fract(vInfo.x / 3.0);
                    float win = step(0.32, fl) * step(fl, 0.74) * step(0.3, col) * step(col, 0.7) * step(2.0, lift);
                    vec3 ray = normalize(vRel);
                    vec3 glass = c * 0.45 + skyColor(reflect(ray, n)) * 0.12;
                    c = mix(c, glass, win * 0.7 * (1.0 - uNight));
                    float on = step(0.5, hash12(vec2(floor(vInfo.x / 3.0), floor(lift / 3.2)) + vInfo.y * 113.0));
                    c = mix(c, c * 0.35, win * uNight);
                    c += vec3(1.0, 0.70, 0.36) * win * on * uNight * 0.85;
                }
                vec2 sxy = vWorld.xy + uLight.xy / max(uLight.z, 0.2) * (uCloudAlt - vWorld.z);
                c *= 1.0 - 0.5 * cloudDensity(sxy) * (1.0 - uNight);
                float dist = length(vRel);
                float fog = 1.0 - exp(-pow(dist / uFogDist, 1.6));
                c = mix(c, uHaze, clamp(fog * 0.9, 0.0, 0.95));
                outColor = vec4(toSrgb(c), 1.0);
            }
        """

        /** How long a milestone burst lasts, and how many sparks fly. */
        const val BURST_S = 1.1
        const val SPARKS = 22

        const val BIKE_VS = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in float aMat;
            uniform mat4 uViewProj;
            uniform mat3 uModel;
            uniform vec3 uPos;
            out vec3 vRel;
            out vec3 vNormal;
            flat out int vMat;
            void main() {
                vec3 rel = uPos + uModel * aPos;
                vRel = rel;
                vNormal = normalize(uModel * aNormal);
                vMat = int(aMat + 0.5);
                gl_Position = uViewProj * vec4(rel, 1.0);
            }
        """

        const val BIKE_FS = """#version 300 es
            precision highp float;
            in vec3 vRel;
            in vec3 vNormal;
            flat in int vMat;
            out vec4 outColor;
            uniform vec3 uMatColor[16];
            uniform float uMatShine[16];
            uniform float uMatGlow[16];
            uniform float uFogDist;
            $COMMON
            void main() {
                vec3 n = normalize(vNormal);
                vec3 base = uMatColor[vMat];
                vec3 view = normalize(-vRel);
                float diffuse = max(dot(n, uLight), 0.0);
                vec3 halfV = normalize(uLight + view);
                float spec = pow(max(dot(n, halfV), 0.0), 40.0) * uMatShine[vMat];
                vec3 c = base * (uAmbient * (0.7 + 0.5 * max(n.z, 0.0)) + uSun * 0.95 * diffuse) + uSun * spec * 0.6;
                // Sky reflected in glossy parts, so paint and glass read as paint and glass.
                c += skyColor(reflect(-view, n)) * 0.12 * uMatShine[vMat];
                // Lights glow, more so after dark.
                c = mix(c, base * (1.2 + 1.5 * uNight), uMatGlow[vMat]);
                float fog = 1.0 - exp(-pow(length(vRel) / uFogDist, 1.6));
                c = mix(c, uHaze, fog * 0.5);
                outColor = vec4(toSrgb(c), 1.0);
            }
        """

        const val SHADOW_VS = """#version 300 es
            layout(location = 0) in vec4 aPos;
            uniform mat4 uViewProj;
            uniform mat3 uModel;
            uniform vec3 uPos;
            out float vDark;
            void main() {
                vDark = aPos.w;
                gl_Position = uViewProj * vec4(uPos + uModel * aPos.xyz, 1.0);
            }
        """

        const val SHADOW_FS = """#version 300 es
            precision mediump float;
            in float vDark;
            out vec4 outColor;
            uniform float uAlpha;
            void main() { outColor = vec4(0.0, 0.0, 0.0, uAlpha * vDark * vDark); }
        """

        const val CLOUD_VS = """#version 300 es
            layout(location = 0) in vec3 aPos;
            uniform mat4 uViewProj;
            uniform vec3 uEye;
            out vec3 vWorld;
            out vec3 vRel;
            void main() {
                vWorld = aPos;
                vRel = aPos - uEye;
                gl_Position = uViewProj * vec4(vRel, 1.0);
            }
        """

        const val CLOUD_FS = """#version 300 es
            precision highp float;
            in vec3 vWorld;
            in vec3 vRel;
            out vec4 outColor;
            uniform float uFogDist;
            uniform float uFade;
            uniform vec4 uArea;
            $COMMON
            void main() {
                float dens = cloudDensity(vWorld.xy);
                if (dens < 0.01) discard;
                vec3 ray = normalize(vRel);
                vec3 lit = uAmbient * 1.4 + uSun * 0.75;
                // Thicker cloud toward the light shades this side.
                float self = cloudDensity(vWorld.xy + uLight.xy * uCloudScale * 0.15);
                vec3 col = mix(lit, lit * 0.55, self * 0.6) + uGlow * 0.35 * pow(max(dot(ray, uLight), 0.0), 4.0);
                float dist = length(vRel);
                float fog = 1.0 - exp(-pow(dist / uFogDist, 1.6));
                col = mix(col, uHaze, fog * 0.8);
                vec2 a = (vWorld.xy - uArea.xy) / uArea.zw;
                float edge = clamp(min(min(a.x, 1.0 - a.x), min(a.y, 1.0 - a.y)) / 0.15, 0.0, 1.0);
                outColor = vec4(toSrgb(col), dens * 0.85 * uFade * edge * (1.0 - fog * 0.5) * (1.0 - 0.7 * uNight));
            }
        """

        const val RIBBON_VS = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aInfo;
            layout(location = 2) in float aValue;
            uniform mat4 uViewProj;
            out vec3 vInfo;
            out float vValue;
            void main() {
                vInfo = aInfo;
                vValue = aValue;
                gl_Position = uViewProj * vec4(aPos, 1.0);
            }
        """

        const val RIBBON_FS = """#version 300 es
            precision highp float;
            in vec3 vInfo;
            in float vValue;
            out vec4 outColor;
            uniform vec3 uColor;
            uniform float uAlpha;
            uniform float uFalloff;
            // Colour by speed or climb: six sRGB stops, blended toward white by uWhite.
            uniform int uRamp;
            uniform vec3 uStops[6];
            uniform float uWhite;
            vec3 ramp(float v) {
                float f = clamp(v, 0.0, 1.0) * 5.0;
                int i = int(min(floor(f), 4.0));
                return mix(uStops[i], uStops[i + 1], f - float(i));
            }
            void main() {
                // GPS gaps are dashed: 40 m on, 40 m off.
                if (vInfo.z > 0.5 && fract(vInfo.y / 80.0) > 0.5) discard;
                float s = abs(vInfo.x);
                float a = uAlpha * exp(-s * s * uFalloff * uFalloff) * smoothstep(1.0, 0.85, s);
                vec3 c = uRamp == 1 ? mix(ramp(vValue), vec3(1.0), uWhite) : pow(uColor, vec3(1.0 / 2.2));
                outColor = vec4(c, a);
            }
        """

        const val SPRITE_VS = """#version 300 es
            layout(location = 0) in vec3 aCenter;
            layout(location = 1) in vec3 aCorner;
            layout(location = 2) in vec4 aColor;
            uniform mat4 uViewProj;
            uniform vec2 uPixel;
            out vec2 vUv;
            out vec4 vColor;
            void main() {
                vec4 c = uViewProj * vec4(aCenter, 1.0);
                // Size in pixels whatever the distance; pulled slightly forward in depth.
                c.xy += aCorner.xy * aCorner.z * 0.5 * uPixel * c.w;
                c.z -= 0.002 * c.w;
                gl_Position = c;
                vUv = aCorner.xy;
                vColor = aColor;
            }
        """

        const val SPRITE_FS = """#version 300 es
            precision highp float;
            in vec2 vUv;
            in vec4 vColor;
            out vec4 outColor;
            void main() {
                float r = length(vUv);
                if (r > 1.0) discard;
                float glow = exp(-r * r * 9.0);
                float core = smoothstep(0.16, 0.10, r);
                vec3 c = mix(pow(vColor.rgb, vec3(1.0 / 2.2)), vec3(1.0), core);
                outColor = vec4(c, max(glow * 0.75, core) * vColor.a);
            }
        """

        const val POST_FS = """#version 300 es
            precision highp float;
            in vec2 vUv;
            out vec4 outColor;
            uniform float uSeed;
            uniform vec2 uSize;
            uniform float uVignette;
            uniform float uGrain;
            float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233)) + uSeed * 7.13) * 43758.5453); }
            void main() {
                vec2 d = (vUv - 0.5) * vec2(uSize.x / uSize.y, 1.0);
                float v = 1.0 - 0.38 * uVignette * pow(length(d) / 0.62, 2.2);
                // Grain can't be negative in an 8-bit target, so darken a touch to stay neutral.
                float grain = hash(floor(vUv * uSize)) * 0.03 * uGrain;
                outColor = vec4(vec3(grain), clamp(v, 0.0, 1.0) * (1.0 - 0.015 * uGrain));
            }
        """

        // With uBlur above zero, streaks the frame toward its edges, as speed does: eight taps along
        // the line to the centre, longer further out, none in the middle where the bike is.
        const val COPY_FS = """#version 300 es
            precision mediump float;
            in vec2 vUv;
            out vec4 outColor;
            uniform sampler2D uTex;
            uniform float uBlur;
            uniform float uAspect;
            void main() {
                if (uBlur <= 0.001) {
                    outColor = vec4(texture(uTex, vUv).rgb, 1.0);
                    return;
                }
                vec2 d = vUv - 0.5;
                float edge = smoothstep(0.18, 0.62, length(d * vec2(uAspect, 1.0)));
                vec2 stepUv = d * (0.03 * uBlur * edge / 7.0);
                vec3 c = vec3(0.0);
                for (int k = 0; k < 8; k++) c += texture(uTex, vUv - stepUv * float(k)).rgb;
                outColor = vec4(c / 8.0, 1.0);
            }
        """

        // aSeed: x = the tree's seed, y = the ground height under it.
        const val TREE_VS = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in vec2 aSeed;
            uniform mat4 uViewProj;
            uniform vec3 uEye;
            uniform float uGrow;
            out vec3 vWorld;
            out vec3 vRel;
            out vec3 vNormal;
            out float vSeed;
            void main() {
                vec3 p = aPos;
                p.z = aSeed.y + (p.z - aSeed.y) * uGrow;
                vec3 rel = p - uEye;
                vWorld = p;
                vRel = rel;
                vNormal = aNormal;
                vSeed = aSeed.x;
                gl_Position = uViewProj * vec4(rel, 1.0);
            }
        """

        const val TREE_FS = """#version 300 es
            precision highp float;
            in vec3 vWorld;
            in vec3 vRel;
            in vec3 vNormal;
            in float vSeed;
            out vec4 outColor;
            uniform float uFogDist;
            $COMMON
            $SHADOW
            void main() {
                vec3 n = normalize(vNormal);
                vec3 base = mix(vec3(0.045, 0.10, 0.03), vec3(0.11, 0.18, 0.05), vSeed);
                float ndl = dot(n, uLight);
                float wrap = max((ndl + 0.4) / 1.4, 0.0);
                vec3 c = base * (uAmbient * (0.7 + 0.3 * n.z) + uSun * (0.85 * max(ndl, 0.0) * sunLit(vWorld, n) + 0.15 * wrap));
                vec2 sxy = vWorld.xy + uLight.xy / max(uLight.z, 0.2) * (uCloudAlt - vWorld.z);
                c *= 1.0 - 0.5 * cloudDensity(sxy) * (1.0 - uNight);
                float dist = length(vRel);
                float fog = 1.0 - exp(-pow(dist / uFogDist, 1.6));
                c = mix(c, uHaze, clamp(fog * 0.9, 0.0, 0.95));
                outColor = vec4(toSrgb(c), 1.0);
            }
        """

        const val OVERLAY_FS = """#version 300 es
            precision mediump float;
            in vec2 vUv;
            out vec4 outColor;
            uniform sampler2D uTex;
            void main() {
                // Bitmaps are stored top row first.
                outColor = texture(uTex, vec2(vUv.x, 1.0 - vUv.y));
            }
        """
    }
}
