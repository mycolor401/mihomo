package dev.jishu.mihomo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.RuleItem

/**
 * 分流规则页 —— 盖在主体之上的整屏页，展示内核当前生效的规则链。
 *
 * 两个必须注意的点：
 *  1. 规则顺序就是匹配顺序。这里绝不重排（按类型分组、按字母排都是错的），
 *     否则用户看到「MATCH 在最前面」会以为自己配置写反了；
 *  2. 接管系统返回键，否则按返回会直接退出 App 而不是回到配置页。
 */
@Composable
fun RulesScreen(
    rules: List<RuleItem>,
    coreUp: Boolean,
    onBack: () -> Unit,
) {
    BackHandler(enabled = true) { onBack() }

    val scheme = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }
    val keyword = query.trim()

    val filtered = remember(rules, keyword) {
        if (keyword.isEmpty()) {
            rules
        } else {
            rules.filter {
                it.type.contains(keyword, true) ||
                    it.payload.contains(keyword, true) ||
                    it.proxy.contains(keyword, true)
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "返回",
                    tint = scheme.onSurface,
                )
            }
            Column(Modifier.weight(1f)) {
                Text("分流规则", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        !coreUp -> "内核未运行"
                        keyword.isNotEmpty() -> "匹配 $keyword · 共 ${filtered.size} 条"
                        else -> "共 ${rules.size} 条 · 按匹配顺序排列"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("搜索规则（类型 / 内容 / 走向）", style = MaterialTheme.typography.labelSmall) },
            singleLine = true,
        )

        Spacer(Modifier.height(8.dp))

        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(16.dp)) {
                SectionCard {
                    Text(
                        if (!coreUp) "内核还在启动" else "没有匹配「$keyword」的规则",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (coreUp) "换个关键词试试；规则类型有 DOMAIN、GEOIP、MATCH 等"
                        else "稍等几秒；一直这样就去配置页重新应用一次订阅",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 用 itemsIndexed 而不是 items + indexOf：
                // 订阅里同一组 (type,payload) 经常重复出现，indexOf 对相等元素只返回
                // 第一个下标，会导致 key 重复、LazyColumn 直接崩。
                itemsIndexed(
                    items = filtered,
                    key = { idx, r -> "$idx|${r.type}|${r.payload}|${r.proxy}" },
                ) { _, rule ->
                    RuleRow(rule)
                }
            }
        }
    }
}

@Composable
private fun RuleRow(rule: RuleItem) {
    val scheme = MaterialTheme.colorScheme
    val badge = when {
        rule.type.equals("MATCH", true) -> scheme.secondary
        rule.type.startsWith("GEOIP", true) || rule.type.startsWith("GEOSITE", true) -> scheme.tertiary
        rule.proxy.equals("DIRECT", true) -> scheme.onSurfaceVariant
        rule.proxy.equals("REJECT", true) -> scheme.error
        else -> scheme.primary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(GlassSurface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 类型做成胶囊，颜色按类别区分，扫读比纯文字快
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badge.copy(alpha = 0.14f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    rule.type,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = badge,
                    maxLines = 1,
                )
            }
            if (rule.payload.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    rule.payload,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (rule.proxy.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    rule.proxy,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
