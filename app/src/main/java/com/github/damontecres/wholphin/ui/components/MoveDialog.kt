package com.github.damontecres.wholphin.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.MoveDestination
import com.github.damontecres.wholphin.data.model.formatLibrarySize
import com.github.damontecres.wholphin.ui.tryRequestFocus

/**
 * Choose where to move a movie or show: one button for each other location, with its free space
 *
 * @param itemTitle the title, with its size if known
 * @param from where it is now
 */
@Composable
fun MoveDialog(
    itemTitle: String,
    from: String?,
    destinations: List<MoveDestination>,
    onCancel: () -> Unit,
    onMove: (String) -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    BasicDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        elevation = 3.dp,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .widthIn(max = 560.dp)
                    .padding(24.dp),
        ) {
            Text(
                text = stringResource(R.string.move_title, itemTitle),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            from?.let {
                Text(
                    text = stringResource(R.string.move_from, it),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                // Requested here, once the dialog's window has the buttons
                LaunchedEffect(Unit) { firstFocus.tryRequestFocus() }
                destinations.forEachIndexed { index, destination ->
                    val free = formatLibrarySize(destination.freeBytes)
                    Button(
                        onClick = { onMove.invoke(destination.name) },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .then(if (index == 0) Modifier.focusRequester(firstFocus) else Modifier),
                    ) {
                        Text(
                            text =
                                if (free != null) {
                                    stringResource(R.string.move_to, destination.name, free)
                                } else {
                                    stringResource(R.string.move_to_unknown, destination.name)
                                },
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Button(
                    onClick = onCancel,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .then(if (destinations.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier),
                ) {
                    Text(
                        text = stringResource(R.string.cancel),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
