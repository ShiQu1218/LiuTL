package tw.luitl.noveltranslator

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.luitl.noveltranslator.web.WebContextMenuTarget

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebContentContextMenu(
    target: WebContextMenuTarget,
    onDismiss: () -> Unit,
    onOpenLink: (String) -> Unit,
    onOpenLinkInNewTab: (String) -> Unit,
    onCopyLink: (String) -> Unit,
    onCopyLinkText: (String) -> Unit,
    onCopyImageUrl: (String) -> Unit,
    onCopyImage: () -> Unit,
    onDownloadImage: (String) -> Unit,
    onDownloadLink: (String) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = target.linkText
                    ?.takeIf(String::isNotBlank)
                    ?: target.linkUrl
                    ?: target.imageUrl
                    ?: stringResource(R.string.context_menu_title),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            target.imageUrl?.let { imageUrl ->
                ContextMenuAction(stringResource(R.string.context_copy_image)) { onCopyImage() }
                ContextMenuAction(stringResource(R.string.context_download_image)) { onDownloadImage(imageUrl) }
                ContextMenuAction(stringResource(R.string.context_copy_image_url)) {
                    onCopyImageUrl(imageUrl)
                    onDismiss()
                }
            }
            target.linkUrl?.let { linkUrl ->
                ContextMenuAction(stringResource(R.string.context_open_link)) { onOpenLink(linkUrl) }
                ContextMenuAction(stringResource(R.string.context_open_in_new_tab)) { onOpenLinkInNewTab(linkUrl) }
                ContextMenuAction(stringResource(R.string.context_copy_link)) {
                    onCopyLink(linkUrl)
                    onDismiss()
                }
                val linkText = target.linkText?.takeIf(String::isNotBlank) ?: linkUrl
                ContextMenuAction(stringResource(R.string.context_copy_link_text)) {
                    onCopyLinkText(linkText)
                    onDismiss()
                }
                ContextMenuAction(stringResource(R.string.context_download_link)) { onDownloadLink(linkUrl) }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun ContextMenuAction(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Start,
        )
    }
}
