package com.example.standby

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.CalendarContract
import android.view.OrientationEventListener
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

// ───────────── Weather (Open-Meteo, no API key) ─────────────

data class Weather(val temp: Int, val hi: Int, val lo: Int, val code: Int)
data class Ev(val title: String, val begin: Long, val allDay: Boolean)
data class Live(val weather: Weather?, val events: List<Ev>, val alarmAt: Long?)

fun hasPerm(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
fun usesFahrenheit() = Locale.getDefault().country in setOf("US", "LR", "BS", "BZ", "KY")

@SuppressLint("MissingPermission")
fun fetchWeather(ctx: Context): Weather? = try {
    if (!hasPerm(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)) null else {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        if (loc == null) null else {
            val unit = if (usesFahrenheit()) "&temperature_unit=fahrenheit" else ""
            val url = "https://api.open-meteo.com/v1/forecast?latitude=${loc.latitude}&longitude=${loc.longitude}" +
                "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min&timezone=auto$unit"
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000; conn.readTimeout = 8000
            val j = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val cur = j.getJSONObject("current"); val d = j.getJSONObject("daily")
            Weather(
                Math.round(cur.getDouble("temperature_2m")).toInt(),
                Math.round(d.getJSONArray("temperature_2m_max").getDouble(0)).toInt(),
                Math.round(d.getJSONArray("temperature_2m_min").getDouble(0)).toInt(),
                cur.getInt("weather_code"))
        }
    }
} catch (e: Exception) { null }

fun weatherLabel(code: Int): Pair<String, String> = when (code) {
    0 -> "☀️" to "Clear"
    1, 2 -> "⛅" to "Partly cloudy"
    3 -> "☁️" to "Cloudy"
    45, 48 -> "🌫️" to "Fog"
    in 51..57 -> "🌦️" to "Drizzle"
    in 61..67, in 80..82 -> "🌧️" to "Rain"
    in 71..77, 85, 86 -> "❄️" to "Snow"
    in 95..99 -> "⛈️" to "Thunderstorm"
    else -> "🌡️" to "—"
}

@Composable
fun rememberWeather(refresh: Int): State<Weather?> {
    val ctx = LocalContext.current
    return produceState<Weather?>(null, refresh) {
        while (true) {
            value = withContext(Dispatchers.IO) { fetchWeather(ctx) } ?: value
            delay(30 * 60_000L)
        }
    }
}

// ───────────── Calendar events ─────────────

fun loadEvents(ctx: Context): List<Ev> {
    if (!hasPerm(ctx, Manifest.permission.READ_CALENDAR)) return emptyList()
    val now = System.currentTimeMillis()
    val out = mutableListOf<Ev>()
    try {
        CalendarContract.Instances.query(
            ctx.contentResolver,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
            now, now + 48 * 3600_000L
        )?.use { c ->
            while (c.moveToNext()) out += Ev(c.getString(0) ?: "Event", c.getLong(1), c.getInt(2) == 1)
        }
    } catch (e: Exception) { }
    return out.sortedBy { it.begin }
}

@Composable
fun rememberEvents(refresh: Int): State<List<Ev>> {
    val ctx = LocalContext.current
    return produceState(emptyList<Ev>(), refresh) {
        while (true) {
            value = withContext(Dispatchers.IO) { loadEvents(ctx) }
            delay(5 * 60_000L)
        }
    }
}

// ───────────── Auto-start: charging + landscape ─────────────
// Foreground service watches the charger and the phone's physical orientation, then opens StandBy
// (needs "Display over other apps" so Android allows the background launch).

class StandByService : Service() {
    private var landscape = false
    private lateinit var orient: OrientationEventListener
    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = evaluate()
    }

    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int) = START_STICKY

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("standby", "StandBy", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "standby")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("StandBy is waiting for your charger").build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)

        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, rx, f, ContextCompat.RECEIVER_EXPORTED)

        orient = object : OrientationEventListener(this) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN) return          // lying flat: keep previous state
                val l = deg in 60..120 || deg in 240..300
                val p = deg <= 30 || deg >= 330 || deg in 150..210
                val next = if (l) true else if (p) false else landscape
                if (next != landscape) { landscape = next; evaluate() }
            }
        }
        if (orient.canDetectOrientation()) orient.enable()
    }

    private fun charging(): Boolean {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    private fun evaluate() {
        val on = charging() && landscape
        val pm = getSystemService(PowerManager::class.java)
        if (on && pm.isInteractive && !MainActivity.active) {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_AUTO, true))
        } else if (!on && MainActivity.active && MainActivity.auto) {
            sendBroadcast(Intent(MainActivity.ACTION_EXIT).setPackage(packageName))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        orient.disable(); unregisterReceiver(rx)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (c.getSharedPreferences("standby", Context.MODE_PRIVATE).getBoolean("auto", false))
            ContextCompat.startForegroundService(c, Intent(c, StandByService::class.java))
    }
}
