package dev.mide.app.ui.git

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.mide.app.data.git.DiffLineKind
import dev.mide.app.data.git.FileDiff
import dev.mide.app.ui.code.fileIconRes

@Composable
fun DiffViewer(diffs: List<FileDiff>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        if (diffs.isEmpty()) {
            Text("No changes.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        diffs.forEach { diff ->
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(fileIconRes(diff.path)),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(diff.path, fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                    Text("+${diff.additions} -${diff.deletions}",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary)
                }
                Column(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(bottom = 6.dp),
                ) {
                    if (diff.isBinary) {
                        Text("  (binary file)", fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp))
                    }
                    diff.lines.forEach { line ->
                        val bg = when (line.kind) {
                            DiffLineKind.ADD -> Color(0x223FB950)
                            DiffLineKind.DEL -> Color(0x22F85149)
                            DiffLineKind.HUNK -> Color(0x2258A6FF)
                            DiffLineKind.HEADER, DiffLineKind.CONTEXT -> Color.Transparent
                        }
                        Text(
                            line.text,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.background(bg).padding(horizontal = 8.dp),
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
