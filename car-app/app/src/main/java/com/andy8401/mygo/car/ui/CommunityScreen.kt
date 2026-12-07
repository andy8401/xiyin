package com.andy8401.mygo.car.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andy8401.mygo.car.bridge.PluginCatalog
import com.andy8401.mygo.car.ui.CarColors.Cyan
import com.andy8401.mygo.car.ui.CarColors.Error
import com.andy8401.mygo.car.ui.CarColors.SurfaceHigh
import com.andy8401.mygo.car.ui.CarColors.Text
import com.andy8401.mygo.car.ui.CarColors.TextMuted

/**
 * Community plugin catalogue: the upstream MyGo Music plugin directory shown
 * inside the car UI, with a one-tap install per row.
 *
 * The list is fetched live from [PluginCatalog.PageUrl] each time the page is
 * opened (or 刷新 tapped), so newly published plugins need no APK update.
 * Installing reuses the existing Go `installPluginFromRepo` path — the same
 * one behind the manual owner/repo box and the mygo-music:// deep link.
 *
 * No plugin is installed without a tap, and the page never auto-switches the
 * active audio source: the driver stays in control while parked.
 */
@Composable
fun CommunityPluginsContent(ui: MainViewModel.UiState, vm: MainViewModel, modifier: Modifier) {
    BackHandler { vm.navigate(ui.communityFrom) }

    val installing = ui.busy.isNotBlank()
    Column(modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = { vm.navigate(ui.communityFrom) }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Cyan,
                    modifier = Modifier.size(32.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("插件社区", color = Text, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Text(
                    "来自 MyGo Music 官方插件目录 · 共 ${ui.community.size} 个 · 点击安装即可联网安装",
                    color = TextMuted, fontSize = 18.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (installing) {
                Text(
                    ui.busy,
                    color = Cyan, fontSize = 20.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(end = 16.dp)
                )
            }
            Text(
                if (ui.communityLoading) "加载中…" else "刷新",
                color = if (ui.communityLoading) TextMuted else Cyan,
                fontSize = 22.sp,
                modifier = Modifier
                    .clickable(enabled = !ui.communityLoading) { vm.loadCommunity() }
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
            IconButton(onClick = { vm.loadCommunity() }, enabled = !ui.communityLoading) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = "刷新插件社区",
                    tint = Cyan,
                    modifier = Modifier.size(26.dp)
                )
            }
        }

        when {
            ui.communityLoading && ui.community.isEmpty() -> Box(
                Modifier.fillMaxSize(), contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Cyan)
                    Spacer(Modifier.height(16.dp))
                    Text("正在读取插件社区目录…", color = TextMuted, fontSize = 22.sp)
                }
            }

            ui.communityError.isNotBlank() && ui.community.isEmpty() -> Box(
                Modifier.fillMaxSize(), contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("插件社区加载失败", color = Error, fontSize = 26.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(ui.communityError, color = TextMuted, fontSize = 20.sp)
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = { vm.loadCommunity() }, modifier = Modifier.height(TouchTarget.dp)) {
                        Text("重试", fontSize = 20.sp)
                    }
                }
            }

            ui.community.isEmpty() -> Box(
                Modifier.fillMaxSize(), contentAlignment = Alignment.Center
            ) {
                Text("插件社区暂时没有可用插件", color = TextMuted, fontSize = 22.sp)
            }

            else -> LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (ui.communityError.isNotBlank()) {
                    item {
                        Text(
                            "刷新失败：${ui.communityError}（仍显示上次读取的结果）",
                            color = Error, fontSize = 18.sp,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }
                items(ui.community, key = { it.repo }) { item ->
                    CommunityCard(
                        item = item,
                        installed = ui.plugins.any { it.repo.equals(item.repo, ignoreCase = true) },
                        installingThis = installing && ui.busy.contains(item.repo),
                        busyElsewhere = installing,
                        onInstall = { vm.installFromRepo(item.repo) }
                    )
                }
                item {
                    Text(
                        "插件由各自作者发布在 GitHub，安装前请确认来源可信；" +
                            "也可在「插件管理」中手动填写 owner/repo 安装。",
                        color = TextMuted, fontSize = 18.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun CommunityCard(
    item: PluginCatalog.Item,
    installed: Boolean,
    installingThis: Boolean,
    busyElsewhere: Boolean,
    onInstall: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(SurfaceHigh, RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The directory ships the author's GitHub avatar. ArtworkImage falls
        // back to a generated placeholder when the URL is empty or fails, so
        // an offline head unit still gets a stable 72dp tile.
        ArtworkImage(
            imageUrl = item.avatarUrl,
            label = item.name,
            modifier = Modifier.size(72.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.name,
                    color = Text, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (installed) {
                    Spacer(Modifier.width(12.dp))
                    Text("已安装", color = Cyan, fontSize = 18.sp)
                }
            }
            Text(
                item.repo,
                color = TextMuted, fontSize = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (item.description.isNotBlank()) {
                Text(
                    item.description,
                    color = Text, fontSize = 18.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        if (item.stars > 0) {
            Icon(
                Icons.Filled.Star,
                contentDescription = "${item.stars} 个星标",
                tint = Cyan,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("${item.stars}", color = Cyan, fontSize = 20.sp)
            Spacer(Modifier.width(20.dp))
        }
        Button(
            onClick = onInstall,
            enabled = !busyElsewhere,
            modifier = Modifier.height(TouchTarget.dp)
        ) {
            Text(
                when {
                    installingThis -> "安装中…"
                    installed -> "更新 / 重装"
                    else -> "安装"
                },
                fontSize = 20.sp,
                maxLines = 1
            )
        }
    }
}
