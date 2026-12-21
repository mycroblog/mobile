package dev.mycroblog.core.data

import dev.mycroblog.core.data.auth.AccountSession
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.TokenVault
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.ReaderContext
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSessionTest {
    @Test
    fun leavingTheScreenDuringDeletionStillRecordsAnExpiredSignIn() = runBlocking<Unit> {
        val context = ReaderContext("https://example.org", "reader")
        val tokens = MemoryVault()
        tokens.write(context.key, Tokens("old", "expired", 1L))
        val deleted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val vault = object : TokenVault by tokens {
            override suspend fun delete(name: String) {
                tokens.delete(name)
                deleted.complete(Unit)
                release.await()
            }
        }
        val engine = MockEngine { respond("""{"error":"invalid_grant"}""", HttpStatusCode.BadRequest) }
        var needsSignIn = false
        val session = AccountSession(context, vault, OAuthClient(engine, OAuthConfig.Default), onExpired = {
            yield()
            needsSignIn = true
        }, now = { 2L })
        val request = launch { session.refresh("old") }
        try {
            withTimeout(5_000) { deleted.await() }
            request.cancel()
        } finally {
            release.complete(Unit)
            request.join()
            engine.close()
        }
        assertNull(session.accessToken())
        assertTrue(needsSignIn)
    }
}
