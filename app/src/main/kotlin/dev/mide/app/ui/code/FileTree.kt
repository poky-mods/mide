package dev.mide.app.ui.code

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mide.app.data.fs.FileEntry

@Composable
fun FileTree(
    currentDir: String,
    entries: List<FileEntry>,
    activePath: String?,
    onNavigate: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onMore: (FileEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (currentDir.isBlank()) "Project root" else currentDir,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (currentDir.isNotBlank()) {
                IconButton(onClick = { onNavigate(currentDir.substringBeforeLast('/')) }) {
                    Icon(Icons.Filled.ArrowUpward, contentDescription = "Parent folder")
                }
            }
        }
        HorizontalDivider()
        LazyColumn {
            items(entries, key = { it.relPath }) { entry ->
                Row(
                    Modifier.fillMaxWidth().height(48.dp)
                        .clickable {
                            if (entry.isDirectory) onNavigate(entry.relPath) else onOpenFile(entry.relPath)
                        }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (entry.isDirectory) {
                        Icon(
                            Icons.Filled.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Icon(
                            painter = painterResource(fileIconRes(entry.name)),
                            contentDescription = null,
                            tint = Color.Unspecified,
                            modifier = Modifier.width(24.dp).height(24.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        entry.name,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (entry.relPath == activePath) {
                        Text("●", color = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = { onMore(entry) }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "File actions")
                    }
                }
            }
            item { Spacer(Modifier.height(40.dp)) }
        }
    }
}
