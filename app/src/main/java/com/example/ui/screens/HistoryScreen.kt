package com.example.ui.screens

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ConversationSummary
import com.example.ui.components.NoticeCard
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBorderStrong
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobError
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobNavIndicator
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.viewmodel.GroupedHistorySection

@Composable
fun HistoryScreen(
    groupedSections: List<GroupedHistorySection>,
    searchQuery: String,
    activeConversationId: String?,
    saveHistoryLocally: Boolean,
    highContrastBorders: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onSelectConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onNewConversation: () -> Unit,
    onBackToHome: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBackToHome)

    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    var pendingDelete by remember { mutableStateOf<ConversationSummary?>(null) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MobBackgroundBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .padding(horizontal = 18.dp)
        ) {
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onBackToHome,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(48.dp)
                            .testTag("history_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back),
                            tint = MobTextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.history_screen_title),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MobTextPrimary,
                        modifier = Modifier
                            .semantics { heading() }
                            .testTag("history_header_title")
                    )
                }

                Button(
                    onClick = onNewConversation,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobAccentLavender,
                        contentColor = MobInkOnAccent
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("history_new_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AddComment,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.new_chat_short),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (!saveHistoryLocally) {
                NoticeCard(
                    text = stringResource(R.string.history_saving_disabled_note),
                    isError = false,
                    isWarning = true,
                    actionLabel = null,
                    onAction = null,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }

            // Search bar (#1C1C1E charcoal, 24dp rounded)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MobSurface)
                    .border(borderWidth, MobDivider, RoundedCornerShape(24.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = MobTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Box(modifier = Modifier.weight(1f)) {
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MobTextPrimary),
                        cursorBrush = SolidColor(MobAccentLavender),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("history_search_input"),
                        decorationBox = { innerTextField ->
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.history_search_placeholder),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MobTextSecondary
                                )
                            }
                            innerTextField()
                        }
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { onSearchQueryChange("") },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("history_clear_search_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.clear_search_cd),
                            tint = MobTextSecondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (groupedSections.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 460.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(MobSurface)
                            .border(borderWidth, MobDivider, RoundedCornerShape(24.dp))
                            .padding(24.dp)
                            .testTag("history_empty_state"),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = MobTextPrimary,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = if (searchQuery.isBlank()) {
                                stringResource(R.string.history_empty)
                            } else {
                                stringResource(R.string.history_search_empty, searchQuery.trim())
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MobTextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("history_list"),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    groupedSections.forEach { section ->
                        item(key = "section_${section.group.name}") {
                            Text(
                                text = stringResource(section.group.labelRes),
                                style = MaterialTheme.typography.titleMedium,
                                color = MobTextSecondary,
                                modifier = Modifier
                                    .padding(top = 8.dp, bottom = 4.dp, start = 4.dp)
                                    .semantics { heading() }
                            )
                        }

                        items(
                            items = section.items,
                            key = { it.id }
                        ) { summary ->
                            val isActive = summary.id == activeConversationId
                            HistoryConversationCard(
                                summary = summary,
                                isActive = isActive,
                                highContrastBorders = highContrastBorders,
                                onClick = { onSelectConversation(summary.id) },
                                onDeleteClick = { pendingDelete = summary }
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = MobSurface,
            titleContentColor = MobTextPrimary,
            textContentColor = MobTextSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = stringResource(R.string.delete_conversation_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.delete_conversation_body, target.title),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MobTextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        onDeleteConversation(target.id)
                    },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobError,
                        contentColor = MobInkOnAccent
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_delete_conversation_button")
                ) {
                    Text(
                        text = stringResource(R.string.delete_action),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(R.string.cancel_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MobTextSecondary
                    )
                }
            },
            modifier = Modifier.testTag("confirm_delete_conversation_dialog")
        )
    }
}

@Composable
private fun HistoryConversationCard(
    summary: ConversationSummary,
    isActive: Boolean,
    highContrastBorders: Boolean,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    val shape = RoundedCornerShape(20.dp)
    val relativeTime = remember(summary.updatedAt) {
        DateUtils.getRelativeTimeSpanString(
            summary.updatedAt,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS
        ).toString()
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(if (isActive) MobNavIndicator else MobSurface)
            .border(
                width = borderWidth,
                color = when {
                    isActive -> MobAccentLavender
                    highContrastBorders -> MobBorderStrong
                    else -> MobDivider
                },
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(start = 18.dp, top = 14.dp, bottom = 14.dp, end = 8.dp)
            .testTag("history_card_${summary.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = summary.title,
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (summary.lastMessagePreview.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = summary.lastMessagePreview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MobTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = relativeTime,
                style = MaterialTheme.typography.labelMedium,
                color = MobTextSecondary
            )
        }

        IconButton(
            onClick = onDeleteClick,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("delete_conversation_${summary.id}")
        ) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = stringResource(R.string.delete_conversation_cd),
                tint = MobTextSecondary
            )
        }
    }
}
