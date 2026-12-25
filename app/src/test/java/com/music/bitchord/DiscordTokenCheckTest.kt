package com.music.bitchord

import com.music.bitchord.auth.CapturedTokenDecision
import com.music.bitchord.auth.DiscordTokenCheck
import com.music.bitchord.auth.decideCapturedDiscordToken
import com.music.bitchord.auth.discordTokenCheckOf
import com.my.kizzy.rpc.DiscordAuthenticationRefused
import com.my.kizzy.rpc.UserInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.UnknownHostException

/** KO: a captured token is saved only once Discord has said whose it is. */
class DiscordTokenCheckTest {

    private val app = "https://discord.com/channels/@me"

    @Test
    fun `only an answered check lets the token through`() {
        val account = UserInfo("1", "fixture", "Fixture", null)
        assertEquals(DiscordTokenCheck.VERIFIED, discordTokenCheckOf(Result.success(account)))
    }

    @Test
    fun `a 401 is a refusal and being offline is not`() {
        assertEquals(DiscordTokenCheck.REFUSED, discordTokenCheckOf(Result.failure(DiscordAuthenticationRefused())))
        assertEquals(DiscordTokenCheck.CHECK_FAILED, discordTokenCheckOf(Result.failure(UnknownHostException())))
        assertEquals(DiscordTokenCheck.CHECK_FAILED, discordTokenCheckOf(Result.failure(IllegalStateException("HTTP 503"))))
    }

    @Test
    fun `a token refused on this screen is not picked up again but another one is`() {
        val refused = "a".repeat(30) + "." + "b".repeat(10) + "." + "c".repeat(20)
        val fresh = "d".repeat(30) + "." + "e".repeat(10) + "." + "f".repeat(20)
        assertEquals(
            CapturedTokenDecision.IGNORE_REJECTED,
            decideCapturedDiscordToken(app, refused, rejectedToken = null, refusedTokens = setOf(refused)),
        )
        assertEquals(
            CapturedTokenDecision.ACCEPT,
            decideCapturedDiscordToken(app, fresh, rejectedToken = null, refusedTokens = setOf(refused)),
        )
    }
}
