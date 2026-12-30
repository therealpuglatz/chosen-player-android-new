package com.chosenplayer.tv.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chosenplayer.tv.BuildConfig
import com.chosenplayer.tv.R
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay

@Composable
fun LaunchSplashScreen(onFinished: () -> Unit) {
    var visiblePhase by remember { mutableStateOf(false) }
    var fadeOutPhase by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        visiblePhase = true
        // The channel opens only after this, so it is short
        delay(600)
        fadeOutPhase = true
        delay(200)
        onFinished()
    }

    val entryScale by animateFloatAsState(
        targetValue = if (visiblePhase) 1f else 0.84f,
        animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing),
        label = "splash_scale"
    )
    val contentAlpha by animateFloatAsState(
        targetValue = when {
            fadeOutPhase -> 0f
            visiblePhase -> 1f
            else -> 0f
        },
        animationSpec = tween(durationMillis = 200),
        label = "splash_alpha"
    )

    val infinite = rememberInfiniteTransition(label = "splash_shimmer")
    val shimmerShift by infinite.animateFloat(
        initialValue = -500f,
        targetValue = 1300f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_x"
    )
    val glowPulse by infinite.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_pulse"
    )

    val goldShimmerBrush = Brush.linearGradient(
        colors = listOf(
            RoyalGoldDark,
            RoyalGold,
            Color(0xFFFFF8DC),
            RoyalGoldLight,
            RoyalGoldDark
        ),
        start = Offset(shimmerShift, 0f),
        end = Offset(shimmerShift + 380f, 160f)
    )

    val sheenOverlayBrush = Brush.linearGradient(
        colors = listOf(
            Color.Transparent,
            Color.White.copy(alpha = 0.04f),
            RoyalGoldLight.copy(alpha = 0.32f),
            Color.White.copy(alpha = 0.04f),
            Color.Transparent
        ),
        start = Offset(shimmerShift - 120f, 0f),
        end = Offset(shimmerShift + 220f, 340f)
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        activeThemePreset.palette.splashTop,
                        activeThemePreset.palette.splashMid,
                        activeThemePreset.palette.splashEdge
                    ),
                    radius = 1100f
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        // Subtle sweeping glossy sheen across the full splash canvas
        Box(
            modifier = Modifier
                .fillMaxSize()
                .alpha(contentAlpha * 0.7f)
                .background(sheenOverlayBrush)
        )

        Column(
            modifier = Modifier
                .scale(entryScale)
                .alpha(contentAlpha)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Illuminated Crowned Shield Emblem with pulsing royal gold halo
            Box(
                modifier = Modifier
                    .size(210.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                RoyalGold.copy(alpha = 0.28f * glowPulse),
                                TurqAccent.copy(alpha = 0.14f * glowPulse),
                                Color.Transparent
                            )
                        )
                    )
                    .border(
                        width = 2.dp,
                        brush = goldShimmerBrush,
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.chosen_logo),
                    contentDescription = "Chosen Player",
                    modifier = Modifier.size(164.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "CHOSEN PLAYER",
                color = Color.White,
                fontSize = 42.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 4.sp,
                textAlign = TextAlign.Center
            )

            Text(
                text = "THE CORONATION",
                style = TextStyle(
                    brush = goldShimmerBrush,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 5.sp
                ),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "ANDROID TV  ·  IPTV  ·  EPG  ·  VOD",
                color = TurqBright,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.2.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .background(NavyPanel.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                    .border(1.dp, TurqBright.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 22.dp, vertical = 7.dp)
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Tagline requested directly underneath ANDROID TV · IPTV · EPG · VOD
            Text(
                text = "Crowning Your Television.",
                style = TextStyle(
                    brush = goldShimmerBrush,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    fontStyle = FontStyle.Italic,
                    letterSpacing = 1.sp
                ),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "v${BuildConfig.VERSION_NAME}",
                color = TextMuted.copy(alpha = 0.75f),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.5.sp
            )
        }
    }
}
