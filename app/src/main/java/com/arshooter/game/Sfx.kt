package com.arshooter.game

import android.app.Activity
import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Bundle
import kotlin.random.Random

/**
 * Sound effects from app/src/main/assets/sfx (CC0, see CREDITS.md). Each name can have several takes
 * (name_1.ogg, name_2.ogg...), picked at random with a slight pitch change so repeats don't sound robotic.
 * The ambience loop starts by itself and pauses with the activity.
 */
class Sfx(ctx: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(14).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
    ).build()
    private val ids = HashMap<String, MutableList<Int>>()
    private var ambienceId = 0
    private val activity = ctx as? Activity

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) { if (a === activity) pool.autoResume() }
        override fun onActivityPaused(a: Activity) { if (a === activity) pool.autoPause() }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }

    init {
        val files = ctx.assets.list("sfx").orEmpty().filter { it.endsWith(".ogg") }.sorted()
        for (f in files) {
            val id = runCatching { pool.load(ctx.assets.openFd("sfx/$f"), 1) }.getOrNull() ?: continue   // a missing sound must not stop the game
            ids.getOrPut(f.substringBeforeLast('_')) { mutableListOf() }.add(id)
        }
        val amb = ids["ambience"]?.firstOrNull()
        pool.setOnLoadCompleteListener { p, id, status -> if (id == amb && status == 0) ambienceId = p.play(id, 0.35f, 0.35f, 0, -1, 1f) }
        activity?.application?.registerActivityLifecycleCallbacks(lifecycle)
    }

    /** pan: -1 left .. 1 right. */
    fun play(event: String, volume: Float = 1f, pan: Float = 0f) {
        val name = ALIAS[event] ?: event
        val takes = ids[name] ?: return
        val v = (volume * (VOLUME[event] ?: VOLUME[name] ?: 1f)).coerceIn(0f, 1f)
        val l = v * (1f - pan.coerceIn(-1f, 1f)).coerceAtMost(1f); val r = v * (1f + pan.coerceIn(-1f, 1f)).coerceAtMost(1f)
        val rate = (RATE[name] ?: 1f) * (0.95f + Random.nextFloat() * 0.1f)
        pool.play(takes[Random.nextInt(takes.size)], l, r, PRIORITY[name] ?: 1, 0, rate)
    }

    fun release() {
        activity?.application?.unregisterActivityLifecycleCallbacks(lifecycle)
        pool.release()
    }

    companion object {
        private val ALIAS = mapOf("shot" to "rifle", "sentry" to "pistol", "explosion" to "airstrike")
        private val VOLUME = mapOf("sentry" to 0.45f, "step" to 0.6f, "empty" to 0.7f, "drone" to 0.7f)
        private val RATE = mapOf("empty" to 1.4f)
        private val PRIORITY = mapOf("rifle" to 2, "pistol" to 2, "shotgun" to 2, "warn" to 3, "hurt" to 3)
    }
}
