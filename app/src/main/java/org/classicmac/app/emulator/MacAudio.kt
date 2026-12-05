package org.classicmac.app.emulator

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.classicmac.core.MachineCore

internal suspend fun playMacAudio() {
    val sampleRate = MachineCore.audioRate()
    if (sampleRate == 0) return
    val channel = AudioFormat.CHANNEL_OUT_MONO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val minimum = AudioTrack.getMinBufferSize(sampleRate, channel, encoding)
    check(minimum > 0) { "Android не поддерживает аудиоформат эмулятора." }
    val output = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
        )
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(channel)
                .setEncoding(encoding).build(),
        )
        .setBufferSizeInBytes(maxOf(minimum * 2, 4096))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
    try {
        check(output.state == AudioTrack.STATE_INITIALIZED) { "Не удалось открыть аудиовыход." }
        val samples = ShortArray(1024)
        output.play()
        while (currentCoroutineContext().isActive) {
            val count = MachineCore.readAudio(samples)
            if (count == 0) {
                delay(8)
                continue
            }
            var offset = 0
            while (offset < count && currentCoroutineContext().isActive) {
                val written = output.write(samples, offset, count - offset, AudioTrack.WRITE_BLOCKING)
                check(written > 0) { "Ошибка вывода звука ($written)." }
                offset += written
            }
        }
    } finally {
        if (output.playState == AudioTrack.PLAYSTATE_PLAYING) output.pause()
        if (output.state == AudioTrack.STATE_INITIALIZED) output.flush()
        output.release()
    }
}
