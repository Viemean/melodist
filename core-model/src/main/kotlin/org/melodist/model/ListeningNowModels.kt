package org.melodist.model

/**
 * 当前正在收听同一首歌曲的在线听众信息。
 */
data class ListeningNowUser(
    val encUin: String = "",
    val nick: String = "",
    val avatarUrl: String = "",
    val listenTimeText: String = "",
)

/**
 * 单曲「当前在听」详情分页数据。
 */
data class ListeningNowDetailPage(
    val totalCount: Int = 0,
    val users: List<ListeningNowUser> = emptyList(),
    val hasMore: Boolean = false,
    val nextMinListenTime: Long = 0L,
    val lastEncUin: String = "",
)

/**
 * 单曲「当前在听」公屏文字消息。
 */
data class ListeningBulletMessage(
    val bulletId: String,
    val content: String,
    val timeSec: Long = 0L,
    val type: Int = 0,
    val encUin: String = "",
    val nick: String = "",
    val avatarUrl: String = "",
    val isSelf: Boolean = false,
)
