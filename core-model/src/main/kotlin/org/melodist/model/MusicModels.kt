package org.melodist.model

import kotlinx.serialization.Serializable

@Serializable
data class Album(
    val id: Long = 0L,
    val mid: String = "",
    val title: String = "",
    val artist: String = "",
    val songCount: Int = 0,
    val coverUrl: String = "",
    val pubTime: Long = 0L,
) {
    val name: String get() = title
}

@Serializable
data class AlbumDetail(
    val mid: String,
    val name: String,
    val artist: String,
    val publishDate: String,
    val company: String,
    val description: String,
    val songs: List<Song>,
    val language: String = "",
    val albumType: String = "",
    val singerList: List<String> = emptyList(),
    val id: Long = 0L,
    val cdNameMap: Map<Int, String> = emptyMap(),
    val songDiscIndexMap: Map<String, Int> = emptyMap(),
    val themeSongMids: Set<String> = emptySet(),
) {
    val isMultiDisc: Boolean
        get() = songDiscIndexMap.values.distinct().size > 1
}

@Serializable
data class Artist(
    val id: Long = 0L,
    val mid: String = "",
    val name: String = "",
    val avatarUrl: String = "",
    val songCount: Int = 0,
    val albumCount: Int = 0,
)

@Serializable
data class ArtistSongTab(
    val tabId: String,
    val name: String,
    val count: Int = 0,
)

@Serializable
data class ArtistTrackVersion(
    val version: Int,
    val name: String,
)

@Serializable
data class ArtistAlbumFilter(
    val id: Int,
    val title: String,
)

@Serializable
data class ArtistSongPageResult(
    val songs: List<Song>,
    val total: Int,
    val hasMore: Boolean,
)

@Serializable
data class ArtistAlbumPageResult(
    val albums: List<Album>,
    val total: Int,
    val hasMore: Boolean,
    val filterTypes: List<ArtistAlbumFilter> = emptyList(),
)

@Serializable
data class ArtistDetail(
    val mid: String,
    val id: Long,
    val name: String,
    val brief: String,
    val songs: List<Song>,
    val totalSongs: Int = 0,
    val totalAlbums: Int = 0,
    val totalMvs: Int = 0,
    val listenProgress: ArtistListenProgress? = null,
    val songTabs: List<ArtistSongTab> = emptyList(),
    val trackVersions: List<ArtistTrackVersion> = emptyList(),
)

@Serializable
data class Playlist(
    val dirId: Long = 0L,
    val name: String = "",
    val songCount: Int = 0,
    val tid: Long = 0L,
    val isFav: Boolean = false,
    val picUrl: String = "",
    val description: String = "",
    val dirShow: Int = 1,
    val creator: String = "",
    val tags: List<String> = emptyList(),
    val playCount: Long = 0L,
    val favCount: Long = 0L,
    val ownerUin: Long = 0L,
) {
    val isPrivate: Boolean get() = dirShow == 2
    val isMyFavorite: Boolean get() = ownerUin <= 0L && (dirId == 201L || name == "我喜欢" || name == "我的喜欢")
    val isMillionRecommend: Boolean get() = dirId == 211111L || name == "百万收藏" || name.contains("百万收藏")
    val isCreated: Boolean get() = !isFav
    val title: String get() = name
    val songNum: Int get() = songCount

    val thumbnailPicUrl: String
        get() = CoverUrlResolver.getThumbnailUrl(picUrl)

    val thumbnailCandidates: List<String>
        get() = CoverUrlResolver.getCandidates(picUrl, CoverScenario.THUMBNAIL)

    val detailCoverCandidates: List<String>
        get() = CoverUrlResolver.getCandidates(picUrl, CoverScenario.DETAIL)
}

@Serializable
data class PlaylistDetailResult(
    val playlist: Playlist,
    val songs: List<Song> = emptyList(),
    val totalSongNum: Int = 0,
)

@Serializable
data class UserSummary(
    val name: String,
    val encryptUin: String = "",
    val uin: String = "",
    val avatarUrl: String = "",
    val fansNum: Int = 0,
    val playlistCount: Int = 0,
    val isMyself: Boolean = false,
    val identify: String = "",
)

@Serializable
data class QualityOption(
    val tier: AudioQualityTier,
    val format: String,
    val bitrate: String,
    val sizeBytes: Long,
    val isAvailable: Boolean,
    val playUrl: String? = null,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 2,
)

@Serializable
data class FavoriteSongsResult(
    val songs: List<Song>,
    val total: Int,
    val hasMore: Boolean,
)

@Serializable
data class RecommendShelf(
    val title: String,
    val rawTemplate: String = "",
    val titleContent: String = "",
    val group: Int = 0,
    val style: Int = 0,
    val moreTitle: String = "",
    val moreId: String = "",
    val songs: List<Song> = emptyList(),
)

@Serializable
data class SongComment(
    val commentId: String,
    val nick: String,
    val avatarUrl: String = "",
    val content: String,
    val timeSec: Long = 0L,
    val praiseNum: Int = 0,
    val isHot: Boolean = false,
    val picUrl: String = "",
    val picSize: String = "",
    val location: String = "",
    val seqNo: String = "",
    val isPraised: Boolean = false,
    val isSelf: Boolean = false,
    val replyCnt: Int = 0,
)

@Serializable
data class ReplyCommentPage(
    val totalCount: Int = 0,
    val comments: List<SongComment> = emptyList(),
    val hasMore: Boolean = false,
    val lastSeqNo: String = "",
)

@Serializable
data class CommentPage(
    val totalCount: Int,
    val hotComments: List<SongComment> = emptyList(),
    val comments: List<SongComment> = emptyList(),
    val hasMore: Boolean = false,
    val lastSeqNo: String = "",
)

/**
 * 评论区业务目标实体抽象。
 */
sealed interface CommentTarget {
    val bizType: Int
    val bizId: Long
    val id: String get() = bizId.toString()
    val title: String
    val subtitle: String

    data class Song(
        val song: org.melodist.model.Song,
    ) : CommentTarget {
        override val bizType: Int get() = 1
        override val bizId: Long get() = song.songId
        override val title: String get() = song.name
        override val subtitle: String get() = song.singer
    }

    data class Album(
        val albumId: Long,
        val albumName: String,
        val artistName: String = "",
    ) : CommentTarget {
        override val bizType: Int get() = 2
        override val bizId: Long get() = albumId
        override val title: String get() = albumName
        override val subtitle: String get() = artistName
    }

    data class Playlist(
        val disstid: Long,
        val playlistName: String,
        val creatorNick: String = "",
    ) : CommentTarget {
        constructor(dissId: String, playlistName: String, creatorName: String = "") : this(
            disstid = dissId.toLongOrNull() ?: 0L,
            playlistName = playlistName,
            creatorNick = creatorName,
        )

        override val bizType: Int get() = 3
        override val bizId: Long get() = disstid
        override val title: String get() = playlistName
        override val subtitle: String get() = creatorNick
    }
}

@Serializable
data class ArtistMedalStat(
    val title: String = "",
    val value: String = "",
)

@Serializable
data class ArtistMedalSummary(
    val medalId: String = "",
    val name: String = "",
    val picUrl: String = "",
    val level: Int = 0,
)

@Serializable
data class ArtistMedalInfo(
    val medalId: String = "",
    val singerMid: String = "",
    val name: String = "",
    val picUrl: String = "",
    val level: Int = 0,
    val sectionAlias: String = "",
    val proportionText: String = "",
    val currentValue: Int = 0,
    val upperLimit: Int = 0,
    val btnState: Int = 0,
    val accTitle: String = "",
    val stats: List<ArtistMedalStat> = emptyList(),
    val honors: List<String> = emptyList(),
    val countyRankTitle: String = "",
    val countyRankText: String = "",
    val cityRankTitle: String = "",
    val cityRankText: String = "",
    val followDate: String = "",
)

@Serializable
data class ArtistListenProgress(
    val listenedCount: Int = 0,
    val totalCount: Int = 0,
    val percentText: String = "",
) {
    val progressFraction: Float
        get() = if (totalCount > 0) (listenedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f) else 0f

    val displayPercent: String
        get() =
            percentText.ifBlank {
                if (totalCount > 0) "${(progressFraction * 100f).toInt()}%" else "0%"
            }
}

@Serializable
data class ArtistListenDetail(
    val listenedCount: Int = 0,
    val totalCount: Int = 0,
    val percentText: String = "",
    val totalListenTime: String = "",
    val unlistenedSongs: List<Song> = emptyList(),
    val hasMoreUnlistened: Boolean = false,
    val listenedSongs: List<Song> = emptyList(),
    val hasMoreListened: Boolean = false,
) {
    val progressFraction: Float
        get() = if (totalCount > 0) (listenedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f) else 0f

    val displayPercent: String
        get() =
            percentText.ifBlank {
                if (totalCount > 0) "${(progressFraction * 100f).toInt()}%" else "0%"
            }
}
