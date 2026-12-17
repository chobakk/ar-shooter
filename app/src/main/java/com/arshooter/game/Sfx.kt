package com.arshooter.game

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Sound effects synthesised at start-up, so the app ships with no audio files. */
class Sfx(ctx: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(8).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
    ).build()
    private val ids = HashMap<String, Int>()

    init {
        val rate = 22050
        fun make(name: String, seconds: Float, gen: (t: Float) -> Float) {
            val n = (rate * seconds).toInt()
            val pcm = ShortArray(n) { i -> (gen(i.toFloat() / rate).coerceIn(-1f, 1f) * 32000).toInt().toShort() }
            val f = File(ctx.cacheDir, "$name.wav"); f.writeBytes(wav(pcm, rate))
            ids[name] = pool.load(f.path, 1)
        }
        val rnd = Random(7)
        fun noise() = rnd.nextFloat() * 2 - 1
        fun tone(t: Float, hz: Float) = sin(2 * PI.toFloat() * hz * t)
        make("shot", 0.16f) { t -> (noise() * 0.8f + tone(t, 90f) * 0.6f) * exp(-t * 28f) }
        make("shotgun", 0.35f) { t -> (noise() + tone(t, 60f) * 0.8f) * exp(-t * 12f) }
        make("hit", 0.05f) { t -> tone(t, 1800f) * 0.5f * exp(-t * 60f) }
        make("head", 0.09f) { t -> (tone(t, 2400f) + tone(t, 3200f)) * 0.35f * exp(-t * 35f) }
        make("kill", 0.25f) { t -> tone(t, 600f + 900f * t) * 0.4f * exp(-t * 9f) }
        make("warn", 0.3f) { t -> tone(t, if (t < 0.15f) 880f else 660f) * 0.45f }
        make("hurt", 0.25f) { t -> (tone(t, 110f) + noise() * 0.3f) * 0.7f * exp(-t * 10f) }
        make("reload", 0.12f) { t -> noise() * 0.5f * exp(-((t - 0.02f) * 90f).let { it * it }) + noise() * 0.5f * exp(-((t - 0.09f) * 90f).let { it * it }) }
        make("empty", 0.04f) { t -> noise() * 0.3f * exp(-t * 80f) }
        make("levelup", 0.5f) { t -> tone(t, if (t < 0.16f) 523f else if (t < 0.32f) 659f else 784f) * 0.4f }
    }

    fun play(name: String) { ids[name]?.let { pool.play(it, 1f, 1f, 1, 0, 1f) } }
    fun release() = pool.release()

    private fun wav(pcm: ShortArray, rate: Int): ByteArray {
        val data = pcm.size * 2
        return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data); pcm.forEach { putShort(it) }
        }.array()
    }
}
