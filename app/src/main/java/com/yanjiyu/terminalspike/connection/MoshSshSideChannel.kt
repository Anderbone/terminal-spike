package com.yanjiyu.terminalspike.connection

import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking

/**
 * Mosh can outlive its bootstrap TCP connection. Reloadable credentials let each attachment use a
 * short-lived authenticated connection if needed, without replaying terminal startup or a partially
 * read file.
 * User-requested project operations can also acquire a fresh connection before doing any work.
 * Background exec operations retain their existing owner.
 */
internal class MoshSshSideChannel(
    private val original: MoshSshExecSession,
    private val config: SshConnectionConfig,
    private val factory: MoshSshExecSessionFactory,
    private val clockNanos: () -> Long = System::nanoTime,
) : MoshSshExecSession by original {
    private val lock = Any()
    private val reconnectLock = Any()
    private var closed = false
    private val connecting = mutableSetOf<AutoCloseable>()
    private var backgroundReplacement: MoshSshExecSession? = null
    private var lastBackgroundReconnectFailureNanos = 0L
    private var hasBackgroundReconnectFailure = false

    override fun openBackgroundExec(command: String): MoshExecChannel {
        val current = synchronized(lock) {
            check(!closed) { "The Mosh session is closed." }
            backgroundReplacement ?: original
        }
        return try {
            current.openExec(command)
        } catch (error: Exception) {
            if (error is CancellationException || error is InterruptedException ||
                !config.authentication.canReloadForSideChannel()
            ) throw error
            val fresh = acquireBackgroundReplacement(failed = current, originalError = error)
            fresh.openExec(command)
        }
    }

    override fun runBackgroundExec(command: String, limits: MoshExecLimits): BoundedExecOutput {
        val current = synchronized(lock) {
            check(!closed) { "The Mosh session is closed." }
            backgroundReplacement ?: original
        }
        return try {
            readBoundedExecOutput(current.openExec(command), limits)
        } catch (error: Exception) {
            if (error is CancellationException || error is InterruptedException ||
                (error is MoshBootstrapException && error.failure == MoshBootstrapFailure.OUTPUT_LIMIT) ||
                !config.authentication.canReloadForSideChannel()
            ) throw error
            val fresh = acquireBackgroundReplacement(failed = current, originalError = error)
            readBoundedExecOutput(fresh.openExec(command), limits)
        }
    }

    override fun clearBackgroundReconnectCooldown() {
        synchronized(lock) {
            hasBackgroundReconnectFailure = false
            lastBackgroundReconnectFailureNanos = 0L
        }
    }

    private fun acquireBackgroundReplacement(
        failed: MoshSshExecSession,
        originalError: Exception,
    ): MoshSshExecSession {
        synchronized(reconnectLock) {
            synchronized(lock) {
                check(!closed) { "The Mosh session is closed." }
                val active = backgroundReplacement ?: original
                if (active !== failed) return active
                if (hasBackgroundReconnectFailure &&
                    clockNanos() - lastBackgroundReconnectFailureNanos < BACKGROUND_RECONNECT_COOLDOWN_NANOS
                ) {
                    throw originalError
                }
            }
            var pending: AutoCloseable? = null
            var opened: MoshSshExecSession? = null
            val installed = try {
                opened = runBlocking {
                    factory.open(
                        config = SshConnectionConfig(
                            host = config.host,
                            port = config.port,
                            username = config.username,
                            authentication = config.authentication,
                            keepaliveIntervalSeconds = config.keepaliveIntervalSeconds,
                        ),
                        onPrompt = { error("Reconnect the terminal to verify the SSH host identity.") },
                        onKeyboardInteractiveChallenge = {
                            error("Reconnect the terminal to answer the SSH authentication challenge.")
                        },
                        onRepositoryReady = {},
                        registerConnectingSession = { resource ->
                            synchronized(lock) {
                                if (closed) false else {
                                    pending = resource
                                    connecting.add(resource)
                                    true
                                }
                            }
                        },
                    )
                }
                val fresh = checkNotNull(opened) { "The Mosh SSH connection was cancelled." }
                val stale = synchronized(lock) {
                    pending?.let(connecting::remove)
                    if (closed) {
                        fresh
                    } else {
                        hasBackgroundReconnectFailure = false
                        val previous = backgroundReplacement
                        backgroundReplacement = fresh
                        previous
                    }
                }
                stale?.let { runCatching { it.close() } }
                synchronized(lock) { check(!closed) { "The Mosh session is closed." } }
                fresh
            } catch (error: Exception) {
                val registered = synchronized(lock) {
                    hasBackgroundReconnectFailure = true
                    lastBackgroundReconnectFailureNanos = clockNanos()
                    pending?.also(connecting::remove)
                }
                if (registered === opened) {
                    runCatching { opened?.close() }
                } else {
                    runCatching { registered?.close() }
                    runCatching { opened?.close() }
                }
                throw error
            }
            return installed
        }
    }

    override fun <T> withLiveProjectSession(operation: (MoshSshExecSession) -> T): T {
        val active = synchronized(lock) {
            check(!closed) { "The Mosh session is closed." }
            backgroundReplacement ?: original
        }
        try {
            // Only this harmless probe may be retried. Never replay workspace creation after
            // a lost response: the host may already have applied it.
            readBoundedExecOutput(active.openExec("/bin/sh -c :"), PROJECT_PROBE_LIMITS).use {
                check(it.exitStatus == 0) { "The SSH side channel is unavailable." }
            }
        } catch (error: Exception) {
            if (error is CancellationException || error is InterruptedException ||
                !config.authentication.canReloadForSideChannel()
            ) throw error
            return withFreshSession(operation)
        }
        synchronized(lock) { check(!closed) { "The Mosh session is closed." } }
        return operation(active)
    }

    override fun uploadPastedImage(fileName: String, source: InputStream): String {
        synchronized(lock) { check(!closed) { "The Mosh session is closed." } }
        // Keep healthy connections (including one-time host trust) working. A failed attempt
        // may only fall back before it reads the file; the caller still owns the source stream.
        var readStarted = false
        val borrowed = object : FilterInputStream(source) {
            override fun read(): Int {
                readStarted = true
                return `in`.read()
            }

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (length > 0) readStarted = true
                return `in`.read(bytes, offset, length)
            }

            override fun close() = Unit
        }
        try {
            return original.uploadPastedImage(fileName, borrowed)
        } catch (error: Exception) {
            if (error is CancellationException || error is InterruptedException || readStarted ||
                !config.authentication.canReloadForSideChannel()
            ) throw error
        }
        return withFreshSession { it.uploadPastedImage(fileName, borrowed) }
    }

    private fun <T> withFreshSession(operation: (MoshSshExecSession) -> T): T {
        // No forwarding listeners, startup commands, or session selection on this connection.
        val reconnectConfig = SshConnectionConfig(
            host = config.host,
            port = config.port,
            username = config.username,
            authentication = config.authentication,
            keepaliveIntervalSeconds = config.keepaliveIntervalSeconds,
        )
        var session: MoshSshExecSession? = null
        var pending: AutoCloseable? = null
        return AutoCloseable {
            // Remove tracking before close: a failing close must not retain the lease until Mosh ends.
            val registered = synchronized(lock) {
                pending?.also(connecting::remove)
            }
            if (registered === session) {
                session?.close()
            } else {
                // These may wrap the same transport, but each independently returned handle owns
                // its cleanup. use preserves the primary failure and attempts both closes.
                registered.use { session?.close() }
            }
        }.use {
            session = runBlocking {
                factory.open(
                    config = reconnectConfig,
                    // Side-channel work must never silently accept a new host key or
                    // wait for an interactive prompt that the terminal does not own.
                    onPrompt = { error("Reconnect the terminal to verify the SSH host identity.") },
                    onKeyboardInteractiveChallenge = {
                        error("Reconnect the terminal to answer the SSH authentication challenge.")
                    },
                    onRepositoryReady = {},
                    registerConnectingSession = { resource ->
                        synchronized(lock) {
                            if (closed) false else {
                                pending = resource
                                connecting.add(resource)
                                true
                            }
                        }
                    },
                )
            }
            val fresh = checkNotNull(session) { "The Mosh SSH connection was cancelled." }
            synchronized(lock) { check(!closed) { "The Mosh session is closed." } }
            operation(fresh)
        }
    }

    override fun close() {
        val (pending, replacement) = synchronized(lock) {
            if (closed) return
            closed = true
            connecting.toList().also { connecting.clear() } to
                backgroundReplacement.also { backgroundReplacement = null }
        }
        try {
            pending.forEach { runCatching { it.close() } }
            replacement?.let { runCatching { it.close() } }
        } finally {
            original.close()
        }
    }

    private companion object {
        const val BACKGROUND_RECONNECT_COOLDOWN_NANOS = 5_000_000_000L
        val PROJECT_PROBE_LIMITS = MoshExecLimits(
            channelConnectTimeoutMillis = 5_000,
            totalTimeoutMillis = 5_000,
            maximumOutputBytes = 1_024,
        )
    }
}

private fun SshAuthentication.canReloadForSideChannel(): Boolean = when (this) {
    is SshAuthentication.StoredPassword,
    is SshAuthentication.KeyboardInteractive.ReusableResponse,
    -> true
    is SshAuthentication.PrivateKey -> passphrase == null
    is SshAuthentication.Password,
    is SshAuthentication.KeyboardInteractive.SessionOnly,
    -> false
}
