package org.classicmac.app.emulator

import android.content.Context
import android.opengl.GLES20 as GL
import android.opengl.GLSurfaceView
import android.view.Choreographer
import android.view.GestureDetector
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import org.classicmac.app.data.AppSettings
import org.classicmac.app.data.MouseMode
import org.classicmac.app.data.ScreenScale
import org.classicmac.core.FrameFormat
import org.classicmac.core.MachineCore
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

private data class Viewport(val left: Int, val top: Int, val width: Int, val height: Int) {
    fun contains(x: Float, y: Float): Boolean =
        x >= left && x < left + width && y >= top && y < top + height
}

private fun viewport(width: Int, height: Int, scale: ScreenScale, format: FrameFormat): Viewport {
    val fit = minOf(width.toFloat() / format.width, height.toFloat() / format.height)
    val factor = if (scale == ScreenScale.INTEGER && fit >= 1f) fit.toInt().toFloat() else fit
    val targetWidth = (format.width * factor).roundToInt()
    val targetHeight = (format.height * factor).roundToInt()
    return Viewport((width - targetWidth) / 2, (height - targetHeight) / 2, targetWidth, targetHeight)
}

internal class MacSurfaceView(context: Context, private val format: FrameFormat) : GLSurfaceView(context) {
    private val screen = MacRenderer(format)
    private var playing = false
    private var lifecycle: Lifecycle? = null
    private val surfaceObserver = object : DefaultLifecycleObserver {
        override fun onResume(owner: LifecycleOwner) {
            this@MacSurfaceView.onResume()
            requestRender()
            schedule()
        }

        override fun onPause(owner: LifecycleOwner) {
            unschedule()
            resetInput()
            this@MacSurfaceView.onPause()
        }
    }
    private var scheduled = false
    private var mode = MouseMode.TRACKPAD
    private var drag = false
    private var fingerDown = false
    private var touchAccepted = false
    private var previousX = 0f
    private var previousY = 0f
    private var remainderX = 0f
    private var remainderY = 0f
    private var mouseButtons = 0
    private var volumeKeysMouse = false
    private val textInput = MacTextInput(this) {
        playing && isAttachedToWindow && hasFocus() && hasWindowFocus()
    }
    private val pressedHardware = mutableMapOf<Int, Int>()
    private val vsync = Choreographer.FrameCallback {
        scheduled = false
        if (isAttachedToWindow && playing) {
            if (MachineCore.hasFrameChanges()) requestRender()
            schedule()
        }
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean = touchAccepted

        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (touchAccepted) click(event)
            return touchAccepted
        }

        override fun onDoubleTapEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP && touchAccepted) click(event)
            return touchAccepted
        }

        override fun onLongPress(event: MotionEvent) {
            if (playing && touchAccepted && fingerDown) {
                drag = true
                if (mode == MouseMode.DIRECT) absolute(event.x, event.y)
                button(BUTTON_TOUCH, true)
            }
        }
    })

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(screen)
        renderMode = RENDERMODE_WHEN_DIRTY
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Экран Macintosh"
    }

    fun display(settings: AppSettings, play: Boolean) {
        if (mode != settings.mouse) {
            resetInput()
            mode = settings.mouse
        }
        if (volumeKeysMouse && !settings.volumeKeysMouse) {
            updateMouseButtons(mouseButtons and (BUTTON_VOLUME_UP or BUTTON_VOLUME_DOWN).inv())
        }
        volumeKeysMouse = settings.volumeKeysMouse
        screen.scale = settings.scale
        screen.linear = settings.linearFilter
        if (playing && !play) {
            hideKeyboard()
            resetInput()
        }
        playing = play
        if (play) schedule() else unschedule()
        requestRender()
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection =
        textInput.connection(outAttrs)

    fun showKeyboard() {
        if (!playing || !requestFocus()) return
        post {
            if (playing && isAttachedToWindow && hasFocus()) {
                context.getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun hideKeyboard() {
        val token = windowToken ?: return
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
    }

    fun handleVolumeKey(event: KeyEvent): Boolean {
        if (!playing || !volumeKeysMouse || !hasWindowFocus()) return false
        val source = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> BUTTON_VOLUME_UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> BUTTON_VOLUME_DOWN
            else -> return false
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> button(source, true)
            KeyEvent.ACTION_UP -> button(source, false)
            else -> return false
        }
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lifecycle = findViewTreeLifecycleOwner()?.lifecycle
        lifecycle?.addObserver(surfaceObserver)
        requestFocus()
        schedule()
    }

    override fun onDetachedFromWindow() {
        lifecycle?.removeObserver(surfaceObserver)
        lifecycle = null
        hideKeyboard()
        unschedule()
        resetInput()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) resetInput()
    }

    private fun resetInput() {
        fingerDown = false
        touchAccepted = false
        mouseButtons = 0
        drag = false
        textInput.clear()
        pressedHardware.clear()
        if (playing) MachineCore.releaseInput()
    }

    private fun schedule() {
        if (!playing || scheduled || !isAttachedToWindow) return
        scheduled = true
        Choreographer.getInstance().postFrameCallback(vsync)
    }

    private fun unschedule() {
        if (!scheduled) return
        scheduled = false
        Choreographer.getInstance().removeFrameCallback(vsync)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!playing) return false
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return hardwareMouse(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                fingerDown = true
                drag = false
                previousX = event.x
                previousY = event.y
                remainderX = 0f
                remainderY = 0f
                touchAccepted = mode == MouseMode.TRACKPAD || bounds().contains(event.x, event.y)
                if (touchAccepted && mode == MouseMode.DIRECT) absolute(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> if (touchAccepted) {
                if (mode == MouseMode.DIRECT) absolute(event.x, event.y) else relative(event.x, event.y)
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == 0 && event.pointerCount > 1) {
                previousX = event.getX(1)
                previousY = event.getY(1)
            }
        }
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            fingerDown = false
            if (drag) button(BUTTON_TOUCH, false)
            drag = false
            if (event.actionMasked == MotionEvent.ACTION_CANCEL) touchAccepted = false
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        if (playing && event.isFromSource(InputDevice.SOURCE_MOUSE) && hardwareMouse(event)) true
        else super.onGenericMotionEvent(event)

    private fun hardwareMouse(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> absolute(event.x, event.y)
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_BUTTON_PRESS -> {
                requestFocus()
                absolute(event.x, event.y)
                button(BUTTON_HARDWARE, true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_CANCEL ->
                button(BUTTON_HARDWARE, false)
            else -> return false
        }
        return true
    }

    private fun bounds() = viewport(width, height, screen.scale, format)

    private fun absolute(x: Float, y: Float) {
        val bounds = bounds()
        if (bounds.width <= 0 || bounds.height <= 0) return
        val macX = ((x - bounds.left) * format.width / bounds.width).toInt()
        val macY = ((y - bounds.top) * format.height / bounds.height).toInt()
        MachineCore.sendMouse(macX.coerceIn(0, format.width - 1), macY.coerceIn(0, format.height - 1), false)
    }

    private fun relative(x: Float, y: Float) {
        val bounds = bounds()
        if (bounds.width <= 0 || bounds.height <= 0) return
        remainderX += (x - previousX) * format.width / bounds.width
        remainderY += (y - previousY) * format.height / bounds.height
        previousX = x
        previousY = y
        val dx = remainderX.toInt()
        val dy = remainderY.toInt()
        remainderX -= dx
        remainderY -= dy
        if (dx != 0 || dy != 0) MachineCore.sendMouse(dx, dy, true)
    }

    private fun button(source: Int, down: Boolean) {
        updateMouseButtons(if (down) mouseButtons or source else mouseButtons and source.inv())
    }

    private fun updateMouseButtons(next: Int) {
        val wasDown = mouseButtons != 0
        val isDown = next != 0
        mouseButtons = next
        if (wasDown != isDown) MachineCore.sendMouse(0, 0, true, if (isDown) 1 else 0)
    }

    private fun click(event: MotionEvent) {
        performClick()
        if (mode == MouseMode.DIRECT) absolute(event.x, event.y)
        button(BUTTON_TOUCH, true)
        button(BUTTON_TOUCH, false)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val key = macKey(keyCode)
        if (!playing || key == null) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) {
            if (key !in pressedHardware.values) MachineCore.sendKey(key, true)
            pressedHardware[keyCode] = key
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val key = pressedHardware.remove(keyCode) ?: return super.onKeyUp(keyCode, event)
        if (playing && key !in pressedHardware.values) MachineCore.sendKey(key, false)
        return true
    }

    private companion object {
        const val BUTTON_TOUCH = 1
        const val BUTTON_HARDWARE = 2
        const val BUTTON_VOLUME_UP = 4
        const val BUTTON_VOLUME_DOWN = 8
    }
}

private class MacRenderer(private val format: FrameFormat) : GLSurfaceView.Renderer {
    @Volatile var scale = ScreenScale.INTEGER
    @Volatile var linear = false

    private val pixels = ByteBuffer.allocateDirect(format.width * format.height * format.pixelBytes)
    private val textureFormat = if (format.pixelBytes == 4) GL.GL_RGBA else GL.GL_LUMINANCE
    private val vertices = ByteBuffer.allocateDirect(16 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f))
            position(0)
        }

    private var frame = 0L
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var program = 0
    private var texture = 0
    private var position = 0
    private var uv = 0
    private var appliedFilter: Boolean? = null

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        frame = 0
        appliedFilter = null
        GL.glClearColor(0f, 0f, 0f, 1f)
        val vertex = shader(GL.GL_VERTEX_SHADER, """
            attribute vec2 position;
            attribute vec2 uv;
            varying vec2 coordinate;
            void main() { gl_Position = vec4(position, 0.0, 1.0); coordinate = uv; }
        """.trimIndent())
        val fragment = shader(GL.GL_FRAGMENT_SHADER, """
            precision mediump float;
            uniform sampler2D screen;
            varying vec2 coordinate;
            void main() { gl_FragColor = texture2D(screen, coordinate); }
        """.trimIndent())
        program = GL.glCreateProgram()
        GL.glAttachShader(program, vertex)
        GL.glAttachShader(program, fragment)
        GL.glLinkProgram(program)
        GL.glDeleteShader(vertex)
        GL.glDeleteShader(fragment)
        GL.glUseProgram(program)
        position = GL.glGetAttribLocation(program, "position")
        uv = GL.glGetAttribLocation(program, "uv")
        GL.glUniform1i(GL.glGetUniformLocation(program, "screen"), 0)
        texture = IntArray(1).also { GL.glGenTextures(1, it, 0) }[0]
        GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 1)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
        GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        GL.glTexImage2D(
            GL.GL_TEXTURE_2D, 0, textureFormat, format.width, format.height,
            0, textureFormat, GL.GL_UNSIGNED_BYTE, null,
        )
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
    }

    override fun onDrawFrame(gl: GL10?) {
        GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        if (position < 0 || uv < 0) return
        val next = MachineCore.copyFrame(pixels, frame)
        if (next == 0L) {
            frame = 0
            return
        }
        GL.glUseProgram(program)
        GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
        val useLinear = linear
        if (appliedFilter != useLinear) {
            val filter = if (useLinear) GL.GL_LINEAR else GL.GL_NEAREST
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, filter)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, filter)
            appliedFilter = useLinear
        }
        if (next != frame) {
            pixels.position(0)
            GL.glTexSubImage2D(
                GL.GL_TEXTURE_2D, 0, 0, 0, format.width, format.height,
                textureFormat, GL.GL_UNSIGNED_BYTE, pixels,
            )
            frame = next
        }
        val bounds = viewport(surfaceWidth, surfaceHeight, scale, format)
        GL.glViewport(bounds.left, surfaceHeight - bounds.top - bounds.height, bounds.width, bounds.height)
        GL.glEnableVertexAttribArray(position)
        GL.glEnableVertexAttribArray(uv)
        vertices.position(0)
        GL.glVertexAttribPointer(position, 2, GL.GL_FLOAT, false, 16, vertices)
        vertices.position(2)
        GL.glVertexAttribPointer(uv, 2, GL.GL_FLOAT, false, 16, vertices)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun shader(type: Int, source: String): Int = GL.glCreateShader(type).also {
        GL.glShaderSource(it, source)
        GL.glCompileShader(it)
    }
}
