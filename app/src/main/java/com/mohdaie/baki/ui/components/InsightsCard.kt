package com.mohdaie.baki.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohdaie.baki.insights.Insight
import com.mohdaie.baki.insights.InsightAction
import com.mohdaie.baki.insights.Tone
import com.mohdaie.baki.ui.theme.*

/** "Insights" card: what Baki noticed in your spending. Shows [limit] items, or all when null. */
@Composable
fun InsightsCard(
    insights: List<Insight>,
    onAction: (InsightAction) -> Unit,
    limit: Int? = null,
    onSeeAll: (() -> Unit)? = null,
) {
    if (insights.isEmpty()) return
    val shown = if (limit != null) insights.take(limit) else insights
    BrutalCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = Ink, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            SectionTitle("Insights", Modifier.weight(1f))
            if (onSeeAll != null && limit != null && insights.size > limit) {
                SmallButton("See all ${insights.size}", onClick = onSeeAll)
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            shown.forEach { InsightRow(it, onAction) }
        }
    }
}

@Composable
private fun InsightRow(insight: Insight, onAction: (InsightAction) -> Unit) {
    val (bg, fg) = when (insight.tone) {
        Tone.WARN -> RedSoft to RedText
        Tone.GOOD -> AccentSoft to Green
        Tone.INFO -> Paper to Ink
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(insight.title, color = fg, fontSize = 14.5.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 19.sp)
        Text(insight.body, color = Muted, fontSize = 12.5.sp, lineHeight = 17.sp)
        when (val action = insight.action) {
            is InsightAction.AddCommitment -> {
                Spacer(Modifier.height(4.dp))
                SmallButton("Add to Commitments", onClick = { onAction(action) })
            }
            null -> Unit
        }
    }
}
