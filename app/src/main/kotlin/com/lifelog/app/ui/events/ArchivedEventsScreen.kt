package com.lifelog.app.ui.events

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lifelog.app.ui.components.EmptyStatePlaceholder
import com.lifelog.app.ui.theme.Spacing
import com.lifelog.app.util.toShortDisplayDate

/**
 * Where archived events are found again. A card opens the event's own screen, which is
 * where it is unarchived or deleted; like the Events list, this one has no actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedEventsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToEvent: (Long) -> Unit,
    viewModel: ArchivedEventsViewModel = hiltViewModel()
) {
    val loaded by viewModel.events.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Archived events") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        val events = loaded ?: return@Scaffold
        if (events.isEmpty()) {
            EmptyStatePlaceholder(
                icon = Icons.Rounded.Archive,
                title = "No archived events",
                subtitle = "Archive an event from its menu to hide it without deleting it",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(
                    start = Spacing.screenEdge,
                    end = Spacing.screenEdge,
                    top = Spacing.sm,
                    bottom = Spacing.xl
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.cardGap)
            ) {
                items(events, key = { it.id }) { event ->
                    EventTypeCard(
                        eventType = event,
                        onClick = { onNavigateToEvent(event.id) },
                        trailingChip = event.archivedAt?.let { "Archived ${it.toShortDisplayDate()}" },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}
