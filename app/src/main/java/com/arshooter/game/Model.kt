package com.arshooter.game

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Loads the .mesh / .anim files made by tools/convert_assets.py and samples animations.
// Pure Kotlin (no GL), so it can be unit tested on a PC. Matrices are 3x4, row-major, 12 floats.

class MeshData(bytes: ByteArray) {
    val vertexCount: Int; val indexCount: Int; val jointCount: Int
    val minY: Float; val maxY: Float
    val minZ: Float; val maxZ: Float
    val vertices: ByteBuffer   // pos3 normal3 uv2 as floats
    val colors: ByteBuffer     // rgba u8
    val joints: ByteBuffer     // 4 x u8
    val weights: ByteBuffer    // 4 x u8 (sum 255)
    val indices: ByteBuffer    // u16
    val inverseBind: FloatArray
    val png: ByteArray?

    init {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.int == 0x48534D41) { "not a mesh file" }   // "AMSH"
        require(b.int == 1) { "mesh version" }
        vertexCount = b.int; indexCount = b.int; jointCount = b.int
        val pngLen = b.int
        val bounds = FloatArray(6) { b.float }
        minY = bounds[1]; maxY = bounds[4]; minZ = bounds[2]; maxZ = bounds[5]
        fun take(n: Int): ByteBuffer {
            val out = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder())
            val slice = b.slice().order(ByteOrder.LITTLE_ENDIAN); slice.limit(n)
            out.put(slice)   // shortcut: assumes a little-endian device (every Android phone is)
            out.position(0); b.position(b.position() + n); return out
        }
        vertices = take(vertexCount * 32)
        colors = take(vertexCount * 4); joints = take(vertexCount * 4); weights = take(vertexCount * 4)
        indices = take(indexCount * 2)
        inverseBind = FloatArray(jointCount * 12) { b.float }
        png = if (pngLen > 0) ByteArray(pngLen).also { b.get(it) } else null
    }
}

class Clip(val name: String, val fps: Float, val frames: Int, val loop: Boolean, val joints: Int, val data: FloatArray) {
    val duration get() = (frames - 1) / fps

    /** Joint world matrices at time t (seconds) into out (joints*12), lerping between baked frames. */
    fun sample(t: Float, out: FloatArray) {
        var f = t * fps
        val last = frames - 1
        f = if (loop) ((f % last) + last) % last else f.coerceIn(0f, last.toFloat())
        val i = f.toInt().coerceAtMost(last); val j = if (i >= last) last else i + 1
        val w = f - i
        val a = i * joints * 12; val b = j * joints * 12
        for (k in 0 until joints * 12) out[k] = data[a + k] + (data[b + k] - data[a + k]) * w
    }
}

class AnimSet(bytes: ByteArray) {
    val joints: Int
    val clips = HashMap<String, Clip>()

    init {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.int == 0x4D4E4141) { "not an anim file" }   // "AANM"
        require(b.int == 1) { "anim version" }
        joints = b.int
        repeat(b.int) {
            val name = ByteArray(b.get().toInt() and 0xff).also { b.get(it) }.decodeToString()
            val fps = b.float; val frames = b.int; val loop = b.get().toInt() != 0
            val data = FloatArray(frames * joints * 12) { halfToFloat(b.short) }
            clips[name] = Clip(name, fps, frames, loop, joints, data)
        }
    }
}

fun halfToFloat(h: Short): Float {
    val bits = h.toInt() and 0xffff
    val sign = bits shr 15; val exp = (bits shr 10) and 0x1f; val mant = bits and 0x3ff
    val v = when (exp) {
        0 -> mant / 1024f * (1f / 16384f)                                 // subnormal
        31 -> if (mant == 0) Float.POSITIVE_INFINITY else Float.NaN
        else -> (1f + mant / 1024f) * Math.scalb(1f, exp - 15)
    }
    return if (sign == 1) -v else v
}

/** out = a * b for 3x4 matrices (implicit last row 0 0 0 1). */
fun mul34(a: FloatArray, ao: Int, b: FloatArray, bo: Int, out: FloatArray, oo: Int) {
    for (r in 0..2) {
        val a0 = a[ao + r * 4]; val a1 = a[ao + r * 4 + 1]; val a2 = a[ao + r * 4 + 2]; val a3 = a[ao + r * 4 + 3]
        for (c in 0..3) out[oo + r * 4 + c] = a0 * b[bo + c] + a1 * b[bo + 4 + c] + a2 * b[bo + 8 + c] + if (c == 3) a3 else 0f
    }
}

/**
 * Which clip an enemy plays and how far in; crossfades for a moment when the clip changes.
 * Lives on the GL thread with the renderer, one per enemy.
 */
class AnimState {
    var clip: Clip? = null; var time = 0f; var speed = 1f
    private var prev: Clip? = null; private var prevTime = 0f; private var prevSpeed = 1f
    private var fade = 0f
    private val b = FloatArray(MAX_JOINTS * 12)
    // Book-keeping the renderer uses to notice changes between frames.
    var lastX = Float.NaN; var lastZ = Float.NaN; var moveSpeed = 0f
    var age = 0f; var attacking = false; var stepTimer = 0f

    fun play(c: Clip, speed: Float = 1f, restart: Boolean = false) {
        if (c === clip && !restart) { this.speed = speed; return }
        prev = clip; prevTime = time; prevSpeed = this.speed
        fade = if (prev == null) 0f else FADE
        clip = c; time = 0f; this.speed = speed
    }

    fun advance(dt: Float) { time += dt * speed; prevTime += dt * prevSpeed; fade = (fade - dt).coerceAtLeast(0f) }

    /** Joint world matrices for this frame. */
    fun pose(out: FloatArray) {
        val c = clip ?: return
        c.sample(time, out)
        val p = prev
        if (fade > 0f && p != null) {
            p.sample(prevTime, b)
            val w = fade / FADE
            for (k in 0 until c.joints * 12) out[k] = out[k] + (b[k] - out[k]) * w
        }
    }

    companion object { const val FADE = 0.18f; const val MAX_JOINTS = 32 }
}
