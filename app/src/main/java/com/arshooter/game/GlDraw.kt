package com.arshooter.game

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

private fun floats(a: FloatArray): FloatBuffer =
    ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

private fun program(vs: String, fs: String): Int {
    fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also {
        GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
        val ok = IntArray(1); GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader error: " + GLES20.glGetShaderInfoLog(it) }
    }
    return GLES20.glCreateProgram().also {
        GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(it)
    }
}

/** Draws the phone camera image full screen. */
class BackgroundRenderer {
    var textureId = 0; private set
    private var prog = 0
    private val quad = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val uv = floats(FloatArray(8))

    fun create() {
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); textureId = t[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, textureId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        prog = program(
            "attribute vec4 p; attribute vec2 t; varying vec2 v; void main(){ gl_Position=p; v=t; }",
            "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 v; " +
                "uniform samplerExternalOES s; void main(){ gl_FragColor=texture2D(s,v); }",
        )
    }

    fun draw(frame: Frame) {
        if (frame.hasDisplayGeometryChanged()) {
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, uv)
        }
        if (frame.timestamp == 0L) return
        quad.position(0); uv.position(0)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST); GLES20.glDepthMask(false)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "s"), 0)
        val p = GLES20.glGetAttribLocation(prog, "p"); val t = GLES20.glGetAttribLocation(prog, "t")
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glEnableVertexAttribArray(p); GLES20.glEnableVertexAttribArray(t)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(p); GLES20.glDisableVertexAttribArray(t)
        GLES20.glDepthMask(true); GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }
}

/** Draws lit, coloured unit cubes (centre at origin, size 1). Enemies are built from these. */
class BoxRenderer {
    private var prog = 0
    private val verts: FloatBuffer
    private val mvp = FloatArray(16)

    init {
        // 6 faces x 2 triangles; each vertex: x,y,z, nx,ny,nz
        val faces = arrayOf(
            floatArrayOf(1f, 0f, 0f), floatArrayOf(-1f, 0f, 0f), floatArrayOf(0f, 1f, 0f),
            floatArrayOf(0f, -1f, 0f), floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, -1f),
        )
        val out = ArrayList<Float>()
        for (n in faces) {
            // two axes perpendicular to n
            val a = if (n[0] != 0f) floatArrayOf(0f, 1f, 0f) else floatArrayOf(1f, 0f, 0f)
            val b = cross(n, a)
            val c = FloatArray(4 * 3)
            val signs = arrayOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f)
            signs.forEachIndexed { i, (sa, sb) -> for (k in 0..2) c[i * 3 + k] = 0.5f * (n[k] + sa * a[k] + sb * b[k]) }
            for (i in intArrayOf(0, 1, 2, 0, 2, 3)) { for (k in 0..2) out.add(c[i * 3 + k]); for (k in 0..2) out.add(n[k]) }
        }
        verts = floats(out.toFloatArray())
    }

    fun create() {
        prog = program(
            "uniform mat4 mvp; uniform mat4 model; attribute vec3 p; attribute vec3 n; varying vec3 vn; " +
                "void main(){ gl_Position = mvp*vec4(p,1.0); vn = mat3(model)*n; }",
            "precision mediump float; uniform vec4 color; uniform float light; varying vec3 vn; " +
                "void main(){ float d = max(dot(normalize(vn), normalize(vec3(0.3,1.0,0.4))), 0.0); " +
                "gl_FragColor = vec4(color.rgb*(0.45+0.6*d)*light, color.a); }",
        )
    }

    /** Must be called once per frame before draw(). */
    fun begin() {
        GLES20.glUseProgram(prog)
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        val p = GLES20.glGetAttribLocation(prog, "p"); val n = GLES20.glGetAttribLocation(prog, "n")
        verts.position(0); GLES20.glVertexAttribPointer(p, 3, GLES20.GL_FLOAT, false, 24, verts)
        verts.position(3); GLES20.glVertexAttribPointer(n, 3, GLES20.GL_FLOAT, false, 24, verts)
        GLES20.glEnableVertexAttribArray(p); GLES20.glEnableVertexAttribArray(n)
    }

    fun draw(model: FloatArray, viewProj: FloatArray, r: Float, g: Float, b: Float, a: Float = 1f, light: Float = 1f) {
        Matrix.multiplyMM(mvp, 0, viewProj, 0, model, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "mvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "model"), 1, false, model, 0)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "color"), r, g, b, a)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "light"), light)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 36)
    }

}
