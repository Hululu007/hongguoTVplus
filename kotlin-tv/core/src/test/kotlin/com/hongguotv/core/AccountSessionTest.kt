// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountSessionTest {
    @Test
    fun `同一用户更新票据和昵称时保留缓存分区`() {
        val first = AccountCredentials("sessionid=first", userId = "1001", nickname = "原昵称")
        val renewed = first.copy(cookie = "sessionid=renewed", nickname = "新昵称")
        assertEquals(first.cacheKey, renewed.cacheKey)
        assertNotEquals(first.cacheKey, renewed.copy(userId = "1002").cacheKey)
    }

    @Test
    fun `加密存储载体保留验证过的身份且兼容旧格式`() {
        val account = AccountCredentials("sessionid=fixture", userId = "1001", nickname = "测试用户")
        assertEquals(account, AccountCredentials.fromJson(account.toJson()))
        assertEquals("", AccountCredentials.fromJson("{\"cookie\":\"sessionid=legacy\"}").userId)
    }

    @Test
    fun `账号会话与当前设备票据合并且保留值中的等号`() {
        val account = AccountCredentials("sessionid=active==; uid_tt=user; install_id=old; ttreq=old; passport_csrf_token=csrf")
        val sent = account.requestCookie("sessionid=guest; install_id=current; ttreq=current; store-region=cn")
            .split("; ").toSet()
        assertTrue("sessionid=active==" in sent)
        assertTrue("uid_tt=user" in sent)
        assertTrue("install_id=current" in sent)
        assertTrue("ttreq=current" in sent)
        assertTrue("store-region=cn" in sent)
        assertTrue("passport_csrf_token=csrf" in sent)
        assertFalse("sessionid=guest" in sent)
        assertFalse("ttreq=old" in sent)
    }

    @Test
    fun `明确失效与普通业务错误分别处理`() {
        assertThrows(AccountSessionExpiredException::class.java) {
            requireAccountSession(JSONObject().put("message", "error")
                .put("data", JSONObject().put("description", "session_expired")))
        }
        requireAccountSession(JSONObject().put("code", 110).put("message", "temporary_failure"))
    }
}
