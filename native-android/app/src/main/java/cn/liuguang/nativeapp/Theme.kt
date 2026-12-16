package cn.liuguang.nativeapp

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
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

@Composable
internal fun LumoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Night else Day, content = content)
}

@Composable
internal fun Lake(modifier: Modifier) {
    val night = isSystemInDarkTheme()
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
