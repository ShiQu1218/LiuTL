package tw.luitl.noveltranslator.ui

import androidx.compose.runtime.State
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The collapsed address pill. Its layout is fixed; [collapse] (0 = expanded, 1 = collapsed) is only
 * read inside the graphicsLayer lambda, so the collapse animation never recomposes or re-lays it out.
 */
@Composable
fun CompactAddressPill(
    label: String,
    collapse: State<Float>,
    color: Color,
    outlineColor: Color,
    contentColor: Color,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = Modifier
            .graphicsLayer {
                val p = collapse.value
                alpha = p
                scaleX = lerpFloat(1.5f, 1f, p)
                scaleY = lerpFloat(1.33f, 1f, p)
                transformOrigin = TransformOrigin(0.5f, 1f)
            }
            .padding(top = 7.dp, bottom = 5.dp)
            .fillMaxWidth(0.44f)
            .height(36.dp)
            .then(modifier)
            .clickable(onClick = onExpand),
        shape = RoundedCornerShape(18.dp),
        color = color,
        border = BorderStroke(0.75.dp, outlineColor),
        shadowElevation = 3.dp,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                modifier = Modifier.fillMaxWidth(),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
