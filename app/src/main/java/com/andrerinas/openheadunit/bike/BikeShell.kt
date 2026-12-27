package com.andrerinas.openheadunit.bike

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapProjectionActivity
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.aap.NightOverlayDistance
import com.andrerinas.openheadunit.aap.NightOverlayState
import com.andrerinas.openheadunit.input.KeyCode
import com.andrerinas.openheadunit.input.LockedInputPolicy
import com.andrerinas.openheadunit.main.MainActivity
import com.andrerinas.openheadunit.main.SettingsActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.view.navigationIconRes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Date

/**
 * The bike screens drawn over the app: the menu bar at the bottom, the Home dashboard, and the music
 * box on the map. One is attached to the connect screen and one to the picture, so the bar never moves.
 *
 * Calls and Map open Android Auto's own phone and map screens above the bar.
 */
class BikeShell(private val activity: AppCompatActivity, private val onPicture: Boolean) {

    private enum class Tab { HOME, MAP, MUSIC, CALLS }

    private class Palette(
        val ground: Int, val ink: Int, val muted: Int, val rail: Int,
        val sign: Int, val signInk: Int, val cap: Int, val key: Int
    )

    private val component get() = App.provide(activity)
    private val settings get() = component.settings
    private val comm get() = component.commManager

    private val bold = face("Khand-Bold.ttf")
    private val semi = face("Khand-SemiBold.ttf")
    private val body = face("Hind-SemiBold.ttf")

    private var tab = if (onPicture) Tab.MAP else null
    private var homeOpen = false
    private var musicOpen = false
    private var content = NightOverlayState.Content()

    private lateinit var root: FrameLayout
    private lateinit var bar: LinearLayout
    private var home: View? = null
    private var music: View? = null

    // Rewritten every second or on a change; null while their screen is closed.
    private var speedText: TextView? = null
    private var speedNote: TextView? = null
    private var clockText: TextView? = null
    private var batteryText: TextView? = null

    private var speedKmh: Int? = null
    private var speedAtMs = 0L

    /** Seconds this session has been showing a picture, up to the moment the full map was asked for. */
    private var pictureSeconds = 0

    fun attach() {
        root = activity.findViewById(android.R.id.content)
        bar = LinearLayout(activity)
        root.addView(bar, FrameLayout.LayoutParams(MATCH, BikeBar.heightPx(), Gravity.BOTTOM))
        raise(bar)
        drawBar()

        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                component.nightOverlayState.content.collect { next ->
                    if (next != content) {
                        content = next
                        if (homeOpen) drawHome()
                        if (musicOpen) drawMusic()
                    }
                }
            }
        }
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                BikeRoute.left.collect { if (homeOpen) drawHome() }
            }
        }
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                startSpeed()
                try {
                    while (true) {
                        tick()
                        openFullMapOnce()
                        delay(1000)
                    }
                } finally {
                    stopSpeed()
                }
            }
        }
    }

    /** Picture-in-picture is a thumbnail: no room for the bar. */
    fun setVisible(visible: Boolean) {
        val state = if (visible) View.VISIBLE else View.GONE
        bar.visibility = state
        home?.visibility = state
        music?.visibility = state
    }

    // ---- menu bar

    private fun drawBar() {
        val c = colors()
        bar.removeAllViews()
        bar.setBackgroundColor(c.rail)
        bar.isClickable = true
        addTab(Tab.HOME, R.drawable.bike_home, R.string.bike_home) { openHome() }
        addTab(Tab.MAP, R.drawable.bike_map, R.string.bike_map) {
            showOnPicture(Tab.MAP, LockedInputPolicy.KEYCODE_AA_NAVIGATION)
        }
        addTab(Tab.MUSIC, R.drawable.bike_music, R.string.bike_music) {
            if (musicOpen) closeMusic() else openMusic()
        }
        addTab(Tab.CALLS, R.drawable.bike_calls, R.string.bike_calls) {
            showOnPicture(Tab.CALLS, KeyCode.KEY_TEL)
        }
    }

    private fun addTab(id: Tab, icon: Int, label: Int, onTap: () -> Unit) {
        val c = colors()
        val on = when {
            musicOpen -> id == Tab.MUSIC
            homeOpen -> id == Tab.HOME
            else -> id == tab
        }
        val ink = if (on) DARK else Color.WHITE
        val cell = column(Gravity.CENTER)
        cell.setBackgroundColor(if (on) c.cap else c.rail)
        cell.addView(icon(icon, ink), LinearLayout.LayoutParams(dp(34), dp(34)))
        cell.addView(text(activity.getString(label), 17f, ink, body), wrapped())
        cell.contentDescription = activity.getString(label)
        cell.isSelected = on
        cell.setOnClickListener { onTap() }
        bar.addView(cell, LinearLayout.LayoutParams(0, MATCH, 1f))
    }

    /** Uncovers the picture and asks Android Auto for one of its own screens. */
    private fun showOnPicture(next: Tab, key: Int) {
        closeHome()
        closeMusic()
        if (!comm.isConnected) {
            // Nothing to show yet: the connect screen is under Home on the first screen.
            tab = if (onPicture) next else null
            drawBar()
            if (onPicture) openConnectScreen()
            return
        }
        press(key, asIs = true)
        if (onPicture) {
            tab = next
            drawBar()
        } else {
            activity.startActivity(
                Intent(activity, AapProjectionActivity::class.java)
                    .putExtra(AapProjectionActivity.EXTRA_FOCUS, true)
            )
        }
    }

    private fun openConnectScreen() {
        if (activity is MainActivity) return
        activity.startActivity(
            Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        )
    }

    /**
     * Android Auto starts on its split screen, where weather and music cards take room from the map.
     * Its map key opens the map over the whole picture, so it is pressed once for each session.
     */
    private fun openFullMapOnce() {
        if (!onPicture) return
        if (!comm.isConnected || component.videoDecoder.lastFrameRenderedMs == 0L) {
            pictureSeconds = 0
            return
        }
        if (pictureSeconds > MAP_AFTER_SECONDS) return
        pictureSeconds++
        if (pictureSeconds > MAP_AFTER_SECONDS && tab == Tab.MAP && !homeOpen) {
            press(LockedInputPolicy.KEYCODE_AA_NAVIGATION, asIs = true)
        }
    }

    /** Android Auto's own app list, which its covered icon strip would otherwise lead to. */
    private fun openAutoApps() {
        closeHome()
        if (!onPicture || !comm.isConnected) {
            openConnectScreen()
            return
        }
        tab = null
        press(KeyEvent.KEYCODE_HOME, asIs = true)
        drawBar()
    }

    // ---- home

    private fun openHome() {
        closeMusic()
        homeOpen = true
        drawHome()
        drawBar()
    }

    private fun closeHome() {
        homeOpen = false
        home?.let(root::removeView)
        home = null
        speedText = null
        speedNote = null
        clockText = null
        batteryText = null
        drawBar()
    }

    private fun drawHome() {
        val c = colors()
        home?.let(root::removeView)

        val page = column(Gravity.NO_GRAVITY)
        page.setPadding(dp(16), 0, dp(16), dp(16))
        page.addView(sign(c), LinearLayout.LayoutParams(MATCH, dp(116)))
        page.addView(speedRow(c), LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(18) })
        BikeRoute.left.value?.let { left ->
            page.addView(plate(c, left), LinearLayout.LayoutParams(MATCH, dp(82)).apply { topMargin = dp(14) })
        }
        page.addView(songRow(c), LinearLayout.LayoutParams(MATCH, dp(72)).apply { topMargin = dp(14) })
        page.addView(tiles(c), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })

        // A short or sideways screen scrolls instead of cutting the buttons off.
        val scroll = ScrollView(activity)
        scroll.setBackgroundColor(c.ground)
        scroll.isFillViewport = true
        scroll.isClickable = true
        scroll.addView(page, FrameLayout.LayoutParams(MATCH, WRAP))
        root.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH).apply { bottomMargin = BikeBar.heightPx() })
        raise(scroll)
        home = scroll
        tick()
    }

    /** The next turn, on a green road sign hanging from the top edge. */
    private fun sign(c: Palette): View {
        val next = content.navigation
        val board = FrameLayout(activity)
        board.background = shape(c.sign, bottom = 20f)
        board.setPadding(dp(6), 0, dp(6), dp(6))
        val inner = row(Gravity.CENTER_VERTICAL)
        inner.background = shape(c.sign, bottom = 15f, line = c.signInk)
        inner.setPadding(dp(18), 0, dp(14), dp(4))
        val words = column(Gravity.CENTER_VERTICAL)
        if (next == null) {
            words.addView(text(activity.getString(R.string.bike_open_map), 42f, c.signInk, bold))
            words.addView(text(activity.getString(R.string.bike_open_map_hint), 17f, c.signInk, body, lines = 2))
        } else {
            next.icon?.let { turn ->
                inner.addView(
                    icon(navigationIconRes(turn), c.signInk),
                    LinearLayout.LayoutParams(dp(78), dp(78)).apply { rightMargin = dp(12) }
                )
            }
            val far = next.distanceMeters?.let { NightOverlayDistance.format(activity, it) }
            words.addView(text(far ?: next.maneuver, if (far != null) 54f else 30f, c.signInk, bold))
            val road = next.road?.takeIf { it.isNotBlank() } ?: next.maneuver.takeIf { far != null }
            if (!road.isNullOrBlank()) words.addView(text(road, 25f, c.signInk, semi))
        }
        inner.addView(words, LinearLayout.LayoutParams(0, MATCH, 1f))
        board.addView(inner, FrameLayout.LayoutParams(MATCH, MATCH))
        board.contentDescription = activity.getString(R.string.bike_open_map)
        board.setOnClickListener {
            showOnPicture(Tab.MAP, LockedInputPolicy.KEYCODE_AA_NAVIGATION)
        }
        return board
    }

    /** Where the route ends: the distance left and the time of arrival. */
    private fun plate(c: Palette, left: BikeRoute.Left): View {
        val board = FrameLayout(activity)
        board.background = shape(c.cap, all = 16f)
        board.setPadding(dp(5), dp(5), dp(5), dp(5))
        val inner = row(Gravity.CENTER_VERTICAL)
        inner.background = shape(c.cap, all = 11f, line = DARK)
        inner.setPadding(dp(14), 0, dp(14), 0)
        val words = column(Gravity.CENTER_VERTICAL)
        words.addView(text(left.place.ifBlank { activity.getString(R.string.bike_destination) }, 26f, DARK, semi))
        val arrival = when {
            left.arrival.isNotBlank() -> activity.getString(R.string.bike_reach, left.arrival)
            left.seconds == null -> null
            left.seconds < 3600 -> activity.getString(R.string.bike_minutes_left, (left.seconds / 60).toInt())
            else -> activity.getString(
                R.string.bike_hours_left, (left.seconds / 3600).toInt(), (left.seconds % 3600 / 60).toInt()
            )
        }
        if (arrival != null) words.addView(text(arrival, 17f, DARK, body))
        inner.addView(words, LinearLayout.LayoutParams(0, MATCH, 1f))
        left.meters?.let { inner.addView(text(NightOverlayDistance.format(activity, it), 44f, DARK, bold)) }
        board.addView(inner, FrameLayout.LayoutParams(MATCH, MATCH))
        return board
    }

    private fun speedRow(c: Palette): View {
        val row = row(Gravity.TOP)
        val left = column(Gravity.CENTER_VERTICAL)
        speedText = text("", 150f, c.ink, bold)
        speedNote = text("", 26f, c.muted, semi, lines = 2)
        left.addView(speedText)
        left.addView(speedNote)
        left.setOnClickListener { askForLocation() }
        row.addView(left, LinearLayout.LayoutParams(0, MATCH, 1f))
        val right = column(Gravity.RIGHT)
        clockText = text("", 38f, c.ink, semi)
        batteryText = text("", 26f, c.muted, semi)
        right.addView(clockText, wrapped())
        right.addView(batteryText, wrapped())
        row.addView(right, LinearLayout.LayoutParams(WRAP, WRAP))
        return row
    }

    private fun songRow(c: Palette): View {
        val row = row(Gravity.CENTER_VERTICAL)
        val words = column(Gravity.CENTER_VERTICAL)
        words.addView(text(songTitle(), 26f, c.ink, semi))
        if (content.artist.isNotBlank()) words.addView(text(content.artist, 17f, c.muted, body))
        row.addView(words, LinearLayout.LayoutParams(0, MATCH, 1f))
        row.addView(squareButton(playIcon(), playLabel(), c.key, c.ink) { togglePlay() }, small())
        row.addView(squareButton(R.drawable.bike_next, R.string.bike_next, c.key, c.ink) {
            press(KeyEvent.KEYCODE_MEDIA_NEXT)
        }, small())
        return row
    }

    private fun small() = LinearLayout.LayoutParams(dp(72), dp(68)).apply { leftMargin = dp(10) }

    private fun tiles(c: Palette): View {
        val night = isNight()
        val grid = column(Gravity.NO_GRAVITY)
        val first = row(Gravity.NO_GRAVITY)
        first.addView(tile(R.drawable.bike_link, R.string.bike_android_auto, c.sign, c.signInk) {
            openAutoApps()
        }, half(left = true))
        first.addView(tile(
            if (night) R.drawable.bike_sun else R.drawable.bike_moon,
            if (night) R.string.bike_day_look else R.string.bike_night_look, c.key, c.ink
        ) { setNight(!night) }, half(left = false))
        val second = row(Gravity.NO_GRAVITY)
        second.addView(tile(R.drawable.bike_lock, R.string.bike_lock, c.key, c.ink) { toggleLock() }, half(left = true))
        second.addView(tile(R.drawable.bike_settings, R.string.bike_settings, c.key, c.ink) {
            activity.startActivity(Intent(activity, SettingsActivity::class.java))
        }, half(left = false))
        grid.addView(first, LinearLayout.LayoutParams(MATCH, dp(66)))
        grid.addView(second, LinearLayout.LayoutParams(MATCH, dp(66)).apply { topMargin = dp(10) })
        return grid
    }

    private fun half(left: Boolean) = LinearLayout.LayoutParams(0, MATCH, 1f).apply {
        if (left) rightMargin = dp(5) else leftMargin = dp(5)
    }

    // ---- music box

    private fun openMusic() {
        closeHome()
        musicOpen = true
        drawMusic()
        drawBar()
    }

    private fun closeMusic() {
        musicOpen = false
        music?.let(root::removeView)
        music = null
        drawBar()
    }

    private fun drawMusic() {
        val c = colors()
        music?.let(root::removeView)
        val box = column(Gravity.NO_GRAVITY)
        box.background = shape(c.rail, all = 22f)
        box.setPadding(dp(14), dp(14), dp(14), dp(14))
        box.isClickable = true
        box.addView(text(songTitle(), 32f, Color.WHITE, semi))
        if (content.artist.isNotBlank()) box.addView(text(content.artist, 17f, PANEL_MUTED, body))
        val keys = row(Gravity.NO_GRAVITY)
        keys.addView(labelButton(R.drawable.bike_prev, R.string.bike_previous, PANEL_KEY, Color.WHITE) {
            press(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }, quarter(first = true))
        keys.addView(labelButton(playIcon(), playLabel(), c.cap, DARK) { togglePlay() }, quarter())
        keys.addView(labelButton(R.drawable.bike_next, R.string.bike_next, PANEL_KEY, Color.WHITE) {
            press(KeyEvent.KEYCODE_MEDIA_NEXT)
        }, quarter())
        keys.addView(labelButton(R.drawable.bike_back, R.string.bike_back, PANEL_KEY, Color.WHITE) {
            closeMusic()
        }, quarter())
        box.addView(keys, LinearLayout.LayoutParams(MATCH, dp(84)).apply { topMargin = dp(12) })
        root.addView(box, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply {
            leftMargin = dp(14)
            rightMargin = dp(14)
            bottomMargin = BikeBar.heightPx() + dp(14)
        })
        raise(box)
        music = box
    }

    private fun quarter(first: Boolean = false) = LinearLayout.LayoutParams(0, MATCH, 1f).apply {
        if (!first) leftMargin = dp(8)
    }

    private fun songTitle(): String = when {
        content.title.isNotBlank() -> content.title
        comm.isConnected -> activity.getString(R.string.bike_no_song)
        else -> activity.getString(R.string.bike_not_connected)
    }

    private fun playIcon() = if (content.isPlaying == true) R.drawable.bike_pause else R.drawable.bike_play
    private fun playLabel() = if (content.isPlaying == true) R.string.bike_pause else R.string.bike_play
    private fun togglePlay() = press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)

    /** [asIs] for Android Auto's own keys, which have no physical key and so no binding to look up. */
    private fun press(key: Int, asIs: Boolean = false) {
        for (down in listOf(true, false)) {
            if (asIs) comm.sendLogicalKey(key, down, source = KEY_SOURCE)
            else comm.sendKey(key, down, null, KEY_SOURCE)
        }
    }

    // ---- speed, clock, battery

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!location.hasSpeed()) return
            speedKmh = Math.round(location.speed * 3.6f)
            speedAtMs = SystemClock.elapsedRealtime()
        }

        // Called by name on Android 10 and older, where the interface has no default bodies.
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    private fun locationAllowed() = ContextCompat.checkSelfPermission(
        activity, Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    private fun locationManager() = activity.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    @SuppressLint("MissingPermission")
    private fun startSpeed() {
        if (!locationAllowed()) return
        try {
            locationManager()?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locationListener)
        } catch (e: Exception) {
            AppLog.w("BikeShell: no GPS updates: ${e.message}")
        }
    }

    private fun stopSpeed() {
        try {
            locationManager()?.removeUpdates(locationListener)
        } catch (e: Exception) {
            AppLog.w("BikeShell: could not stop GPS updates: ${e.message}")
        }
    }

    private fun askForLocation() {
        if (locationAllowed()) return
        ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 0)
    }

    private fun tick() {
        val number = speedText ?: return
        val fresh = speedKmh != null && SystemClock.elapsedRealtime() - speedAtMs < SPEED_STALE_MS
        number.text = if (fresh) speedKmh.toString() else "--"
        speedNote?.text = activity.getString(
            when {
                fresh -> R.string.bike_kmh
                !locationAllowed() -> R.string.bike_allow_location
                else -> R.string.bike_finding_gps
            }
        )
        clockText?.text = DateFormat.getTimeFormat(activity).format(Date())
        batteryText?.text = batteryLevel()?.let { "$it%" }.orEmpty()
    }

    private fun batteryLevel(): Int? {
        // A null receiver only reads the last sticky battery broadcast.
        val state = activity.applicationContext
            .registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = state.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = state.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) level * 100 / scale else null
    }

    // ---- night look and lock

    private fun isNight(): Boolean = when (settings.nightMode) {
        Settings.NightMode.NIGHT -> true
        Settings.NightMode.DAY -> false
        else -> Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it >= 19 || it < 6 }
    }

    private fun setNight(night: Boolean) {
        settings.nightMode = if (night) Settings.NightMode.NIGHT else Settings.NightMode.DAY
        activity.sendBroadcast(
            Intent(AapService.ACTION_REQUEST_NIGHT_MODE_UPDATE).setPackage(activity.packageName)
        )
        drawBar()
        if (homeOpen) drawHome()
    }

    /** Android's own screen pinning: it asks first, and shows how to get out. */
    private fun toggleLock() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        val manager = activity.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        @Suppress("DEPRECATION")
        val pinned = manager.isInLockTaskMode
        try {
            if (pinned) activity.stopLockTask() else activity.startLockTask()
        } catch (e: Exception) {
            AppLog.w("BikeShell: screen pinning refused: ${e.message}")
        }
    }

    private fun colors(): Palette = if (isNight()) NIGHT else DAY

    // ---- small view helpers

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private fun face(file: String): Typeface = try {
        Typeface.createFromAsset(activity.assets, "bike/$file")
    } catch (e: Exception) {
        Typeface.DEFAULT_BOLD
    }

    /** Sizes are in dp: the boxes are fixed, so the phone's font size must not push words out. */
    private fun text(value: String, size: Float, ink: Int, face: Typeface, lines: Int = 1) = TextView(activity).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        setTextColor(ink)
        typeface = face
        includeFontPadding = false
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun icon(res: Int, ink: Int) = ImageView(activity).apply {
        setImageDrawable(AppCompatResources.getDrawable(activity, res)?.mutate())
        setColorFilter(ink)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    /** Without this a vertical row stretches its words, which puts them at the left edge. */
    private fun wrapped() = LinearLayout.LayoutParams(WRAP, WRAP)

    private fun column(gravity: Int) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        this.gravity = gravity
    }

    private fun row(gravity: Int) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        this.gravity = gravity
    }

    private fun shape(fill: Int, all: Float = 0f, bottom: Float = 0f, line: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        val density = activity.resources.displayMetrics.density
        if (all > 0f) cornerRadius = all * density
        else (bottom * density).let { r -> cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) }
        if (line != null) setStroke(dp(3), line)
    }

    private fun squareButton(icon: Int, label: Int, fill: Int, ink: Int, onTap: () -> Unit): View {
        val button = FrameLayout(activity)
        button.background = shape(fill, all = 16f)
        button.addView(icon(icon, ink), FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER))
        button.contentDescription = activity.getString(label)
        button.setOnClickListener { onTap() }
        return button
    }

    private fun labelButton(icon: Int, label: Int, fill: Int, ink: Int, onTap: () -> Unit): View {
        val button = column(Gravity.CENTER)
        button.background = shape(fill, all = 16f)
        button.addView(icon(icon, ink), LinearLayout.LayoutParams(dp(36), dp(36)))
        button.addView(text(activity.getString(label), 15f, ink, body), wrapped())
        button.setOnClickListener { onTap() }
        return button
    }

    private fun tile(icon: Int, label: Int, fill: Int, ink: Int, onTap: () -> Unit): View {
        val button = row(Gravity.CENTER_VERTICAL)
        button.background = shape(fill, all = 16f)
        button.setPadding(dp(12), 0, dp(8), 0)
        button.addView(icon(icon, ink), LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(10) })
        button.addView(text(activity.getString(label), 24f, ink, semi))
        button.setOnClickListener { onTap() }
        return button
    }

    /** Above the picture and the app's own overlays, whose highest elevation is 201. */
    private fun raise(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) view.elevation = 300f
        else view.bringToFront()
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val KEY_SOURCE = "remote-command"
        const val SPEED_STALE_MS = 5000L
        const val MAP_AFTER_SECONDS = 3

        val DARK = Color.parseColor("#12191B")
        val PANEL_KEY = Color.parseColor("#334144")
        val PANEL_MUTED = Color.parseColor("#C9D6D6")

        val DAY = Palette(
            ground = Color.parseColor("#F2F6F6"), ink = DARK, muted = Color.parseColor("#465357"),
            rail = DARK, sign = Color.parseColor("#00643C"), signInk = Color.WHITE,
            cap = Color.parseColor("#FFC20E"), key = Color.parseColor("#D5DFE0")
        )
        val NIGHT = Palette(
            ground = Color.parseColor("#10261F"), ink = Color.parseColor("#EDF3EE"),
            muted = Color.parseColor("#A7BBB1"), rail = Color.parseColor("#091813"),
            sign = Color.parseColor("#0B5239"), signInk = Color.parseColor("#EDF3EE"),
            cap = Color.parseColor("#E3A900"), key = Color.parseColor("#1D4035")
        )
    }
}
