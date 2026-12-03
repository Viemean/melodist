package org.melodist.core.connect.dlna

/**
 * UPnP AVTransport 标准状态。
 */
enum class DlnaTransportState(
    val wireValue: String,
) {
    NO_MEDIA_PRESENT("NO_MEDIA_PRESENT"),
    STOPPED("STOPPED"),
    PAUSED_PLAYBACK("PAUSED_PLAYBACK"),
    PLAYING("PLAYING"),
    TRANSITIONING("TRANSITIONING"),
}

/**
 * DMR 当前位置与媒体信息快照。
 */
data class DlnaPositionSnapshot(
    val trackDurationMs: Long = 0L,
    val positionMs: Long = 0L,
    val currentUri: String = "",
    val currentMetaData: String = "",
    val nextUri: String = "",
    val nextMetaData: String = "",
)

/**
 * SOAP Action 执行异常，携带标准 UPnP 错误码。
 */
class DlnaSoapFaultException(
    val errorCode: Int,
    override val message: String,
) : Exception(message)

/**
 * `core-connect` 与播放宿主（如 TV 端 `TvDlnaRendererManager`）之间的控制反转接口。
 */
interface DlnaDmrHandler {
    suspend fun onSetAVTransportUri(
        uri: String,
        rawMetaData: String,
        metadata: DlnaMediaMetadata,
    )

    suspend fun onSetNextAVTransportUri(
        uri: String,
        rawMetaData: String,
        metadata: DlnaMediaMetadata,
    )

    suspend fun onPlay(speed: String)

    suspend fun onPause()

    suspend fun onStop()

    suspend fun onSeek(positionMs: Long)

    suspend fun onNext()

    suspend fun onPrevious()

    suspend fun onSetPlayMode(playMode: String) {
        if (!playMode.equals("NORMAL", ignoreCase = true)) {
            throw DlnaSoapFaultException(712, "Play mode not supported: $playMode")
        }
    }

    fun getTransportState(): DlnaTransportState

    fun getPositionSnapshot(): DlnaPositionSnapshot

    fun getVolume(): Int

    suspend fun setVolume(volume: Int)

    fun getMute(): Boolean

    suspend fun setMute(mute: Boolean)
}
