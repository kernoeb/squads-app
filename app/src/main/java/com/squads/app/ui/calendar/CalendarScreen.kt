package com.squads.app.ui.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.squads.app.R
import com.squads.app.data.CalendarEvent
import com.squads.app.data.EventResponse
import com.squads.app.data.toTimeString
import com.squads.app.ui.components.EmptyScreen
import com.squads.app.ui.components.GlassHeaderScaffold
import com.squads.app.ui.components.LoadingScreen
import com.squads.app.ui.components.ScreenHeader
import com.squads.app.ui.components.ScrollToTopOnTabReselect
import com.squads.app.ui.theme.BottomNavHeight
import com.squads.app.viewmodel.CalendarViewModel
import java.time.format.DateTimeFormatter
import com.squads.app.ui.navigation.Calendar as CalendarRoute

private val DAY_HEADER_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, MMM d")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(viewModel: CalendarViewModel = hiltViewModel()) {
    val events by viewModel.events.collectAsState()
    val showWeek by viewModel.showWeek.collectAsState()
    val weekOffset by viewModel.weekOffset.collectAsState()
    val selectedEvent by viewModel.selectedEvent.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isResponding by viewModel.isResponding.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.statusMessage.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onAppResumed()
    }

    // Each day or week opens at the top, not where the previous one was scrolled to.
    val listState = key(showWeek, weekOffset) { rememberLazyListState() }
    ScrollToTopOnTabReselect(CalendarRoute, listState)
    val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(modifier = Modifier.fillMaxSize()) {
        GlassHeaderScaffold(
            scrolled = listState.canScrollBackward,
            header = {
                ScreenHeader("Calendar") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !showWeek,
                            onClick = { if (showWeek) viewModel.toggleWeekView() },
                            label = { Text("Today") },
                        )
                        FilterChip(
                            selected = showWeek,
                            onClick = { if (!showWeek) viewModel.toggleWeekView() },
                            label = { Text("Week") },
                        )
                    }
                }

                if (showWeek) {
                    val weekStart by viewModel.weekStartDate.collectAsState()
                    val weekLabel =
                        remember(weekStart) {
                            val formatter = DateTimeFormatter.ofPattern("MMM d")
                            "${weekStart.format(formatter)} - ${weekStart.plusDays(6).format(formatter)}"
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { viewModel.previousWeek() }) {
                            Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = "Previous week")
                        }
                        Text(
                            weekLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        IconButton(onClick = { viewModel.nextWeek() }) {
                            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = "Next week")
                        }
                    }
                }
            },
        ) { padding ->
            val bottomPadding = BottomNavHeight + systemNavInset
            val topPadding = padding.calculateTopPadding()

            if (isLoading && events.isEmpty()) {
                LoadingScreen(Modifier.padding(top = topPadding, bottom = bottomPadding))
            } else if (events.isEmpty()) {
                EmptyScreen(
                    title = if (showWeek) "No events this week" else "No events today",
                    subtitle = "Your schedule is clear!",
                    icon = painterResource(R.drawable.ic_calendar),
                    modifier = Modifier.padding(top = topPadding, bottom = bottomPadding),
                )
            } else {
                val grouped = remember(events) { events.groupBy { it.startTime.toLocalDate() } }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
                ) {
                    grouped.forEach { (date, dayEvents) ->
                        item(contentType = "dateHeader") {
                            Text(
                                text = date.format(DAY_HEADER_FORMATTER),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                        }
                        items(dayEvents, key = { it.id }, contentType = { "event" }) { event ->
                            EventCard(event = event, onClick = { viewModel.selectEvent(event) })
                        }
                    }
                }
            }
        }

        if (selectedEvent == null) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = BottomNavHeight + systemNavInset + 8.dp),
            )
        }
    }

    // Event detail bottom sheet
    if (selectedEvent != null) {
        val event = selectedEvent!!
        ModalBottomSheet(
            onDismissRequest = { viewModel.dismissEvent() },
            sheetState =
                rememberBottomSheetState(
                    initialValue = SheetValue.Hidden,
                    enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
                ),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                EventDetailSheet(
                    event = event,
                    isResponding = isResponding,
                    onRespond = { response -> viewModel.respondToEvent(event, response) },
                    onJoin = { viewModel.dismissEvent() },
                )
                SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun EventCard(
    event: CalendarEvent,
    onClick: () -> Unit,
) {
    val responseColor =
        when (event.responseStatus) {
            "accepted" -> Color(0xFF107C10)
            EventResponse.TENTATIVE.statusValue -> Color(0xFFFFB900)
            "declined" -> Color(0xFFD13438)
            else -> MaterialTheme.colorScheme.outline
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // Time column
        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier.width(52.dp),
        ) {
            Text(
                event.startTime.toTimeString(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                event.endTime.toTimeString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.width(12.dp))

        // Color indicator
        Box(
            modifier =
                Modifier
                    .width(4.dp)
                    .height(48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(responseColor),
        )

        Spacer(Modifier.width(12.dp))

        // Event details
        Column(modifier = Modifier.weight(1f)) {
            Text(
                event.subject,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (event.isOnlineMeeting) {
                    Icon(
                        painterResource(R.drawable.ic_video),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "Online",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (event.location != null) {
                    if (event.isOnlineMeeting) {
                        Text(" · ", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(
                        painterResource(R.drawable.ic_map_pin),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        event.location,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun EventDetailSheet(
    event: CalendarEvent,
    isResponding: Boolean = false,
    onRespond: (EventResponse) -> Unit = {},
    onJoin: () -> Unit = {},
) {
    Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
        Text(
            event.subject,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        Spacer(Modifier.height(16.dp))

        DetailRow(painterResource(R.drawable.ic_clock), "${event.startTime.toTimeString()} - ${event.endTime.toTimeString()}")
        if (event.location != null) DetailRow(painterResource(R.drawable.ic_map_pin), event.location)
        if (event.isOnlineMeeting &&
            !com.squads.app.JoinMeeting(event.meetingUrl, event.subject, onJoin)
        ) {
            DetailRow(painterResource(R.drawable.ic_video), "Join online meeting")
        }

        // Graph refuses an answer to your own events. One without guests can come back as "none".
        val isOwnEvent = event.responseStatus == "organizer" || (event.responseStatus == "none" && event.attendees.isEmpty())
        if (!isOwnEvent) {
            Spacer(Modifier.height(16.dp))
            Text("RSVP", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = event.responseStatus == "accepted",
                    enabled = !isResponding,
                    onClick = { onRespond(EventResponse.ACCEPT) },
                    leadingIcon = {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text("Accept") },
                )
                FilterChip(
                    selected = event.responseStatus == EventResponse.TENTATIVE.statusValue,
                    enabled = !isResponding,
                    onClick = { onRespond(EventResponse.TENTATIVE) },
                    leadingIcon = {
                        Icon(
                            painterResource(R.drawable.ic_help_circle),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text("Tentative") },
                )
                FilterChip(
                    selected = event.responseStatus == "declined",
                    enabled = !isResponding,
                    onClick = { onRespond(EventResponse.DECLINE) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_x), contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Decline") },
                )
            }
        }

        if (event.attendees.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text("Attendees", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            event.attendees.forEach { attendee ->
                Row(
                    modifier = Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when (attendee.response) {
                                        "accepted" -> Color(0xFF107C10)
                                        EventResponse.TENTATIVE.statusValue -> Color(0xFFFFB900)
                                        "declined" -> Color(0xFFD13438)
                                        else -> Color.Gray
                                    },
                                ),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(attendee.name, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "(${attendee.response})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun DetailRow(
    icon: Painter,
    text: String,
) {
    Row(
        modifier = Modifier.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
