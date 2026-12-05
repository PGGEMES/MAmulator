package org.classicmac.core

import java.nio.ByteBuffer

data class FrameFormat(val width: Int, val height: Int, val pixelBytes: Int)

object MachineCore {
    const val MAX_DRIVES = 6
    const val OK = 0
    const val ROM_MISSING = 1
    const val ROM_INVALID = 2
    const val UNSUPPORTED = 3
    const val BUSY = 5
    const val DISK_UNAVAILABLE = -1
    const val DISK_FULL = -2
    const val DISK_INVALID = -3
    const val DISK_IN_USE = -4
    const val DISK_SHUTDOWN_REQUIRED = -5
    const val MAX_RAM_TRANSFER = 64
    const val RAM_PATCHED = 0
    const val RAM_CHANGED = 1
    const val RAM_OUT_OF_RANGE = 2
    const val RAM_UNAVAILABLE = 3

    init {
        System.loadLibrary("classicmac")
    }

    fun start(romPath: String?, model: Int, ram: Int, paused: Boolean = false): Int =
        startNative(romPath, model, ram, paused)

    fun insertDisk(path: String, slot: Int = -1): Int = insertDiskNative(path, slot)

    private external fun startNative(romPath: String?, model: Int, ram: Int, paused: Boolean): Int
    private external fun insertDiskNative(path: String, slot: Int): Int
    fun frameFormat(): FrameFormat {
        val dimensions = frameFormatNative()
        return FrameFormat(dimensions[0], dimensions[1], dimensions[2])
    }

    private external fun frameFormatNative(): IntArray
    external fun finishBoot(): Int
    external fun audioRate(): Int
    external fun stop()
    external fun pause(paused: Boolean = true)
    external fun isRunning(): Boolean
    external fun ejectDisk(slot: Int): Boolean
    external fun mountedDisks(): Array<String?>
    external fun sendMouse(x: Int, y: Int, relative: Boolean, button: Int = -1)
    external fun sendKey(macKey: Int, down: Boolean)
    external fun typeKey(macKey: Int, shifted: Boolean): Boolean
    external fun releaseInput()
    external fun setSpeed(speed: Int)
    external fun setSound(enabled: Boolean)
    external fun hasFrameChanges(): Boolean
    external fun copyFrame(pixels: ByteBuffer, previousFrame: Long): Long
    external fun readAudio(samples: ShortArray): Int
    external fun takeWarning(): Int
    external fun readRam(offset: Int, length: Int): ByteArray?
    external fun patchRam(offset: Int, expected: ByteArray, replacement: ByteArray): Int
    external fun saveState(): ByteArray?
    external fun restoreState(bytes: ByteArray): Boolean
}
