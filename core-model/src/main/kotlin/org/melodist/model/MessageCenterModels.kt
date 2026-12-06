package org.melodist.model

import kotlinx.serialization.Serializable

/**
 * 消息中心顶部快捷入口类型。
 */
enum class MessageQuickEntryType(
    val typeCode: Int,
) {
    FRIENDS_AND_FANS(1),
    PRAISE_AND_COLLECT(2),
    COMMENT_AND_AT(3),
    UNKNOWN(-1),
    ;

    companion object {
        fun fromCode(code: Int): MessageQuickEntryType = entries.firstOrNull { it.typeCode == code } ?: UNKNOWN
    }
}

/**
 * 消息中心 Tab 类型（用于 `music.musicMessageCenter.musicMessageCenterRead.GetMessage`）。
 */
enum class OfficialNoticeTab(
    val tabId: Int,
) {
    COMMENT(2),
    ACTIVITY(3),
    NOTIFICATION(4),
}

/**
 * 消息中心用户信息（用于会话、私信及通知列表）。
 */
@Serializable
data class MessageUser(
    val uin: String = "",
    val encryptUin: String = "",
    val nick: String = "",
    val avatarUrl: String = "",
    val identity: Int = -1,
    val identityPicUrl: String = "",
    val userType: Int = -1,
    val isConcern: Int = 0,
)

/**
 * 私信消息元数据。
 */
@Serializable
data class PrivateMessageMetaData(
    val title: String = "",
    val content: String = "",
    val picUrl: String = "",
    val bizId: String = "",
    val bizType: Int = 0,
    val url: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val duration: Int = 0,
    val size: Long = 0L,
)

/**
 * 单条私信消息。
 */
@Serializable
data class PrivateMessageItem(
    val id: String = "",
    val msgType: Int = 0,
    val showType: Int = 0,
    val timeSec: Long = 0L,
    val tips: String = "",
    val sequence: Long = 0L,
    val fromUser: MessageUser? = null,
    val metaData: PrivateMessageMetaData? = null,
)

/**
 * 消息中心顶部快捷入口。
 */
@Serializable
data class MessageQuickEntry(
    val title: String = "",
    val iconUrl: String = "",
    val jumpUrl: String = "",
    val unreadCount: Int = 0,
    val type: Int = -1,
    val clearRedDotValue: String = "",
)

/**
 * 消息会话条目（含官方通知号、音乐人号、普通私信及虚拟聚合入口）。
 */
@Serializable
data class MessageSession(
    val sessionId: String = "",
    val user: MessageUser? = null,
    val latestMessage: PrivateMessageItem? = null,
    val unreadCount: Int = 0,
    val sortTimeSec: Long = 0L,
    val jumpUrl: String = "",
    val from: Int = 0,
    val smStarVirtualUin: String = "",
) {
    /** 是否为虚拟聚合跳转入口（如“新歌”“官方通知”，无法直接拉取 IM 聊天流）。 */
    val isVirtualEntry: Boolean
        get() = jumpUrl.isNotBlank() && user?.uin.isNullOrBlank()
}

/**
 * 私信会话列表分页结果。
 */
@Serializable
data class MessageSessionListPage(
    val sessions: List<MessageSession> = emptyList(),
    val quickEntries: List<MessageQuickEntry> = emptyList(),
    val unreadCount: Int = 0,
    val hasMore: Boolean = false,
)

/**
 * 单个会话内的私信消息分页结果。
 */
@Serializable
data class PrivateMessageListPage(
    val messages: List<PrivateMessageItem> = emptyList(),
    val hasMore: Boolean = false,
    val unreadCount: Int = 0,
    val endMsgSeq: Long = 0L,
    val sessionUser: MessageUser? = null,
)

/**
 * 通知中心消息条目（兼容官方通知/活动、评论/@我、赞与收藏）。
 */
@Serializable
data class NoticeMessageItem(
    val id: String = "",
    val seq: String = "",
    val timeSec: Long = 0L,
    val type: Int = 0,
    val showType: Int = 0,
    val serviceType: Int = 0,
    val title: String = "",
    val text: String = "",
    val picUrl: String = "",
    val linkUrl: String = "",
    val detailPageUrl: String = "",
    val user: MessageUser? = null,
    val bizType: Int = 0,
    val bizId: String = "",
    val repliedContent: String = "",
    val unreadCount: Int = 0,
)

/**
 * 通知中心分页结果。
 */
@Serializable
data class NoticeMessagePage(
    val items: List<NoticeMessageItem> = emptyList(),
    val hasMore: Boolean = false,
    val nextLegacyOffset: Int = 0,
    val hint: String = "",
    val newNum: Int = 0,
)

/**
 * 关注歌手新歌动态条目。
 */
@Serializable
data class NewSongFeedItem(
    val id: Long = 0L,
    val type: Int = 0,
    val timeSec: Long = 0L,
    val scheme: String = "",
    val albumId: Long = 0L,
    val albumMid: String = "",
    val albumTitle: String = "",
    val albumCoverUrl: String = "",
    val trackCount: Int = 0,
    val singerId: Long = 0L,
    val singerMid: String = "",
    val singerName: String = "",
    val singerAvatarUrl: String = "",
    val isNew: Boolean = false,
)

/**
 * 关注歌手新歌动态分页结果。
 */
@Serializable
data class NewSongFeedPage(
    val items: List<NewSongFeedItem> = emptyList(),
    val hasMore: Boolean = false,
    val lastId: String = "",
)

/**
 * 好友 / 关注 / 粉丝关系用户条目。
 */
@Serializable
data class MessageRelationUser(
    val encryptUin: String = "",
    val nick: String = "",
    val avatarUrl: String = "",
    val isFollow: Boolean = false,
)

/**
 * 好友 / 关注 / 粉丝列表分页结果。
 */
@Serializable
data class MessageRelationPage(
    val users: List<MessageRelationUser> = emptyList(),
    val hasMore: Boolean = false,
    val total: Int = 0,
)
