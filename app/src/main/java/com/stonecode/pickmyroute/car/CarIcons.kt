package com.stonecode.pickmyroute.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.core.graphics.drawable.IconCompat

private const val SIZE = 128

/** The phone's icons as pictures, which is what Android Auto takes. It colors them itself. */
internal fun ImageVector.forCar(): CarIcon {
    val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap).apply { scale(SIZE / viewportWidth, SIZE / viewportHeight) }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
    fun draw(group: VectorGroup) {
        for (node in group) when (node) {
            is VectorPath -> canvas.drawPath(node.pathData.toPath().asAndroidPath(), paint)
            is VectorGroup -> draw(node)
        }
    }
    draw(root)
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).setTint(CarColor.DEFAULT).build()
}
