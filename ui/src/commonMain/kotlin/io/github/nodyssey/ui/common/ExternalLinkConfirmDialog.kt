package io.github.nodyssey.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.action_cancel
import io.github.nodyssey.ui.resources.action_copy_link
import io.github.nodyssey.ui.resources.external_link_confirm_open
import io.github.nodyssey.ui.resources.external_link_confirm_title
import io.github.nodyssey.ui.resources.post_link_copied
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.component.rememberClipboardCopy
import io.github.plaza.designsys.theme.PlazaTheme
import io.github.plaza.designsys.theme.Spacing
import org.jetbrains.compose.resources.stringResource

/**
 * Confirmation shown before handing an external link from user content to the browser.
 *
 * Shows the extracted host and the full unwrapped URL (including query parameters such as `?aff=`)
 * so disguised referral or redirect links are never opened blindly, with a one-tap copy action.
 */
@Composable
fun ExternalLinkConfirmDialog(
    url: String,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = remember(url) { NodeSeekSite.externalUrlHost(url) }
    val copy = rememberClipboardCopy()
    val copiedMessage = stringResource(Res.string.post_link_copied)

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        icon = {
            Icon(
                PlazaIcons.OpenInNew,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                stringResource(Res.string.external_link_confirm_title),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (host != null) {
                    Text(
                        text = host,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                lineBreak = LineBreak.Simple,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = URL_MAX_HEIGHT)
                                .verticalScroll(rememberScrollState())
                                .padding(Spacing.md),
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        copy("link", url, copiedMessage)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        PlazaIcons.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(Spacing.sm))
                    Text(stringResource(Res.string.action_copy_link))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onOpen) {
                Text(stringResource(Res.string.external_link_confirm_open))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.action_cancel))
            }
        },
        shape = MaterialTheme.shapes.extraLarge,
    )
}

private val URL_MAX_HEIGHT = 180.dp

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "External link confirmation")
@Composable
private fun ExternalLinkConfirmDialogPreview() {
    PlazaTheme {
        ExternalLinkConfirmDialog(
            url = "https://vendor.example.com/cart.php?a=add&pid=12&aff=98765",
            onOpen = {},
            onDismiss = {},
        )
    }
}
