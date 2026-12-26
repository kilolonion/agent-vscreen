package com.kilon.agentvscreen.live.skydive

import com.kilon.agentvscreen.live.LiveFault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SkydiveAccountTest {
    @Test fun aRefusedCodeSaysWhichErrorTheServiceGave() {
        val region = SkydiveAccount.refusedToken(403, null, """{"error":{"code":"unsupported_country_region_territory","message":"x"}}""")
        assertEquals("HTTP 403 unsupported_country_region_territory", region.detail)
        assertEquals(LiveFault.Kind.EXIT, region.kind)
        assertEquals("HTTP 400 invalid_grant", SkydiveAccount.refusedToken(400, null, """{"error":"invalid_grant"}""").detail)
    }

    @Test fun aBrowserCheckIsSaidAsSoAndNothingOfThePageIsKept() {
        val page = "<!DOCTYPE html><title>Just a moment</title>access_token=secret"
        assertEquals("HTTP 403 challenge", SkydiveAccount.refusedToken(403, "challenge", page).detail)
        val kept = SkydiveAccount.refusedToken(403, null, page).detail
        assertEquals("HTTP 403 challenge", kept)
        assertFalse(kept.orEmpty().contains("secret"))
    }

    @Test fun anUnreadableOrOddCodeIsLeftOut() {
        assertEquals("HTTP 401", SkydiveAccount.refusedToken(401, null, "not json").detail)
        assertEquals("HTTP 401", SkydiveAccount.refusedToken(401, null, """{"error":{"code":"has spaces and {braces}"}}""").detail)
    }
}
