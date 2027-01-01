package com.kairo.reader.ui.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kairo.reader.R
import com.kairo.reader.ui.theme.readingColor

@Composable
internal fun ReaderAside(
    asideId: Int,
    previousId: Int?,
    paragraphSpacing: Dp,
    content: @Composable (headerHeight: () -> Float) -> Unit,
) {
    if (asideId == 0) {
        content { 0f }
        return
    }
    val accent = readingColor(MaterialTheme.colorScheme.primary)
    val startsAside = asideId != previousId
    var headerHeight by remember(startsAside) { mutableIntStateOf(0) }
    Column(
        Modifier.fillMaxWidth().drawBehind {
            val width = 3.dp.toPx()
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
            val gap = if (startsAside) 0f else paragraphSpacing.roundToPx().toFloat()
            drawRect(accent, Offset(x, -gap), Size(width, size.height + gap))
        }.padding(start = 16.dp, end = 8.dp),
    ) {
        if (startsAside) {
            Text(
                stringResource(R.string.reader_aside),
                modifier = Modifier.onSizeChanged { headerHeight = it.height }.padding(bottom = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.labelLarge,
                color = accent,
            )
        }
        content { headerHeight.toFloat() }
    }
}
