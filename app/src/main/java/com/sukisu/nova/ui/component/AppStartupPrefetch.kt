package com.sukisu.nova.ui.component

import android.content.Context
import com.sukisu.nova.ui.onboarding.AnnouncementRepository
import com.sukisu.nova.ui.onboarding.RemoteAnnouncement
import com.sukisu.nova.ui.util.module.LatestVersionInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Invisible backend warm-up started as early as possible in MainActivity.onCreate.
 *
 * Announcement and both update channels are fetched in parallel (never one
 * blocking the other), and every request has a hard UI deadline so a missing
 * network can never hold the app at the splash/agreement screen. Once the
 * state says ready, the gates only consume the cached result: no info -> pass
 * straight through; update/announcement available -> pop immediately.
 */
data class StartupBackendState(
    val announcementReady: Boolean = false,
    val announcement: RemoteAnnouncement? = null,
    val stableReady: Boolean = false,
    val stableCandidate: LatestVersionInfo? = null,
    val betaReady: Boolean = false,
    val betaCandidate: LatestVersionInfo? = null,
)

object AppStartupPrefetch {
    private const val FAST_DEADLINE_MS = 3000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(StartupBackendState())
    val state: StateFlow<StartupBackendState> = _state.asStateFlow()

    private var started = false

    private var updateGeneration = 0
    private var announcementGeneration = 0

    fun start(context: Context) {
        synchronized(this) {
            if (started) return
            started = true
        }
        refreshAll(context)
    }

    fun isStarted(): Boolean = synchronized(this) { started }

    /** Full warm-up (announcements + stable + beta) in parallel. */
    fun refreshAll(context: Context) {
        val app = context.applicationContext
        val (updateGen, announcementGen) = synchronized(this) {
            ++updateGeneration to ++announcementGeneration
        }
        scope.launch { fetchAnnouncement(app, announcementGen) }
        scope.launch { fetchUpdates(app, updateGen) }
    }

    /** Forces a fresh announcement fetch on every new Activity launch (even when the process stayed alive). */
    fun refreshAnnouncement(context: Context) {
        val app = context.applicationContext
        val gen = synchronized(this) { ++announcementGeneration }
        _state.update { it.copy(announcementReady = false) }
        scope.launch { fetchAnnouncement(app, gen) }
    }

    /** Silent foreground-resume refresh for update manifests only. */
    fun refreshUpdates(context: Context) {
        val app = context.applicationContext
        val gen = synchronized(this) { ++updateGeneration }
        scope.launch { fetchUpdates(app, gen) }
    }

    private suspend fun fetchAnnouncement(context: Context, gen: Int) {
        val announcement = withTimeoutOrNull(FAST_DEADLINE_MS) {
            runCatching { AnnouncementRepository.fetch(context) }.getOrNull()
        }
        if (gen != announcementGeneration) return
        _state.update { current ->
            current.copy(
                announcementReady = true,
                announcement = announcement ?: current.announcement,
            )
        }
    }

    private suspend fun fetchUpdates(context: Context, gen: Int) {
        val (stableResult, betaResult) = coroutineScope {
            val stable = async {
                withTimeoutOrNull(FAST_DEADLINE_MS) {
                    runCatching { AppUpdateChecker.check(betaChannel = false) }.getOrNull()
                }
            }
            val beta = async {
                withTimeoutOrNull(FAST_DEADLINE_MS) {
                    runCatching { AppUpdateChecker.check(betaChannel = true) }.getOrNull()
                }
            }
            stable.await() to beta.await()
        }
        if (gen != updateGeneration) return
        _state.update { current ->
            val nextStable = when {
                stableResult == null -> current.stableCandidate
                stableResult.isSuccess -> stableResult.getOrNull()
                else -> current.stableCandidate
            }
            val nextBeta = when {
                betaResult == null -> current.betaCandidate
                betaResult.isSuccess -> betaResult.getOrNull()
                else -> current.betaCandidate
            }
            current.copy(
                stableReady = true,
                stableCandidate = nextStable,
                betaReady = true,
                betaCandidate = nextBeta,
            )
        }
    }
}