package it.mensa.app.features.today._components

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import it.mensa.app.support.tr
import it.mensa.shared.model.WrapInfo
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** I colori del marchio del wrap: gli stessi della pagina. */
internal object WrapColors {
    val Deep = Color(0xFF184295)
    val Blue = Color(0xFF2949A5)
    val Sky = Color(0xFF70D1F2)
    val Lavender = Color(0xFF93A3D1)
}

/**
 * La scheda del wrap in Home, sotto la tessera: compare solo quando il server
 * dice che ce n'e' uno ([WrapInfo] non nullo).
 *
 * Struttura, forma, tipografia, pulsante e stato premuto sono quelli della
 * `Card` cliccabile e del `Button` Material 3, come [BirthdaysCard]. Di custom
 * c'e' solo cio' che la fa notare: il fondo con i colori del marchio che si
 * muove piano, un riflesso che passa ogni tanto, le barrette delle storie in
 * alto e il timbro accanto al titolo. Con le animazioni spente dal sistema il
 * fondo resta fermo. Il testo e' bianco sul blu del marchio (contrasto oltre
 * 4,5:1), con le macchie di colore lontane dal testo: uguale in tema chiaro e
 * scuro, come la tessera. Mirrors iOS `WrapCard`.
 */
@Composable
fun WrapCard(
    wrap: WrapInfo,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val animate = !rememberReducedMotion()
    val watch = tr("today.wrap.cta", fallback = "Guarda")

    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = WrapColors.Deep,
            contentColor = Color.White,
        ),
    ) {
        Box {
            WrapBackground(animate = animate, modifier = Modifier.matchParentSize())
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
            ) {
                StoryBars(animate = animate)
                Spacer(Modifier.height(14.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    StampBadge()
                    Column(modifier = Modifier.weight(1f)) {
                        if (wrap.year > 0) {
                            Text(
                                text = tr("today.wrap.kicker", fallback = "Il tuo anno · {year}", "year" to wrap.year),
                                style = MaterialTheme.typography.labelMedium,
                                color = WrapColors.Sky,
                            )
                        }
                        Text(
                            text = wrap.title.ifBlank { tr("today.wrap.title", fallback = "Il tuo anno in Mensa") },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = tr("today.wrap.subtitle", fallback = "Timbri, eventi e compagni di viaggio: rivivi il tuo anno."),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.88f),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onOpen,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = WrapColors.Deep,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(watch)
                }
            }
        }
    }
}

/** Le animazioni spente dal sistema (Opzioni sviluppatore o Accessibilita'). */
@Composable
private fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/** Un valore che gira da 0 a 1 in [millis]; fermo a [still] senza animazioni. */
@Composable
private fun rememberPhase(animate: Boolean, millis: Int, still: Float = 0f): State<Float> {
    if (!animate) return remember { mutableFloatStateOf(still) }
    val transition = rememberInfiniteTransition(label = "wrap")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(millis, easing = LinearEasing), RepeatMode.Restart),
        label = "wrapPhase",
    )
}

/**
 * Il fondo: il gradiente del marchio con due macchie (azzurro e lavanda) che
 * girano piano sulla destra, e ogni sette secondi un riflesso in diagonale.
 * Le fasi si leggono solo nel disegno: l'animazione ridisegna, non ricompone.
 */
@Composable
private fun WrapBackground(animate: Boolean, modifier: Modifier = Modifier) {
    val drift = rememberPhase(animate, millis = 16_000, still = 0.15f)
    val sheen = rememberPhase(animate, millis = 7_000, still = -1f)
    Canvas(modifier.clearAndSetSemantics { }) {
        drawRect(Brush.linearGradient(listOf(WrapColors.Deep, WrapColors.Blue), Offset.Zero, Offset(size.width, size.height)))
        val a = drift.value * 2 * PI.toFloat()
        blob(WrapColors.Sky, Offset(size.width * (0.86f + 0.06f * cos(a)), size.height * (0.30f + 0.12f * sin(a))), 0.55f)
        blob(WrapColors.Lavender, Offset(size.width * (0.70f + 0.08f * sin(a)), size.height * (1.0f + 0.10f * cos(a))), 0.60f)
        // Il riflesso passa nel primo quinto del giro, poi la scheda riposa.
        val t = sheen.value
        if (t in 0f..0.2f) {
            val x = (t / 0.2f) * (size.width * 1.6f) - size.width * 0.3f
            val band = size.width * 0.18f
            drawRect(
                Brush.linearGradient(
                    0f to Color.Transparent,
                    0.5f to Color.White.copy(alpha = 0.16f),
                    1f to Color.Transparent,
                    start = Offset(x - band, 0f),
                    end = Offset(x + band, size.height * 0.35f),
                ),
            )
        }
    }
}

private fun DrawScope.blob(color: Color, center: Offset, radiusFraction: Float) {
    val radius = max(size.width, size.height) * radiusFraction
    drawCircle(
        Brush.radialGradient(listOf(color.copy(alpha = 0.26f), Color.Transparent), center, radius),
        radius = radius,
        center = center,
    )
}

/** Le barrette delle storie, come in cima alla pagina: la prima si riempie. */
@Composable
private fun StoryBars(animate: Boolean) {
    val fill = rememberPhase(animate, millis = 5_000, still = 1f)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clearAndSetSemantics { },
    ) {
        val count = 4
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (count - 1)) / count
        val r = CornerRadius(size.height / 2)
        for (i in 0 until count) {
            val x = i * (w + gap)
            drawRoundRect(Color.White.copy(alpha = 0.3f), Offset(x, 0f), Size(w, size.height), r)
        }
        drawRoundRect(Color.White, Offset.Zero, Size(w * fill.value, size.height), r)
    }
}

/** Il timbro: un cerchio perforato, come quello del passaporto Tableport. */
@Composable
private fun StampBadge() {
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = 1.5.dp.toPx()
            drawCircle(Color.White.copy(alpha = 0.14f), radius = size.minDimension / 2 - stroke)
            drawCircle(
                color = Color.White.copy(alpha = 0.75f),
                radius = size.minDimension / 2 - stroke,
                style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.5.dp.toPx()))),
            )
            drawCircle(WrapColors.Sky.copy(alpha = 0.5f), radius = size.minDimension / 2 - 7.dp.toPx(), style = Stroke(width = stroke))
        }
        Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(22.dp),
        )
    }
}
