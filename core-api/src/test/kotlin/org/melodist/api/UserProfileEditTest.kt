package org.melodist.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UserProfileEditTest {
    @Test
    fun `validateUserNickname accepts normal Chinese English and emoji within 15 graphemes`() {
        val result = validateUserNickname("测试🎵123456")
        assertTrue(result.isValid)
        assertEquals(9, result.graphemeCount)
        assertEquals(6, result.digitCount)
    }

    @Test
    fun `validateUserNickname rejects blank overlength and over 6 digits`() {
        assertFalse(validateUserNickname("").isValid)
        assertFalse(validateUserNickname("一二三四五六七八九十一二三四五六").isValid)
        val tooManyDigits = validateUserNickname("用户1234567")
        assertFalse(tooManyDigits.isValid)
        assertEquals(7, tooManyDigits.digitCount)
    }

    @Test
    fun `parseEditableUserProfile extracts profile birthday limit and auditing logo`() {
        val json =
            """
            {
              "userInfo": {
                "code": 0,
                "data": {
                  "identify": 0,
                  "identifyHintMsg": "",
                  "identifyHintURL": "",
                  "info": {
                    "nick": "测试用户",
                    "logo": "https://example.com/avatar/default.png",
                    "hasUnuditLogo": 1,
                    "gender": 2,
                    "birthday": 20000101,
                    "notAlterable": 0,
                    "birthdayEx": {
                      "date": 20000101,
                      "canAlter": 0,
                      "hint": "一年内仅可修改一次生日"
                    }
                  }
                }
              },
              "auditing": {
                "code": 0,
                "data": {
                  "info": {
                    "logo": "https://example.com/avatar/pending.jpg"
                  }
                }
              }
            }
            """.trimIndent()
        val profile = parseEditableUserProfile(Json.parseToJsonElement(json).jsonObject)
        assertNotNull(profile)
        requireNotNull(profile)
        assertEquals("测试用户", profile.nick)
        assertEquals(USER_GENDER_FEMALE, profile.gender)
        assertEquals(20000101, profile.birthday)
        assertFalse(profile.canAlterBirthday)
        assertEquals("一年内仅可修改一次生日", profile.birthdayHint)
        assertTrue(profile.hasAuditingAvatar)
        assertEquals("https://example.com/avatar/pending.jpg", profile.auditingAvatarUrl)
        assertFalse(profile.isCertified)
    }

    @Test
    fun `parseAlterUserInfoResult identifies auditing and certified restriction codes`() {
        val auditJson =
            """{"alter":{"code":70005,"data":{"errMsg":"","hintMsg":"头像审核中","hintURL":""}}}"""
        val audit = parseAlterUserInfoResult(Json.parseToJsonElement(auditJson).jsonObject)
        assertFalse(audit.isSuccess)
        assertTrue(audit.isAuditing)
        assertEquals("头像审核中", audit.message)

        val certJson =
            """{"alter":{"code":70006,"data":{"errMsg":"","hintMsg":"认证用户请按指引修改","hintURL":"https://y.qq.com/guide"}}}"""
        val cert = parseAlterUserInfoResult(Json.parseToJsonElement(certJson).jsonObject)
        assertTrue(cert.isCertifiedRestricted)
        assertEquals("https://y.qq.com/guide", cert.hintUrl)
    }

    @Test
    fun `parseUploadAvatarResult returns url on success`() {
        val okJson =
            """{"upload":{"code":0,"data":{"msg":"","url":"https://example.com/avatar/uploaded.jpg"}}}"""
        val ok = parseUploadAvatarResult(Json.parseToJsonElement(okJson).jsonObject)
        assertTrue(ok.success)
        assertEquals("https://example.com/avatar/uploaded.jpg", ok.url)
    }
}
