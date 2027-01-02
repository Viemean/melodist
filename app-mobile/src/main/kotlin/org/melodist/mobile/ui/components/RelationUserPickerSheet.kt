package org.melodist.mobile.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getFansList
import org.melodist.api.getFollowUserList
import org.melodist.api.getFriendList
import org.melodist.model.MessageRelationUser
import org.melodist.core.ui.R as CoreUiR

private enum class RelationPickerTab(
    val label: String,
) {
    FRIENDS("好友"),
    FOLLOWING("关注"),
    FANS("粉丝"),
}

private data class RelationTabCacheEntry(
    val users: List<MessageRelationUser>,
    val hasMore: Boolean,
    val nextPage: Int,
    val fetchedAtMs: Long,
)

private object RelationUserPickerCache {
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    @Volatile
    private var accountKey: String = ""

    private val entries = mutableMapOf<RelationPickerTab, RelationTabCacheEntry>()

    @Synchronized
    fun ensureAccount(currentAccount: String) {
        if (accountKey != currentAccount) {
            accountKey = currentAccount
            entries.clear()
        }
    }

    @Synchronized
    fun get(tab: RelationPickerTab): RelationTabCacheEntry? = entries[tab]

    @Synchronized
    fun put(
        tab: RelationPickerTab,
        entry: RelationTabCacheEntry,
    ) {
        entries[tab] = entry
    }

    fun isStale(entry: RelationTabCacheEntry): Boolean = System.currentTimeMillis() - entry.fetchedAtMs >= CACHE_TTL_MS
}

/**
 * 好友 / 关注 / 粉丝选择底部弹窗。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RelationUserPickerSheet(
    title: String,
    apiService: MusicApiService,
    onDismiss: () -> Unit,
    onSelectUser: (MessageRelationUser) -> Unit,
) {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    val scope = rememberCoroutineScope()
    val currentAccount = remember { UserSession.profile.let { it.uin.ifBlank { it.encryptedUin } } }
    remember(currentAccount) { RelationUserPickerCache.ensureAccount(currentAccount) }

    var selectedTab by remember { mutableStateOf(RelationPickerTab.FRIENDS) }
    val usersMap =
        remember(currentAccount) {
            mutableStateMapOf<RelationPickerTab, List<MessageRelationUser>>().apply {
                RelationPickerTab.entries.forEach { tab ->
                    RelationUserPickerCache.get(tab)?.let { put(tab, it.users) }
                }
            }
        }
    val hasMoreMap =
        remember(currentAccount) {
            mutableStateMapOf<RelationPickerTab, Boolean>().apply {
                RelationPickerTab.entries.forEach { tab ->
                    RelationUserPickerCache.get(tab)?.let { put(tab, it.hasMore) }
                }
            }
        }
    val pageMap =
        remember(currentAccount) {
            mutableStateMapOf<RelationPickerTab, Int>().apply {
                RelationPickerTab.entries.forEach { tab ->
                    RelationUserPickerCache.get(tab)?.let { put(tab, it.nextPage) }
                }
            }
        }
    val loadingMap = remember { mutableStateMapOf<RelationPickerTab, Boolean>() }
    val errorCodeMap = remember(currentAccount) { mutableStateMapOf<RelationPickerTab, Int>() }

    suspend fun loadPage(
        tab: RelationPickerTab,
        reset: Boolean,
    ) {
        if (loadingMap[tab] == true) return
        val currentList = if (reset) emptyList() else usersMap[tab].orEmpty()
        val nextPage = if (reset) 0 else (pageMap[tab] ?: 0)
        loadingMap[tab] = true
        try {
            val result =
                when (tab) {
                    RelationPickerTab.FRIENDS -> {
                        apiService.getFriendList(page = nextPage, pageSize = 30)
                    }

                    RelationPickerTab.FOLLOWING -> {
                        apiService.getFollowUserList(from = currentList.size, size = 30)
                    }

                    RelationPickerTab.FANS -> {
                        apiService.getFansList(from = currentList.size, size = 30)
                    }
                }
            errorCodeMap[tab] = result.errorCode
            val mergedUsers = (currentList + result.users).distinctBy { it.encryptUin }
            val hasMore = result.hasMore && result.users.isNotEmpty()
            val updatedNextPage = nextPage + 1
            usersMap[tab] = mergedUsers
            hasMoreMap[tab] = hasMore
            pageMap[tab] = updatedNextPage
            if (result.errorCode == 0) {
                RelationUserPickerCache.put(
                    tab = tab,
                    entry =
                        RelationTabCacheEntry(
                            users = mergedUsers,
                            hasMore = hasMore,
                            nextPage = updatedNextPage,
                            fetchedAtMs = System.currentTimeMillis(),
                        ),
                )
            }
        } finally {
            loadingMap[tab] = false
        }
    }

    LaunchedEffect(selectedTab) {
        val cached = RelationUserPickerCache.get(selectedTab)
        if (cached == null) {
            loadPage(selectedTab, reset = true)
        } else {
            if (!usersMap.containsKey(selectedTab)) {
                usersMap[selectedTab] = cached.users
                hasMoreMap[selectedTab] = cached.hasMore
                pageMap[selectedTab] = cached.nextPage
            }
            if (RelationUserPickerCache.isStale(cached)) {
                loadPage(selectedTab, reset = true)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.8f)
                    .navigationBarsPadding(),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RelationPickerTab.entries.forEach { tab ->
                    val selected = selectedTab == tab
                    val bgColor by animateColorAsState(
                        targetValue =
                            if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            },
                        label = "relationPickerBg",
                    )
                    val textColor by animateColorAsState(
                        targetValue =
                            if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        label = "relationPickerText",
                    )
                    Surface(
                        shape = CircleShape,
                        color = bgColor,
                        modifier =
                            Modifier
                                .clip(CircleShape)
                                .clickable { selectedTab = tab },
                    ) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = textColor,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            val currentUsers = usersMap[selectedTab].orEmpty()
            val isLoading = loadingMap[selectedTab] == true
            val hasMore = hasMoreMap[selectedTab] == true

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
            ) {
                when {
                    isLoading && currentUsers.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }

                    currentUsers.isEmpty() -> {
                        val tabErrorCode = errorCodeMap[selectedTab] ?: 0
                        val requiresFriendAuth =
                            selectedTab == RelationPickerTab.FRIENDS && (tabErrorCode == 48001 || tabErrorCode == 1002)
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (requiresFriendAuth) {
                                val isWeChatLogin = UserSession.loginType == 1
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 28.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = if (isWeChatLogin) "未授权读取微信好友关系" else "未授权读取 QQ 好友关系",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        textAlign = TextAlign.Center,
                                    )
                                    Text(
                                        text =
                                            if (isWeChatLogin) {
                                                "请在微信或官方 QQ 音乐中\n开启微信好友关系授权后重试"
                                            } else {
                                                "请在 QQ 应用中依次打开：\n" +
                                                    "设置 - 账号与安全 - 账号绑定与授权管理\n" +
                                                    "移动应用与网络应用 - QQ音乐\n" +
                                                    "开启「授权你的QQ好友关系」"
                                            },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                    TextButton(
                                        onClick = { scope.launch { loadPage(selectedTab, reset = true) } },
                                    ) {
                                        Text("重试")
                                    }
                                }
                            } else {
                                Text(
                                    text = "暂无${selectedTab.label}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 2.dp, bottom = 20.dp),
                        ) {
                            itemsIndexed(
                                currentUsers,
                                key = { index, user -> "${selectedTab.name}_${index}_${user.encryptUin}" },
                            ) { _, user ->
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable { onSelectUser(user) }
                                            .padding(horizontal = 20.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(44.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (user.avatarUrl.isNotBlank()) {
                                            AsyncImage(
                                                model = user.avatarUrl,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            Icon(
                                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = user.nick.ifBlank { "未知用户" },
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (selectedTab == RelationPickerTab.FANS && user.isFollow) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        ) {
                                            Text(
                                                text = "互关",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (hasMore) {
                                item(key = "relation_load_more_${selectedTab.name}") {
                                    LaunchedEffect(currentUsers.size, selectedTab) {
                                        loadPage(selectedTab, reset = false)
                                    }
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isLoading) {
                                            CircularProgressIndicator(modifier = Modifier.size(22.dp))
                                        } else {
                                            TextButton(
                                                onClick = {
                                                    scope.launch { loadPage(selectedTab, reset = false) }
                                                },
                                            ) {
                                                Text("加载更多")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
