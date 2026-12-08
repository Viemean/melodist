package org.melodist.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MusicApiArtistTest {
    @Test
    fun parseArtistHomepageHeader_extractsSongTabsAlbumCountAndSongs() {
        val raw =
            """
            {
              "code": 0,
              "data": {
                "Info": {
                  "Singer": {
                    "SingerID": 4558,
                    "SingerMid": "0025NhlN2yWrP4",
                    "Name": "周杰伦"
                  }
                },
                "TabDetail": {
                  "TabList": [
                    { "TabGroup": 11, "TabID": "wiki", "TabName": "百科", "Count": 0 },
                    { "TabGroup": 1, "TabID": "song_sing", "TabName": "歌曲", "Count": 1012 },
                    { "TabGroup": 1, "TabID": "song_lyric", "TabName": "作词", "Count": 1093 },
                    { "TabGroup": 1, "TabID": "song_composing", "TabName": "作曲", "Count": 3725 },
                    { "TabGroup": 1, "TabID": "musician", "TabName": "乐手", "Count": 0 },
                    { "TabGroup": 2, "TabID": "album", "TabName": "专辑", "Count": 43 }
                  ],
                  "SongTab": {
                    "FilteredTotal": 1012,
                    "List": [
                      {
                        "id": 97773,
                        "mid": "0027oMO61wWi55",
                        "name": "发如雪",
                        "interval": 299,
                        "singer": [{ "id": 4558, "mid": "0025NhlN2yWrP4", "name": "周杰伦" }],
                        "album": { "id": 8220, "mid": "0024bjiL2aocxT", "name": "十一月的萧邦" }
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()

        val parsed = parseArtistHomepageHeader(Json.parseToJsonElement(raw).jsonObject)
        assertNotNull(parsed)
        assertEquals(4558L, parsed!!.singerId)
        assertEquals("周杰伦", parsed.singerName)
        assertEquals(43, parsed.albumTotal)
        assertEquals(1012, parsed.filteredTotal)
        assertEquals(3, parsed.songTabs.size)
        assertEquals("song_sing", parsed.songTabs[0].tabId)
        assertEquals("歌曲", parsed.songTabs[0].name)
        assertEquals(1012, parsed.songTabs[0].count)
        assertEquals("song_lyric", parsed.songTabs[1].tabId)
        assertEquals("song_composing", parsed.songTabs[2].tabId)
        assertEquals(1, parsed.firstPageSongs.size)
        assertEquals("发如雪", parsed.firstPageSongs[0].name)
    }

    @Test
    fun parseArtistHomepageHeader_returnsNullOnNonZeroCode() {
        val raw = """{ "code": 10000, "data": {} }"""
        assertNull(parseArtistHomepageHeader(Json.parseToJsonElement(raw).jsonObject))
    }

    @Test
    fun parseArtistTrackVersions_filtersInvalidEntries() {
        val raw =
            """
            {
              "code": 0,
              "data": {
                "versions": [
                  { "version": 1, "name": "标准发行版" },
                  { "version": 8, "name": "现场版Live" },
                  { "version": 11, "name": "" }
                ]
              }
            }
            """.trimIndent()

        val versions = parseArtistTrackVersions(Json.parseToJsonElement(raw).jsonObject)
        assertEquals(2, versions.size)
        assertEquals(1, versions[0].version)
        assertEquals("标准发行版", versions[0].name)
        assertEquals(8, versions[1].version)
        assertEquals("现场版Live", versions[1].name)
    }

    @Test
    fun parseArtistTabSongs_readsFilteredTotalAndHasMore() {
        val raw =
            """
            {
              "code": 0,
              "data": {
                "HasMore": 1,
                "SongTab": {
                  "FilteredTotal": 704,
                  "List": [
                    {
                      "id": 97773,
                      "mid": "0039MnYb0qxYhV",
                      "name": "晴天",
                      "interval": 269,
                      "singer": [{ "id": 4558, "mid": "0025NhlN2yWrP4", "name": "周杰伦" }],
                      "album": { "id": 8218, "mid": "000MkMni19ClKG", "name": "叶惠美" }
                    }
                  ]
                }
              }
            }
            """.trimIndent()

        val page = parseArtistTabSongs(Json.parseToJsonElement(raw).jsonObject)
        assertTrue(page.hasMore)
        assertEquals(704, page.total)
        assertEquals(1, page.songs.size)
        assertEquals("晴天", page.songs[0].name)
    }

    @Test
    fun parseArtistTabAlbums_readsFilterTypesAndAlbumList() {
        val raw =
            """
            {
              "code": 0,
              "data": {
                "HasMore": 0,
                "AlbumTab": {
                  "TypeList": {
                    "DefaultID": 0,
                    "ItemList": [
                      { "ID": 0, "Title": "全部" },
                      { "ID": 1, "Title": "专辑" },
                      { "ID": 3, "Title": "EP" }
                    ]
                  },
                  "AlbumList": [
                    {
                      "albumID": 87495226,
                      "albumMid": "0041WVfh2vtlJE",
                      "albumName": "太阳之子",
                      "singerName": "周杰伦",
                      "publishDate": "2026-03-25",
                      "totalNum": 13
                    }
                  ]
                }
              }
            }
            """.trimIndent()

        val page = parseArtistTabAlbums(Json.parseToJsonElement(raw).jsonObject)
        assertFalse(page.hasMore)
        assertEquals(3, page.filterTypes.size)
        assertEquals(1, page.filterTypes[1].id)
        assertEquals("专辑", page.filterTypes[1].title)
        assertEquals(1, page.albums.size)
        assertEquals("0041WVfh2vtlJE", page.albums[0].mid)
        assertEquals("太阳之子", page.albums[0].title)
        assertEquals("周杰伦 (2026-03-25)", page.albums[0].artist)
        assertEquals(13, page.albums[0].songCount)
    }

    @Test
    fun parseArtistTabAlbums_handlesJsonNullTypeListAndAlbumList() {
        val raw =
            """
            {
              "code": 0,
              "data": {
                "HasMore": 0,
                "AlbumTab": {
                  "TypeList": {
                    "DefaultID": 0,
                    "ItemList": null
                  },
                  "AlbumList": [
                    {
                      "albumID": 123,
                      "albumMid": "001",
                      "albumName": "范特西",
                      "singerName": "周杰伦",
                      "publishDate": "2001-09-14",
                      "totalNum": 10
                    }
                  ]
                }
              }
            }
            """.trimIndent()

        val page = parseArtistTabAlbums(Json.parseToJsonElement(raw).jsonObject)
        assertFalse(page.hasMore)
        assertTrue(page.filterTypes.isEmpty())
        assertEquals(1, page.albums.size)
        assertEquals("范特西", page.albums[0].title)
    }
}
