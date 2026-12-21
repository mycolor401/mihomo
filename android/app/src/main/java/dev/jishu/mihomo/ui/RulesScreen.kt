package dev.jishu.mihomo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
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
 *
 * 视觉上和配置页/按应用分流页同一套语言：搜索框 + 一整张卡里的细分割线行，
 * 而不是每行自己一个圆角矩形 —— 几十上百行时「一格格斑马纹」会把顺序感打乱，
 * 而这一页最重要的信息恰恰是顺序。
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
        // 顶栏：返回 + 标题 + 条数
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.ArrowBack,
                contentDescription = "返回",
                tint = scheme.onSurface,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onBack)
                    .padding(8.dp)
                    .size(22.dp),
            )
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "分流规则",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = PagePadding),
            placeholder = {
                Text("搜索规则（类型 / 内容 / 走向）", style = MaterialTheme.typography.labelSmall)
            },
            singleLine = true,
            leadingIcon = {
                Icon(
                    Icons.Default.Search,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "清空搜索",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { query = "" }
                            .padding(4.dp)
                            .size(16.dp),
                    )
                }
            },
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
                unfocusedBorderColor = scheme.outlineVariant,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
        )

        Spacer(Modifier.height(12.dp))

        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(horizontal = PagePadding)) {
                GlassCard(corner = GroupCorner, contentPadding = PaddingValues(16.dp)) {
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
            // 逐行懒加载：规则动辄几百条，整卡塞进一个 item 会一次测量所有文本，
            // 滚起来明显掉帧。外层不留间距（行内自己带上下边距），
            // 首末行的圆角由 ListRowFrame 负责，合起来仍是一张连续的卡。
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = PagePadding, end = PagePadding, bottom = 24.dp),
            ) {
                // 用 itemsIndexed 而不是 items + indexOf：订阅里同一组 (type,payload)
                // 经常重复出现，indexOf 对相等元素只返回第一个下标，会导致 key 重复、
                // LazyColumn 直接崩。key 里带下标就彻底躲开这个坑。
                itemsIndexed(
                    items = filtered,
                    key = { idx, r -> "$idx|${r.type}|${r.payload}|${r.proxy}" },
                ) { index, rule ->
                    ListRowFrame(index = index, count = filtered.size) {
                        RuleRow(rule, index = index)
                    }
                }
            }
        }
    }
}

/**
 * 单条规则：左端序号 + 类型胶囊 + 内容 + 走向。
 *
 * 序号常驻是有意义的：这一页的顺序就是匹配顺序，用户排查
 * 「为什么这条没生效」时要能说清「第几条」。
 */
@Composable
private fun RuleRow(rule: RuleItem, index: Int) {
    val scheme = MaterialTheme.colorScheme
    val badge = when {
        rule.type.equals("MATCH", true) -> scheme.secondary
        rule.type.startsWith("GEOIP", true) || rule.type.startsWith("GEOSITE", true) -> scheme.tertiary
        rule.proxy.equals("DIRECT", true) -> scheme.onSurfaceVariant
        rule.proxy.equals("REJECT", true) -> scheme.error
        else -> scheme.primary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 序号列固定宽度：数字位数不同时也不会把后面的类型胶囊顶歪
        Text(
            "${index + 1}",
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.width(24.dp),
            maxLines = 1,
        )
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
