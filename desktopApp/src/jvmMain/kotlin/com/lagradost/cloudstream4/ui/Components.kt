package com.lagradost.cloudstream4.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.compose.HORIZONTAL_ASPECT_RATIO
import com.lagradost.cloudstream4.compose.ImmutableSearchResponse
import com.lagradost.cloudstream4.compose.SearchResponseItem
import com.lagradost.cloudstream4.compose.SearchResponseOperation
import com.lagradost.cloudstream4.compose.VERTICAL_ASPECT_RATIO
import com.lagradost.cloudstream4.compose.calculateImageSize
import kotlinx.coroutines.launch

/** Hand pointer cursor for clickable desktop controls and cards. */
fun Modifier.handCursor(): Modifier = pointerHoverIcon(PointerIcon.Hand)

/** Poster width used inside horizontal carousels and adaptive grid cell minimums. */
internal val DESKTOP_VERTICAL_CARD_MIN: Dp = 152.dp
internal val DESKTOP_HORIZONTAL_CARD_MIN: Dp = 260.dp

/**
 * Wraps upstream's [SearchResponseItem] with desktop hover feedback (subtle primary border
 * highlight + hand cursor) so posters feel responsive in both grids and horizontal carousels.
 */
@Composable
fun DesktopPosterCard(
    item: SearchResponse,
    horizontalImages: Boolean,
    onOpen: (SearchResponse) -> Unit,
    modifier: Modifier = Modifier,
) {
    val immutable = remember(item) { ImmutableSearchResponse.from(item) }
    val imageSize = calculateImageSize(horizontalImages)
    val hoverSource = remember { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    val borderColor by animateColorAsState(
        if (hovered) MaterialTheme.colorScheme.primary else Color.Transparent,
        label = "posterHoverBorder",
    )

    Box(
        modifier = modifier
            .hoverable(hoverSource)
            .handCursor()
            .clip(RoundedCornerShape(12.dp))
            .border(2.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(2.dp),
    ) {
        SearchResponseItem(
            imageSize = imageSize,
            response = immutable,
            onAction = { action ->
                if (action.operation == SearchResponseOperation.Open || action.operation == SearchResponseOperation.Play) {
                    onOpen(item)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            isHorizontal = horizontalImages,
        )
    }
}

/** Compact pill badge for item counts, statuses, and metadata tags. */
@Composable
fun StatusPill(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** Section header shared by Home, Search, and Details sections. */
@Composable
fun SectionHeader(
    title: String,
    count: Int? = null,
    subtitle: String? = null,
    onSeeAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (count != null) StatusPill("$count")
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
        if (onSeeAll != null) {
            TextButton(onClick = onSeeAll, modifier = Modifier.handCursor()) {
                Text("See all ›")
            }
        }
    }
}

/** Toggle between full-window responsive Grid and horizontal Rows. */
@Composable
fun LayoutModeToggle(
    layout: BrowseLayout,
    onSelect: (BrowseLayout) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(
            selected = layout == BrowseLayout.Grid,
            onClick = { onSelect(BrowseLayout.Grid) },
            label = { Text("⊞ Grid") },
            modifier = Modifier.handCursor(),
        )
        FilterChip(
            selected = layout == BrowseLayout.Rows,
            onClick = { onSelect(BrowseLayout.Rows) },
            label = { Text("☰ Rows") },
            modifier = Modifier.handCursor(),
        )
    }
}

/**
 * A titled horizontal row of posters with desktop ◀ / ▶ scroll buttons and an optional
 * "See all" button to expand the section into a full-window grid.
 */
@Composable
fun PosterRow(
    title: String,
    items: List<SearchResponse>,
    horizontalImages: Boolean,
    onOpen: (SearchResponse) -> Unit,
    subtitle: String? = null,
    onSeeAll: (() -> Unit)? = null,
    horizontalPadding: Dp = 16.dp,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val cardWidth = if (horizontalImages) DESKTOP_HORIZONTAL_CARD_MIN else DESKTOP_VERTICAL_CARD_MIN
    val stepPx = if (horizontalImages) 640f else 560f

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        SectionHeader(
            title = title,
            count = items.size,
            subtitle = subtitle,
            onSeeAll = onSeeAll,
            modifier = Modifier.padding(horizontal = horizontalPadding),
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledTonalIconButton(
                        onClick = { scope.launch { listState.animateScrollBy(-stepPx) } },
                        enabled = listState.canScrollBackward,
                        modifier = Modifier.size(30.dp).handCursor(),
                        shape = CircleShape,
                    ) { Text("‹", style = MaterialTheme.typography.titleMedium) }
                    FilledTonalIconButton(
                        onClick = { scope.launch { listState.animateScrollBy(stepPx) } },
                        enabled = listState.canScrollForward,
                        modifier = Modifier.size(30.dp).handCursor(),
                        shape = CircleShape,
                    ) { Text("›", style = MaterialTheme.typography.titleMedium) }
                }
            },
        )
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = horizontalPadding),
        ) {
            itemsIndexed(items = items, key = { idx, item -> "$idx|${item.apiName}|${item.url}" }) { _, item ->
                DesktopPosterCard(
                    item = item,
                    horizontalImages = horizontalImages,
                    onOpen = onOpen,
                    modifier = Modifier.width(cardWidth),
                )
            }
        }
    }
}

/** Pulsing skeleton card used in grids while extensions or home feeds are loading. */
@Composable
fun SkeletonPosterTile(
    horizontalImages: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "skeletonAlpha",
    )
    val tint = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(if (horizontalImages) HORIZONTAL_ASPECT_RATIO else VERTICAL_ASPECT_RATIO)
                .clip(RoundedCornerShape(10.dp))
                .background(tint),
        )
        Box(
            Modifier
                .fillMaxWidth(0.82f)
                .height(12.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(tint),
        )
        Box(
            Modifier
                .fillMaxWidth(0.48f)
                .height(10.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(tint.copy(alpha = alpha * 0.7f)),
        )
    }
}

@Composable
fun CenteredMessage(
    text: String,
    loading: Boolean = false,
    title: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (loading) CircularProgressIndicator()
            if (!title.isNullOrBlank()) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
            Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                Button(onClick = onAction, modifier = Modifier.handCursor()) { Text(actionLabel) }
            }
        }
    }
}

fun Throwable.short(): String = (message ?: this::class.simpleName ?: "Error").lineSequence().first().take(200)
