package org.melodist.mobile.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getListeningBullets
import org.melodist.api.getListeningNowDetail
import org.melodist.api.sendListeningBullet
import org.melodist.model.ListeningBulletMessage
import org.melodist.model.ListeningNowDetailPage
import org.melodist.model.ListeningNowUser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.melodist.core.ui.R as CoreUiR

/**
 * 单曲「当前在听」视图：上方展示横向在线听众头像，下方展示公屏文字消息流，底部复用输入框发送公屏文字。
 */
@Composable
internal fun SongListeningNowView(
    songId: Long,
    apiService: MusicApiService,
    initialDetail: ListeningNowDetailPage?,
    onCountUpdated: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val currentOnCountUpdated by rememberUpdatedState(onCountUpdated)

    val users = remember(songId) { mutableStateListOf<ListeningNowUser>() }
    val seenUserKeys = remember(songId) { mutableSetOf<String>() }
    val bullets = remember(songId) { mutableStateListOf<ListeningBulletMessage>() }

    var hasMoreUsers by remember(songId) { mutableStateOf(false) }
    var nextMinListenTime by remember(songId) { mutableLongStateOf(0L) }
    var lastEncUin by remember(songId) { mutableStateOf("") }
    var isLoading by remember(songId) { mutableStateOf(true) }
    var isLoadingMoreUsers by remember(songId) { mutableStateOf(false) }
    var isError by remember(songId) { mutableStateOf(false) }

    val inputState = rememberTextFieldState()
    var isSending by remember(songId) { mutableStateOf(false) }

    val usersRowState = rememberLazyListState()
    val bulletsListState = rememberLazyListState()

    fun applyInitialDetail(page: ListeningNowDetailPage) {
        users.clear()
        seenUserKeys.clear()
        page.users.forEach { user ->
            val key = user.encUin.ifBlank { user.nick }
            if (seenUserKeys.add(key)) {
                users.add(user)
            }
        }
        hasMoreUsers = page.hasMore
        nextMinListenTime = page.nextMinListenTime
        lastEncUin = page.lastEncUin
        currentOnCountUpdated(page.totalCount)
    }

    suspend fun loadInitialData() {
        isLoading = true
        isError = false
        try {
            coroutineScope {
                val detailDeferred =
                    if (initialDetail != null && users.isEmpty()) {
                        null
                    } else {
                        async { apiService.getListeningNowDetail(songId = songId) }
                    }
                val bulletsDeferred = async { apiService.getListeningBullets(songId = songId) }

                val detailPage = initialDetail?.takeIf { users.isEmpty() } ?: detailDeferred?.await()
                val loadedBullets = bulletsDeferred.await()

                if (detailPage != null) {
                    applyInitialDetail(detailPage)
                }
                bullets.clear()
                bullets.addAll(loadedBullets)
                isError = detailPage == null && loadedBullets.isEmpty()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            isError = users.isEmpty() && bullets.isEmpty()
        } finally {
            isLoading = false
        }
    }

    fun loadMoreUsers() {
        if (isLoading || isLoadingMoreUsers || !hasMoreUsers || lastEncUin.isBlank()) return
        isLoadingMoreUsers = true
        scope.launch {
            try {
                val page =
                    apiService.getListeningNowDetail(
                        songId = songId,
                        lastEncUin = lastEncUin,
                        minListenTime = nextMinListenTime,
                    )
                if (page != null && page.users.isNotEmpty()) {
                    var addedCount = 0
                    page.users.forEach { user ->
                        val key = user.encUin.ifBlank { user.nick }
                        if (seenUserKeys.add(key)) {
                            users.add(user)
                            addedCount++
                        }
                    }
                    hasMoreUsers = page.hasMore && addedCount > 0
                    nextMinListenTime = page.nextMinListenTime
                    lastEncUin = page.lastEncUin
                    currentOnCountUpdated(page.totalCount)
                } else {
                    hasMoreUsers = false
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                hasMoreUsers = false
            } finally {
                isLoadingMoreUsers = false
            }
        }
    }

    // 合并服务端列表时保留 30 秒内尚未落库同步的本地已发消息，避免读缓存延迟导致消息闪现后消失
    fun mergeServerBullets(serverBullets: List<ListeningBulletMessage>) {
        val nowSec = System.currentTimeMillis() / 1000L
        val pendingLocal =
            bullets.filter { local ->
                if (!local.bulletId.startsWith("local_")) return@filter false
                if (nowSec - local.timeSec > 30L) return@filter false
                serverBullets.none { srv ->
                    srv.content == local.content &&
                        (srv.isSelf || (local.encUin.isNotBlank() && srv.encUin == local.encUin)) &&
                        kotlin.math.abs(srv.timeSec - local.timeSec) <= 60L
                }
            }
        bullets.clear()
        bullets.addAll(pendingLocal)
        bullets.addAll(serverBullets)
    }

    fun doSendBullet() {
        val text = inputState.text.toString().trim()
        if (text.isEmpty() || isSending) return
        if (!UserSession.isLoggedIn) {
            Toast.makeText(context, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        isSending = true
        keyboardController?.hide()
        scope.launch {
            try {
                val result = apiService.sendListeningBullet(songId = songId, content = text)
                if (result.isSuccess) {
                    inputState.clearText()
                    val profile = UserSession.profile
                    val localMsg =
                        ListeningBulletMessage(
                            bulletId = "local_${System.currentTimeMillis()}",
                            content = text,
                            timeSec = System.currentTimeMillis() / 1000L,
                            encUin = profile.encryptedUin,
                            nick = profile.nick.ifBlank { "我" },
                            avatarUrl = profile.effectiveAvatarUrl,
                            isSelf = true,
                        )
                    bullets.add(0, localMsg)
                    bulletsListState.animateScrollToItem(0)
                    delay(2500L)
                    val refreshed = apiService.getListeningBullets(songId = songId)
                    if (refreshed.isNotEmpty()) {
                        mergeServerBullets(refreshed)
                    }
                } else {
                    Toast.makeText(context, result.exceptionOrNull()?.message ?: "发送失败", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(context, e.message ?: "发送失败", Toast.LENGTH_SHORT).show()
            } finally {
                isSending = false
            }
        }
    }

    // 首次加载与每 10 秒轻轮询刷新公屏消息
    LaunchedEffect(songId) {
        loadInitialData()
        while (isActive) {
            delay(10_000L)
            if (!UserSession.isLoggedIn) break
            try {
                val refreshedBullets = apiService.getListeningBullets(songId = songId)
                if (refreshedBullets.isNotEmpty()) {
                    mergeServerBullets(refreshedBullets)
                }
                val refreshedDetail = apiService.getListeningNowDetail(songId = songId)
                if (refreshedDetail != null) {
                    currentOnCountUpdated(refreshedDetail.totalCount)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    // 横向听众列表滑动到末尾时自动加载下一页
    LaunchedEffect(usersRowState, hasMoreUsers) {
        snapshotFlow {
            val info = usersRowState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            hasMoreUsers && !isLoading && !isLoadingMoreUsers && total > 0 && lastVisible >= total - 3
        }.distinctUntilChanged()
            .collect { shouldLoad ->
                if (shouldLoad) {
                    loadMoreUsers()
                }
            }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when {
            isLoading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(30.dp),
                        strokeWidth = 3.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            isError -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "加载在听数据失败，请检查网络",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    TextButton(onClick = { scope.launch { loadInitialData() } }) {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_refresh),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("点击重试")
                    }
                }
            }

            else -> {
                LazyColumn(
                    state = bulletsListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 88.dp),
                ) {
                    if (users.isNotEmpty()) {
                        item(key = "listening_users_strip") {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                LazyRow(
                                    state = usersRowState,
                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    items(
                                        items = users,
                                        key = { it.encUin.ifBlank { "${it.nick}_${it.listenTimeText}" } },
                                    ) { user ->
                                        ListeningUserAvatarItem(user = user)
                                    }
                                    if (isLoadingMoreUsers) {
                                        item(key = "users_loading_more") {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .width(44.dp)
                                                        .height(64.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (bullets.isEmpty()) {
                        item(key = "empty_bullets") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 64.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "暂无公屏消息，发一句打个招呼吧",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        items(
                            items = bullets,
                            key = { it.bulletId },
                        ) { bullet ->
                            ListeningBulletItem(bullet = bullet)
                        }
                    }
                }
            }
        }

        CommentInputBottomBar(
            inputState = inputState,
            replyingTo = null,
            onCancelReply = {},
            isSending = isSending,
            onSend = ::doSendBullet,
            focusRequester = focusRequester,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .imePadding(),
        )
    }
}

@Composable
private fun ListeningUserAvatarItem(user: ListeningNowUser) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(56.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (user.avatarUrl.isNotBlank()) {
                AsyncImage(
                    model = user.avatarUrl,
                    contentDescription = user.nick,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.height(5.dp))
        Text(
            text = user.listenTimeText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = user.nick,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ListeningBulletItem(bullet: ListeningBulletMessage) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier =
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (bullet.avatarUrl.isNotBlank()) {
                AsyncImage(
                    model = bullet.avatarUrl,
                    contentDescription = bullet.nick,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = bullet.nick,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (bullet.isSelf) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(4.dp),
                        ) {
                            Text(
                                text = "我",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                if (bullet.timeSec > 0L) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formatBulletTime(bullet.timeSec),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = bullet.content,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

private fun formatBulletTime(timeSec: Long): String {
    val nowSec = System.currentTimeMillis() / 1000L
    val diff = (nowSec - timeSec).coerceAtLeast(0L)
    return when {
        diff < 60L -> "刚刚"
        diff < 3600L -> "${diff / 60L}分钟前"
        diff < 86400L -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timeSec * 1000L))
        else -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timeSec * 1000L))
    }
}
