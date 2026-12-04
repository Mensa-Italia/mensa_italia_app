package it.mensa.app.features.documents

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import it.mensa.app.support.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Scale rispetto a "immagine intera nello schermo". */
private const val MIN_IMAGE_SCALE = 0.25f
private const val MAX_IMAGE_SCALE = 10f
private const val DOUBLE_TAP_IMAGE_SCALE = 2.5f

/** Oltre questo lato una foto da 48 MP costerebbe quasi 200 MB di memoria. */
private const val MAX_IMAGE_SIDE = 4096

private sealed interface LoadedImage {
    object Loading : LoadedImage
    object Failed : LoadedImage
    class Ready(val bitmap: ImageBitmap) : LoadedImage
}

/**
 * Un'immagine da leggere: parte intera nello schermo e si puo' ingrandire,
 * ma anche rimpicciolire sotto quella misura.
 *
 * Prima le immagini si aprivano con l'app di sistema, o nell'anteprima iOS,
 * bloccate alla larghezza dello schermo: una scansione piccola finiva
 * ingrandita da bordo a bordo, sgranata, senza modo di tornare indietro.
 * Qui il pizzico va da un quarto a dieci volte, il trascinamento sposta, e il
 * doppio tocco alterna tra intera e ingrandita nel punto toccato.
 */
@Composable
fun ZoomableImage(path: String) {
    val loaded by produceState<LoadedImage>(LoadedImage.Loading, path) {
        value = withContext(Dispatchers.IO) {
            decode(File(path))?.let { LoadedImage.Ready(it.asImageBitmap()) } ?: LoadedImage.Failed
        }
    }
    when (val image = loaded) {
        LoadedImage.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        LoadedImage.Failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                tr("addons.documents.image_error", fallback = "Impossibile aprire l'immagine"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is LoadedImage.Ready -> ZoomableBitmap(image.bitmap, key = path)
    }
}

@Composable
private fun ZoomableBitmap(bitmap: ImageBitmap, key: String) {
    // Salvata: ruotando il telefono per leggere meglio, lo zoom resta.
    var scale by rememberSaveable(key) { mutableFloatStateOf(1f) }
    var offset by remember(key) { mutableStateOf(Offset.Zero) }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val viewW = constraints.maxWidth.toFloat()
        val viewH = constraints.maxHeight.toFloat()
        val fit = min(viewW / bitmap.width, viewH / bitmap.height)

        /** Lo spostamento possibile: zero sul lato in cui l'immagine sta tutta. */
        fun clamp(o: Offset, s: Float): Offset {
            val maxX = max((bitmap.width * fit * s - viewW) / 2, 0f)
            val maxY = max((bitmap.height * fit * s - viewH) / 2, 0f)
            return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
        }

        /** Nuova scala tenendo fermo il punto [focus] (rispetto al centro). */
        fun zoomAround(newScale: Float, focus: Offset) {
            val target = newScale.coerceIn(MIN_IMAGE_SCALE, MAX_IMAGE_SCALE)
            val next = focus - (focus - offset) * (target / scale)
            scale = target
            offset = clamp(next, target)
        }

        val center = Offset(viewW / 2, viewH / 2)
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(viewW, viewH) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        zoomAround(scale * zoom, centroid - center)
                        offset = clamp(offset + pan, scale)
                    }
                }
                .pointerInput(viewW, viewH) {
                    detectTapGestures(
                        onDoubleTap = { tap ->
                            if (abs(scale - 1f) > 0.05f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                // Almeno a tutta larghezza: per una pagina
                                // scansionata e' la misura per leggere una riga.
                                val fillWidth = (viewW / bitmap.width) / fit
                                zoomAround(max(DOUBLE_TAP_IMAGE_SCALE, fillWidth), tap - center)
                            }
                        },
                    )
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )
    }
}

/**
 * Decodifica ridotta a [MAX_IMAGE_SIDE]. Da Android 9 `ImageDecoder` applica
 * da solo la rotazione EXIF delle foto e legge anche HEIC; prima si passa da
 * `BitmapFactory`. Un errore, compreso un `OutOfMemoryError`, da' `null`:
 * meglio il messaggio che un crash.
 */
private fun decode(file: File): Bitmap? = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.setTargetSampleSize(sampleSize(info.size.width, info.size.height))
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) },
        )
    }
} catch (_: Throwable) {
    null
}

private fun sampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (max(width, height) / sample > MAX_IMAGE_SIDE) sample *= 2
    return sample
}
