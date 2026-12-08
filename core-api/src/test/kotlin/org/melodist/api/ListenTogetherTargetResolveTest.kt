package org.melodist.api

import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ListenTogetherTargetResolveTest {
    @Test
    fun `test resolve pure room id`() =
        runBlocking {
            val api = MusicApiService()
            val (showId, encUin, songId) = api.resolveListenTogetherShareTarget("LUGC000AKC4340fcDu")
            assertEquals("LUGC000AKC4340fcDu", showId)
            assertEquals("", encUin)
            assertEquals(0L, songId)
        }

    @Test
    fun `test resolve room id with mixed text`() =
        runBlocking {
            val api = MusicApiService()
            val (showId, _, _) = api.resolveListenTogetherShareTarget("邀请你一起听歌，房间号为 LUGC0027eFVU0AfrvQ 点击加入")
            assertEquals("LUGC0027eFVU0AfrvQ", showId)
        }

    @Test
    fun `test resolve landing page url`() =
        runBlocking {
            val api = MusicApiService()
            val url = "https://i.y.qq.com/n2/m/share/listen_together/index.html?share_encrypt_uin=mock_uin_123&showid=LUGC000AKC4340fcDu&songid=578521842"
            val (showId, encUin, songId) = api.resolveListenTogetherShareTarget(url)
            assertEquals("LUGC000AKC4340fcDu", showId)
            assertEquals("mock_uin_123", encUin)
            assertEquals(578521842L, songId)
        }

    @Test
    fun `test resolve landing page with hosteuin fallback`() =
        runBlocking {
            val api = MusicApiService()
            val url = "https://i.y.qq.com/n2/m/share/listen_together/index.html?ADTAG=cbshare&hosteuin=mock_host_456&showid=LUGC0027eFVU0AfrvQ&songid=369178464"
            val (showId, encUin, songId) = api.resolveListenTogetherShareTarget(url)
            assertEquals("LUGC0027eFVU0AfrvQ", showId)
            assertEquals("mock_host_456", encUin)
            assertEquals(369178464L, songId)
        }

    @Test
    fun `test resolve c6 short url redirect with mock response`() =
        runBlocking {
            val mockClient =
                okhttp3.OkHttpClient
                    .Builder()
                    .addInterceptor { chain ->
                        val request = chain.request()
                        if (request.url.host == "c6.y.qq.com") {
                            okhttp3.Response
                                .Builder()
                                .request(request)
                                .protocol(okhttp3.Protocol.HTTP_1_1)
                                .code(302)
                                .message("Found")
                                .header(
                                    "Location",
                                    "https://i.y.qq.com/n2/m/share/listen_together/index.html?showid=LUGC_MOCK_ROOM_001&songid=123456&share_encrypt_uin=dummy_uin_mock",
                                ).body("".toResponseBody(null))
                                .build()
                        } else {
                            chain.proceed(request)
                        }
                    }.build()

            val api = MusicApiService(mockClient)
            val shortUrlText = "【一起听】邀请你一起来听歌！https://c6.y.qq.com/base/fcgi-bin/u?__=dummy_code，快来听吧"
            val (showId, encUin, songId) = api.resolveListenTogetherShareTarget(shortUrlText)
            assertEquals("LUGC_MOCK_ROOM_001", showId)
            assertEquals("dummy_uin_mock", encUin)
            assertEquals(123456L, songId)
        }

    @Test
    fun `test resolve space stats from mock SSR html`() =
        runBlocking {
            val mockHtml =
                """
                <!DOCTYPE html><html><head>
                <script>window.__ssrFirstPageData__="{\"rsp_1\":{\"req_0\":{\"code\":0,\"data\":{\"Together\":{\"TogetherData\":{\"ListenTime\":14160,\"ListenNum\":17,\"FavoriteSongNum\":1}}}}}}"</script>
                </head><body></body></html>
                """.trimIndent()

            val mockClient =
                okhttp3.OkHttpClient
                    .Builder()
                    .addInterceptor { chain ->
                        val request = chain.request()
                        if (request.url.encodedPath.contains("close_friend_space")) {
                            okhttp3.Response
                                .Builder()
                                .request(request)
                                .protocol(okhttp3.Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(mockHtml.toResponseBody(null))
                                .build()
                        } else {
                            chain.proceed(request)
                        }
                    }.build()

            val api = MusicApiService(mockClient)
            val stats = api.getListenTogetherSpaceStats("LUGC_MOCK_ROOM", "dummy_partner_uin")
            org.junit.jupiter.api.Assertions
                .assertNotNull(stats)
            assertEquals(236L, stats?.listenMinutes)
            assertEquals(17, stats?.listenSongsCount)
            assertEquals(1, stats?.favoriteSongsCount)
        }

    @Test
    fun `test parse heartbeat with code 1000 marks room as invalid`() {
        val jsonStr = """{"code":0,"ts":1791906002808,"req_hb":{"code":1000}}"""
        val state = parseHeartbeatResponse(jsonStr, "LUGC_MOCK_ROOM")
        org.junit.jupiter.api.Assertions
            .assertNotNull(state)
        assertEquals(false, state?.isRoomValid)
    }

    @Test
    fun `test parse heartbeat with normal data`() {
        val jsonStr =
            """
            {
                "code": 0,
                "req_hb": {
                    "code": 0,
                    "data": {
                        "songInfo": {
                            "playingSongInfo": {
                                "songID": 1001,
                                "title": "Test Song"
                            },
                            "playStatus": 1,
                            "songOffset": 25000,
                            "songPlayVersion": 1,
                            "mediaVersion": 1
                        },
                        "users": [
                            {"encryptUin": "dummy_uin_1"},
                            {"encryptUin": "dummy_uin_2"}
                        ]
                    }
                }
            }
            """.trimIndent()
        val state = parseHeartbeatResponse(jsonStr, "LUGC_MOCK_ROOM")
        org.junit.jupiter.api.Assertions
            .assertNotNull(state)
        assertEquals(true, state?.isRoomValid)
        assertEquals(1001L, state?.currentSongId)
        assertEquals(2, state?.usersCount)
        assertEquals(listOf("dummy_uin_1", "dummy_uin_2"), state?.userEncUins)
    }

    @Test
    fun `test parse heartbeat extracts playMode durationText and member profiles`() {
        val jsonStr =
            """
            {
                "code": 0,
                "req_hb": {
                    "code": 0,
                    "data": {
                        "mediaVersion": 5,
                        "playMode": 2,
                        "durationText": "<weListen>我们一起听了640分钟</weListen><img>https://y.qq.com/music/common/upload/light_UGC_picture/4034877.png</img>",
                        "songInfo": {
                            "playingSongInfo": { "songID": 2002, "title": "Mock Track" },
                            "playStatus": 1,
                            "songOffset": 12000,
                            "songPlayVersion": 3
                        },
                        "users": [
                            {"encryptUin": "mock_u1", "nick": "Alice", "headUrl": "https://example.com/a.png"},
                            {"encryptUin": "mock_u2", "nick": "Bob", "headUrl": "https://example.com/b.png"}
                        ]
                    }
                }
            }
            """.trimIndent()
        val state = requireNotNull(parseHeartbeatResponse(jsonStr, "LUGC_MOCK_ROOM"))
        assertEquals(5L, state.mediaVersion)
        assertEquals(2, state.playMode)
        assertEquals("我们一起听了640分钟", state.durationText)
        assertEquals(2, state.members.size)
        assertEquals("Alice", state.members[0].nick)
        assertEquals("https://example.com/a.png", state.members[0].headUrl)
        assertEquals("Bob", state.members[1].nick)
    }

    @Test
    fun `test parse listen together history response`() {
        val jsonStr =
            """
            {
                "code": 0,
                "req_hist": {
                    "code": 0,
                    "data": {
                        "list": [
                            {
                                "showID": "LUGC_MOCK_HIST_1",
                                "dataID": "DATA_001",
                                "startTime": 1796560635,
                                "subText": "20:37 | 听了6分钟，1首歌",
                                "inviteText": "邀请",
                                "user": {
                                    "encUin": "mock_friend_enc",
                                    "nickname": "FriendA",
                                    "avatar": "https://example.com/f.png",
                                    "online": true
                                }
                            }
                        ]
                    }
                }
            }
            """.trimIndent()
        val records = parseListenTogetherHistoryResponse(jsonStr)
        assertEquals(1, records.size)
        val rec = records.first()
        assertEquals("DATA_001", rec.dataId)
        assertEquals("LUGC_MOCK_HIST_1", rec.showId)
        assertEquals(1796560635L, rec.startTime)
        assertEquals("20:37 | 听了6分钟，1首歌", rec.subText)
        assertEquals("邀请", rec.inviteText)
        assertEquals("mock_friend_enc", rec.friendEncUin)
        assertEquals("FriendA", rec.friendNick)
        assertEquals("https://example.com/f.png", rec.friendAvatar)
        assertEquals(true, rec.friendOnline)
    }

    @Test
    fun `test parse comment count response`() {
        val jsonStr =
            """
            {
                "code": 0,
                "req": {
                    "code": 0,
                    "data": {
                        "response_list": [
                            {
                                "biz_type": 1,
                                "biz_id": "1001",
                                "biz_sub_type": 0,
                                "count": 12345
                            }
                        ]
                    }
                }
            }
            """.trimIndent()
        val count = parseCommentCountResponse(jsonStr)
        assertEquals(12345, count)
    }
}
