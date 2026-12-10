package com.tranthor.inapp.compose

import android.util.Log
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.tranthor.inapp.InAppItem
import com.tranthor.inapp.TranthorInApp
import com.tranthor.inapp.ui.ContentCardView

/**
 * One content card, drawn and handled as [ContentCardView] does: it reports the card seen, marks it read on a tap,
 * dismisses it on a swipe and handles its buttons.
 */
@Composable
public fun ContentCard(inApp: TranthorInApp, item: InAppItem, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ContentCardView(it) },
        update = { it.bind(inApp, item) },
        modifier = modifier.fillMaxWidth(),
    )
}

/** The customer's open content cards, pinned first then newest. [empty] is shown when there are none. */
@Composable
public fun ContentCardList(
    inApp: TranthorInApp,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    empty: @Composable () -> Unit = {},
) {
    val snapshot by inApp.updates.collectAsState()
    LaunchedEffect(inApp) {
        // A failed read leaves the cards there are; it must not fail the composition.
        try {
            inApp.fetchCards()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TranthorInApp", "Cards not refreshed (${error.javaClass.simpleName})")
        }
    }
    if (snapshot.cards.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { empty() }
    } else {
        LazyColumn(modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(snapshot.cards, key = { it.id }) { ContentCard(inApp, it) }
        }
    }
}
