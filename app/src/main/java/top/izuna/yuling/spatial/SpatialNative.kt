package top.izuna.yuling.spatial

import java.nio.ByteBuffer

internal object SpatialNative {
    init { System.loadLibrary("folia_bridge") }
    const val DAILY_SPATIAL_FLOATS = DailySpatialProtocol.FLOATS
    private external fun nativeDailySpatialCreate(): Long
    fun dailySpatialCreate(): Long = nativeDailySpatialCreate()
    private external fun nativeDailySpatialRelease(id: Long): Unit
    fun dailySpatialRelease(id: Long): Unit = nativeDailySpatialRelease(id)
    private external fun nativeDailySpatialCommand(id: Long, op: Int, index: Int, a: Float, b: Float): Boolean
    fun dailySpatialCommand(id: Long, op: Int, index: Int, a: Float, b: Float): Boolean = nativeDailySpatialCommand(id, op, index, a, b)
    private external fun nativeDailySpatialHit(id: Long, x: Float, y: Float): Int
    fun dailySpatialHit(id: Long, x: Float, y: Float): Int = nativeDailySpatialHit(id, x, y)
    private external fun nativeDailySpatialStep(id: Long, dt: Float, w: Float, h: Float, output: ByteBuffer): Boolean
    fun dailySpatialStep(id: Long, dt: Float, w: Float, h: Float, output: ByteBuffer): Boolean = nativeDailySpatialStep(id, dt, w, h, output)
    private external fun nativeCoverAccent(pixels: IntArray): Int
    fun coverAccent(pixels: IntArray): Int = nativeCoverAccent(pixels)
    private external fun nativeCoverClusters(pixels: IntArray,width: Int,height: Int,output: IntArray): Boolean
    fun coverClusters(pixels: IntArray,width: Int,height: Int): IntArray? = IntArray(12).takeIf {nativeCoverClusters(pixels,width,height,it)}
    private external fun nativeLyricPreloadQuota(period: Long, elapsed: Long, cost: Long, remaining: Int): Int
    fun lyricPreloadQuota(period: Long, elapsed: Long, cost: Long, remaining: Int): Int = nativeLyricPreloadQuota(period, elapsed, cost, remaining)
    private external fun nativeDailyContextBlurKernel(radius: Float, density: Float, output: ByteBuffer): Boolean
    fun dailyContextBlurKernel(radius: Float, density: Float, output: ByteBuffer): Boolean = nativeDailyContextBlurKernel(radius, density, output)
    private external fun nativeDailyBlurRegions(height: Int, density: Float, top: Float, bottom: Float, radius: Float): Long
    fun dailyBlurRegions(height: Int, density: Float, top: Float, bottom: Float, radius: Float): Long = nativeDailyBlurRegions(height, density, top, bottom, radius)
    private external fun nativeDailyMeshLevel(span: Float, radius: Float, density: Float): Int
    fun dailyMeshLevel(span: Float, radius: Float, density: Float): Int = nativeDailyMeshLevel(span, radius, density)
    private external fun nativeDailySnapshotPixels(rgba: ByteBuffer, width: Int, height: Int, argb: IntArray): Boolean
    fun dailySnapshotPixels(rgba: ByteBuffer, width: Int, height: Int, argb: IntArray): Boolean = nativeDailySnapshotPixels(rgba, width, height, argb)
    private external fun nativeDailyRhineMesh(kind: Int, output: ByteBuffer): Int
    fun dailyRhineMesh(kind: Int, output: ByteBuffer): Int = nativeDailyRhineMesh(kind, output)
    private external fun nativeDailyRhineIndexedMesh(kind: Int, vertices: ByteBuffer, indices: ByteBuffer): Long
    fun dailyRhineIndexedMesh(kind: Int, vertices: ByteBuffer, indices: ByteBuffer): Long = nativeDailyRhineIndexedMesh(kind, vertices, indices)
    private external fun nativeDailyRhinePack(scene: ByteBuffer, bindings: ByteBuffer, output: ByteBuffer, foreground: Boolean): Int
    fun dailyRhinePack(scene: ByteBuffer, bindings: ByteBuffer, output: ByteBuffer, foreground: Boolean): Int = nativeDailyRhinePack(scene, bindings, output, foreground)
    private external fun nativeDailyRhinePackChanged(scene: ByteBuffer, bindings: ByteBuffer, output: ByteBuffer, previousCount: Int): Long
    fun dailyRhinePackChanged(scene: ByteBuffer, bindings: ByteBuffer, output: ByteBuffer, previousCount: Int): Long = nativeDailyRhinePackChanged(scene, bindings, output, previousCount)
    private external fun nativeDailyPackInstances(scene: ByteBuffer, bindings: ByteBuffer, output: ByteBuffer, density: Float): Long
    fun dailyPackInstances(scene: ByteBuffer, bindings: ByteBuffer, output: ByteBuffer, density: Float): Long = nativeDailyPackInstances(scene, bindings, output, density)
    private external fun nativeLiquidGlassRender(output: IntArray, width: Int, height: Int, radius: Float, time: Float, dark: Boolean, accent: Int): Boolean
    fun liquidGlassRender(output: IntArray, width: Int, height: Int, radius: Float, time: Float, dark: Boolean, accent: Int): Boolean = nativeLiquidGlassRender(output, width, height, radius, time, dark, accent)
    const val GRID3D_SLOTS = 24
    const val GRID3D_FLOATS = 8 + GRID3D_SLOTS * 6
    private external fun nativeGrid3DCreate(): Long
    fun grid3dCreate(): Long = nativeGrid3DCreate()
    private external fun nativeGrid3DRelease(id: Long): Unit
    fun grid3dRelease(id: Long): Unit = nativeGrid3DRelease(id)
    private external fun nativeGrid3DConfigure(id: Long, count: Int, cover: Float, gap: Float, maxDistance: Float): Boolean
    fun grid3dConfigure(id: Long, count: Int, cover: Float, gap: Float, maxDistance: Float): Boolean = nativeGrid3DConfigure(id, count, cover, gap, maxDistance)
    private external fun nativeGrid3DStep(id: Long, dt: Float, width: Float, height: Float, output: FloatArray): Boolean
    fun grid3dStep(id: Long, dt: Float, width: Float, height: Float, output: FloatArray): Boolean = nativeGrid3DStep(id, dt, width, height, output)
    private external fun nativeGrid3DDrag(id: Long, deltaDp: Float): Boolean
    fun grid3dDrag(id: Long, deltaDp: Float): Boolean = nativeGrid3DDrag(id, deltaDp)
    private external fun nativeGrid3DFling(id: Long, velocityDp: Float): Boolean
    fun grid3dFling(id: Long, velocityDp: Float): Boolean = nativeGrid3DFling(id, velocityDp)
    private external fun nativeGrid3DFocus(id: Long, index: Int): Boolean
    fun grid3dFocus(id: Long, index: Int): Boolean = nativeGrid3DFocus(id, index)
    private external fun nativeGrid3DFocused(id: Long): Int
    fun grid3dFocused(id: Long): Int = nativeGrid3DFocused(id)
    private external fun nativeGrid3DTap(id: Long, x: Float, y: Float, width: Float, height: Float): Int
    fun grid3dTap(id: Long, x: Float, y: Float, width: Float, height: Float): Int = nativeGrid3DTap(id, x, y, width, height)
}
