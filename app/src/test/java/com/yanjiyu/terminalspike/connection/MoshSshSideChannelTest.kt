package com.yanjiyu.terminalspike.connection

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class MoshSshSideChannelTest {
    @Test
    fun freshUploadSuccessLeavesTheInputStreamOwnedByItsCaller() {
        val input = TrackedInput()
        val original = disconnectedUploadSession()
        val fresh = Session()
        val uploader = object : MoshSshExecSession by fresh {
            override fun uploadPastedImage(fileName: String, source: InputStream): String {
                source.use { assertArrayEquals(byteArrayOf(1, 2, 3), it.readBytes()) }
                return "/uploaded.png"
            }
        }
        try {
            owner(original, uploader, uploader).use { owner ->
                assertEquals("/uploaded.png", owner.uploadPastedImage("image.png", input))
                assertEquals(0, input.closes)
                assertEquals(1, fresh.closes)
            }
        } finally {
            input.close()
        }
        assertEquals(1, input.closes)
    }

    @Test
    fun freshUploadFailureDoesNotCloseCallerInputOrSuppressItsCloseFailure() {
        val failure = IOException("Upload failed")
        val input = TrackedInput(closeFailure = IOException("Caller close failed"))
        val fresh = Session()
        val uploader = object : MoshSshExecSession by fresh {
            override fun uploadPastedImage(fileName: String, source: InputStream): String =
                source.use {
                    assertEquals(1, it.read())
                    throw failure
                }
        }
        try {
            owner(disconnectedUploadSession(), uploader, uploader).use { owner ->
                assertSame(failure, assertThrows(IOException::class.java) {
                    owner.uploadPastedImage("image.png", input)
                })
                assertEquals(0, input.closes)
                assertEquals(setOf(failure), failure.failureTree())
                assertEquals(1, fresh.closes)
            }
        } finally {
            runCatching { input.close() }
        }
        assertEquals(1, input.closes)
    }

    @Test
    fun projectFailureSurvivesSessionAndPendingLeaseCloseFailures() {
        val operationFailure = IOException("Project operation failed")
        val sessionFailure = IOException("Session close failed")
        val leaseFailure = IOException("Pending lease close failed")
        val original = Session()
        val fresh = Session(closeFailure = sessionFailure)
        val pending = Lease(leaseFailure)
        val owner = owner(original, fresh, pending)
        try {
            val actual = assertThrows(IOException::class.java) {
                owner.withLiveProjectSession<Unit> { throw operationFailure }
            }
            assertSame(operationFailure, actual)
            assertEquals(setOf(operationFailure, sessionFailure, leaseFailure), actual.failureTree())
            assertEquals(1, fresh.closes)
            assertEquals(1, pending.closes)
        } finally {
            owner.close()
        }
        assertEquals(1, pending.closes)
        assertEquals(1, original.closes)
    }

    @Test
    fun failedSessionCloseStillClosesAndUnregistersDistinctAuthenticationLease() {
        val failure = IOException("Session close failed")
        val fresh = Session(closeFailure = failure)
        val pending = Lease()
        val owner = owner(Session(), fresh, pending)
        try {
            assertSame(failure, assertThrows(IOException::class.java) {
                owner.withLiveProjectSession { "result" }
            })
            assertEquals(1, fresh.closes)
            assertEquals(1, pending.closes)
        } finally {
            owner.close()
        }
        assertEquals("A completed operation must leave no pending lease to close again", 1, pending.closes)
    }

    @Test
    fun authenticationCancellationSurvivesPendingLeaseCloseFailure() {
        val cancelled = CancellationException("Authentication cancelled")
        val closeFailure = IOException("Pending lease close failed")
        val pending = Lease(closeFailure)
        val owner = owner(Session(), Session(), pending, cancelled)
        try {
            val actual = assertThrows(CancellationException::class.java) {
                owner.withLiveProjectSession { error("Authentication did not finish") }
            }
            assertSame(cancelled, actual)
            assertEquals(setOf(cancelled, closeFailure), actual.failureTree())
        } finally {
            owner.close()
        }
        assertEquals(1, pending.closes)
    }

    @Test
    fun failedPendingCloseIsNotRetriedWhenMoshEnds() {
        val failure = IOException("Pending lease close failed")
        val fresh = Session()
        val pending = Lease(failure)
        val owner = owner(Session(), fresh, pending)
        try {
            assertSame(failure, assertThrows(IOException::class.java) {
                owner.withLiveProjectSession { "result" }
            })
        } finally {
            owner.close()
        }
        assertEquals(1, fresh.closes)
        assertEquals(1, pending.closes)
    }

    @Test
    fun sameRegisteredAndReturnedSessionClosesOnceAfterEachOperation() {
        val original = Session()
        val fresh = Session()
        val owner = owner(original, fresh, fresh)
        try {
            assertEquals("result", owner.withLiveProjectSession { "result" })
            assertEquals(1, fresh.closes)
            assertEquals(0, original.closes)
        } finally {
            owner.close()
        }
        assertEquals(1, fresh.closes)
        assertEquals(1, original.closes)
    }

    @Test
    fun interruptedUploadDoesNotStartFreshAuthentication() {
        val interrupted = InterruptedException("Upload interrupted before reading")
        val original = object : MoshSshExecSession by Session() {
            override fun uploadPastedImage(fileName: String, source: InputStream): String =
                throw interrupted
        }
        var opens = 0
        val factory = factory(Session(), Lease(), beforeOpen = { opens++ })
        MoshSshSideChannel(original, configuration(), factory).use { owner ->
            assertSame(interrupted, assertThrows(InterruptedException::class.java) {
                owner.uploadPastedImage("image.png", ByteArrayInputStream(byteArrayOf(1)))
            })
        }
        assertEquals(0, opens)
    }

    @Test
    fun backgroundExecReusesOneFreshSessionAcrossRepeatedPollsAndClosesItOnShutdown() {
        var opens = 0
        var execs = 0
        var freshCloses = 0
        val fresh = object : MoshSshExecSession by Session() {
            override fun openExec(command: String): MoshExecChannel {
                execs++
                return FakeExecChannel()
            }
            override fun close() {
                freshCloses++
            }
        }
        val factory = factory(fresh, fresh, beforeOpen = { opens++ })
        MoshSshSideChannel(Session(), configuration(), factory).use { owner ->
            owner.openBackgroundExec("cmd1").close()
            owner.openBackgroundExec("cmd2").close()
            owner.openBackgroundExec("cmd3").close()
            assertEquals(1, opens)
            assertEquals(3, execs)
            assertEquals(0, freshCloses)
        }
        assertEquals(1, opens)
        assertEquals(1, freshCloses)
    }

    @Test
    fun backgroundExecReplacesAFailedReplacementSession() {
        var opens = 0
        val firstCloses = intArrayOf(0)
        val first = object : MoshSshExecSession {
            private var calls = 0
            override val numericAddress: InetAddress = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))
            override fun openExec(command: String): MoshExecChannel {
                calls++
                if (calls == 1) return FakeExecChannel()
                throw IOException("Replacement dropped")
            }
            override fun uploadPastedImage(fileName: String, source: InputStream): String = "/uploaded.png"
            override fun close() { firstCloses[0]++ }
        }
        val secondCloses = intArrayOf(0)
        val second = object : MoshSshExecSession {
            override val numericAddress: InetAddress = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))
            override fun openExec(command: String): MoshExecChannel = FakeExecChannel()
            override fun uploadPastedImage(fileName: String, source: InputStream): String = "/uploaded.png"
            override fun close() { secondCloses[0]++ }
        }
        val factory = object : MoshSshExecSessionFactory {
            override suspend fun open(
                config: SshConnectionConfig,
                onPrompt: (HostIdentityPrompt) -> Unit,
                onKeyboardInteractiveChallenge: (KeyboardInteractiveChallenge) -> Unit,
                onRepositoryReady: (VerifyingHostKeyRepository) -> Unit,
                registerConnectingSession: (AutoCloseable) -> Boolean,
            ): MoshSshExecSession {
                val next = if (opens++ == 0) first else second
                check(registerConnectingSession(next))
                return next
            }
        }
        MoshSshSideChannel(Session(), configuration(), factory).use { owner ->
            owner.openBackgroundExec("cmd1").close()
            owner.openBackgroundExec("cmd2").close()
            assertEquals(2, opens)
            assertEquals(1, firstCloses[0])
            assertEquals(0, secondCloses[0])
        }
        assertEquals(1, secondCloses[0])
    }

    @Test
    fun backgroundExecAppliesCooldownAfterFailedReconnect() {
        var opens = 0
        var nowNanos = 1_000_000_000L
        val factory = factory(
            fresh = Session(),
            pending = Lease(),
            failure = IOException("Network down"),
            beforeOpen = { opens++ },
        )
        MoshSshSideChannel(Session(), configuration(), factory, clockNanos = { nowNanos }).use { owner ->
            assertThrows(IOException::class.java) { owner.openBackgroundExec("cmd1") }
            assertEquals(1, opens)
            nowNanos += 1_000_000_000L
            assertThrows(IOException::class.java) { owner.openBackgroundExec("cmd2") }
            assertEquals(1, opens)
            nowNanos += 5_000_000_000L
            assertThrows(IOException::class.java) { owner.openBackgroundExec("cmd3") }
            assertEquals(2, opens)
        }
    }

    @Test
    fun runBackgroundExecRecoversWhenHalfOpenChannelConnectFails() {
        var opens = 0
        val staleChannel = object : MoshExecChannel {
            override val stdout: InputStream = ByteArrayInputStream(ByteArray(0))
            override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
            override val isClosed: Boolean = false
            override val exitStatus: Int = -1
            override fun connect(timeoutMillis: Int) = throw IOException("Half-open socket timed out")
            override fun close() = Unit
        }
        val original = object : MoshSshExecSession by Session() {
            override fun openExec(command: String): MoshExecChannel = staleChannel
        }
        val fresh = object : MoshSshExecSession by Session() {
            override fun openExec(command: String): MoshExecChannel = object : MoshExecChannel {
                override val stdout: InputStream = ByteArrayInputStream("ok\n".toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val isClosed: Boolean = true
                override val exitStatus: Int = 0
                override fun connect(timeoutMillis: Int) = Unit
                override fun close() = Unit
            }
        }
        val factory = factory(fresh, fresh, beforeOpen = { opens++ })
        MoshSshSideChannel(original, configuration(), factory).use { owner ->
            owner.runBackgroundExec("herdr pane layout", MoshExecLimits()).use { output ->
                assertEquals(0, output.exitStatus)
                assertEquals("ok\n", output.stdout.toString(Charsets.UTF_8))
            }
            owner.runBackgroundExec("herdr pane get", MoshExecLimits()).use { output ->
                assertEquals(0, output.exitStatus)
            }
            assertEquals("Replacement must be acquired once and reused", 1, opens)
        }
    }

    @Test
    fun clearBackgroundReconnectCooldownAllowsImmediateRecoveryAfterNetworkReturns() {
        var opens = 0
        var shouldFail = true
        val fresh = object : MoshSshExecSession by Session() {
            override fun openExec(command: String): MoshExecChannel = FakeExecChannel()
        }
        val factory = object : MoshSshExecSessionFactory {
            override suspend fun open(
                config: SshConnectionConfig,
                onPrompt: (HostIdentityPrompt) -> Unit,
                onKeyboardInteractiveChallenge: (KeyboardInteractiveChallenge) -> Unit,
                onRepositoryReady: (VerifyingHostKeyRepository) -> Unit,
                registerConnectingSession: (AutoCloseable) -> Boolean,
            ): MoshSshExecSession {
                opens++
                if (shouldFail) throw IOException("Offline")
                check(registerConnectingSession(fresh))
                return fresh
            }
        }
        MoshSshSideChannel(Session(), configuration(), factory, clockNanos = { 1_000_000_000L }).use { owner ->
            assertThrows(IOException::class.java) { owner.runBackgroundExec("cmd1", MoshExecLimits()) }
            assertEquals(1, opens)
            shouldFail = false
            owner.clearBackgroundReconnectCooldown()
            owner.runBackgroundExec("cmd2", MoshExecLimits()).use { assertEquals(0, it.exitStatus) }
            assertEquals(2, opens)
        }
    }

    @Test
    fun withLiveProjectSessionReusesActiveBackgroundReplacementInsteadOfOpeningAnotherSession() {
        var opens = 0
        var freshCloses = 0
        val fresh = object : MoshSshExecSession by Session() {
            override fun openExec(command: String): MoshExecChannel = FakeExecChannel()
            override fun close() { freshCloses++ }
        }
        val factory = factory(fresh, fresh, beforeOpen = { opens++ })
        MoshSshSideChannel(Session(), configuration(), factory).use { owner ->
            owner.runBackgroundExec("poll", MoshExecLimits()).close()
            assertEquals(1, opens)
            val result = owner.withLiveProjectSession { session ->
                assertSame(fresh, session)
                "ok"
            }
            assertEquals("ok", result)
            assertEquals("Live replacement must be reused without a second SSH handshake", 1, opens)
            assertEquals(0, freshCloses)
        }
        assertEquals(1, freshCloses)
    }

    private fun owner(
        original: MoshSshExecSession,
        fresh: MoshSshExecSession,
        pending: AutoCloseable,
        failure: Exception? = null,
    ) = MoshSshSideChannel(original, configuration(), factory(fresh, pending, failure))

    private fun factory(
        fresh: MoshSshExecSession,
        pending: AutoCloseable,
        failure: Exception? = null,
        beforeOpen: () -> Unit = {},
    ) = object : MoshSshExecSessionFactory {
        override suspend fun open(
            config: SshConnectionConfig,
            onPrompt: (HostIdentityPrompt) -> Unit,
            onKeyboardInteractiveChallenge: (KeyboardInteractiveChallenge) -> Unit,
            onRepositoryReady: (VerifyingHostKeyRepository) -> Unit,
            registerConnectingSession: (AutoCloseable) -> Boolean,
        ): MoshSshExecSession {
            beforeOpen()
            check(registerConnectingSession(pending))
            failure?.let { throw it }
            return fresh
        }
    }

    private fun configuration() = SshConnectionConfig(
        host = "example.test",
        port = 22,
        username = "user",
        authentication = SshAuthentication.StoredPassword { byteArrayOf(1) },
    )

    private fun disconnectedUploadSession() = object : MoshSshExecSession by Session() {
        override fun uploadPastedImage(fileName: String, source: InputStream): String =
            throw IOException("SSH disconnected before reading")
    }

    private class TrackedInput(private val closeFailure: IOException? = null) :
        ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
        var closes = 0
        override fun close() {
            closes++
            closeFailure?.let { throw it }
        }
    }

    private class Lease(private val failure: IOException? = null) : AutoCloseable {
        var closes = 0
        override fun close() {
            closes++
            failure?.let { throw it }
        }
    }

    private class FakeExecChannel : MoshExecChannel {
        override val stdout: InputStream = ByteArrayInputStream(ByteArray(0))
        override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
        override val isClosed: Boolean = true
        override val exitStatus: Int = 0
        override fun connect(timeoutMillis: Int) = Unit
        override fun close() = Unit
    }

    private class Session(private val closeFailure: IOException? = null) : MoshSshExecSession {
        override val numericAddress: InetAddress = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))
        var closes = 0
        override fun openExec(command: String): MoshExecChannel = throw IOException("SSH disconnected")
        override fun uploadPastedImage(fileName: String, source: InputStream): String = "/uploaded.png"
        override fun close() {
            closes++
            closeFailure?.let { throw it }
        }
    }

    private fun Throwable.failureTree(): Set<Throwable> = buildSet {
        fun visit(error: Throwable) {
            if (!add(error)) return
            error.suppressed.forEach(::visit)
        }
        visit(this@failureTree)
    }
}
