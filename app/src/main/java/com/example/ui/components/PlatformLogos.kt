package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.R

enum class PlatformBrand {
    KINOPOISK,
    IVI,
    MEGOGO,
    RUTUBE,
    VK_VIDEO,
    VIJU,
    TVIGLE,
    OK_VIDEO
}

private object PlatformBrandPalette {
    val DarkBadgeBorder = Color(0xFF2D2D2D)

    val RutubeBg = Color(0xFF100E1B)
    val RutubeBorder = Color(0xFF292542)
    val RutubeRed = Color(0xFFED143B)

    val OkOrangeTop = Color(0xFFFF8C1A)
    val OkOrangeBottom = Color(0xFFED6B00)
}

@Composable
fun PlatformLogoBadge(
    brand: PlatformBrand,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    val badgeModifier = modifier
        .size(42.dp)
        .clip(shape)

    when (brand) {
        PlatformBrand.KINOPOISK -> Image(
            painter = painterResource(id = R.drawable.ic_logo_kinopoisk),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = badgeModifier.border(0.75.dp, PlatformBrandPalette.DarkBadgeBorder, shape)
        )
        PlatformBrand.IVI -> Image(
            painter = painterResource(id = R.drawable.ic_logo_ivi),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = badgeModifier
        )
        PlatformBrand.MEGOGO -> Image(
            painter = painterResource(id = R.drawable.ic_logo_megogo),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = badgeModifier.border(0.75.dp, PlatformBrandPalette.DarkBadgeBorder, shape)
        )
        PlatformBrand.RUTUBE -> RutubeLogo(badgeModifier.border(0.75.dp, PlatformBrandPalette.RutubeBorder, shape))
        PlatformBrand.VK_VIDEO -> Image(
            painter = painterResource(id = R.drawable.ic_logo_vk_video),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = badgeModifier
        )
        PlatformBrand.VIJU -> Image(
            painter = painterResource(id = R.drawable.ic_logo_viju),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = badgeModifier.border(0.75.dp, PlatformBrandPalette.DarkBadgeBorder, shape)
        )
        PlatformBrand.TVIGLE -> Image(
            painter = painterResource(id = R.drawable.ic_logo_tvigle),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = badgeModifier
        )
        PlatformBrand.OK_VIDEO -> OkVideoLogo(badgeModifier)
    }
}

@Composable
private fun RutubeLogo(modifier: Modifier) {
    Box(
        modifier = modifier.background(PlatformBrandPalette.RutubeBg),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 7.dp)) {
            val w = size.width
            val h = size.height
            val strokeW = h * 0.18f
            val rLeft = w * 0.18f
            val rPath = Path().apply {
                moveTo(rLeft, h * 0.92f)
                lineTo(rLeft, h * 0.20f)
                lineTo(w * 0.54f, h * 0.20f)
                cubicTo(w * 0.78f, h * 0.20f, w * 0.78f, h * 0.56f, w * 0.54f, h * 0.56f)
                lineTo(rLeft, h * 0.56f)
            }
            drawPath(
                path = rPath,
                color = Color.White,
                style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawLine(
                color = Color.White,
                start = Offset(w * 0.44f, h * 0.56f),
                end = Offset(w * 0.72f, h * 0.92f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
            drawCircle(
                color = PlatformBrandPalette.RutubeRed,
                radius = h * 0.13f,
                center = Offset(w * 0.87f, h * 0.15f)
            )
        }
    }
}

@Composable
private fun OkVideoLogo(modifier: Modifier) {
    Box(
        modifier = modifier.background(
            Brush.verticalGradient(
                colors = listOf(PlatformBrandPalette.OkOrangeTop, PlatformBrandPalette.OkOrangeBottom)
            )
        ),
        contentAlignment = Alignment.Center
    ) {
        // Authentic bold white Odnoklassniki emblem (thick head ring + connected smile arc + V legs)
        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 5.dp)) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val strokeW = h * 0.135f

            drawCircle(
                color = Color.White,
                radius = h * 0.165f,
                center = Offset(cx, h * 0.24f),
                style = Stroke(width = strokeW)
            )

            val arcPath = Path().apply {
                moveTo(cx - h * 0.26f, h * 0.54f)
                quadraticTo(cx, h * 0.71f, cx + h * 0.26f, h * 0.54f)
            }
            drawPath(
                path = arcPath,
                color = Color.White,
                style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )

            val legsTopY = h * 0.625f
            val legsPath = Path().apply {
                moveTo(cx - h * 0.21f, h * 0.90f)
                lineTo(cx, legsTopY)
                lineTo(cx + h * 0.21f, h * 0.90f)
            }
            drawPath(
                path = legsPath,
                color = Color.White,
                style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}
