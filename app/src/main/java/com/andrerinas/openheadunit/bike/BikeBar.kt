package com.andrerinas.openheadunit.bike

import android.content.Context
import android.content.res.Resources
import com.andrerinas.openheadunit.utils.Settings

/** The menu at the bottom of the bike screens, and the room the picture leaves for it. */
object BikeBar {
    const val HEIGHT_DP = 84

    /** Added to the bottom margin of every window that shows the picture or measures room for it. */
    fun heightPx(): Int = (HEIGHT_DP * Resources.getSystem().displayMetrics.density).toInt()

    /**
     * What a phone on a handlebar needs, set once on a new install so the rider can still change it:
     * an upright screen, and the sound left on the main phone for the helmet headset.
     */
    fun applyFirstRunDefaults(context: Context, settings: Settings) {
        val own = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (own.getBoolean(KEY_DEFAULTS_SET, false)) return
        settings.screenOrientation = Settings.ScreenOrientation.PORTRAIT
        settings.enableAudioSink = false
        own.edit().putBoolean(KEY_DEFAULTS_SET, true).apply()
    }

    private const val PREFS = "bike"
    private const val KEY_DEFAULTS_SET = "bike-defaults-set"
}
