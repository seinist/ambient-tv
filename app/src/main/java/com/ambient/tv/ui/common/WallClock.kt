package com.ambient.tv.ui.common

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ambient.tv.data.local.ClockSettings
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Clock settings shared by the page header, the app home, the player OSD and the screensaver. */
val LocalClockSettings = staticCompositionLocalOf { ClockSettings() }

// Accessed only by main-thread DisposableEffects. Keep the application context, never an Activity.
// The scope owns no running work when the last visible clock has disposed its subscription.
private var sharedWallClockTicker: WallClockTicker? = null

private fun wallClockTicker(context: Context): WallClockTicker =
    sharedWallClockTicker ?: WallClockTicker(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        wallMillis = System::currentTimeMillis,
        now = { LocalDateTime.now() },
        registerTimeChanges = { changed ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { changed() }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            context.registerReceiver(receiver, filter)
            val unregister: () -> Unit = { runBestEffort { context.unregisterReceiver(receiver) } }
            unregister
        },
    ).also { sharedWallClockTicker = it }

/**
 * Wall time that recomposes once a minute, on the minute ([seconds]: once a second). A time or
 * zone change (TVs often get NTP time only after boot) updates it at once. All clocks share the
 * receiver and cadence timers, while each composition keeps its own freshly initialized value.
 */
@Composable
fun rememberWallClock(seconds: Boolean = false): State<LocalDateTime> {
    val context = LocalContext.current.applicationContext
    val clock = remember(context, seconds) { mutableStateOf(LocalDateTime.now()) }
    DisposableEffect(context, seconds) {
        val release = wallClockTicker(context).subscribe(seconds) { clock.value = it }
        onDispose { release() }
    }
    return clock
}

/** Clock/timezone changes without a periodic wall-clock subscription. */
@Composable
internal fun rememberWallTimeChanges(): State<Long> {
    val context = LocalContext.current.applicationContext
    val revision = remember(context) { mutableStateOf(0L) }
    DisposableEffect(context) {
        val release = wallClockTicker(context).observeTimeChanges { revision.value++ }
        onDispose { release() }
    }
    return revision
}

@Composable
fun rememberUse24Hour(settings: ClockSettings = LocalClockSettings.current): Boolean =
    settings.use24Hour(DateFormat.is24HourFormat(LocalContext.current))

@Composable
fun rememberTimeFormatter(
    use24Hour: Boolean = rememberUse24Hour(),
    seconds: Boolean = false,
): DateTimeFormatter {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    return remember(locale, use24Hour, seconds) {
        val time = (if (use24Hour) "HH:mm" else "h:mm") + if (seconds) ":ss" else ""
        DateTimeFormatter.ofPattern(if (use24Hour) time else "$time a", locale)
    }
}

/** Null for [ClockSettings.DATE_OFF]. German keeps "d. MMM", English leads with the month, others follow the platform. */
@Composable
fun rememberDateFormatter(style: String): DateTimeFormatter? {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    return remember(locale, style) {
        val german = locale.language == "de"
        // German and English keep their fixed patterns; other languages get the platform's
        // order and separators for the same fields.
        val pattern = when (style) {
            ClockSettings.DATE_OFF -> null
            ClockSettings.DATE_LONG -> com.ambient.tv.util.localizedDatePattern(locale, "EEEEMMMMd",
                if (german) "EEEE, d. MMMM" else "EEEE, MMMM d")
            ClockSettings.DATE_NUMERIC -> com.ambient.tv.util.localizedDatePattern(locale, "MMdd",
                if (german) "dd.MM." else "MM/dd")
            else -> com.ambient.tv.util.localizedDatePattern(locale, "EEEMMMd",
                if (german) "EEE, d. MMM" else "EEE, MMM d")
        }
        pattern?.let { DateTimeFormatter.ofPattern(it, locale) }
    }
}

/** Time with the date beneath or beside it, styled by [settings]. */
@Composable
fun AmbientClock(
    settings: ClockSettings,
    modifier: Modifier = Modifier,
    /** An integrated second-line accessory shares the date baseline without moving the time. */
    dateTrailing: (@Composable () -> Unit)? = null,
) {
    val clock = rememberWallClock(settings.seconds)
    val timeFormatter = rememberTimeFormatter(rememberUse24Hour(settings), settings.seconds)
    val dateFormatter = rememberDateFormatter(settings.date)
    // The date label must not recompose at the seconds/minutes cadence of the clock.
    // The date-only projection still changes immediately on midnight and time-zone broadcasts.
    val calendarDate by remember(clock) {
        derivedStateOf(structuralEqualityPolicy()) { clock.value.toLocalDate() }
    }
    val (timeSize, dateSize) = when (settings.size) {
        ClockSettings.SIZE_SMALL -> 18.sp to 11.sp
        ClockSettings.SIZE_LARGE -> 30.sp to 14.sp
        else -> 22.sp to 12.sp
    }
    val weight = when (settings.font) {
        ClockSettings.FONT_LIGHT -> FontWeight.Light
        ClockSettings.FONT_BOLD -> FontWeight.Bold
        else -> FontWeight.Medium
    }
    val family = if (settings.font == ClockSettings.FONT_MONO) FontFamily.Monospace else null
    val opacity = settings.opacityPercent / 100f
    val timeColor = when (settings.color) {
        ClockSettings.COLOR_ACCENT -> MaterialTheme.colorScheme.primary
        ClockSettings.COLOR_DIM -> Color.White.copy(alpha = 0.7f)
        else -> Color.White
    }.let { it.copy(alpha = it.alpha * opacity) }
    val dateColor = Color.White.copy(alpha = 0.62f * opacity)
    val style = when (settings.shadow) {
        ClockSettings.SHADOW_OFF -> TextStyle.Default
        ClockSettings.SHADOW_STRONG -> TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.85f), Offset(0f, 2f), 14f))
        else -> TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 2f), 8f))
    }
    val time: @Composable () -> Unit = {
        // Text can shrink before a crowded TV header steals space from the action buttons.
        BasicText(
            text = clock.value.format(timeFormatter),
            style = LocalTextStyle.current.merge(style).merge(TextStyle(
                color = timeColor, fontSize = timeSize, fontWeight = weight, fontFamily = family,
            )),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = remember(timeSize) {
                TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = timeSize, stepSize = 0.5.sp)
            },
        )
    }
    val date: @Composable (Modifier) -> Unit = { dateModifier ->
        if (dateFormatter != null) Text(remember(calendarDate, dateFormatter) { calendarDate.format(dateFormatter) }, modifier = dateModifier, color = dateColor, fontSize = dateSize,
            fontWeight = FontWeight.Medium, fontFamily = family, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
    }
    if (settings.dateBeside) {
        // Keep Kodi's date-before-time option; put the integrated weather on its own short line.
        val dateAndTime: @Composable (Modifier) -> Unit = { rowModifier ->
            Row(rowModifier.width(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                date(Modifier.weight(1f, fill = false)); time()
            }
        }
        if (dateTrailing == null) dateAndTime(modifier)
        else Column(modifier, horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(1.dp)) {
            dateAndTime(Modifier)
            dateTrailing()
        }
    } else {
        Column(modifier, horizontalAlignment = Alignment.End) {
            time()
            if (dateTrailing != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (dateFormatter != null) date(Modifier.weight(1f, fill = false))
                    dateTrailing()
                }
            } else date(Modifier)
        }
    }
}

/** Arranges the clock and forecast as one trailing accessory. It never draws over header buttons. */
@Composable
fun ClockWeatherDisplay(
    settings: ClockSettings,
    showClock: Boolean,
    showWeather: Boolean,
    modifier: Modifier = Modifier,
    weatherContent: @Composable () -> Unit,
) {
    if (!showClock && !showWeather) return
    if (!showWeather) {
        if (showClock) AmbientClock(settings, modifier)
        return
    }
    if (!showClock) {
        Box(modifier, contentAlignment = Alignment.TopEnd) { weatherContent() }
        return
    }
    when (settings.resolvedWeatherLayout(tv = !LocalHandheldUi.current)) {
        ClockSettings.WEATHER_LAYOUT_INTEGRATED ->
            AmbientClock(settings, modifier, dateTrailing = weatherContent)
        ClockSettings.WEATHER_LAYOUT_LEFT, ClockSettings.WEATHER_LAYOUT_RIGHT -> {
            val left = settings.weatherLayout == ClockSettings.WEATHER_LAYOUT_LEFT
            Row(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (left) weatherContent()
                AmbientClock(settings)
                if (!left) weatherContent()
            }
        }
        ClockSettings.WEATHER_LAYOUT_ABOVE -> Column(modifier, horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(1.dp)) {
            weatherContent()
            AmbientClock(settings)
        }
        else -> Column(modifier, horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(1.dp)) {
            AmbientClock(settings)
            weatherContent()
        }
    }
}

/** Bounded right-side widget for headers, Home and settings. The left-side actions keep their space. */
@Composable
fun HeaderClock(
    modifier: Modifier = Modifier,
    showClock: Boolean = LocalClockSettings.current.inHeader,
    /** Standalone clocks retain their original 8dp inset; shared TV headers own the 20dp gap. */
    leadingPadding: Dp = 8.dp,
) {
    val presentation = com.ambient.tv.ui.weather.LocalWeatherPresentation.current
    val weather = presentation.header
    val showWeather = presentation.hasHeader
    if (!showClock && !showWeather) return
    val settings = LocalClockSettings.current
    // A long date or a horizontal weather layout must yield to navigation and search actions.
    val maxWidth = if (LocalHandheldUi.current) {
        (LocalConfiguration.current.screenWidthDp - 64).coerceIn(140, 290).dp
    } else 320.dp
    val opacity = settings.opacityPercent / 100f
    val weatherText = Color.White.copy(alpha = 0.86f * opacity)
    val weatherIcon = if (settings.weatherAccent) MaterialTheme.colorScheme.primary.copy(alpha = opacity)
        else weatherText
    Box(modifier.padding(start = leadingPadding).widthIn(max = maxWidth), contentAlignment = Alignment.TopEnd) {
        ClockWeatherDisplay(settings, showClock, showWeather, Modifier.widthIn(max = maxWidth)) {
            // Reserve the same weather slot for a pending forecast; no data is fetched here.
            Box(if (weather == null) Modifier.widthIn(min = 68.dp).heightIn(min = 20.dp) else Modifier,
                contentAlignment = Alignment.CenterEnd) {
                weather?.let {
                    com.ambient.tv.ui.weather.WeatherCompactSummary(
                        snapshot = it, textColor = weatherText, iconColor = weatherIcon,
                        animateChanges = settings.weatherTransitions,
                    )
                }
            }
        }
    }
}
