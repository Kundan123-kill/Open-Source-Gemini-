package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.Conversation
import com.example.model.UiState
import com.example.ui.NexaViewModel
import com.example.ui.components.NexaGeometricLogo

enum class NexaDestination {
    CHAT,
    LIVE,
    ASSISTANTS,
    IMAGE_STUDIO,
    STUDY_MODE,
    SETTINGS,
    INFO
}

@Composable
fun NexaDrawerContent(
    viewModel: NexaViewModel,
    activeConversationId: String?,
    onNewChat: () -> Unit,
    onSelectConversation: (Conversation) -> Unit,
    onNavigate: (NexaDestination) -> Unit,
    onOpenUsageSheet: () -> Unit
) {
    val conversationsState by viewModel.conversationsState.collectAsStateWithLifecycle()
    var searchQuery by remember { mutableStateOf("") }
    var renamingConv by remember { mutableStateOf<Conversation?>(null) }

    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier.width(310.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NexaGeometricLogo(size = 28.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Nexa",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }

            Button(
                onClick = onNewChat,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("drawer_new_chat_button")
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("New chat")
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search chats") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("drawer_search_input")
            )

            // Feature Destinations
            DrawerFeatureRow(Icons.Outlined.SmartToy, "Custom Assistants") { onNavigate(NexaDestination.ASSISTANTS) }
            DrawerFeatureRow(Icons.Outlined.Image, "Image Studio") { onNavigate(NexaDestination.IMAGE_STUDIO) }
            DrawerFeatureRow(Icons.Outlined.School, "Study Mode") { onNavigate(NexaDestination.STUDY_MODE) }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            // Conversations list
            Box(modifier = Modifier.weight(1f)) {
                when (val state = conversationsState) {
                    is UiState.Loading -> {
                        Text(
                            text = "Loading chats...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                    is UiState.Error -> {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                    is UiState.Success -> {
                        val filtered = remember(state.data, searchQuery) {
                            if (searchQuery.isBlank()) state.data
                            else state.data.filter {
                                it.title.contains(searchQuery, ignoreCase = true) ||
                                    it.lastMessagePreview.contains(searchQuery, ignoreCase = true)
                            }
                        }
                        val pinned = filtered.filter { it.pinned }
                        val recent = filtered.filterNot { it.pinned }

                        if (filtered.isEmpty()) {
                            Text(
                                text = if (searchQuery.isBlank()) "No saved chats yet." else "No matching chats.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(8.dp)
                            )
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (pinned.isNotEmpty()) {
                                    item {
                                        Text(
                                            text = "Pinned",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                    items(pinned, key = { "pin_${it.id}" }) { conv ->
                                        ConversationDrawerItem(
                                            conversation = conv,
                                            isSelected = conv.id == activeConversationId,
                                            onClick = { onSelectConversation(conv) },
                                            onRename = { renamingConv = conv },
                                            onTogglePin = { viewModel.togglePinConversation(conv) },
                                            onDelete = { viewModel.deleteConversation(conv.id) }
                                        )
                                    }
                                }
                                if (recent.isNotEmpty()) {
                                    item {
                                        Text(
                                            text = "Recent",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                    items(recent, key = { "rec_${it.id}" }) { conv ->
                                        ConversationDrawerItem(
                                            conversation = conv,
                                            isSelected = conv.id == activeConversationId,
                                            onClick = { onSelectConversation(conv) },
                                            onRename = { renamingConv = conv },
                                            onTogglePin = { viewModel.togglePinConversation(conv) },
                                            onDelete = { viewModel.deleteConversation(conv.id) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is UiState.Idle -> {}
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            DrawerFeatureRow(Icons.Outlined.BarChart, "Usage & Limits", onOpenUsageSheet)
            DrawerFeatureRow(Icons.Outlined.Settings, "Settings") { onNavigate(NexaDestination.SETTINGS) }
        }
    }

    if (renamingConv != null) {
        val conv = renamingConv!!
        var titleDraft by remember(conv) { mutableStateOf(conv.title) }
        AlertDialog(
            onDismissRequest = { renamingConv = null },
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(
                    value = titleDraft,
                    onValueChange = { titleDraft = it.take(120) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.renameConversation(conv.id, titleDraft)
                        renamingConv = null
                    },
                    enabled = titleDraft.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renamingConv = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun DrawerFeatureRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ConversationDrawerItem(
    conversation: Conversation,
    isSelected: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.background,
        border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)) else null,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (conversation.pinned) {
                Icon(
                    imageVector = Icons.Outlined.PushPin,
                    contentDescription = "Pinned",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = conversation.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = "Chat actions",
                        modifier = Modifier.size(16.dp)
                    )
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(if (conversation.pinned) "Unpin" else "Pin") },
                        onClick = {
                            onTogglePin()
                            menuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        onClick = {
                            onRename()
                            menuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            onDelete()
                            menuExpanded = false
                        }
                    )
                }
            }
        }
    }
}
