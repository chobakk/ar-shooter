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
        begin()   // cheap; models drawn in between use their own program and buffers
        Matrix.multiplyMM(mvp, 0, viewProj, 0, model, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "mvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "model"), 1, false, model, 0)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "color"), r, g, b, a)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "light"), light)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 36)
    }

}

/** A model uploaded to the GPU. */
class GpuMesh(val data: MeshData, val vbo: IntArray, val texture: Int)

/** Draws textured, skinned models (enemies) and static ones (guns), lit like the boxes. */
class ModelRenderer {
    private var prog = 0
    private var white = 0
    private val mvp = FloatArray(16)
    private var uMvp = 0; private var uModel = 0; private var uBones = 0; private var uTint = 0; private var uFlash = 0
    private var uLight = 0; private var uRim = 0; private var uEye = 0; private var uTex = 0
    private val aLoc = IntArray(6)
    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f)

    fun create() {
        prog = program(
            "uniform mat4 mvp; uniform mat4 model; uniform vec4 bones[${AnimState.MAX_JOINTS * 3}];\n" +
                "attribute vec3 p; attribute vec3 n; attribute vec2 uv; attribute vec4 col; attribute vec4 j; attribute vec4 w;\n" +
                "varying vec2 vuv; varying vec4 vcol; varying vec3 vn; varying vec3 vpos;\n" +
                "vec3 tr(int b, vec4 v){ return vec3(dot(bones[b*3],v), dot(bones[b*3+1],v), dot(bones[b*3+2],v)); }\n" +
                "void main(){ vec4 v=vec4(p,1.0); vec4 m=vec4(n,0.0);\n" +
                " vec3 sp = tr(int(j.x),v)*w.x + tr(int(j.y),v)*w.y + tr(int(j.z),v)*w.z + tr(int(j.w),v)*w.w;\n" +
                " vec3 sn = tr(int(j.x),m)*w.x + tr(int(j.y),m)*w.y + tr(int(j.z),m)*w.z + tr(int(j.w),m)*w.w;\n" +
                " gl_Position = mvp*vec4(sp,1.0); vn = (model*vec4(sn,0.0)).xyz; vpos = (model*vec4(sp,1.0)).xyz; vuv = uv; vcol = col; }",
            "precision mediump float; uniform sampler2D tex; uniform vec4 tint; uniform vec4 flash; uniform vec4 rim;\n" +
                "uniform float light; uniform vec3 eye; varying vec2 vuv; varying vec4 vcol; varying vec3 vn; varying vec3 vpos;\n" +
                "void main(){ vec3 N = normalize(vn); vec3 V = normalize(eye - vpos);\n" +
                " vec3 base = texture2D(tex, vuv).rgb * vcol.rgb * tint.rgb;\n" +
                " float d = max(dot(N, normalize(vec3(0.3,1.0,0.4))), 0.0);\n" +
                " float r = pow(1.0 - max(dot(N, V), 0.0), 2.5);\n" +
                " vec3 c = base*(0.5+0.6*d)*light + rim.rgb*r*rim.a + vec3(0.12)*r;\n" +
                " gl_FragColor = vec4(mix(c, flash.rgb, flash.a), tint.a); }",
        )
        listOf("p", "n", "uv", "col", "j", "w").forEachIndexed { i, name -> aLoc[i] = GLES20.glGetAttribLocation(prog, name) }
        uMvp = GLES20.glGetUniformLocation(prog, "mvp"); uModel = GLES20.glGetUniformLocation(prog, "model")
        uBones = GLES20.glGetUniformLocation(prog, "bones"); uTint = GLES20.glGetUniformLocation(prog, "tint")
        uFlash = GLES20.glGetUniformLocation(prog, "flash"); uLight = GLES20.glGetUniformLocation(prog, "light")
        uRim = GLES20.glGetUniformLocation(prog, "rim"); uEye = GLES20.glGetUniformLocation(prog, "eye")
        uTex = GLES20.glGetUniformLocation(prog, "tex")
        white = texture(android.graphics.Bitmap.createBitmap(intArrayOf(-1), 1, 1, android.graphics.Bitmap.Config.ARGB_8888))
    }

    private fun texture(bmp: android.graphics.Bitmap): Int {
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        return t[0]
    }

    /** Uploads a mesh; call on the GL thread. */
    fun upload(d: MeshData): GpuMesh {
        val ids = IntArray(5); GLES20.glGenBuffers(5, ids, 0)
        fun put(target: Int, id: Int, buf: java.nio.Buffer, size: Int) {
            GLES20.glBindBuffer(target, id); GLES20.glBufferData(target, size, buf, GLES20.GL_STATIC_DRAW)
        }
        put(GLES20.GL_ARRAY_BUFFER, ids[0], d.vertices, d.vertexCount * 32)
        put(GLES20.GL_ARRAY_BUFFER, ids[1], d.colors, d.vertexCount * 4)
        put(GLES20.GL_ARRAY_BUFFER, ids[2], d.joints, d.vertexCount * 4)
        put(GLES20.GL_ARRAY_BUFFER, ids[3], d.weights, d.vertexCount * 4)
        put(GLES20.GL_ELEMENT_ARRAY_BUFFER, ids[4], d.indices, d.indexCount * 2)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0); GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        val tex = d.png?.let { png -> android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size)?.let { texture(it) } } ?: white
        return GpuMesh(d, ids, tex)
    }

    /**
     * palette: joints*12 skinning matrices (null = static mesh). tint rgba multiplies the colours (a = opacity),
     * flash rgba blends towards a colour, rim rgba adds a coloured edge glow.
     */
    fun draw(
        g: GpuMesh, model: FloatArray, viewProj: FloatArray, eye: FloatArray, palette: FloatArray?, light: Float,
        tint: FloatArray = ONE, flash: FloatArray = NONE, rim: FloatArray = NONE,
    ) {
        GLES20.glUseProgram(prog)
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        Matrix.multiplyMM(mvp, 0, viewProj, 0, model, 0)
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0)
        if (palette != null) GLES20.glUniform4fv(uBones, g.data.jointCount * 3, palette, 0)
        else GLES20.glUniform4fv(uBones, 3, identity, 0)
        GLES20.glUniform4fv(uTint, 1, tint, 0); GLES20.glUniform4fv(uFlash, 1, flash, 0); GLES20.glUniform4fv(uRim, 1, rim, 0)
        GLES20.glUniform1f(uLight, light); GLES20.glUniform3f(uEye, eye[0], eye[1], eye[2])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, g.texture)
        GLES20.glUniform1i(uTex, 0)
        val v = g.vbo
        fun attr(loc: Int, id: Int, n: Int, type: Int, norm: Boolean, stride: Int, off: Int) {
            if (loc < 0) return
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, id)
            GLES20.glVertexAttribPointer(loc, n, type, norm, stride, off); GLES20.glEnableVertexAttribArray(loc)
        }
        attr(aLoc[0], v[0], 3, GLES20.GL_FLOAT, false, 32, 0)
        attr(aLoc[1], v[0], 3, GLES20.GL_FLOAT, false, 32, 12)
        attr(aLoc[2], v[0], 2, GLES20.GL_FLOAT, false, 32, 24)
        attr(aLoc[3], v[1], 4, GLES20.GL_UNSIGNED_BYTE, true, 4, 0)
        attr(aLoc[4], v[2], 4, GLES20.GL_UNSIGNED_BYTE, false, 4, 0)
        attr(aLoc[5], v[3], 4, GLES20.GL_UNSIGNED_BYTE, true, 4, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, v[4])
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, g.data.indexCount, GLES20.GL_UNSIGNED_SHORT, 0)
        for (l in aLoc) if (l >= 0) GLES20.glDisableVertexAttribArray(l)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0); GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    companion object { val ONE = floatArrayOf(1f, 1f, 1f, 1f); val NONE = floatArrayOf(0f, 0f, 0f, 0f) }
}
