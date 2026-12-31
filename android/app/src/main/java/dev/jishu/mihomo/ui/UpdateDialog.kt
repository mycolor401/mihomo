package dev.jishu.mihomo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.AppViewModel
import dev.jishu.mihomo.data.UiState
import dev.jishu.mihomo.data.UpdateChecker
import java.io.File

/**
 * 发现新版本时的弹窗。
 *
 * 开机自动检查只有真的有新版本才把 state.updateDialog 置为 true，
 * 没新版本、没网、检查失败都不会弹；弹窗里直接走完
 * 下载 → 取消 / 重试 → 安装 的全部流程，不用再去设置页找入口。
 */
@Composable
fun UpdateDialog(vm: AppViewModel, state: UiState) {
    val version = state.updateVersion ?: return
    val progress = state.updateProgress
    val apkPath = state.updateApkPath
    val err = state.updateError
    val ctx = LocalContext.current

    AlertDialog(
        onDismissRequest = vm::dismissUpdateDialog,
        title = { Text("发现新版本 $version") },
        text = {
            Column {
                when {
                    progress != null -> {
                        Text("正在下载新版本 ${(progress * 100).toInt()}%…")
                        Spacer(Modifier.height(12.dp))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(progress.coerceIn(0.02f, 1f))
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "下载在后台进行，可随时点「隐藏」回到应用",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    apkPath != null -> Text("新版本已下载完成，是否立即安装？")

                    err != null -> Text(err, color = MaterialTheme.colorScheme.error)

                    else -> {
                        Text("当前版本 ${vm.appVersion}，新版本 $version 已发布。")
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "点「立即更新」下载安装包，下载完成后直接拉起系统安装器。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            when {
                progress != null -> TextButton(onClick = vm::cancelUpdate) { Text("取消下载") }

                apkPath != null -> TextButton(onClick = {
                    // 先要「安装未知来源应用」授权，没有就跳去授权页
                    if (!UpdateChecker.canInstall(ctx)) {
                        runCatching { ctx.startActivity(UpdateChecker.installPermissionIntent(ctx)) }
                            .onFailure { vm.showError("无法打开安装权限设置") }
                    } else {
                        runCatching {
                            ctx.startActivity(UpdateChecker.installIntent(ctx, File(apkPath)))
                        }.onFailure { vm.showError("无法拉起安装器：${it.message}") }
                    }
                }) { Text("立即安装") }

                err != null -> TextButton(onClick = vm::downloadUpdate) { Text("重试") }

                else -> TextButton(onClick = vm::downloadUpdate) { Text("立即更新") }
            }
        },
        dismissButton = {
            TextButton(onClick = vm::dismissUpdateDialog) {
                Text(if (progress != null) "隐藏" else "稍后")
            }
        },
    )
}
