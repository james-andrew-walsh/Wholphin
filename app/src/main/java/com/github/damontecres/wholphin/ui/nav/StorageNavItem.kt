package com.github.damontecres.wholphin.ui.nav

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.NavigationDrawerScope
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.LibraryStats
import com.github.damontecres.wholphin.data.model.diskShares
import com.github.damontecres.wholphin.data.model.formatLibrarySize
import com.github.damontecres.wholphin.ui.FontAwesome
import com.github.damontecres.wholphin.ui.discover.DiskShareBar
import com.github.damontecres.wholphin.ui.discover.statsColors

/**
 * How full the server's disk is, under the user in the nav drawer. Opens the Stats page.
 *
 * In the collapsed drawer there is only room for an icon, so it has a small bar under it.
 */
@Composable
fun NavigationDrawerScope.StorageNavItem(
    stats: LibraryStats,
    onClick: () -> Unit,
    selected: Boolean,
    drawerOpen: Boolean,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val focused by interactionSource.collectIsFocusedAsState()
    val shares = remember(stats) { stats.diskShares() }
    val free = formatLibrarySize(stats.disk?.freeBytes)
    val total = formatLibrarySize(stats.disk?.totalBytes)
    NavigationDrawerItem(
        modifier = modifier,
        selected = false,
        onClick = onClick,
        leadingContent = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                modifier = Modifier.fillMaxSize(),
            ) {
                Text(
                    text = stringResource(R.string.fa_hard_drive),
                    fontSize = 14.sp,
                    lineHeight = 16.sp,
                    fontFamily = FontAwesome,
                    color = navItemColor(selected, focused, drawerOpen),
                )
                if (!drawerOpen && shares != null) {
                    DiskShareBar(
                        shares = shares,
                        colors = statsColors(LocalContentColor.current),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(4.dp),
                    )
                }
            }
        },
        // Always there, so that the item is as tall with the drawer open as with it closed
        supportingContent = {
            if (drawerOpen && shares != null) {
                DiskShareBar(
                    shares = shares,
                    // The focused item is light, so the neutral parts follow the text's color
                    colors = statsColors(LocalContentColor.current),
                    modifier =
                        Modifier
                            .padding(top = 4.dp)
                            .fillMaxWidth()
                            .height(8.dp),
                )
            }
        },
        interactionSource = interactionSource,
    ) {
        Text(
            text =
                if (free != null && total != null) {
                    stringResource(R.string.stats_storage, free, total)
                } else {
                    stringResource(R.string.stats_storage_unknown)
                },
            // Small enough for both sizes on the drawer's one line
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
