package com.lagradost.cloudstream4.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.compose.ImmutableSearchResponse
import com.lagradost.cloudstream4.compose.SearchResponseItem
import com.lagradost.cloudstream4.compose.SearchResponseOperation
import com.lagradost.cloudstream4.compose.calculateImageSize
import com.lagradost.cloudstream4.compose.posterWidth

/** A titled horizontal row of posters, same look as upstream's home rows. */
@Composable
fun PosterRow(
    title: String,
    items: List<SearchResponse>,
    horizontalImages: Boolean,
    onOpen: (SearchResponse) -> Unit,
    subtitle: String? = null,
) {
    val immutable = remember(items) { items.map { it to ImmutableSearchResponse.from(it) } }
    val byUuid = remember(immutable) { immutable.associate { (raw, im) -> im.uuid to raw } }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            title,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.titleMedium,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                modifier = Modifier.padding(horizontal = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val imageSize = calculateImageSize(horizontalImages)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) {
            items(items = immutable, key = { it.second.uuid }) { (_, response) ->
                SearchResponseItem(
                    imageSize = imageSize,
                    response = response,
                    onAction = { action ->
                        if (action.operation == SearchResponseOperation.Open || action.operation == SearchResponseOperation.Play) {
                            byUuid[action.response.uuid]?.let(onOpen)
                        }
                    },
                    modifier = Modifier.width(posterWidth(horizontalImages)),
                    isHorizontal = horizontalImages,
                )
            }
        }
    }
}

@Composable
fun CenteredMessage(text: String, loading: Boolean = false) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (loading) CircularProgressIndicator()
            Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

fun Throwable.short(): String = (message ?: this::class.simpleName ?: "Error").lineSequence().first().take(200)
