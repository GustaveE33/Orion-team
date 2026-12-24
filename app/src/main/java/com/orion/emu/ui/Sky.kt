package com.orion.emu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import androidx.compose.ui.draw.clip
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.orion.emu.ui.Astronomy.DEG
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Orion as it really stands: the stars are placed from their catalogue coordinates for this minute and this part of the
 * world, so the figure rises on its side in the east, stands upright in the south and sets leaning the other way.
 * Near the horizon it is dimmer, redder and twinkles more, as the longer path through the air makes it. On request
 * each star runs its yearly parallax ellipse, enlarged [PARALLAX_ENLARGED] times, so the near ones can be told from
 * the far ones; at all other times every star stands exactly in its place.
 */
object OrionStars {
    private fun star(name: String, ra: Double, dec: Double, mag: Double, bv: Double, ly: Double) = Astronomy.Star(name, ra, dec, mag, bv, ly)

    val list = listOf(
        star("Betelgeuse", 88.7929, 7.4071, 0.50, 1.85, 548.0),
        star("Rigel", 78.6345, -8.2016, 0.13, -0.03, 860.0),
        star("Bellatrix", 81.2828, 6.3497, 1.64, -0.22, 250.0),
        star("Mintaka", 83.0017, -0.2991, 2.23, -0.18, 1200.0),
        star("Alnilam", 84.0534, -1.2019, 1.69, -0.18, 2000.0),
        star("Alnitak", 85.1897, -1.9426, 1.77, -0.21, 1260.0),
        star("Saiph", 86.9391, -9.6696, 2.09, -0.17, 650.0),
        star("Meissa", 83.7845, 9.9342, 3.33, -0.18, 1100.0),
        // the sword
        star("42 Orionis", 83.8468, -4.8383, 4.58, -0.19, 900.0),
        star("Theta Orionis", 83.8186, -5.3897, 3.9, 0.02, 1340.0),
        star("Hatysa", 83.8583, -5.9099, 2.77, -0.24, 1340.0),
        // the club, raised from Betelgeuse
        star("Mu Orionis", 90.5958, 9.6473, 4.12, 0.17, 155.0),
        star("Nu Orionis", 91.8930, 14.7685, 4.42, -0.17, 520.0),
        star("Xi Orionis", 92.9850, 14.2088, 4.45, -0.18, 610.0),
        // the shield, held out from Bellatrix
        star("Pi1 Orionis", 73.7239, 10.1508, 4.65, 0.08, 116.0),
        star("Pi2 Orionis", 72.6530, 8.9002, 4.35, 0.01, 194.0),
        star("Tabit", 72.4600, 6.9613, 3.19, 0.48, 26.3),
        star("Pi4 Orionis", 72.8015, 5.6051, 3.69, -0.17, 1050.0),
        star("Pi5 Orionis", 73.5629, 2.4407, 3.72, -0.18, 1300.0),
        star("Pi6 Orionis", 74.6371, 1.7140, 4.47, 1.40, 900.0),
        // the two the belt points to
        star("Aldebaran", 68.9802, 16.5093, 0.86, 1.54, 65.0),
        star("Sirius", 101.2872, -16.7161, -1.46, 0.00, 8.6),
    )

    val lines = listOf(
        7 to 0, 7 to 2, 0 to 2, 0 to 5, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 3 to 1, 8 to 9, 9 to 10,
        0 to 11, 11 to 12, 12 to 13, 2 to 16, 14 to 15, 15 to 16, 16 to 17, 17 to 18, 18 to 19,
    )

    /** The middle of the figure, which the picture is turned about. */
    val centreRa = 83.8 * DEG
    val centreDec = 0.5 * DEG
}

/** What time the sky shows: now, except while it is catching up at the start or running through a day on request. */
object SkyClock {
    /** The frame time a whole day began to play at, or 0. */
    var lapse by mutableStateOf(false)
    internal var lapseFrom = 0L
    internal var arrival = 0L
    internal var arrived = false

    /** Two years of parallax are being shown. */
    var parallax by mutableStateOf(false)
    private var parallaxFrom = 0L

    /** The Sun's place along the ecliptic in the parallax show, and how far the shifts are faded in, 0 to 1. */
    fun year(frame: Long): Pair<Double, Float> {
        if (!parallax) return 0.0 to 0f
        if (parallaxFrom == 0L) parallaxFrom = frame
        val part = (frame - parallaxFrom).toDouble() / (2 * YEAR)
        if (part >= 1.0) {
            parallax = false
            parallaxFrom = 0L
            return 0.0 to 0f
        }
        return part * 4 * PI to minOf(1.0, part * 12, (1 - part) * 12).toFloat()
    }

    private const val YEAR = 12_000_000_000L
    const val LAPSE = 16_000_000_000L
    private const val ARRIVAL = 2_600_000_000L
    private const val ARRIVAL_SPAN = 5 * 3_600_000.0

    fun time(frame: Long): Long {
        val now = System.currentTimeMillis()
        if (lapse) {
            if (lapseFrom == 0L) lapseFrom = frame
            val part = (frame - lapseFrom).toDouble() / LAPSE
            if (part < 1.0) return now + (part * Astronomy.SIDEREAL_DAY).toLong()
            lapse = false
            lapseFrom = 0L
        }
        if (!arrived) {
            if (frame == 0L) return now - ARRIVAL_SPAN.toLong()
            if (arrival == 0L) arrival = frame
            val part = (frame - arrival).toDouble() / ARRIVAL
            if (part < 1.0) return now - ((1.0 - part).pow(3) * ARRIVAL_SPAN).toLong()
            arrived = true
        }
        return now
    }
}

/** The faint far stars, the same on every start. */
private class Speck(
    val x: Float, val y: Float, val radius: Float, val color: Color,
    val drift: Float, val phase: Double, val speed: Double,
)

private val FIELD = Random(1572).let { random ->
    List(90) {
        Speck(
            random.nextFloat(), random.nextFloat(), 0.35f + random.nextFloat() * 0.55f,
            Color.White.copy(alpha = 0.05f + random.nextFloat() * random.nextFloat() * 0.28f),
            drift = 0.004f + random.nextFloat() * 0.014f,
            phase = random.nextDouble() * 2 * PI,
            speed = 0.06 + random.nextDouble() * 0.12,
        )
    }
}

private const val TOP_STAR_BAND = 0.25f

private const val PARALLAX_ENLARGED = 40_000.0

private val TINTS: List<Color> = OrionStars.list.map { colourOf(Astronomy.temperature(it.colourIndex)) }

/** The colour of a black body at [kelvin] (Tanner Helland's fit), drawn a little towards white as the eye sees stars. */
private fun colourOf(kelvin: Double): Color {
    val t = kelvin / 100.0
    val red = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
    val green = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661 else 288.1221695283 * (t - 60).pow(-0.0755148492)
    val blue = if (t >= 66) 255.0 else if (t <= 19) 0.0 else 138.5177312231 * ln(t - 10) - 305.0447927307
    fun part(v: Double) = (v.coerceIn(0.0, 255.0) / 255.0).toFloat()
    return lerp(Color(part(red), part(green), part(blue)), Color.White, 0.28f)
}

/** Black, and a breath of warm light at the top, with a slow-moving field of faint stars. */
private fun Modifier.backdrop(accent: Color, frame: MutableLongState? = null): Modifier = drawWithCache {
    val warmth = Offset(size.width * 0.08f, -size.height * 0.06f)
    val reach = maxOf(size.width, size.height) * 0.46f
    val glow = Brush.radialGradient(listOf(accent.copy(alpha = 0.12f), accent.copy(alpha = 0.03f), Color.Transparent), warmth, reach)
    onDrawBehind {
        drawRect(Night)
        drawCircle(glow, reach, warmth)
        val seconds = frame?.longValue?.div(1_000_000_000.0)
        FIELD.forEach { star ->
            val angle = (seconds ?: 0.0) * star.speed + star.phase
            // Stars that move stay inside the top quarter; stars already lower in the sky stay where they are.
            val moving = seconds != null && star.y < TOP_STAR_BAND
            val x = if (moving) {
                (star.x + star.drift * sin(angle).toFloat()).coerceIn(0.002f, 0.998f)
            } else star.x
            val y = if (moving) {
                val verticalRoom = minOf(0.012f, star.y, TOP_STAR_BAND - star.y)
                star.y + verticalRoom * sin(angle * 0.73 + star.phase * 0.5).toFloat()
            } else star.y
            val shimmer = if (seconds == null) 1f else {
                (0.86 + 0.14 * (0.5 + 0.5 * sin(angle * 0.7 + star.phase))).toFloat()
            }
            drawCircle(star.color.copy(alpha = star.color.alpha * shimmer), star.radius.dp.toPx(), Offset(size.width * x, size.height * y))
        }
    }
}

/** The constellation at [time], [seconds] into the twinkling; a negative [seconds] draws it at rest. */
private fun DrawScope.constellation(
    time: Long, seconds: Double, observer: Astronomy.Observer, year: Pair<Double, Float> = 0.0 to 0f, accent: Color,
) {
    val julian = Astronomy.julianDay(time)
    val (ra0, dec0) = Astronomy.precessed(OrionStars.centreRa, OrionStars.centreDec, julian)
    val centre = Astronomy.horizontal(ra0, dec0, julian, observer)
    val turn = -Astronomy.parallacticAngle(centre.hourAngle, dec0, observer.latitude)
    val upright = size.height >= size.width
    // 20 degrees of sky take up this much of the shorter side
    val scale = minOf(size.width, size.height) * (if (upright) 0.46f else 0.52f) / (20 * DEG).toFloat()
    // an observer north of the equator faces south and has the east on the left; one to the south the other way round
    val facing = if (observer.latitude >= 0) 1f else -1f
    // high on the screen, where the titles leave the sky open: it climbs and swings across as the real one does
    val middle = Offset(
        size.width * (if (upright) 0.62f else 0.66f) + size.width * 0.11f * facing * sin(centre.hourAngle).toFloat(),
        size.height * (if (upright) 0.13f else 0.25f) - size.height * (if (upright) 0.045f else 0.1f) * sin(centre.altitude).toFloat(),
    )

    val places = arrayOfNulls<Offset>(OrionStars.list.size)
    val light = FloatArray(OrionStars.list.size)
    val colour = arrayOfNulls<Color>(OrionStars.list.size)
    OrionStars.list.forEachIndexed { i, star ->
        var (ra, dec) = Astronomy.precessed(star.ra, star.dec, julian)
        val seen = Astronomy.horizontal(ra, dec, julian, observer)
        if (year.second > 0f) {
            // the true parallax in arcseconds, from the distance, and every star enlarged alike
            val arcseconds = 3.2616 / star.lightYears
            val (dRa, dDec) = Astronomy.parallaxShift(ra, dec, arcseconds / 3600 * DEG * PARALLAX_ENLARGED * year.second, year.first)
            ra += dRa
            dec += dDec
        }
        val (east, north) = Astronomy.project(ra, dec, ra0, dec0)
        val x = -east.toFloat()
        val y = north.toFloat()
        val c = cos(turn).toFloat()
        val s = sin(turn).toFloat()
        places[i] = Offset(middle.x + (x * c - y * s) * scale, middle.y - (x * s + y * c) * scale)

        val up = seen.altitude > 0
        val air = if (up) Astronomy.airMass(seen.altitude) else 1.0
        // 0.2 magnitudes are lost per air mass; below the horizon the figure stays as a faint memory of itself
        val through = if (up) 10.0.pow(-0.08 * (air - 1)).coerceAtLeast(0.45) else 0.34
        val twinkle = if (seconds < 0 || !up) 0.0 else {
            val strength = (0.035 * air.pow(0.9)).coerceAtMost(0.3)
            strength * (0.6 * sin(seconds * (5.3 + i % 7) + i * 2.4) + 0.4 * sin(seconds * (11.7 + i % 5) + i))
        }
        light[i] = ((1.08 - 0.15 * star.magnitude).coerceIn(0.35, 1.0) * through * (1 + twinkle)).toFloat().coerceIn(0f, 1f)
        colour[i] = if (up) lerp(TINTS[i], accent, ((air - 1) / 14).toFloat().coerceIn(0f, 0.6f)) else TINTS[i]
    }

    OrionStars.lines.forEach { (a, b) ->
        drawLine(Color.White.copy(alpha = 0.13f * minOf(light[a], light[b]) + 0.025f), places[a]!!, places[b]!!, 0.7.dp.toPx())
    }
    // the nebula glows about the middle of the sword without per-frame shader allocations
    val nebula = places[9]!!
    val nebulaRadius = 20.dp.toPx()
    drawCircle(Color(0x06E0A0C8), nebulaRadius, nebula)
    drawCircle(Color(0x0E9FB4FF), nebulaRadius * 0.65f, nebula)
    drawCircle(Color(0x1A9FB4FF), nebulaRadius * 0.35f, nebula)
    OrionStars.list.forEachIndexed { i, star ->
        val at = places[i]!!
        val radius = (0.45 + 1.8 * 10.0.pow(-0.1 * star.magnitude)).coerceAtMost(3.0).toFloat().dp.toPx()
        val c = colour[i]!!
        val alpha = light[i]
        if (star.magnitude < 2.5) {
            drawCircle(c.copy(alpha = 0.06f * alpha), radius * 5f, at)
            drawCircle(c.copy(alpha = 0.14f * alpha), radius * 2.8f, at)
        }
        drawCircle(c.copy(alpha = alpha), radius, at)
    }
}

/** The sky behind every screen. It moves only while it is on the screen, thirty times a second. */
@Composable
private fun rememberSkyFrame(animate: Boolean): MutableLongState {
    val frame = remember { mutableLongStateOf(0L) }
    LaunchedEffect(animate) {
        if (animate) while (true) withFrameNanos { now ->
            if (now - frame.longValue >= 31_000_000L) frame.longValue = now
        }
    }
    return frame
}

@Composable
fun OrionSky(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val accent = Amber
    val observer = remember { Astronomy.observer() }
    // a phone with animations turned off gets the sky at rest
    val still = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    val frame = rememberSkyFrame(!still)
    Box(modifier) {
        Box(Modifier.fillMaxSize().backdrop(accent, if (still) null else frame))
        Canvas(Modifier.fillMaxSize()) {
            if (still) constellation(System.currentTimeMillis(), -1.0, observer, accent = accent)
            else constellation(SkyClock.time(frame.longValue), frame.longValue / 1e9, observer, SkyClock.year(frame.longValue), accent)
        }
    }
}

/** While a whole day runs through the sky: what time it is up there and how high Orion stands. */
@Composable
fun SkyLapseLabel(modifier: Modifier = Modifier) {
    if (SkyClock.parallax) SkyNote("A year of parallax, enlarged 40,000 times", modifier)
    if (!SkyClock.lapse) return
    val context = LocalContext.current
    val observer = remember { Astronomy.observer() }
    var time by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { time = SkyClock.time(it) }
    }
    val shown = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(time))
    SkyNote("$shown  ·  ${orionWhere(time, observer)}", modifier)
}

@Composable
private fun SkyNote(words: String, modifier: Modifier) {
    Text(
        words, modifier.clip(CircleShape).background(SheetFill).glass(CircleShape).padding(horizontal = 14.dp, vertical = 8.dp),
        color = Ink, style = MaterialTheme.typography.labelLarge,
    )
}

/** How high Orion stands at [time] and which way to look. */
fun orionWhere(time: Long, observer: Astronomy.Observer): String {
    val julian = Astronomy.julianDay(time)
    val (ra, dec) = Astronomy.precessed(OrionStars.centreRa, OrionStars.centreDec, julian)
    val seen = Astronomy.horizontal(ra, dec, julian, observer)
    val height = Math.round(seen.altitude / DEG)
    if (height <= 0) return "below the horizon"
    return when (((seen.azimuth / DEG / 45.0) + 0.5).toInt() % 8) {
        0 -> "$height° up in the north"
        1 -> "$height° up in the north-east"
        2 -> "$height° up in the east"
        3 -> "$height° up in the south-east"
        4 -> "$height° up in the south"
        5 -> "$height° up in the south-west"
        6 -> "$height° up in the west"
        else -> "$height° up in the north-west"
    }
}

/** The next time Orion's middle rises or sets, as a time of day on the phone. */
fun orionNext(time: Long, observer: Astronomy.Observer, rising: Boolean): Long? {
    val julian = Astronomy.julianDay(time)
    val (ra, dec) = Astronomy.precessed(OrionStars.centreRa, OrionStars.centreDec, julian)
    return Astronomy.untilHorizon(ra, dec, julian, observer, rising)?.let { time + it }
}

/** The sky at rest, as a background that is drawn once. */
@Composable
fun Modifier.nightSky(): Modifier {
    val accent = Amber
    val context = LocalContext.current
    val still = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    val frame = rememberSkyFrame(!still)
    return backdrop(accent, if (still) null else frame).drawWithCache {
        val observer = Astronomy.observer()
        onDrawBehind { constellation(System.currentTimeMillis(), -1.0, observer, accent = accent) }
    }
}
