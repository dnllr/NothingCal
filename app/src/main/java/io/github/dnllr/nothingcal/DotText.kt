package io.github.dnllr.nothingcal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import androidx.core.content.res.ResourcesCompat
import kotlin.math.ceil

object DotText {

    private var cached: Typeface? = null

    private fun font(context: Context): Typeface {
        cached?.let { return it }
        val tf = ResourcesCompat.getFont(context, R.font.ndot77) ?: Typeface.MONOSPACE
        cached = tf
        return tf
    }

    private fun paint(context: Context, sizeSp: Float, color: Int): TextPaint {
        val sizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, sizeSp, context.resources.displayMetrics
        )
        return TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font(context)
            textSize = sizePx
            this.color = color
        }
    }

    // Larghezza in pixel che occupa il testo su una riga
    fun measure(context: Context, text: String, sizeSp: Float): Int {
        val p = paint(context, sizeSp, 0xFFFFFFFF.toInt())
        return ceil(p.measureText(text)).toInt() + 2
    }

    // Larghezza in pixel della sola parte disegnata (senza lo spazio vuoto ai lati del simbolo)
    fun inkWidth(context: Context, text: String, sizeSp: Float): Int {
        val b = Rect()
        paint(context, sizeSp, 0xFFFFFFFF.toInt()).getTextBounds(text, 0, text.length, b)
        return b.width() + 2
    }

    // Disegna il testo allineato a sinistra, su al massimo maxLines righe.
    // Se non ci sta, lo accorcia con i puntini.
    fun render(
        context: Context,
        text: String,
        sizeSp: Float,
        color: Int,
        widthPx: Int,
        maxLines: Int = 1,
        fit: Boolean = false,  // true = se il testo è corto, il bitmap è largo solo quanto il testo
        strike: Boolean = false // true = testo barrato
    ): Bitmap {
        val p = paint(context, sizeSp, color)
        p.isStrikeThruText = strike
        // Bitmap più piccoli = meno memoria (Android ha un limite per tutto il widget)
        val w = if (fit) minOf(widthPx, ceil(p.measureText(text)).toInt() + 2).coerceAtLeast(1)
        else widthPx
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, p, w)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

        val bitmap = Bitmap.createBitmap(
            w, layout.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888
        )
        layout.draw(Canvas(bitmap))
        return bitmap
    }

    // Disegna un simbolo (pallino, triangolino...) centrato in uno spazio largo glyphPx,
    // alto quanto una riga di testo da textSizeSp. Il simbolo può essere più grande del testo
    // (markSizeSp): resta centrato alla stessa altezza che avrebbe alla grandezza del testo.
    // Il bitmap è largo widthPx (lo spazio dopo glyphPx resta vuoto e fa da distanza).
    fun renderMark(
        context: Context,
        mark: String,
        textSizeSp: Float,
        markSizeSp: Float,
        color: Int,
        glyphPx: Int,
        widthPx: Int
    ): Bitmap {
        val textPaint = paint(context, textSizeSp, color)
        val line = StaticLayout.Builder
            .obtain(mark, 0, mark.length, textPaint, Int.MAX_VALUE / 2)
            .build()
        val baseline = line.getLineBaseline(0).toFloat()

        // Centro verticale del simbolo alla grandezza del testo
        val ref = Rect()
        textPaint.getTextBounds(mark, 0, mark.length, ref)
        val centerY = baseline + (ref.top + ref.bottom) / 2f

        val markPaint = paint(context, markSizeSp, color)
        val b = Rect()
        markPaint.getTextBounds(mark, 0, mark.length, b)
        val x = (glyphPx - b.width()) / 2f - b.left
        val y = centerY - (b.top + b.bottom) / 2f

        val bitmap = Bitmap.createBitmap(
            widthPx, line.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888
        )
        Canvas(bitmap).drawText(mark, x, y, markPaint)
        return bitmap
    }

    // Disegna un'icona a punti da una griglia: ogni "X" è un punto, ogni "." è vuoto.
    // sizeDp = lato dell'icona; i punti occupano circa l'80% della loro cella.
    fun renderGrid(context: Context, rows: List<String>, sizeDp: Float, color: Int): Bitmap {
        val density = context.resources.displayMetrics.density
        val cols = rows.maxOf { it.length }
        val side = (sizeDp * density).toInt().coerceAtLeast(cols)
        val cell = side.toFloat() / maxOf(cols, rows.size)
        val radius = cell * 0.4f
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        rows.forEachIndexed { j, row ->
            row.forEachIndexed { i, ch ->
                if (ch == 'X') canvas.drawCircle(cell * (i + 0.5f), cell * (j + 0.5f), radius, p)
            }
        }
        return bitmap
    }
}