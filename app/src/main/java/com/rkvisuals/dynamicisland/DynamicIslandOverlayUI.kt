package com.rkvisuals.dynamicisland

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private enum class IslandMode { Hidden, Idle, Notification, Charging, Media }

/** Remembers the last non-null value so content can fade out instead of vanishing. */
private class LastValue<T>(var value: T? = null)

private val IslandGreen = Color(0xFF30D158)
private val IslandGray = Color(0xFF8E8E93)
private val IslandWave = Color(0xFF64D2FF)
private val IslandChip = Color(0xFF2C2C2E)

@Composable
fun DynamicIslandOverlay() {
    val settings by IslandPreferences.settings.collectAsState()
    val notif by IslandState.notification.collectAsState()
    val media by IslandState.media.collectAsState()
    val charging by ChargingState.info.collectAsState()
    val calibrating by OverlayControl.calibrating.collectAsState()

    val context = LocalContext.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp

    val n = notif
    val m = media

    val initialChargeSeq = remember { ChargingState.info.value.seq }
    var chargingVisible by remember { mutableStateOf(false) }
    var mediaExpanded by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableStateOf(0) }
    var pausedTimedOut by remember { mutableStateOf(false) }
    var notifFull by remember(n?.seq) { mutableStateOf(false) }

    // ---- Timers -------------------------------------------------------------------------

    LaunchedEffect(charging.seq) {
        if (charging.seq != initialChargeSeq &&
            IslandPreferences.settings.value.chargingEnabled &&
            IslandPreferences.settings.value.masterEnabled
        ) {
            chargingVisible = true
            delay(4_000)
            chargingVisible = false
        }
    }

    LaunchedEffect(charging.plugged) {
        if (!charging.plugged) chargingVisible = false
    }

    LaunchedEffect(n?.seq, notifFull) {
        if (n != null && !notifFull) {
            delay(5_000)
            IslandState.clearNotification()
        }
    }

    LaunchedEffect(m?.isPlaying, m?.title) {
        pausedTimedOut = false
        if (m != null && !m.isPlaying) {
            delay(10_000)
            pausedTimedOut = true
        }
    }

    LaunchedEffect(mediaExpanded, interactionTick) {
        if (mediaExpanded) {
            delay(8_000)
            mediaExpanded = false
        }
    }

    // ---- Mode (priority: notification > charging > media > idle) --------------------------

    val mediaAvailable = settings.mediaEnabled &&
        m != null &&
        (m.isPlaying || !pausedTimedOut || mediaExpanded)

    val mode = when {
        !settings.masterEnabled -> IslandMode.Hidden
        n != null && settings.notificationsEnabled -> IslandMode.Notification
        chargingVisible && settings.chargingEnabled -> IslandMode.Charging
        mediaAvailable -> IslandMode.Media
        calibrating || !settings.autoHideWhenIdle -> IslandMode.Idle
        else -> IslandMode.Hidden
    }

    LaunchedEffect(mode) {
        if (mode != IslandMode.Media) mediaExpanded = false
    }

    val lastMode = remember { LastValue(IslandMode.Idle) }
    val lastNotif = remember { LastValue<IslandNotification>() }
    val lastMedia = remember { LastValue<IslandMedia>() }
    if (mode != IslandMode.Hidden) lastMode.value = mode
    if (n != null) lastNotif.value = n
    if (m != null) lastMedia.value = m
    val contentMode = lastMode.value ?: IslandMode.Idle

    // ---- Target size (all values in dp) --------------------------------------------------

    val h = settings.pillHeightDp
    val w = settings.pillWidthDp
    val wide = minOf(screenWidthDp - 16, 360)

    val targetW: Int
    val targetH: Int
    when (mode) {
        IslandMode.Hidden -> {
            targetW = 0
            targetH = 0
        }
        IslandMode.Idle -> {
            targetW = w
            targetH = h
        }
        IslandMode.Charging -> {
            targetW = w + 110
            targetH = h
        }
        IslandMode.Media -> {
            if (mediaExpanded) {
                targetW = wide
                targetH = h + 130
            } else {
                targetW = w + 90
                targetH = h
            }
        }
        IslandMode.Notification -> {
            targetW = wide
            targetH = if (notifFull) h + 130 else h + 50
        }
    }

    val sizeSpec = spring<Dp>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMedium
    )
    val animW by animateDpAsState(targetValue = targetW.dp, animationSpec = sizeSpec, label = "width")
    val animH by animateDpAsState(targetValue = targetH.dp, animationSpec = sizeSpec, label = "height")
    val fade by animateFloatAsState(
        targetValue = if (mode == IslandMode.Hidden) 0f else 1f,
        animationSpec = tween(180),
        label = "fade"
    )

    val widthDp = animW.value.coerceAtLeast(0f).dp
    val heightDp = animH.value.coerceAtLeast(0f).dp
    val radiusDp = (heightDp.value / 2f).coerceIn(0f, 32f).dp

    Box(
        modifier = Modifier
            .size(widthDp, heightDp)
            .alpha(fade)
            .clip(RoundedCornerShape(radiusDp))
            .background(Color.Black)
    ) {
        Crossfade(targetState = contentMode, animationSpec = tween(140), label = "content") { shown ->
            when (shown) {
                IslandMode.Hidden -> Unit

                IslandMode.Idle -> Box(Modifier.fillMaxSize())

                IslandMode.Charging -> ChargingContent(percent = charging.percent)

                IslandMode.Notification -> {
                    val item = lastNotif.value
                    if (item != null) {
                        NotificationContent(
                            n = item,
                            full = notifFull,
                            topInset = h,
                            onTap = {
                                launchNotification(context, item)
                                IslandState.clearNotification()
                            },
                            onLongPress = {
                                if (!notifFull) {
                                    notifFull = true
                                } else {
                                    IslandState.dismissNotification(item.key)
                                }
                            },
                            onDismiss = { IslandState.dismissNotification(item.key) }
                        )
                    }
                }

                IslandMode.Media -> {
                    val item = lastMedia.value
                    if (item != null) {
                        MediaContent(
                            m = item,
                            expanded = mediaExpanded,
                            h = h,
                            onExpand = {
                                mediaExpanded = true
                                interactionTick++
                            },
                            onCollapse = { mediaExpanded = false },
                            onOpenApp = {
                                openPackage(context, item.packageName)
                                mediaExpanded = false
                            },
                            onInteract = { interactionTick++ }
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// Notification content
// ---------------------------------------------------------------------------------------

@Composable
private fun NotificationContent(
    n: IslandNotification,
    full: Boolean,
    topInset: Int,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDismiss: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .gestures(onTap = onTap, onLongPress = onLongPress)
            .padding(
                start = 16.dp,
                end = 12.dp,
                top = (topInset + if (full) 6 else 0).dp,
                bottom = 8.dp
            ),
        verticalAlignment = if (full) Alignment.Top else Alignment.CenterVertically
    ) {
        ArtImage(
            bitmap = n.icon,
            sizeDp = 36,
            cornerDp = 9,
            fallbackLetter = n.appName.take(1).uppercase()
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = n.title,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (n.text.isNotEmpty()) {
                Text(
                    text = n.text,
                    color = IslandGray,
                    fontSize = 13.sp,
                    maxLines = if (full) 5 else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (full) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(IslandChip)
                    .gestures(onTap = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// Media content
// ---------------------------------------------------------------------------------------

@Composable
private fun MediaContent(
    m: IslandMedia,
    expanded: Boolean,
    h: Int,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onOpenApp: () -> Unit,
    onInteract: () -> Unit
) {
    if (!expanded) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .gestures(onTap = onExpand)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ArtImage(
                bitmap = m.albumArt,
                sizeDp = (h - 10).coerceAtLeast(12),
                cornerDp = 6
            )
            Spacer(Modifier.weight(1f))
            Waveform(
                active = m.isPlaying,
                color = IslandWave,
                modifier = Modifier.size(width = 22.dp, height = (h - 16).coerceAtLeast(8).dp)
            )
        }
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            // Camera zone: tapping here collapses the card.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(h.dp)
                    .gestures(onTap = onCollapse)
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 18.dp, end = 18.dp, bottom = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ArtImage(
                        bitmap = m.albumArt,
                        sizeDp = 52,
                        cornerDp = 10,
                        modifier = Modifier.gestures(onTap = onOpenApp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = m.title,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (m.artist.isNotEmpty()) {
                            Text(
                                text = m.artist,
                                color = IslandGray,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Waveform(
                        active = m.isPlaying,
                        color = IslandWave,
                        modifier = Modifier.size(width = 24.dp, height = 22.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ControlButton(icon = Icons.Rounded.SkipPrevious, iconSizeDp = 34, label = "Previous") {
                        IslandState.mediaPrevious()
                        onInteract()
                    }
                    ControlButton(
                        icon = if (m.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        iconSizeDp = 42,
                        label = if (m.isPlaying) "Pause" else "Play"
                    ) {
                        IslandState.mediaPlayPause()
                        onInteract()
                    }
                    ControlButton(icon = Icons.Rounded.SkipNext, iconSizeDp = 34, label = "Next") {
                        IslandState.mediaNext()
                        onInteract()
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlButton(
    icon: ImageVector,
    iconSizeDp: Int,
    label: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size((iconSizeDp + 14).dp)
            .clip(CircleShape)
            .gestures(onTap = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White,
            modifier = Modifier.size(iconSizeDp.dp)
        )
    }
}

// ---------------------------------------------------------------------------------------
// Charging content
// ---------------------------------------------------------------------------------------

@Composable
private fun ChargingContent(percent: Int) {
    val transition = rememberInfiniteTransition(label = "charge")
    val pulse by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    Row(
        modifier = Modifier
            .fillMaxSize()
            .border(1.5.dp, IslandGreen.copy(alpha = pulse), RoundedCornerShape(percent = 50))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Bolt,
            contentDescription = "Charging",
            tint = IslandGreen.copy(alpha = pulse),
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = "$percent%",
            color = IslandGreen,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

// ---------------------------------------------------------------------------------------
// Small building blocks
// ---------------------------------------------------------------------------------------

@Composable
private fun ArtImage(
    bitmap: Bitmap?,
    sizeDp: Int,
    cornerDp: Int,
    modifier: Modifier = Modifier,
    fallbackLetter: String? = null
) {
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(cornerDp.dp))
            .background(IslandChip),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null && !bitmap.isRecycled) {
            val image = remember(bitmap) { bitmap.asImageBitmap() }
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                m
