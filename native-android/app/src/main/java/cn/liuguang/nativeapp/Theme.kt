package cn.liuguang.nativeapp

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform

private val Day = lightColorScheme(
    primary = Color(0xFFB74E2C), onPrimary = Color.White,
    secondaryContainer = Color(0xFFF9E5D7), onSecondaryContainer = Color(0xFF843B25),
    background = Color(0xFFFFF9F1), onBackground = Color(0xFF392D29),
    surface = Color(0xFFFFFDFA), onSurface = Color(0xFF392D29),
    onSurfaceVariant = Color(0xFF78675D), outlineVariant = Color(0xFFEADFD2),
    tertiary = Color(0xFF417160)
)
private val Night = darkColorScheme(
    primary = Color(0xFFFFA47E), onPrimary = Color(0xFF50210F),
    secondaryContainer = Color(0xFF58372B), onSecondaryContainer = Color(0xFFFFD7BF),
    background = Color(0xFF231E1B), onBackground = Color(0xFFFFF4E9),
    surface = Color(0xFF332B26), onSurface = Color(0xFFFFF4E9),
    onSurfaceVariant = Color(0xFFD3BFB0), outlineVariant = Color(0xFF57463D),
    tertiary = Color(0xFF9AD2BB)
)

internal val LocalNight = compositionLocalOf { false }

internal fun journalColors(palette: Int,dark: Boolean): androidx.compose.material3.ColorScheme {
    val base = if (dark) Night else Day
    val colors = when (palette) {
        1 -> base.copy(primary = if (dark) Color(0xFF9ADBC2) else Color(0xFF246654),
            onPrimary = if (dark) Color(0xFF103A30) else Color.White,
            secondaryContainer = if (dark) Color(0xFF264B40) else Color(0xFFD8EEE4),
            onSecondaryContainer = if (dark) Color(0xFFC6F7DF) else Color(0xFF184C3D),
            onSurfaceVariant = if (dark) Color(0xFFBFD3CA) else Color(0xFF4C655C),
            outlineVariant = if (dark) Color(0xFF455D55) else Color(0xFFCDDCD5),
            background = if (dark) Color(0xFF14221E) else Color(0xFFF3F8F3),
            surface = if (dark) Color(0xFF20312C) else Color(0xFFFCFFFB))
        2 -> base.copy(primary = if (dark) Color(0xFFA6D6FA) else Color(0xFF285E88),
            onPrimary = if (dark) Color(0xFF113654) else Color.White,
            secondaryContainer = if (dark) Color(0xFF234660) else Color(0xFFDCECFB),
            onSecondaryContainer = if (dark) Color(0xFFCDE8FF) else Color(0xFF204D70),
            onSurfaceVariant = if (dark) Color(0xFFBBCDDD) else Color(0xFF4D6378),
            outlineVariant = if (dark) Color(0xFF41576F) else Color(0xFFCFDEEB),
            background = if (dark) Color(0xFF141E2B) else Color(0xFFF3F7FC),
            surface = if (dark) Color(0xFF202D3C) else Color(0xFFFCFDFF))
        3 -> base.copy(primary=if (dark) Color(0xFFD5BCFA) else Color(0xFF68478C),
            onPrimary=if (dark) Color(0xFF361D50) else Color.White,
            background=if (dark) Color(0xFF201B29) else Color(0xFFF8F5FB),
            surface=if (dark) Color(0xFF2E273A) else Color(0xFFFFFCFF),
            secondaryContainer=if (dark) Color(0xFF493761) else Color(0xFFECE1FA),
            onSecondaryContainer=if (dark) Color(0xFFF0E3FF) else Color(0xFF472E65),
            onSurfaceVariant=if (dark) Color(0xFFD1C5DF) else Color(0xFF665972),
            outlineVariant=if (dark) Color(0xFF564860) else Color(0xFFE4DBEF))
        4 -> base.copy(primary=if (dark) Color(0xFFFFAFC0) else Color(0xFF9C3956),
            onPrimary=if (dark) Color(0xFF50162B) else Color.White,
            background=if (dark) Color(0xFF291C22) else Color(0xFFFFF5F6),
            surface=if (dark) Color(0xFF39272E) else Color(0xFFFFFCFC),
            secondaryContainer=if (dark) Color(0xFF5D3040) else Color(0xFFFADFE6),
            onSecondaryContainer=if (dark) Color(0xFFFFE3EA) else Color(0xFF76233D),
            onSurfaceVariant=if (dark) Color(0xFFDEC1CB) else Color(0xFF75565F),
            outlineVariant=if (dark) Color(0xFF63414F) else Color(0xFFF0D9E0))
        5 -> base.copy(primary=if (dark) Color(0xFFE7BF97) else Color(0xFF74502D),
            onPrimary=if (dark) Color(0xFF412509) else Color.White,
            background=if (dark) Color(0xFF211E19) else Color(0xFFFAF6EF),
            surface=if (dark) Color(0xFF302B24) else Color(0xFFFFFCF6),
            secondaryContainer=if (dark) Color(0xFF51402B) else Color(0xFFF0E4D1),
            onSecondaryContainer=if (dark) Color(0xFFFFE6C5) else Color(0xFF52371B),
            onSurfaceVariant=if (dark) Color(0xFFDACCB9) else Color(0xFF645746),
            outlineVariant=if (dark) Color(0xFF594D40) else Color(0xFFE6DACA))
        else -> base
    }
    fun layer(amount: Float) = androidx.compose.ui.graphics.lerp(colors.surface,colors.primary,amount)
    return colors.copy(primaryContainer=colors.secondaryContainer,onPrimaryContainer=colors.onSecondaryContainer,
        secondary=colors.primary,onSecondary=colors.onPrimary,surfaceTint=colors.primary,
        surfaceContainerLowest=colors.background,surfaceContainerLow=colors.surface,
        surfaceContainer=layer(.035f),surfaceContainerHigh=layer(.06f),surfaceContainerHighest=layer(.1f),
        surfaceVariant=layer(.08f),outline=colors.onSurfaceVariant,inversePrimary=colors.onPrimary)
}

@Composable
internal fun LumoTheme(content: @Composable () -> Unit) {
    var systemMotion by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(android.animation.ValueAnimator.areAnimatorsEnabled())
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        systemMotion = android.animation.ValueAnimator.areAnimatorsEnabled()
        onPauseOrDispose {}
    }
    val context = LocalContext.current
    val store = remember(context) { context.getSharedPreferences("reading", 0) }
    var options by remember(store) { mutableStateOf(DisplayOptions.read(store)) }
    val dark = when(options.brightness) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val colors = remember(options.palette,dark) { journalColors(options.palette,dark) }
    val activity = androidx.activity.compose.LocalActivity.current
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(activity,view,dark) {
        if (activity != null) androidx.core.view.WindowCompat.getInsetsController(activity.window,view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    val density = LocalDensity.current
    val factor = when (options.size) { 0 -> .92f; 2 -> 1.12f; else -> 1f }
    CompositionLocalProvider(LocalMotionEnabled provides (systemMotion && options.motion),
        LocalNight provides dark,LocalDisplay provides options, LocalChangeDisplay provides {
        val recolor = options.palette != it.palette
        options = it
        it.save(store)
        if (recolor) {
            CalendarWidget.refresh(context)
            MemoryWidget.refresh(context)
        }
    }, LocalDensity provides Density(density.density, density.fontScale * factor)) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}

@Composable
internal fun Lake(modifier: Modifier) {
    val night = LocalNight.current
    val paper = MaterialTheme.colorScheme.background
    val golden = if (night) Color(0xFF684839) else Color(0xFFFFDBAC)
    val glow = if (night) Color(0xFFFFD69B) else Color(0xFFFF9963)
    val rock = if (night) Color(0xFF3C373D) else Color(0xFFEFB38B)
    val ink = if (night) Color(0xFFDFA787) else Color(0xFF964F36)
    Canvas(modifier) {
        withTransform({ scale(size.width / 400f, size.height / 184f, Offset.Zero) }) {
            drawRect(Brush.verticalGradient(
                0f to paper, .56f to golden, 1f to paper, endY = 184f
            ), size = androidx.compose.ui.geometry.Size(400f, 184f))
            val sun = Offset(247f, 78f)
            drawCircle(glow.copy(alpha = .10f), 66f, sun)
            drawCircle(glow.copy(alpha = .14f), 49f, sun)
            drawCircle(Brush.verticalGradient(listOf(glow, Color(0xFFFFE7AA)), 43f, 104f), 34f, sun)
            drawPath(Path().apply {
                moveTo(0f, 57f)
                cubicTo(54f, 49f, 77f, 100f, 115f, 85f)
                cubicTo(180f, 58f, 196f, 106f, 248f, 98f)
                cubicTo(285f, 96f, 349f, 36f, 400f, 47f)
                lineTo(400f, 105f); lineTo(0f, 105f); close()
            }, rock.copy(alpha = .55f))
            drawPath(Path().apply {
                moveTo(0f, 71f)
                cubicTo(80f, 75f, 90f, 101f, 183f, 107f)
                lineTo(0f, 107f); close()
                moveTo(400f, 66f)
                cubicTo(353f, 64f, 344f, 96f, 279f, 106f)
                lineTo(400f, 106f); close()
            }, rock)
            drawPath(Path().apply {
                moveTo(0f, 88f); quadraticTo(45f, 95f, 81f, 111f)
                lineTo(0f, 111f); close()
            }, ink.copy(alpha = .44f))
            fun ripple(x: Float, y: Float, w: Float, color: Color) {
                drawLine(color, Offset(x, y), Offset(x+w, y), 1.8f, StrokeCap.Round)
            }
            listOf(56, 33, 44, 22, 15, 8).forEachIndexed { i, w ->
                ripple(246f - w/2 + i%2*5, 109f + i*6, w.toFloat(), Color(0xFFFFF5D5))
            }
            for ((x, y, w) in listOf(Triple(130f, 42f, 9f), Triple(153f, 33f, 6f), Triple(161f, 50f, 4f))) {
                drawPath(Path().apply {
                    moveTo(x-w, y-3); quadraticTo(x-2, y-3, x, y+2)
                    quadraticTo(x+2, y-4, x+w, y-5)
                }, ink, style = Stroke(1.55f, cap = StrokeCap.Round))
            }
            // A folded paper boat on the lake.
            drawPath(Path().apply {
                moveTo(89f, 123f); lineTo(117f, 129f); lineTo(143f, 120f)
                lineTo(131f, 134f); lineTo(101f, 134f); close()
            }, ink)
            drawPath(Path().apply {
                moveTo(101f, 126f); lineTo(117f, 109f); lineTo(128f, 125f)
                lineTo(117f, 129f); close()
            }, Color(0xFFFFFEEC))
            drawPath(Path().apply {
                moveTo(89f, 123f); lineTo(117f, 129f); lineTo(131f, 134f)
                lineTo(101f, 134f); close()
            }, glow)
            ripple(93f, 139f, 48f, ink.copy(alpha = .30f))
            ripple(104f, 144f, 22f, ink.copy(alpha = .16f))
        }
    }
}
