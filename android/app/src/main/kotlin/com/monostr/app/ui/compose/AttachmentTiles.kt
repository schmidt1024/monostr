package com.monostr.app.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.monostr.app.R
import com.monostr.app.ui.common.asString
import com.monostr.app.ui.theme.PlainShapes
import com.monostr.app.ui.theme.Spacing

/**
 * Spec 5.2: one tile per attached picture, in the order they will appear in the note - preview,
 * progress while it uploads, a mark when it failed, and a button to take it off. Failures are
 * spelled out below the row, each with "try again". A shared picture waits dimmed with an upload-off mark; one «Upload»
 * under the row sends all that wait.
 */
@Composable
fun AttachmentTiles(attachments: List<Attachment>, enabled: Boolean, onRemove: (Long) -> Unit, onRetry: (Long) -> Unit, onUpload: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            attachments.forEachIndexed { i, a ->
                Box(
                    Modifier.size(84.dp).clip(PlainShapes.medium).background(MaterialTheme.colorScheme.surfaceVariant).testTag("compose-attachment-$i"),
                ) {
                    // a video shows its poster once it is up; before that the tile stays plain (no frame is decoded here)
                    val model = a.uploaded?.posterUrl ?: a.source.takeUnless { a.video }
                    if (model != null) AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (a.uploading) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                progress = { a.progress },
                                color = Color.White,
                                modifier = Modifier.size(32.dp).testTag("compose-attachment-progress-$i"),
                            )
                            if (a.preparing != null) {
                                Text(
                                    stringResource(R.string.compose_video_preparing), style = MaterialTheme.typography.labelSmall, color = Color.White,
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = Spacing.xs).testTag("compose-attachment-preparing-$i"),
                                )
                            } else if (a.checking) {
                                // sent: the server scores and stores it, which takes a while for a long video
                                Text(
                                    stringResource(R.string.compose_media_checking), style = MaterialTheme.typography.labelSmall, color = Color.White,
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = Spacing.xs).testTag("compose-attachment-checking-$i"),
                                )
                            }
                        }
                    }
                    if (a.waiting) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).testTag("compose-attachment-waiting-$i"), contentAlignment = Alignment.Center) {
                            // a waiting video keeps the middle for its play mark: the «not uploaded» mark goes small into a corner
                            val mark = if (a.video) Modifier.align(Alignment.BottomStart).padding(Spacing.xs).size(20.dp) else Modifier.size(28.dp)
                            Icon(Icons.Filled.CloudOff, contentDescription = stringResource(R.string.compose_share_waiting_mark), tint = Color.White, modifier = mark)
                        }
                    }
                    // after the waiting veil, so a waiting video's play mark stays as clear as an uploaded one's
                    if (a.video && !a.uploading) {
                        Icon(
                            Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.compose_video_tile), tint = Color.White,
                            modifier = Modifier.align(Alignment.Center).size(36.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape).testTag("compose-attachment-video-$i"),
                        )
                    }
                    if (a.error != null) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    // the button keeps its full 48 dp touch target; only the dark disc inside is small
                    IconButton(
                        onClick = { onRemove(a.id) },
                        enabled = enabled,
                        modifier = Modifier.align(Alignment.TopEnd).testTag("compose-attachment-remove-$i"),
                    ) {
                        Box(Modifier.size(24.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.compose_attachment_remove), tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        if (attachments.any { it.waiting }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.compose_share_waiting), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onUpload, enabled = enabled, modifier = Modifier.testTag("compose-upload-waiting")) {
                    Text(stringResource(R.string.compose_share_upload))
                }
            }
        }
        attachments.forEachIndexed { i, a ->
            a.error?.let { error ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        error.asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f).testTag("compose-attachment-error-$i"),
                    )
                    TextButton(onClick = { onRetry(a.id) }, enabled = enabled, modifier = Modifier.testTag("compose-attachment-retry-$i")) {
                        Text(stringResource(R.string.upload_retry))
                    }
                }
            }
        }
    }
}
