package com.example.standby

import androidx.compose.foundation.interaction.MutableInteractionSource
import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle as DayStyle
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val Card = Color(0xFF1C1C1E)
private val Orange = Color(0xFFFF9F0A)
private val NightRed = Color(0xFFB3261E)
private val Grey = Color(0xFF8E8E93)

// ───────────────────────── State helpers ─────────────────────────

@Composable
fun rememberNow(): State<LocalDateTime> = produceState(LocalDateTime.now()) {
    while (true) {
        value = LocalDateTime.now()
        delay(1000 - System.currentTimeMillis() % 1000)
    }
}

@Composable
fun rememberDarkRoom(): State<Boolean> {
    val ctx = LocalContext.current
    val dark = remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { dark.value = e.values[0] < 4f }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sensor?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_NORMAL) }
        onDispose { sm.unregisterListener(l) }
    }
    return dark
}

@Composable
fun rememberBattery(): State<Int> {
    val ctx = LocalContext.current
    return produceState(100) {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        while (true) {
            value = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            delay(30_000)
        }
    }
}

// ───────────────────────── Root ─────────────────────────

@Composable
fun StandByApp(applyDisplay: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val ld = LocalLayoutDirection.current
    val now by rememberNow()
    val darkRoom by rememberDarkRoom()
    var manual by remember { mutableStateOf<Boolean?>(null) }   // long-press toggles Night Mode
    var showSettings by remember { mutableStateOf(false) }       // double-tap opens settings
    var refresh by remember { mutableIntStateOf(0) }
    var photos by remember { mutableStateOf<List<Uri>>(emptyList()) }

    val weather by rememberWeather(refresh)
    val events by rememberEvents(refresh)
    val alarmAt = remember(now.hour, now.minute) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextAlarmClock?.triggerTime
    }
    val live = Live(weather, events, alarmAt)

    val night = manual ?: darkRoom
    val accent = if (night) NightRed else Orange
    val pager = rememberPagerState { 3 }
    LaunchedEffect(night) { applyDisplay(night) }

    // S23+ punch-hole: in landscape it sits on one short edge, so pad both sides equally to stay symmetric.
    val cut = WindowInsets.displayCutout
    val side = with(density) { maxOf(cut.getLeft(density, ld), cut.getRight(density, ld)).toDp() }

    // AMOLED burn-in protection: nudge the whole layout a few dp every minute.
    val shiftX by animateDpAsState(3.dp * ((now.minute % 5) - 2), tween(3000), label = "sx")
    val shiftY by animateDpAsState(3.dp * (((now.minute / 5) % 5) - 2), tween(3000), label = "sy")

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onSizeChanged { s ->
                // Keep One UI's edge back-gesture from stealing page swipes near the sides.
                val w = (24 * density.density).toInt()
                val h = min(s.height, (200 * density.density).toInt())
                val top = (s.height - h) / 2
                view.systemGestureExclusionRects = listOf(
                    android.graphics.Rect(0, top, w, top + h),
                    android.graphics.Rect(s.width - w, top, s.width, top + h))
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { showSettings = true },
                    onLongPress = { manual = !(manual ?: darkRoom) })
            }
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = if (night) 0.7f else 1f
            }
            .drawWithContent {
                drawContent()
                if (night) drawRect(Color(0xFFFF2A1A), blendMode = BlendMode.Multiply)
            }
    ) {
        Box(Modifier.fillMaxSize().offset(shiftX, shiftY)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                when (page) {
                    0 -> WidgetsPage(now, live, accent, side)
                    1 -> PhotosPage(now, photos, { photos = it }, night)
                    else -> ClockPage(now, accent, side)
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            repeat(3) { i ->
                Box(Modifier.size(6.dp).clip(CircleShape)
                    .background(if (pager.currentPage == i) Color.White else Color(0xFF48484A)))
            }
        }
        if (showSettings) SettingsOverlay(accent, { refresh++ }) { showSettings = false }
    }
}

// ───────────────────────── Page 1: Widgets ─────────────────────────

@Composable
fun WidgetsPage(now: LocalDateTime, live: Live, accent: Color, side: Dp) {
    Row(
        Modifier.fillMaxSize().padding(horizontal = side + 16.dp, vertical = 20.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        WidgetStack(3) { i ->
            when (i) {
                0 -> AnalogClock(accent, numerals = false, Modifier.fillMaxSize().padding(14.dp))
                1 -> DigitalWidget(now, accent)
                else -> BatteryWidget()
            }
        }
        WidgetStack(3) { i ->
            when (i) {
                0 -> CalendarWidget(now.toLocalDate(), live.events, accent)
                1 -> WeatherWidget(live.weather, accent)
                else -> AlarmWidget(live.alarmAt, accent)
            }
        }
    }
}

@Composable
fun WidgetStack(count: Int, content: @Composable (Int) -> Unit) {
    val state = rememberPagerState { count }
    Box(Modifier.fillMaxHeight().aspectRatio(1f).clip(RoundedCornerShape(28.dp)).background(Card)) {
        VerticalPager(state, Modifier.fillMaxSize()) { content(it) }
        Column(Modifier.align(Alignment.CenterEnd).padding(end = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(count) { i ->
                Box(Modifier.size(5.dp).clip(CircleShape)
                    .background(if (state.currentPage == i) Color.White else Color(0xFF48484A)))
            }
        }
    }
}

@Composable
fun CalendarWidget(d: LocalDate, events: List<Ev>, accent: Color) {
    val fmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    Column(Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 20.dp)) {
        Text(d.dayOfWeek.getDisplayName(DayStyle.FULL, Locale.getDefault()).uppercase(),
            color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(d.dayOfMonth.toString(), color = Color.White, fontSize = 76.sp, fontWeight = FontWeight.Light)
            Text(d.month.getDisplayName(DayStyle.FULL, Locale.getDefault()),
                Modifier.padding(start = 10.dp, bottom = 16.dp), color = Grey, fontSize = 16.sp)
        }
        Spacer(Modifier.weight(1f))
        if (events.isEmpty()) {
            Text("No events", color = Grey, fontSize = 15.sp, modifier = Modifier.padding(bottom = 6.dp))
        } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            events.take(3).forEach { e ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(4.dp).height(34.dp).clip(RoundedCornerShape(2.dp)).background(accent))
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(e.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (e.allDay) "All day" else Instant.ofEpochMilli(e.begin)
                            .atZone(ZoneId.systemDefault()).format(fmt), color = Grey, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun WeatherWidget(w: Weather?, accent: Color) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text("WEATHER", color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        if (w == null) {
            Text("Double-tap the screen, then allow location access.", color = Grey, fontSize = 15.sp)
            Spacer(Modifier.height(1.dp))
        } else {
            val (icon, label) = weatherLabel(w.code)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(icon, fontSize = 54.sp)
                Text("${w.temp}°", Modifier.padding(start = 12.dp), color = Color.White,
                    fontSize = 72.sp, fontWeight = FontWeight.Light)
            }
            Column {
                Text(label, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Text("H:${w.hi}°  L:${w.lo}°", color = Grey, fontSize = 15.sp)
            }
        }
    }
}

@Composable
fun AlarmWidget(at: Long?, accent: Color) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text("ALARM", color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        if (at == null) {
            Text("No alarm set", color = Grey, fontSize = 22.sp)
            Spacer(Modifier.height(1.dp))
        } else {
            val t = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
            val is24 = DateFormat.is24HourFormat(LocalContext.current)
            Text(t.format(DateTimeFormatter.ofPattern(if (is24) "H:mm" else "h:mm")),
                color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Light)
            val mins = ((at - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)
            Text(if (mins >= 60) "in ${mins / 60}h ${mins % 60}m" else "in ${mins}m", color = Grey, fontSize = 16.sp)
        }
    }
}

@Composable
fun DigitalWidget(now: LocalDateTime, accent: Color) {
    val is24 = DateFormat.is24HourFormat(LocalContext.current)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(now.format(DateTimeFormatter.ofPattern(if (is24) "H:mm" else "h:mm")),
            color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Light)
        if (!is24) Text(now.format(DateTimeFormatter.ofPattern("a")), color = accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun BatteryWidget() {
    val pct by rememberBattery()
    Box(Modifier.fillMaxSize().padding(36.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.minDimension * 0.1f
            val s = Size(size.minDimension - w, size.minDimension - w)
            val tl = Offset(w / 2, w / 2)
            drawArc(Color(0xFF3A3A3C), 0f, 360f, false, tl, s, style = Stroke(w, cap = StrokeCap.Round))
            drawArc(if (pct <= 20) Color(0xFFFF453A) else Color(0xFF30D158), -90f, 360f * pct / 100f,
                false, tl, s, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text("$pct%", color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.SemiBold)
    }
}

// ───────────────────────── Page 2: Photos ─────────────────────────

@Composable
fun PhotosPage(now: LocalDateTime, photos: List<Uri>, onPick: (List<Uri>) -> Unit, night: Boolean) {
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { onPick(it) }
    val fallback = listOf(
        listOf(Color(0xFF42275A), Color(0xFF734B6D)), listOf(Color(0xFF0F2027), Color(0xFF2C5364)),
        listOf(Color(0xFFFF512F), Color(0xFFDD2476)), listOf(Color(0xFF134E5E), Color(0xFF71B280)),
    )
    val count = if (photos.isEmpty()) fallback.size else photos.size
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(count) { while (true) { delay(8000); index = (index + 1) % count } }

    Box(Modifier.fillMaxSize()) {
        Crossfade(index, animationSpec = tween(1200), label = "photo") { i ->
            if (photos.isEmpty()) {
                Box(Modifier.fillMaxSize().background(Brush.linearGradient(fallback[i % fallback.size])))
            } else {
                val bmp by produceState<Bitmap?>(null, photos[i % photos.size]) {
                    value = withContext(Dispatchers.IO) { loadBitmap(ctx, photos[i % photos.size]) }
                }
                bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
        Text(now.format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(ctx)) "H:mm" else "h:mm")),
            Modifier.align(Alignment.BottomStart).padding(start = 40.dp, bottom = 28.dp),
            color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Light)
        if (!night) {
            Text("Choose photos", Modifier.align(Alignment.TopEnd).padding(20.dp)
                .clip(RoundedCornerShape(50)).background(Color(0x55000000))
                .clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                .padding(horizontal = 14.dp, vertical = 8.dp),
                color = Color(0xCCFFFFFF), fontSize = 13.sp)
        }
    }
}

private fun loadBitmap(ctx: Context, uri: Uri, maxDim: Int = 2000): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
    ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
} catch (e: Exception) { null }

// ───────────────────────── Page 3: Clock styles ─────────────────────────

@Composable
fun ClockPage(now: LocalDateTime, accent: Color, side: Dp) {
    val state = rememberPagerState { 4 }
    Box(Modifier.fillMaxSize().padding(horizontal = side + 16.dp)) {
        VerticalPager(state, Modifier.fillMaxSize()) { page ->
            when (page) {
                0 -> DigitalClock(now, accent)
                1 -> AnalogClock(accent, numerals = true, Modifier.fillMaxSize().padding(vertical = 20.dp))
                2 -> FloatClock(now)
                else -> WordClock(now.toLocalTime(), accent)
            }
        }
        Column(Modifier.align(Alignment.CenterEnd), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(4) { i ->
                Box(Modifier.size(6.dp).clip(CircleShape)
                    .background(if (state.currentPage == i) Color.White else Color(0xFF48484A)))
            }
        }
    }
}

@Composable
fun DigitalClock(now: LocalDateTime, accent: Color) {
    val is24 = DateFormat.is24HourFormat(LocalContext.current)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val size = with(LocalDensity.current) { min(maxHeight.value * 0.62f, maxWidth.value / 3.1f).dp.toSp() }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(now.format(DateTimeFormatter.ofPattern(if (is24) "H:mm" else "h:mm")),
                color = Color.White, fontSize = size, fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif, letterSpacing = (-4).sp)
            if (!is24) Text(now.format(DateTimeFormatter.ofPattern("a")),
                Modifier.padding(start = 12.dp, bottom = 24.dp),
                color = accent, fontSize = size * 0.16f, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun FloatClock(now: LocalDateTime) {
    val is24 = DateFormat.is24HourFormat(LocalContext.current)
    val digits = now.format(DateTimeFormatter.ofPattern(if (is24) "HH:mm" else "hh:mm")).filter { it != ':' }
    val colors = listOf(Color(0xFFFF9F0A), Color(0xFFFFD60A), Color(0xFF30D158), Color(0xFF64D2FF))
    val t = rememberInfiniteTransition(label = "float")
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        digits.forEachIndexed { i, ch ->
            val dy by t.animateFloat(-10f, 10f, infiniteRepeatable(
                tween(2200 + i * 450, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "dy$i")
            Box(
                Modifier.padding(horizontal = 8.dp).offset(y = dy.dp).fillMaxHeight(0.55f).aspectRatio(0.8f)
                    .clip(RoundedCornerShape(36.dp)).background(colors[i]),
                contentAlignment = Alignment.Center
            ) { Text(ch.toString(), color = Color.Black, fontSize = 96.sp, fontWeight = FontWeight.Bold) }
            if (i == 1) Spacer(Modifier.width(14.dp))
        }
    }
}

private val HOURS = listOf("twelve", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven")
private val MINS = mapOf(5 to "five past", 10 to "ten past", 15 to "quarter past", 20 to "twenty past",
    25 to "twenty-five past", 30 to "half past", 35 to "twenty-five to", 40 to "twenty to",
    45 to "quarter to", 50 to "ten to", 55 to "five to")

fun timeInWords(t: LocalTime): Pair<String, String> {
    var m = ((t.minute + 2) / 5) * 5
    var h = t.hour
    if (m == 60) { m = 0; h += 1 }
    if (m > 30) h += 1
    val hour = HOURS[h % 12]
    return if (m == 0) hour to "o'clock" else hour to MINS.getValue(m)
}

@Composable
fun WordClock(t: LocalTime, accent: Color) {
    val (hour, mins) = timeInWords(t)
    Column(Modifier.fillMaxSize().padding(horizontal = 40.dp), verticalArrangement = Arrangement.Center) {
        Text("IT'S", color = accent, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
        Text(mins, color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.Bold, lineHeight = 66.sp)
        Text(hour, color = accent, fontSize = 64.sp, fontWeight = FontWeight.Bold, lineHeight = 66.sp)
    }
}

// ───────────────────────── Analog clock (smooth 120 Hz sweep) ─────────────────────────

@Composable
fun AnalogClock(accent: Color, numerals: Boolean, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    // Frame-driven so the second hand glides at the S23+'s 120 Hz; only runs while this clock is on screen.
    val clock = produceState(LocalTime.now()) { while (true) withFrameNanos { value = LocalTime.now() } }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxHeight().aspectRatio(1f)) {
            val t = clock.value
            val r = size.minDimension / 2
            val c = center
            fun pt(deg: Float, dist: Float) = Offset(
                c.x + cos(Math.toRadians(deg - 90.0)).toFloat() * dist,
                c.y + sin(Math.toRadians(deg - 90.0)).toFloat() * dist)

            for (i in 0 until 60) {
                val major = i % 5 == 0
                drawLine(
                    if (major) Color.White else Grey,
                    pt(i * 6f, r * (if (major) 0.86f else 0.92f)), pt(i * 6f, r * 0.98f),
                    strokeWidth = r * (if (major) 0.03f else 0.012f), cap = StrokeCap.Round)
            }
            if (numerals) for (n in 1..12) {
                val layout = measurer.measure(n.toString(),
                    TextStyle(color = Color.White, fontSize = (r * 0.17f).toSp(), fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center))
                val p = pt(n * 30f, r * 0.7f)
                drawText(layout, topLeft = Offset(p.x - layout.size.width / 2f, p.y - layout.size.height / 2f))
            }

            val sec = t.second + t.nano / 1_000_000_000f
            val min = t.minute + sec / 60f
            val hr = (t.hour % 12) + min / 60f
            drawLine(Color.White, pt(hr * 30f + 180f, r * 0.08f), pt(hr * 30f, r * 0.5f), r * 0.055f, StrokeCap.Round)
            drawLine(Color.White, pt(min * 6f + 180f, r * 0.1f), pt(min * 6f, r * 0.78f), r * 0.04f, StrokeCap.Round)
            drawLine(accent, pt(sec * 6f + 180f, r * 0.15f), pt(sec * 6f, r * 0.85f), r * 0.015f, StrokeCap.Round)
            drawCircle(accent, r * 0.045f, c)
            drawCircle(Color.Black, r * 0.015f, c)
        }
    }
}

// ───────────────────────── Settings (double-tap) ─────────────────────────

@Composable
fun Pill(text: String, accent: Color, onClick: () -> Unit) {
    Text(text, Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF2C2C2E)).clickable(onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 8.dp), color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
fun SettingsOverlay(accent: Color, onPermissionsChanged: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("standby", Context.MODE_PRIVATE) }
    var autoOn by remember { mutableStateOf(prefs.getBoolean("auto", false)) }
    var tick by remember { mutableIntStateOf(0) }
    val loc = remember(tick) { hasPerm(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) }
    val cal = remember(tick) { hasPerm(ctx, Manifest.permission.READ_CALENDAR) }
    val overlayOk by produceState(false) { while (true) { value = Settings.canDrawOverlays(ctx); delay(1000) } }

    fun startAuto() {
        if (!Settings.canDrawOverlays(ctx)) ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
        ContextCompat.startForegroundService(ctx, Intent(ctx, StandByService::class.java))
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { startAuto() }
    val dataLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        tick++; onPermissionsChanged()
    }

    Box(Modifier.fillMaxSize().background(Color(0xCC000000)).clickable(
        interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.widthIn(max = 460.dp).heightIn(max = 340.dp).clip(RoundedCornerShape(24.dp)).background(Card)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .verticalScroll(rememberScrollState()).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("StandBy settings", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Start when charging in landscape", color = Color.White, fontSize = 15.sp)
                    Text(if (overlayOk) "Display-over-apps: allowed" else "Needs “Display over other apps”",
                        color = Grey, fontSize = 12.sp)
                }
                Switch(autoOn, { on ->
                    autoOn = on; prefs.edit().putBoolean("auto", on).apply()
                    if (on) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else ctx.stopService(Intent(ctx, StandByService::class.java))
                }, colors = SwitchDefaults.colors(checkedTrackColor = accent))
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Weather & calendar", color = Color.White, fontSize = 15.sp)
                    Text("Location: ${if (loc) "on" else "off"} · Calendar: ${if (cal) "on" else "off"}",
                        color = Grey, fontSize = 12.sp)
                }
                if (!(loc && cal)) Pill("Allow", accent) {
                    dataLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.READ_CALENDAR))
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Keep it running", color = Color.White, fontSize = 15.sp)
                    Text("Set Battery to “Unrestricted” so Samsung doesn’t stop the service.", color = Grey, fontSize = 12.sp)
                }
                Pill("Open", accent) {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
                }
            }

            Text("Tip: long-press toggles red Night Mode. Prefer Samsung Modes & Routines? " +
                "If “Charger connected” → Open app “StandBy”.", color = Grey, fontSize = 12.sp)
            Pill("Done", accent, onClose)
        }
    }
}
