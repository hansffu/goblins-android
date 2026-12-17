package io.github.hansffu.goblins.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.domain.Goblin
import io.github.hansffu.goblins.ui.theme.*

@Composable
internal fun GoblinIdentity(g: Goblin, host: String? = null, stacked: Boolean = false) {
    val raid = g.raid
    val project = g.project?.projectName?.let(::plain) ?: "Project unknown"
    val where = if (raid == null) "$project · no raid" else "${plain(raid.name)} › $project"
    val location = if (host == null) where else
        listOfNotNull(where, plain(host), g.branch?.let(::plain)).joinToString(" · ")
    FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (stacked) 1 else 2,
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(painterResource(if (raid == null) R.drawable.chat_folder else R.drawable.members),
                if (raid == null) null else "Raid", Modifier.size(15.dp), muted)
            Text(location, color = muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(g.displayName, Modifier.weight(1f, fill = false), fontWeight = FontWeight.Bold,
                fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (raid != null && !g.role.isNullOrBlank()) {
                Text(plain(g.role.orEmpty()), Modifier.widthIn(max = 112.dp).border(1.dp, line, RoundedCornerShape(6.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp), color = muted, fontSize = 11.sp, lineHeight = 14.sp)
            }
        }
    }
}
