package com.sunlocator.ar.gl

import android.opengl.GLES30
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer

data class ProjectedPoint(
    val x: Float,
    val y: Float,
    val visible: Boolean
)

/**
 * Low-level OpenGL ES 3.0 shader, buffer, and 3D->2D projection helpers.
 */
object GlUtils {

    fun compileShader(type: Int, source: String): Int {
        // GLSL ES 3.0 strictly requires '#version 300 es' on line 1 with no leading blank lines.
        val normalizedSource = source.trimIndent().trimStart()
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, normalizedSource)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw RuntimeException("OpenGL shader compilation failed: $log")
        }
        return shader
    }

    fun linkProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw RuntimeException("OpenGL program link failed: $log")
        }
        return program
    }

    fun createFloatBuffer(data: FloatArray): FloatBuffer {
        return ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }
    }

    fun createShortBuffer(data: ShortArray): ShortBuffer {
        return ByteBuffer.allocateDirect(data.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply {
                put(data)
                position(0)
            }
    }

    /**
     * Projects a 3D world point (x, y, z) through a column-major 4x4 [vpMatrix]
     * into Android screen pixel coordinates (origin top-left).
     */
    fun projectWorldToScreen(
        wx: Float,
        wy: Float,
        wz: Float,
        vpMatrix: FloatArray,
        viewportWidth: Int,
        viewportHeight: Int
    ): ProjectedPoint {
        if (viewportWidth <= 0 || viewportHeight <= 0) {
            return ProjectedPoint(0f, 0f, false)
        }
        val inVec = floatArrayOf(wx, wy, wz, 1f)
        val clip = FloatArray(4)
        Matrix.multiplyMV(clip, 0, vpMatrix, 0, inVec, 0)

        val w = clip[3]
        if (w <= 0.0001f) {
            return ProjectedPoint(0f, 0f, false)
        }
        val ndcX = clip[0] / w
        val ndcY = clip[1] / w
        val ndcZ = clip[2] / w

        val visible = ndcZ in -1f..1f && ndcX in -1.25f..1.25f && ndcY in -1.25f..1.25f
        val sx = (ndcX * 0.5f + 0.5f) * viewportWidth
        val sy = (1f - (ndcY * 0.5f + 0.5f)) * viewportHeight
        return ProjectedPoint(sx, sy, visible)
    }

    /**
     * Builds a perspective projection matrix from explicit horizontal and vertical FOV angles
     * in degrees — critical for zero-drift dynamic FOV synchronization in Camera AR.
     */
    fun perspectiveFromFovXY(
        outMatrix: FloatArray,
        fovXDeg: Float,
        fovYDeg: Float,
        near: Float,
        far: Float
    ) {
        val tanHalfX = kotlin.math.tan(Math.toRadians((fovXDeg.coerceIn(1f, 175f) * 0.5).toDouble())).toFloat()
        val tanHalfY = kotlin.math.tan(Math.toRadians((fovYDeg.coerceIn(1f, 175f) * 0.5).toDouble())).toFloat()

        val fX = 1f / tanHalfX
        val fY = 1f / tanHalfY
        val rangeInv = 1f / (near - far)

        outMatrix.fill(0f)
        outMatrix[0] = fX
        outMatrix[5] = fY
        outMatrix[10] = (near + far) * rangeInv
        outMatrix[11] = -1f
        outMatrix[14] = 2f * near * far * rangeInv
    }
}
