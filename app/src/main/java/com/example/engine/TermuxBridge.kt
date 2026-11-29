package com.example.engine

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.model.DiagnosticCheckState
import com.example.model.TermuxDiagnosticItem
import com.example.model.TermuxEnvironmentStatus
import com.example.model.TermuxErrorCode
import com.example.security.TermuxSecurityPolicy
import com.example.service.TermuxResultReceiver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class TermuxCommandOutput(
    val executed: Boolean,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val errorCode: TermuxErrorCode = TermuxErrorCode.NONE,
    val errorMessage: String? = null,
    val recoveryAction: String? = null,
    val durationMs: Long = 0L,
    val stdoutOriginalLength: Int? = null,
    val stderrOriginalLength: Int? = null
) {
    val stdoutTruncated: Boolean
        get() = stdoutOriginalLength != null && stdoutOriginalLength > stdout.length
}

/**
 * Transport interface for dispatching official Termux RUN_COMMAND intents and receiving real callbacks.
 * Production builds use AndroidTermuxCommandTransport; tests can inject deterministic transports.
 */
interface TermuxCommandTransport {
    suspend fun execute(
        executablePath: String,
        arguments: List<String>,
        workDir: String,
        background: Boolean,
        label: String,
        description: String,
        timeoutMs: Long
    ): TermuxCommandOutput
}

class AndroidTermuxCommandTransport(private val context: Context) : TermuxCommandTransport {

    override suspend fun execute(
        executablePath: String,
        arguments: List<String>,
        workDir: String,
        background: Boolean,
        label: String,
        description: String,
        timeoutMs: Long
    ): TermuxCommandOutput {
        val startMs = System.currentTimeMillis()
        val requestId = UUID.randomUUID().toString()
        val requestCode = requestCounter.incrementAndGet()
        val deferred = CompletableDeferred<TermuxCommandOutput>()
        pendingRequests[requestId] = deferred

        // Explicit BroadcastReceiver intent ensures Android 12–16 FLAG_MUTABLE security compliance
        // while allowing Termux RunCommandService to attach the official "result" Bundle.
        val resultIntent = Intent(context, TermuxResultReceiver::class.java).apply {
            putExtra(TermuxConstants.EXTRA_REQUEST_ID, requestId)
        }
        val pendingFlags = PendingIntent.FLAG_ONE_SHOT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            resultIntent,
            pendingFlags
        )

        val runIntent = Intent(TermuxConstants.ACTION_RUN_COMMAND).apply {
            setClassName(TermuxConstants.TERMUX_PACKAGE_NAME, TermuxConstants.RUN_COMMAND_SERVICE_NAME)
            putExtra(TermuxConstants.EXTRA_COMMAND_PATH, executablePath)
            putExtra(TermuxConstants.EXTRA_ARGUMENTS, arguments.toTypedArray())
            putExtra(TermuxConstants.EXTRA_WORKDIR, workDir)
            putExtra(TermuxConstants.EXTRA_BACKGROUND, background)
            putExtra(TermuxConstants.EXTRA_SESSION_ACTION, "0")
            putExtra(TermuxConstants.EXTRA_COMMAND_LABEL, label)
            putExtra(TermuxConstants.EXTRA_COMMAND_DESCRIPTION, description)
            putExtra(TermuxConstants.EXTRA_PENDING_INTENT, pendingIntent)
        }

        val dispatchFailure: TermuxCommandOutput? = try {
            val component = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(runIntent)
            } else {
                context.startService(runIntent)
            }
            if (component == null) {
                TermuxCommandOutput(
                    executed = false,
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    errorCode = TermuxErrorCode.TERMUX_SERVICE_UNAVAILABLE,
                    errorMessage = "Android could not resolve or start ${TermuxConstants.RUN_COMMAND_SERVICE_NAME}.",
                    recoveryAction = "Ensure Termux v0.118+ from F-Droid is installed and has been opened at least once.",
                    durationMs = System.currentTimeMillis() - startMs
                )
            } else {
                null
            }
        } catch (se: SecurityException) {
            TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING,
                errorMessage = "SecurityException invoking Termux: ${se.message ?: "RUN_COMMAND permission denied."}",
                recoveryAction = "Grant 'Run commands in Termux environment' in LoopCast App Info -> Permissions -> Additional permissions.",
                durationMs = System.currentTimeMillis() - startMs
            )
        } catch (anfe: ActivityNotFoundException) {
            TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.TERMUX_SERVICE_UNAVAILABLE,
                errorMessage = "Termux RunCommandService was not found: ${anfe.message}",
                recoveryAction = "Install the latest official Termux build from F-Droid (v0.118+).",
                durationMs = System.currentTimeMillis() - startMs
            )
        } catch (ise: IllegalStateException) {
            TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.TERMUX_SERVICE_UNAVAILABLE,
                errorMessage = "Android blocked starting Termux service in background: ${ise.message}",
                recoveryAction = "Keep LoopCast in the foreground when verifying and disable battery optimization for Termux.",
                durationMs = System.currentTimeMillis() - startMs
            )
        } catch (t: Throwable) {
            TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.TERMUX_SERVICE_UNAVAILABLE,
                errorMessage = "Failed to launch Termux RunCommandService: ${t.message ?: t::class.java.simpleName}",
                recoveryAction = "Open Termux once, verify allow-external-apps = true, and retry.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        if (dispatchFailure != null) {
            pendingRequests.remove(requestId)
            return dispatchFailure
        }

        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pendingRequests.remove(requestId)
        val elapsed = System.currentTimeMillis() - startMs

        if (result == null) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.COMMAND_TIMEOUT,
                errorMessage = "Timed out after ${timeoutMs / 1000}s waiting for Termux RUN_COMMAND response.",
                recoveryAction = "Most common cause: 'allow-external-apps = true' is missing or disabled in ~/.termux/termux.properties, or Termux has not reloaded settings. Run the fix command in Termux, execute 'termux-reload-settings', and disable battery optimization for Termux.",
                durationMs = elapsed
            )
        }

        return result.copy(durationMs = elapsed)
    }

    companion object {
        private val requestCounter = AtomicInteger(1000)
        private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<TermuxCommandOutput>>()

        fun deliverResult(
            requestId: String,
            exitCode: Int,
            stdout: String,
            stderr: String,
            errCode: Int,
            errMsg: String,
            stdoutOriginalLength: Int? = null,
            stderrOriginalLength: Int? = null
        ) {
            val deferred = pendingRequests.remove(requestId) ?: return
            val internalOk = TermuxResultReceiver.isInternalSuccess(errCode, errMsg)
            val classifiedError = classifyTermuxError(internalOk, exitCode, stderr, errMsg)
            deferred.complete(
                TermuxCommandOutput(
                    executed = internalOk,
                    exitCode = exitCode,
                    stdout = stdout,
                    stderr = stderr,
                    errorCode = classifiedError.first,
                    errorMessage = if (!internalOk) {
                        errMsg.ifBlank { "Termux internal error (code $errCode)." }
                    } else if (exitCode != 0) {
                        extractReadableStderrSummary(stderr)
                            ?: "Command exited with code $exitCode."
                    } else {
                        null
                    },
                    recoveryAction = classifiedError.second,
                    stdoutOriginalLength = stdoutOriginalLength,
                    stderrOriginalLength = stderrOriginalLength
                )
            )
        }

        private fun extractReadableStderrSummary(stderr: String): String? {
            val lines = stderr.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.isEmpty()) return null
            lines.lastOrNull { it.startsWith("BRIDGE_ERROR:", ignoreCase = true) }?.let { return it }
            lines.lastOrNull { it.startsWith("ERROR:", ignoreCase = true) }?.let { return it }
            val excType = lines.firstOrNull { it.startsWith("ExceptionType:") }?.substringAfter("ExceptionType:")?.trim()
            val excMsg = lines.firstOrNull { it.startsWith("ExceptionMessage:") }?.substringAfter("ExceptionMessage:")?.trim()
            if (!excType.isNullOrBlank() && !excMsg.isNullOrBlank()) {
                return "$excType: $excMsg"
            }
            return lines.lastOrNull { line ->
                !line.startsWith("Traceback (most recent call last)", ignoreCase = true) &&
                    !line.startsWith("File \"") &&
                    !line.all { c -> c == '^' || c == '~' || c == ' ' }
            } ?: lines.first()
        }

        private fun classifyTermuxError(
            internalOk: Boolean,
            exitCode: Int,
            stderr: String,
            errMsg: String
        ): Pair<TermuxErrorCode, String?> {
            val combined = "$errMsg\n$stderr".lowercase()
            return when {
                combined.contains("allow-external-apps") || combined.contains("external apps") ->
                    TermuxErrorCode.EXTERNAL_APPS_DISABLED to
                        "Open Termux, set 'allow-external-apps = true' in ~/.termux/termux.properties, then run 'termux-reload-settings'."
                combined.contains("permission") && combined.contains("run_command") ->
                    TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING to
                        "Grant 'Run commands in Termux environment' in Android App Info -> Permissions -> Additional permissions."
                combined.contains("mediacodec") || combined.contains("cannot create mediacodec") ->
                    TermuxErrorCode.COMMAND_EXECUTION_FAILED to
                        "Hardware MediaCodec encoder failed inside Termux CLI. LoopCast will fall back to Software (libx264), or switch Video Encoder to Software in Stream Profile."
                combined.contains("permission denied") ->
                    TermuxErrorCode.COMMAND_EXECUTION_FAILED to
                        "FFmpeg could not open the input path in Termux. LoopCast now stages media directly into Termux's workspace (~loopcast/media) — tap Refresh/Re-import if the file was moved."
                !internalOk ->
                    TermuxErrorCode.TERMUX_SERVICE_UNAVAILABLE to
                        "Verify Termux v0.118+ from F-Droid is installed, open Termux once, and ensure the requested executable exists."
                exitCode != 0 ->
                    TermuxErrorCode.COMMAND_EXECUTION_FAILED to
                        "Inspect the command output in Engine Logs and verify the required Termux package is installed."
                else -> TermuxErrorCode.NONE to null
            }
        }
    }
}

/**
 * Production Termux RUN_COMMAND integration bridge.
 * Performs real 10-point environment verification, enforces TermuxSecurityPolicy + explicit consent,
 * verifies executable paths before execution, and never simulates or hardcodes success.
 */
class TermuxBridge(
    private val permissionManager: TermuxPermissionManager,
    private val transport: TermuxCommandTransport,
    private val consentProvider: () -> Boolean = { false }
) {
    constructor(
        context: Context,
        consentProvider: () -> Boolean = { false }
    ) : this(
        permissionManager = TermuxPermissionManager(context),
        transport = AndroidTermuxCommandTransport(context),
        consentProvider = consentProvider
    )

    private val verifiedBinaries = ConcurrentHashMap<String, Boolean>()

    fun inspectPermissionSnapshot(
        hasRequestedOnce: Boolean = false,
        shouldShowRationale: Boolean = false
    ): TermuxPermissionSnapshot = permissionManager.inspect(hasRequestedOnce, shouldShowRationale)

    fun isTermuxInstalled(): Boolean = permissionManager.inspect().termuxInstalled

    fun hasRunCommandPermission(): Boolean = permissionManager.inspect().permissionGranted

    /**
     * Quick synchronous refresh of Termux installation and RUN_COMMAND permission state
     * (used immediately on Activity ON_RESUME when returning from Android Settings).
     */
    fun buildQuickPermissionRefreshStatus(
        previous: TermuxEnvironmentStatus,
        userConsentGranted: Boolean,
        hasRequestedOnce: Boolean,
        shouldShowRationale: Boolean
    ): TermuxEnvironmentStatus {
        val snap = permissionManager.inspect(hasRequestedOnce, shouldShowRationale)
        val canProceed = snap.permissionGranted && snap.isTermuxCompatible && userConsentGranted
        if (!canProceed) {
            return buildBlockedStatus(snap, userConsentGranted)
        }
        // Keep existing verified binary results only if permission remained granted; otherwise require re-verify
        val updatedChecks = if (previous.checks.isEmpty() || !previous.runCommandPermissionGranted) {
            buildPendingVerificationChecks(snap, userConsentGranted, inProgress = false)
        } else {
            previous.checks
        }
        return previous.copy(
            termuxInstalled = snap.termuxInstalled,
            termuxVersionName = snap.termuxVersionName,
            termuxCompatible = snap.isTermuxCompatible,
            permissionDeclaredInApk = snap.permissionDeclaredInApk,
            permissionDefinedByTermux = snap.permissionDefinedByTermux,
            runCommandPermissionGranted = snap.permissionGranted,
            permissionState = snap.state,
            userConsentGranted = userConsentGranted,
            checks = updatedChecks,
            diagnosticMessage = if (previous.communicationVerified) {
                previous.diagnosticMessage
            } else {
                "Permission verified. Tap Verify Now to run real Termux environment & binary checks."
            }
        )
    }

    fun buildInProgressStatus(
        userConsentGranted: Boolean,
        hasRequestedOnce: Boolean,
        shouldShowRationale: Boolean
    ): TermuxEnvironmentStatus {
        val snap = permissionManager.inspect(hasRequestedOnce, shouldShowRationale)
        return TermuxEnvironmentStatus(
            termuxInstalled = snap.termuxInstalled,
            termuxVersionName = snap.termuxVersionName,
            termuxCompatible = snap.isTermuxCompatible,
            permissionDeclaredInApk = snap.permissionDeclaredInApk,
            permissionDefinedByTermux = snap.permissionDefinedByTermux,
            runCommandPermissionGranted = snap.permissionGranted,
            permissionState = snap.state,
            userConsentGranted = userConsentGranted,
            checks = buildPendingVerificationChecks(snap, userConsentGranted, inProgress = true),
            isVerifying = true,
            lastCheckedAt = System.currentTimeMillis(),
            diagnosticMessage = "Running real Termux RUN_COMMAND verification checks..."
        )
    }

    /**
     * Executes an allowlisted Termux binary using official RUN_COMMAND argument arrays.
     * Enforces explicit user consent, path validation, and optional executable existence pre-check.
     */
    suspend fun runExecutable(
        executablePath: String,
        arguments: List<String>,
        workDir: String = TermuxConstants.TERMUX_HOME,
        background: Boolean = true,
        timeoutMs: Long = 15_000L,
        label: String = "LoopCast Command",
        description: String = "Approved LoopCast Studio operation",
        verifyBinaryExistsFirst: Boolean = true
    ): TermuxCommandOutput {
        val snap = permissionManager.inspect()
        if (!snap.permissionDeclaredInApk) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.PERMISSION_NOT_DECLARED_IN_APK,
                errorMessage = snap.summary,
                recoveryAction = snap.recoveryAction
            )
        }
        if (!snap.termuxInstalled) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.TERMUX_NOT_INSTALLED,
                errorMessage = snap.summary,
                recoveryAction = snap.recoveryAction
            )
        }
        if (!snap.isTermuxCompatible) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.TERMUX_INCOMPATIBLE,
                errorMessage = snap.summary,
                recoveryAction = snap.recoveryAction
            )
        }
        if (!snap.permissionGranted) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING,
                errorMessage = snap.summary,
                recoveryAction = snap.recoveryAction
            )
        }

        val consent = consentProvider()
        val policyCheck = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = executablePath,
            arguments = arguments,
            workDir = workDir,
            userConsentGranted = consent,
            isInternalDiagnosticScript = false
        )
        if (policyCheck is TermuxSecurityPolicy.ValidationResult.Rejected) {
            val code = if (!consent) TermuxErrorCode.USER_CONSENT_REQUIRED else TermuxErrorCode.COMMAND_EXECUTION_FAILED
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = code,
                errorMessage = policyCheck.reason,
                recoveryAction = if (!consent) {
                    "Enable 'Authorize Termux Command Execution' in Mobile Processing Engine Setup."
                } else {
                    "Verify the requested file paths and operation parameters."
                }
            )
        }

        // Pre-verify executable path exists in Termux before dispatching operational command
        if (verifyBinaryExistsFirst && verifiedBinaries[executablePath] != true) {
            val exists = checkExecutablePathExists(executablePath, consent)
            if (!exists.first) {
                return exists.second
            }
            verifiedBinaries[executablePath] = true
        }

        return transport.execute(
            executablePath = executablePath,
            arguments = arguments,
            workDir = workDir,
            background = background,
            label = label,
            description = description,
            timeoutMs = timeoutMs
        )
    }

    /**
     * Extracts complete, untruncated yt-dlp metadata via `--dump-single-json` inside Termux.
     *
     * Why this avoids Binder truncation:
     * Termux's PendingIntent ResultSender caps returned stdout at ~100 KB to prevent Android
     * TransactionTooLargeException, which previously truncated YouTube's multi-megabyte
     * `automatic_captions` / `subtitles` JSON mid-stream and caused JSON parsing failures.
     *
     * When Python is present in Termux, LoopCast runs a strictly static, allowlisted Python
     * extractor that invokes `yt-dlp --dump-single-json --no-playlist --no-warnings -- <url>`
     * with strictly separated stdout/stderr pipes (`shell=False`), reads 100% of stdout in
     * native Termux memory, validates complete JSON, preserves all metadata/formats/caption
     * track listings, strips megabytes of signed `timedtext` URLs, and returns compact,
     * complete, validated JSON well within the IPC limit.
     *
     * If Python is absent, falls back cleanly to direct `yt-dlp --dump-single-json` while
     * propagating `stdoutOriginalLength` so truncated payloads are explicitly detected.
     */
    suspend fun probeYtDlpMetadata(
        url: String,
        timeoutMs: Long = 35_000L
    ): TermuxCommandOutput {
        if (!com.example.security.InputValidator.isValidDownloadUrl(url)) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.COMMAND_EXECUTION_FAILED,
                errorMessage = "Invalid URL. Only http:// and https:// URLs are permitted."
            )
        }

        val snap = permissionManager.inspect()
        if (!snap.permissionDeclaredInApk) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.PERMISSION_NOT_DECLARED_IN_APK,
                errorMessage = snap.summary,
                recoveryAction = snap.recoveryAction
            )
        }
        if (!snap.termuxInstalled) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.TERMUX_NOT_INSTALLED,
                errorMessage = snap.summary,
                recoveryAction = snap.recoveryAction
            )
        }
        if (!snap.isTermuxCompatible) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.TERMUX_INCOMPATIBLE,
                errorMessage = snap.summary,
                recoveryAction = snap.recoveryAction
            )
        }
        if (!snap.permissionGranted) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING,
                errorMessage = snap.summary,
                recoveryAction = snap.recoveryAction
            )
        }

        val consent = consentProvider()
        if (!consent) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.USER_CONSENT_REQUIRED,
                errorMessage = "Explicit user consent is required before LoopCast can execute commands in Termux.",
                recoveryAction = "Enable 'Authorize Termux Command Execution' in Mobile Processing Engine Setup."
            )
        }

        // Verify yt-dlp binary exists first
        if (verifiedBinaries[TermuxConstants.YT_DLP_PATH] != true) {
            val ytdlpExists = checkExecutablePathExists(TermuxConstants.YT_DLP_PATH, consent)
            if (!ytdlpExists.first) return ytdlpExists.second
            verifiedBinaries[TermuxConstants.YT_DLP_PATH] = true
        }

        // Check whether Termux Python is available for untruncated in-process JSON extraction
        val pythonAvailable = if (verifiedBinaries[TermuxConstants.PYTHON_PATH] == true) {
            true
        } else {
            val check = checkExecutablePathExists(TermuxConstants.PYTHON_PATH, consent)
            if (check.first) {
                verifiedBinaries[TermuxConstants.PYTHON_PATH] = true
                true
            } else {
                false
            }
        }

        if (pythonAvailable) {
            val pyArgs = listOf(
                "-c",
                STATIC_YTDLP_METADATA_PROBE_PY,
                TermuxConstants.YT_DLP_PATH,
                url
            )
            val policyCheck = TermuxSecurityPolicy.validateApprovedCommand(
                executablePath = TermuxConstants.PYTHON_PATH,
                arguments = pyArgs,
                workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
                userConsentGranted = consent,
                isInternalMetadataProbe = true
            )
            if (policyCheck is TermuxSecurityPolicy.ValidationResult.Rejected) {
                return TermuxCommandOutput(
                    executed = false,
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    errorCode = TermuxErrorCode.COMMAND_EXECUTION_FAILED,
                    errorMessage = policyCheck.reason
                )
            }
            return transport.execute(
                executablePath = TermuxConstants.PYTHON_PATH,
                arguments = pyArgs,
                workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
                background = true,
                label = "Probe Media URL",
                description = "Extract complete yt-dlp metadata via --dump-single-json",
                timeoutMs = timeoutMs
            )
        }

        // Fallback when Python is not installed: run yt-dlp directly with strict truncation tracking
        return runExecutable(
            executablePath = TermuxConstants.YT_DLP_PATH,
            arguments = listOf("--dump-single-json", "--no-playlist", "--no-warnings", "--", url),
            workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
            timeoutMs = timeoutMs,
            label = "Probe Media URL",
            description = "Inspect media formats via Termux yt-dlp",
            verifyBinaryExistsFirst = false
        )
    }

    /**
     * Executes a real yt-dlp download inside Termux and streams progress + verified final media
     * bytes directly to LoopCast's authenticated loopback TermuxDownloadBridgeServer.
     */
    suspend fun executeDownloadWithBridge(
        taskId: String,
        plan: com.example.model.ResolvedDownloadPlan,
        bridgeBaseUrl: String,
        bearerToken: String,
        timeoutMs: Long = 3_600_000L
    ): TermuxCommandOutput {
        val snap = permissionManager.inspect()
        if (!snap.permissionDeclaredInApk) {
            return TermuxCommandOutput(false, -1, "", "", TermuxErrorCode.PERMISSION_NOT_DECLARED_IN_APK, snap.summary, snap.recoveryAction)
        }
        if (!snap.termuxInstalled) {
            return TermuxCommandOutput(false, -1, "", "", TermuxErrorCode.TERMUX_NOT_INSTALLED, snap.summary, snap.recoveryAction)
        }
        if (!snap.isTermuxCompatible) {
            return TermuxCommandOutput(false, -1, "", "", TermuxErrorCode.TERMUX_INCOMPATIBLE, snap.summary, snap.recoveryAction)
        }
        if (!snap.permissionGranted) {
            return TermuxCommandOutput(false, -1, "", "", TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING, snap.summary, snap.recoveryAction)
        }
        val consent = consentProvider()
        if (!consent) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.USER_CONSENT_REQUIRED,
                errorMessage = "Explicit user consent is required before LoopCast can execute downloads in Termux.",
                recoveryAction = "Enable 'Authorize Termux Command Execution' in Mobile Processing Engine Setup."
            )
        }

        // Verify required binaries exist (yt-dlp + python, and ffmpeg if merge/convert is required)
        val requiredBins = buildList {
            add(TermuxConstants.YT_DLP_PATH)
            add(TermuxConstants.PYTHON_PATH)
            if (plan.requiresFfmpeg) add(TermuxConstants.FFMPEG_PATH)
        }
        for (bin in requiredBins) {
            if (verifiedBinaries[bin] != true) {
                val check = checkExecutablePathExists(bin, consent)
                if (!check.first) return check.second
                verifiedBinaries[bin] = true
            }
        }

        val safeTaskId = TermuxDownloadBridgeServer.sanitizeTaskId(taskId)
        val safeTitle = plan.title.replace("\u0000", "").replace("\n", " ").replace("\r", " ").trim().take(220)
        val workerArgs = listOf(
            "-c",
            STATIC_YTDLP_DOWNLOAD_WORKER_PY,
            TermuxConstants.YT_DLP_PATH,
            safeTaskId,
            bridgeBaseUrl,
            bearerToken,
            plan.url,
            plan.ytDlpFormatSelector,
            plan.mode.name,
            plan.mergeOutputFormat.orEmpty().lowercase(),
            plan.extractAudioFormat?.extension.orEmpty().lowercase(),
            safeTitle
        )

        val policy = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = workerArgs,
            workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
            userConsentGranted = consent,
            isInternalDownloadWorker = true
        )
        if (policy is TermuxSecurityPolicy.ValidationResult.Rejected) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.COMMAND_EXECUTION_FAILED,
                errorMessage = policy.reason
            )
        }

        return transport.execute(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = workerArgs,
            workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
            background = true,
            label = "LoopCast Download",
            description = "Download media via Termux yt-dlp and transfer to LoopCast Personal Media Library",
            timeoutMs = timeoutMs
        )
    }

    /**
     * Stages a LoopCast-owned media file or playlist manifest into Termux's private writable
     * `~/loopcast/media/` workspace over the authenticated 127.0.0.1 loopback bridge.
     *
     * Avoids Android 11+ Scoped Storage EACCES (`Permission denied`) when Termux FFmpeg reads
     * SAF-imported files, `filesDir/loopcast_personal_library` downloads, or `.ffconcat` playlists,
     * without requiring extra Android storage permissions.
     */
    suspend fun stageMediaToTermux(
        registration: OutboundMediaRegistration,
        timeoutMs: Long = 180_000L
    ): TermuxCommandOutput {
        val preflightError = checkOperationalPrerequisites()
        if (preflightError != null) return preflightError

        val consent = consentProvider()
        if (!consent) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.USER_CONSENT_REQUIRED,
                errorMessage = "Explicit user consent is required before staging media into Termux.",
                recoveryAction = "Enable 'Authorize Termux Command Execution' in Mobile Processing Engine Setup."
            )
        }

        if (verifiedBinaries[TermuxConstants.PYTHON_PATH] != true) {
            val check = checkExecutablePathExists(TermuxConstants.PYTHON_PATH, consent)
            if (!check.first) return check.second
            verifiedBinaries[TermuxConstants.PYTHON_PATH] = true
        }

        val safeDestName = registration.targetFileName
            .replace(Regex("[^A-Za-z0-9._()-]"), "_")
            .replace("..", "_")
            .take(180)
            .ifBlank { "staged_media.mp4" }

        val stagerArgs = listOf(
            "-c",
            STATIC_MEDIA_STAGE_WORKER_PY,
            registration.bridgeBaseUrl,
            registration.bearerToken,
            registration.mediaKey,
            safeDestName,
            registration.expectedSizeBytes.toString()
        )

        val policy = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = stagerArgs,
            workDir = TermuxConstants.LOOPCAST_MEDIA_DIR,
            userConsentGranted = consent,
            isInternalMediaStager = true
        )
        if (policy is TermuxSecurityPolicy.ValidationResult.Rejected) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.COMMAND_EXECUTION_FAILED,
                errorMessage = policy.reason
            )
        }

        return transport.execute(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = stagerArgs,
            workDir = TermuxConstants.LOOPCAST_MEDIA_DIR,
            background = true,
            label = "Stage Media for Termux",
            description = "Transfer media file to Termux ~/loopcast/media workspace",
            timeoutMs = timeoutMs
        )
    }

    /**
     * Launches a continuous Termux FFmpeg live stream in a detached session (`start_new_session=True`),
     * verifies startup health for ~2.2 seconds, and returns immediately once FFmpeg is actively
     * streaming (or returns FFmpeg's real stderr if startup fails) so `RUN_COMMAND` never times out.
     */
    suspend fun launchDetachedStream(
        taskId: String,
        ffmpegArgsWithoutBinary: List<String>,
        timeoutMs: Long = 20_000L
    ): TermuxCommandOutput {
        val preflightError = checkOperationalPrerequisites()
        if (preflightError != null) return preflightError

        val consent = consentProvider()
        if (!consent) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.USER_CONSENT_REQUIRED,
                errorMessage = "Explicit user consent is required before starting a Termux live stream.",
                recoveryAction = "Enable 'Authorize Termux Command Execution' in Mobile Processing Engine Setup."
            )
        }

        for (bin in listOf(TermuxConstants.PYTHON_PATH, TermuxConstants.FFMPEG_PATH)) {
            if (verifiedBinaries[bin] != true) {
                val check = checkExecutablePathExists(bin, consent)
                if (!check.first) return check.second
                verifiedBinaries[bin] = true
            }
        }

        val safeTaskId = TermuxDownloadBridgeServer.sanitizeTaskId(taskId)
        val launcherArgs = listOf(
            "-c",
            STATIC_STREAM_LAUNCHER_PY,
            safeTaskId,
            TermuxConstants.FFMPEG_PATH
        ) + ffmpegArgsWithoutBinary

        val policy = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = launcherArgs,
            workDir = TermuxConstants.LOOPCAST_ROOT_DIR,
            userConsentGranted = consent,
            isInternalStreamLauncher = true
        )
        if (policy is TermuxSecurityPolicy.ValidationResult.Rejected) {
            return TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.COMMAND_EXECUTION_FAILED,
                errorMessage = policy.reason
            )
        }

        return transport.execute(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = launcherArgs,
            workDir = TermuxConstants.LOOPCAST_ROOT_DIR,
            background = true,
            label = "LoopCast Live Stream",
            description = "Start detached FFmpeg RTMP/RTMPS broadcast pipeline",
            timeoutMs = timeoutMs
        )
    }

    /**
     * Gracefully stops the detached LoopCast FFmpeg stream tracked in `~/loopcast/active_stream.pid`,
     * falling back to `pkill -INT ffmpeg` if Python or the PID file is unavailable.
     */
    suspend fun stopDetachedStream(timeoutMs: Long = 8_000L): TermuxCommandOutput {
        val preflightError = checkOperationalPrerequisites()
        if (preflightError != null) return preflightError

        val consent = consentProvider()
        if (verifiedBinaries[TermuxConstants.PYTHON_PATH] == true ||
            checkExecutablePathExists(TermuxConstants.PYTHON_PATH, consent).first
        ) {
            val stopArgs = listOf("-c", STATIC_STREAM_STOP_PY)
            val policy = TermuxSecurityPolicy.validateApprovedCommand(
                executablePath = TermuxConstants.PYTHON_PATH,
                arguments = stopArgs,
                workDir = TermuxConstants.LOOPCAST_ROOT_DIR,
                userConsentGranted = consent,
                isInternalStreamStopper = true
            )
            if (policy is TermuxSecurityPolicy.ValidationResult.Valid) {
                val res = transport.execute(
                    executablePath = TermuxConstants.PYTHON_PATH,
                    arguments = stopArgs,
                    workDir = TermuxConstants.LOOPCAST_ROOT_DIR,
                    background = true,
                    label = "Stop Stream",
                    description = "Gracefully stop LoopCast detached FFmpeg stream",
                    timeoutMs = timeoutMs
                )
                if (res.executed && res.exitCode == 0) return res
            }
        }

        return runExecutable(
            executablePath = TermuxConstants.PKILL_PATH,
            arguments = listOf("-INT", "ffmpeg"),
            timeoutMs = timeoutMs,
            label = "Stop Stream",
            description = "Gracefully stop LoopCast FFmpeg process",
            verifyBinaryExistsFirst = false
        )
    }

    private fun checkOperationalPrerequisites(): TermuxCommandOutput? {
        val snap = permissionManager.inspect()
        return when {
            !snap.permissionDeclaredInApk -> TermuxCommandOutput(false, -1, "", "", TermuxErrorCode.PERMISSION_NOT_DECLARED_IN_APK, snap.summary, snap.recoveryAction)
            !snap.termuxInstalled -> TermuxCommandOutput(false, -1, "", "", TermuxErrorCode.TERMUX_NOT_INSTALLED, snap.summary, snap.recoveryAction)
            !snap.isTermuxCompatible -> TermuxCommandOutput(false, -1, "", "", TermuxErrorCode.TERMUX_INCOMPATIBLE, snap.summary, snap.recoveryAction)
            !snap.permissionGranted -> TermuxCommandOutput(false, -1, "", "", TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING, snap.summary, snap.recoveryAction)
            else -> null
        }
    }

    private suspend fun checkExecutablePathExists(
        executablePath: String,
        consentGranted: Boolean
    ): Pair<Boolean, TermuxCommandOutput> {
        val script = "if [ -x \"\$1\" ]; then echo EXISTS; else echo MISSING; fi"
        val args = listOf("-c", script, "loopcast_bin_check", executablePath)
        val policy = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.SH_PATH,
            arguments = args,
            workDir = TermuxConstants.TERMUX_HOME,
            userConsentGranted = consentGranted,
            isInternalDiagnosticScript = true
        )
        if (policy is TermuxSecurityPolicy.ValidationResult.Rejected) {
            return false to TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.COMMAND_EXECUTION_FAILED,
                errorMessage = policy.reason
            )
        }
        val res = transport.execute(
            executablePath = TermuxConstants.SH_PATH,
            arguments = args,
            workDir = TermuxConstants.TERMUX_HOME,
            background = true,
            label = "LoopCast Binary Check",
            description = "Verify required Termux executable exists",
            timeoutMs = 8_000L
        )
        if (!res.executed) return false to res
        if (res.stdout.trim() == "EXISTS") {
            return true to res
        }
        val missingCode = when (executablePath) {
            TermuxConstants.FFMPEG_PATH -> TermuxErrorCode.FFMPEG_MISSING
            TermuxConstants.PYTHON_PATH -> TermuxErrorCode.PYTHON_MISSING
            TermuxConstants.YT_DLP_PATH -> TermuxErrorCode.YT_DLP_MISSING
            else -> TermuxErrorCode.COMMAND_EXECUTION_FAILED
        }
        val recovery = when (missingCode) {
            TermuxErrorCode.FFMPEG_MISSING -> "Open Termux and run: pkg update -y && pkg install -y ffmpeg"
            TermuxErrorCode.PYTHON_MISSING -> "Open Termux and run: pkg update -y && pkg install -y python"
            TermuxErrorCode.YT_DLP_MISSING -> "Open Termux and run: pip install -U yt-dlp"
            else -> "Install the missing Termux package and tap Verify Now."
        }
        return false to TermuxCommandOutput(
            executed = false,
            exitCode = 127,
            stdout = res.stdout,
            stderr = res.stderr,
            errorCode = missingCode,
            errorMessage = "Required executable not found or not executable: $executablePath",
            recoveryAction = recovery
        )
    }

    /**
     * Full 10-point real Termux Mobile Processing Engine verification:
     * 1. Termux package installation & compatibility
     * 2. RUN_COMMAND permission (APK declaration + Termux definition + grant status)
     * 3. External application execution configuration (~/.termux/termux.properties)
     * 4. FFmpeg installation and version (/data/data/com.termux/files/usr/bin/ffmpeg)
     * 5. Python installation and version (/data/data/com.termux/files/usr/bin/python)
     * 6. yt-dlp installation and version (/data/data/com.termux/files/usr/bin/yt-dlp)
     * 7. LoopCast media directories (~/loopcast/{media,downloads,recordings,converted})
     * 8. Storage read/write functionality
     * 9. Termux communication (round-trip nonce verification)
     * 10. Actual command execution result
     */
    suspend fun inspectEnvironment(
        userConsentGranted: Boolean = consentProvider(),
        hasRequestedOnce: Boolean = false,
        shouldShowRationale: Boolean = false
    ): TermuxEnvironmentStatus {
        verifiedBinaries.clear()
        val snap = permissionManager.inspect(hasRequestedOnce, shouldShowRationale)

        if (!snap.permissionDeclaredInApk || !snap.termuxInstalled || !snap.isTermuxCompatible || !snap.permissionGranted || !userConsentGranted) {
            return buildBlockedStatus(snap, userConsentGranted)
        }

        // Step A: Real round-trip communication + external apps + directories + storage R/W + binary existence probe
        val probeNonce = UUID.randomUUID().toString().replace("-", "").take(12)
        val probeArgs = listOf("-c", STATIC_ENV_PROBE_SCRIPT, "loopcast_env_probe", probeNonce)
        val probeRes = transport.execute(
            executablePath = TermuxConstants.SH_PATH,
            arguments = probeArgs,
            workDir = TermuxConstants.TERMUX_HOME,
            background = true,
            label = "LoopCast Environment Probe",
            description = "Verify Termux communication, external-apps config, workspace directories, and binary paths",
            timeoutMs = 12_000L
        )

        if (!probeRes.executed || probeRes.exitCode != 0) {
            return buildCommunicationFailedStatus(snap, userConsentGranted, probeRes)
        }

        val parsed = parseProbeOutput(probeRes.stdout)
        val commOk = parsed["NONCE"] == probeNonce
        if (!commOk) {
            return buildCommunicationFailedStatus(
                snap,
                userConsentGranted,
                probeRes.copy(
                    executed = false,
                    errorCode = TermuxErrorCode.COMMAND_EXECUTION_FAILED,
                    errorMessage = "Termux responded, but the verification token did not match expected round-trip output.",
                    recoveryAction = "Ensure Termux is updated (F-Droid v0.118+) and run the setup script inside Termux."
                )
            )
        }

        val externalAppsState = parsed["EXTERNAL_APPS"] ?: "missing"
        val externalAppsOk = externalAppsState == "true"
        val externalAppsDetail = when (externalAppsState) {
            "true" -> "allow-external-apps = true confirmed in ~/.termux/termux.properties"
            "false" -> "allow-external-apps is set to false in ~/.termux/termux.properties"
            else -> "allow-external-apps entry missing or commented out in ~/.termux/termux.properties"
        }

        val dirMap = linkedMapOf(
            "~/loopcast/media" to (parsed["DIR_MEDIA"] == "true"),
            "~/loopcast/downloads" to (parsed["DIR_DOWNLOADS"] == "true"),
            "~/loopcast/recordings" to (parsed["DIR_RECORDINGS"] == "true"),
            "~/loopcast/converted" to (parsed["DIR_CONVERTED"] == "true")
        )
        val dirsOk = dirMap.values.all { it }
        val storageRwOk = parsed["STORAGE_RW_OK"] == "true"
        val sharedStorageLinked = parsed["SHARED_STORAGE_LINKED"] == "true"

        val ffmpegExists = parsed["FFMPEG_EXISTS"] == "true"
        val pythonExists = parsed["PYTHON_EXISTS"] == "true"
        val ytdlpExists = parsed["YTDLP_EXISTS"] == "true"

        verifiedBinaries[TermuxConstants.FFMPEG_PATH] = ffmpegExists
        verifiedBinaries[TermuxConstants.PYTHON_PATH] = pythonExists
        verifiedBinaries[TermuxConstants.YT_DLP_PATH] = ytdlpExists

        // Step B: Execute actual verified binaries directly (never via shell concatenation!)
        val ffmpegRun = if (ffmpegExists) {
            transport.execute(
                executablePath = TermuxConstants.FFMPEG_PATH,
                arguments = listOf("-version"),
                workDir = TermuxConstants.TERMUX_HOME,
                background = true,
                label = "Verify FFmpeg",
                description = "Check installed FFmpeg version",
                timeoutMs = 10_000L
            )
        } else null

        val ffmpegOk = ffmpegRun != null && ffmpegRun.executed && ffmpegRun.exitCode == 0 && ffmpegRun.stdout.isNotBlank()
        val ffmpegVer = if (ffmpegOk) {
            ffmpegRun.stdout.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(72)
        } else null

        val pythonRun = if (pythonExists) {
            transport.execute(
                executablePath = TermuxConstants.PYTHON_PATH,
                arguments = listOf("--version"),
                workDir = TermuxConstants.TERMUX_HOME,
                background = true,
                label = "Verify Python",
                description = "Check installed Python version",
                timeoutMs = 10_000L
            )
        } else null

        val pythonOutput = ((pythonRun?.stdout.orEmpty()) + "\n" + (pythonRun?.stderr.orEmpty())).trim()
        val pythonOk = pythonRun != null && pythonRun.executed && pythonRun.exitCode == 0 && pythonOutput.isNotBlank()
        val pythonVer = if (pythonOk) pythonOutput.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(48) else null

        val ytdlpRun = if (ytdlpExists) {
            transport.execute(
                executablePath = TermuxConstants.YT_DLP_PATH,
                arguments = listOf("--version"),
                workDir = TermuxConstants.TERMUX_HOME,
                background = true,
                label = "Verify yt-dlp",
                description = "Check installed yt-dlp version",
                timeoutMs = 10_000L
            )
        } else null

        val ytdlpOk = ytdlpRun != null && ytdlpRun.executed && ytdlpRun.exitCode == 0 && ytdlpRun.stdout.isNotBlank()
        val ytdlpVer = if (ytdlpOk) ytdlpRun.stdout.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(48) else null

        // Real encoder detection when FFmpeg is working
        val detectedEncoders = mutableListOf<String>()
        if (ffmpegOk) {
            val encRun = transport.execute(
                executablePath = TermuxConstants.FFMPEG_PATH,
                arguments = listOf("-hide_banner", "-encoders"),
                workDir = TermuxConstants.TERMUX_HOME,
                background = true,
                label = "Probe FFmpeg Encoders",
                description = "Detect available video and audio encoders",
                timeoutMs = 10_000L
            )
            if (encRun.executed && encRun.exitCode == 0) {
                listOf("h264_mediacodec", "hevc_mediacodec", "libx264", "libx265", "aac", "libmp3lame", "libopus").forEach { enc ->
                    if (encRun.stdout.contains(enc)) detectedEncoders += enc
                }
            }
        }

        val successfulRuns = listOfNotNull(
            if (ffmpegOk) "ffmpeg(0)" else null,
            if (pythonOk) "python(0)" else null,
            if (ytdlpOk) "yt-dlp(0)" else null
        )
        val failedRuns = listOfNotNull(
            if (ffmpegRun != null && !ffmpegOk) "ffmpeg(exit ${ffmpegRun.exitCode})" else null,
            if (pythonRun != null && !pythonOk) "python(exit ${pythonRun.exitCode})" else null,
            if (ytdlpRun != null && !ytdlpOk) "yt-dlp(exit ${ytdlpRun.exitCode})" else null
        )
        val commandExecutionVerified = ffmpegOk && pythonOk && ytdlpOk
        val execSummary = when {
            commandExecutionVerified ->
                "All live command runs succeeded: ${successfulRuns.joinToString(", ")} (${probeRes.durationMs}ms probe)"
            successfulRuns.isNotEmpty() ->
                "Partial execution: ok=[${successfulRuns.joinToString(", ")}]${if (failedRuns.isNotEmpty()) ", failed=[${failedRuns.joinToString(", ")}]" else ""}"
            failedRuns.isNotEmpty() ->
                "Command execution failed: ${failedRuns.joinToString(", ")}"
            else ->
                "No target binaries available to execute yet."
        }

        val checks = buildList {
            // 1. Termux package installation
            add(
                TermuxDiagnosticItem(
                    id = "termux_install",
                    title = "1. Termux Package Installed",
                    state = DiagnosticCheckState.VERIFIED,
                    detail = "com.termux ${snap.termuxVersionName ?: ""} (RunCommandService verified)".trim()
                )
            )
            // 2. RUN_COMMAND permission
            add(
                TermuxDiagnosticItem(
                    id = "run_command_perm",
                    title = "2. RUN_COMMAND Permission",
                    state = DiagnosticCheckState.VERIFIED,
                    detail = "Declared in APK & granted by Android"
                )
            )
            // 3. External application execution config
            add(
                TermuxDiagnosticItem(
                    id = "external_apps",
                    title = "3. External Apps Configuration",
                    state = if (externalAppsOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.ACTION_REQUIRED,
                    detail = externalAppsDetail,
                    recoveryAction = if (externalAppsOk) null else "Open Termux, set 'allow-external-apps = true' in ~/.termux/termux.properties, and run 'termux-reload-settings'. LoopCast cannot modify Termux's private config automatically.",
                    errorCode = if (externalAppsOk) TermuxErrorCode.NONE else TermuxErrorCode.EXTERNAL_APPS_DISABLED
                )
            )
            // 4. FFmpeg installation and version
            add(
                TermuxDiagnosticItem(
                    id = "ffmpeg",
                    title = "4. FFmpeg Binary & Version",
                    state = if (ffmpegOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
                    detail = when {
                        ffmpegOk -> ffmpegVer ?: TermuxConstants.FFMPEG_PATH
                        !ffmpegExists -> "Missing: ${TermuxConstants.FFMPEG_PATH}"
                        else -> ffmpegRun?.errorMessage ?: "FFmpeg execution failed (exit ${ffmpegRun?.exitCode})"
                    },
                    recoveryAction = if (ffmpegOk) null else "Open Termux and run: pkg update -y && pkg install -y ffmpeg",
                    errorCode = if (ffmpegOk) TermuxErrorCode.NONE else if (!ffmpegExists) TermuxErrorCode.FFMPEG_MISSING else TermuxErrorCode.COMMAND_EXECUTION_FAILED
                )
            )
            // 5. Python installation and version
            add(
                TermuxDiagnosticItem(
                    id = "python",
                    title = "5. Python Binary & Version",
                    state = if (pythonOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
                    detail = when {
                        pythonOk -> pythonVer ?: TermuxConstants.PYTHON_PATH
                        !pythonExists -> "Missing: ${TermuxConstants.PYTHON_PATH}"
                        else -> pythonRun?.errorMessage ?: "Python execution failed (exit ${pythonRun?.exitCode})"
                    },
                    recoveryAction = if (pythonOk) null else "Open Termux and run: pkg update -y && pkg install -y python",
                    errorCode = if (pythonOk) TermuxErrorCode.NONE else if (!pythonExists) TermuxErrorCode.PYTHON_MISSING else TermuxErrorCode.COMMAND_EXECUTION_FAILED
                )
            )
            // 6. yt-dlp installation and version
            add(
                TermuxDiagnosticItem(
                    id = "yt_dlp",
                    title = "6. yt-dlp Binary & Version",
                    state = if (ytdlpOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
                    detail = when {
                        ytdlpOk -> "yt-dlp $ytdlpVer"
                        !ytdlpExists -> "Missing: ${TermuxConstants.YT_DLP_PATH}"
                        else -> ytdlpRun?.errorMessage ?: "yt-dlp execution failed (exit ${ytdlpRun?.exitCode})"
                    },
                    recoveryAction = if (ytdlpOk) null else "Open Termux and run: pip install -U yt-dlp",
                    errorCode = if (ytdlpOk) TermuxErrorCode.NONE else if (!ytdlpExists) TermuxErrorCode.YT_DLP_MISSING else TermuxErrorCode.COMMAND_EXECUTION_FAILED
                )
            )
            // 7. LoopCast media directories
            val missingDirs = dirMap.filterValues { !it }.keys
            add(
                TermuxDiagnosticItem(
                    id = "loopcast_dirs",
                    title = "7. LoopCast Media Directories",
                    state = if (dirsOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
                    detail = if (dirsOk) {
                        "Verified: media, downloads, recordings, converted"
                    } else {
                        "Unavailable: ${missingDirs.joinToString(", ")}"
                    },
                    recoveryAction = if (dirsOk) null else "Open Termux and run: mkdir -p ~/loopcast/media ~/loopcast/downloads ~/loopcast/recordings ~/loopcast/converted",
                    errorCode = if (dirsOk) TermuxErrorCode.NONE else TermuxErrorCode.STORAGE_PROBLEM
                )
            )
            // 8. Storage read/write functionality
            add(
                TermuxDiagnosticItem(
                    id = "storage_rw",
                    title = "8. Storage Read/Write Test",
                    state = if (storageRwOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
                    detail = when {
                        storageRwOk && sharedStorageLinked -> "Read/write verified + ~/storage linked"
                        storageRwOk -> "Workspace read/write verified (optional: run termux-setup-storage for shared storage)"
                        else -> "Failed read/write probe in ~/loopcast directories"
                    },
                    recoveryAction = if (storageRwOk) null else "Open Termux, run 'termux-setup-storage', grant Termux Android storage permission, and verify free disk space.",
                    errorCode = if (storageRwOk) TermuxErrorCode.NONE else TermuxErrorCode.STORAGE_PROBLEM
                )
            )
            // 9. Termux communication
            add(
                TermuxDiagnosticItem(
                    id = "termux_comm",
                    title = "9. Termux RUN_COMMAND Communication",
                    state = DiagnosticCheckState.VERIFIED,
                    detail = "Verified round-trip PendingIntent callback (${probeRes.durationMs}ms)"
                )
            )
            // 10. Actual command execution result
            add(
                TermuxDiagnosticItem(
                    id = "cmd_exec",
                    title = "10. Live Command Execution Result",
                    state = when {
                        commandExecutionVerified -> DiagnosticCheckState.VERIFIED
                        successfulRuns.isNotEmpty() -> DiagnosticCheckState.ACTION_REQUIRED
                        else -> DiagnosticCheckState.FAILED
                    },
                    detail = execSummary,
                    recoveryAction = if (commandExecutionVerified) null else "Install any missing binaries (FFmpeg, Python, yt-dlp) using the bootstrap script in Termux and tap Verify Now.",
                    errorCode = if (commandExecutionVerified) TermuxErrorCode.NONE else TermuxErrorCode.COMMAND_EXECUTION_FAILED
                )
            )
        }

        val firstIssue = checks.firstOrNull { it.state != DiagnosticCheckState.VERIFIED }
        val passedCount = checks.count { it.state == DiagnosticCheckState.VERIFIED }
        val summary = if (firstIssue == null) {
            "All 10/10 Mobile Termux checks verified (${detectedEncoders.joinToString(", ").ifEmpty { "libx264" }})."
        } else {
            "Verified $passedCount/10 checks. Action required: ${firstIssue.title} — ${firstIssue.detail}"
        }

        return TermuxEnvironmentStatus(
            termuxInstalled = true,
            termuxVersionName = snap.termuxVersionName,
            termuxCompatible = true,
            permissionDeclaredInApk = true,
            permissionDefinedByTermux = true,
            runCommandPermissionGranted = true,
            permissionState = TermuxPermissionState.GRANTED,
            userConsentGranted = true,
            externalAppsEnabled = externalAppsOk,
            externalAppsDetail = externalAppsDetail,
            ffmpegAvailable = ffmpegOk,
            ffmpegVersion = ffmpegVer,
            ytdlpAvailable = ytdlpOk,
            ytdlpVersion = ytdlpVer,
            pythonAvailable = pythonOk,
            pythonVersion = pythonVer,
            directoriesVerified = dirsOk,
            verifiedDirectories = dirMap,
            storageReadWriteVerified = storageRwOk,
            sharedStorageLinked = sharedStorageLinked,
            communicationVerified = true,
            commandExecutionVerified = commandExecutionVerified,
            lastExecutionSummary = execSummary,
            detectedEncoders = detectedEncoders,
            checks = checks,
            primaryErrorCode = firstIssue?.errorCode,
            primaryRecoveryInstruction = firstIssue?.recoveryAction,
            isVerifying = false,
            lastCheckedAt = System.currentTimeMillis(),
            diagnosticMessage = summary
        )
    }

    private fun buildBlockedStatus(
        snap: TermuxPermissionSnapshot,
        userConsentGranted: Boolean
    ): TermuxEnvironmentStatus {
        val primaryCode: TermuxErrorCode
        val primaryMsg: String
        val primaryRecovery: String?

        when {
            !snap.permissionDeclaredInApk -> {
                primaryCode = TermuxErrorCode.PERMISSION_NOT_DECLARED_IN_APK
                primaryMsg = snap.summary
                primaryRecovery = snap.recoveryAction
            }
            !snap.termuxInstalled -> {
                primaryCode = TermuxErrorCode.TERMUX_NOT_INSTALLED
                primaryMsg = snap.summary
                primaryRecovery = snap.recoveryAction
            }
            !snap.isTermuxCompatible -> {
                primaryCode = TermuxErrorCode.TERMUX_INCOMPATIBLE
                primaryMsg = snap.summary
                primaryRecovery = snap.recoveryAction
            }
            !snap.permissionGranted -> {
                primaryCode = TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING
                primaryMsg = snap.summary
                primaryRecovery = snap.recoveryAction
            }
            else -> {
                primaryCode = TermuxErrorCode.USER_CONSENT_REQUIRED
                primaryMsg = "Explicit user consent is required before LoopCast can send commands to Termux."
                primaryRecovery = "Toggle on 'Authorize Termux Command Execution' below, then tap Verify Now."
            }
        }

        val checks = buildPendingVerificationChecks(snap, userConsentGranted, inProgress = false)
        return TermuxEnvironmentStatus(
            termuxInstalled = snap.termuxInstalled,
            termuxVersionName = snap.termuxVersionName,
            termuxCompatible = snap.isTermuxCompatible,
            permissionDeclaredInApk = snap.permissionDeclaredInApk,
            permissionDefinedByTermux = snap.permissionDefinedByTermux,
            runCommandPermissionGranted = snap.permissionGranted,
            permissionState = snap.state,
            userConsentGranted = userConsentGranted,
            externalAppsEnabled = false,
            externalAppsDetail = "Blocked until Termux, permission, and consent checks pass",
            communicationVerified = false,
            commandExecutionVerified = false,
            lastExecutionSummary = "Not executed — prerequisites incomplete",
            checks = checks,
            primaryErrorCode = primaryCode,
            primaryRecoveryInstruction = primaryRecovery,
            isVerifying = false,
            lastCheckedAt = System.currentTimeMillis(),
            diagnosticMessage = primaryMsg
        )
    }

    private fun buildCommunicationFailedStatus(
        snap: TermuxPermissionSnapshot,
        userConsentGranted: Boolean,
        probeRes: TermuxCommandOutput
    ): TermuxEnvironmentStatus {
        val isTimeout = probeRes.errorCode == TermuxErrorCode.COMMAND_TIMEOUT
        val isExternalAppsLikely = isTimeout || probeRes.errorCode == TermuxErrorCode.EXTERNAL_APPS_DISABLED
        val errDetail = probeRes.errorMessage ?: "Termux did not return a valid execution result."
        val recovery = probeRes.recoveryAction
            ?: "Open Termux, enable 'allow-external-apps = true' in ~/.termux/termux.properties, run 'termux-reload-settings', and retry."

        val checks = listOf(
            TermuxDiagnosticItem(
                id = "termux_install",
                title = "1. Termux Package Installed",
                state = DiagnosticCheckState.VERIFIED,
                detail = "com.termux ${snap.termuxVersionName ?: ""} (RunCommandService resolved)".trim()
            ),
            TermuxDiagnosticItem(
                id = "run_command_perm",
                title = "2. RUN_COMMAND Permission",
                state = DiagnosticCheckState.VERIFIED,
                detail = "Declared in APK & granted by Android"
            ),
            TermuxDiagnosticItem(
                id = "external_apps",
                title = "3. External Apps Configuration",
                state = if (isExternalAppsLikely) DiagnosticCheckState.ACTION_REQUIRED else DiagnosticCheckState.FAILED,
                detail = if (isExternalAppsLikely) {
                    "Unverified — Termux did not accept external command (allow-external-apps may be disabled)"
                } else {
                    "Could not verify ~/.termux/termux.properties"
                },
                recoveryAction = "Run the external-apps configuration command inside Termux and execute 'termux-reload-settings'. LoopCast cannot modify Termux's private properties file directly.",
                errorCode = TermuxErrorCode.EXTERNAL_APPS_DISABLED
            ),
            TermuxDiagnosticItem("ffmpeg", "4. FFmpeg Binary & Version", DiagnosticCheckState.FAILED, "Not verified (communication failed)", errorCode = probeRes.errorCode),
            TermuxDiagnosticItem("python", "5. Python Binary & Version", DiagnosticCheckState.FAILED, "Not verified (communication failed)", errorCode = probeRes.errorCode),
            TermuxDiagnosticItem("yt_dlp", "6. yt-dlp Binary & Version", DiagnosticCheckState.FAILED, "Not verified (communication failed)", errorCode = probeRes.errorCode),
            TermuxDiagnosticItem("loopcast_dirs", "7. LoopCast Media Directories", DiagnosticCheckState.FAILED, "Not verified (communication failed)", errorCode = probeRes.errorCode),
            TermuxDiagnosticItem("storage_rw", "8. Storage Read/Write Test", DiagnosticCheckState.FAILED, "Not verified (communication failed)", errorCode = probeRes.errorCode),
            TermuxDiagnosticItem(
                id = "termux_comm",
                title = "9. Termux RUN_COMMAND Communication",
                state = DiagnosticCheckState.FAILED,
                detail = errDetail,
                recoveryAction = recovery,
                errorCode = probeRes.errorCode
            ),
            TermuxDiagnosticItem(
                id = "cmd_exec",
                title = "10. Live Command Execution Result",
                state = DiagnosticCheckState.FAILED,
                detail = "Probe failed (exit ${probeRes.exitCode})",
                recoveryAction = recovery,
                errorCode = probeRes.errorCode
            )
        )

        return TermuxEnvironmentStatus(
            termuxInstalled = true,
            termuxVersionName = snap.termuxVersionName,
            termuxCompatible = true,
            permissionDeclaredInApk = true,
            permissionDefinedByTermux = true,
            runCommandPermissionGranted = true,
            permissionState = TermuxPermissionState.GRANTED,
            userConsentGranted = userConsentGranted,
            externalAppsEnabled = false,
            externalAppsDetail = errDetail,
            communicationVerified = false,
            commandExecutionVerified = false,
            lastExecutionSummary = "Failed: $errDetail",
            checks = checks,
            primaryErrorCode = probeRes.errorCode,
            primaryRecoveryInstruction = recovery,
            isVerifying = false,
            lastCheckedAt = System.currentTimeMillis(),
            diagnosticMessage = errDetail
        )
    }

    private fun buildPendingVerificationChecks(
        snap: TermuxPermissionSnapshot,
        userConsentGranted: Boolean,
        inProgress: Boolean
    ): List<TermuxDiagnosticItem> {
        val termuxCheck = when {
            !snap.termuxInstalled -> TermuxDiagnosticItem(
                id = "termux_install",
                title = "1. Termux Package Installed",
                state = DiagnosticCheckState.FAILED,
                detail = "com.termux not installed",
                recoveryAction = snap.recoveryAction,
                errorCode = TermuxErrorCode.TERMUX_NOT_INSTALLED
            )
            !snap.isTermuxCompatible -> TermuxDiagnosticItem(
                id = "termux_install",
                title = "1. Termux Package Installed",
                state = DiagnosticCheckState.FAILED,
                detail = "Incompatible Termux (${snap.termuxVersionName ?: "unknown"}) — RunCommandService unavailable",
                recoveryAction = snap.recoveryAction,
                errorCode = TermuxErrorCode.TERMUX_INCOMPATIBLE
            )
            else -> TermuxDiagnosticItem(
                id = "termux_install",
                title = "1. Termux Package Installed",
                state = DiagnosticCheckState.VERIFIED,
                detail = "com.termux ${snap.termuxVersionName ?: ""} detected".trim()
            )
        }

        val permCheck = when (snap.state) {
            TermuxPermissionState.NOT_DECLARED_IN_APK -> TermuxDiagnosticItem(
                id = "run_command_perm",
                title = "2. RUN_COMMAND Permission",
                state = DiagnosticCheckState.FAILED,
                detail = "Developer configuration error: not declared in installed APK",
                recoveryAction = snap.recoveryAction,
                errorCode = TermuxErrorCode.PERMISSION_NOT_DECLARED_IN_APK
            )
            TermuxPermissionState.GRANTED -> TermuxDiagnosticItem(
                id = "run_command_perm",
                title = "2. RUN_COMMAND Permission",
                state = DiagnosticCheckState.VERIFIED,
                detail = "Declared in APK & granted by Android"
            )
            TermuxPermissionState.TERMUX_NOT_INSTALLED,
            TermuxPermissionState.TERMUX_INCOMPATIBLE -> TermuxDiagnosticItem(
                id = "run_command_perm",
                title = "2. RUN_COMMAND Permission",
                state = DiagnosticCheckState.FAILED,
                detail = "Waiting for compatible Termux installation",
                recoveryAction = snap.recoveryAction,
                errorCode = TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING
            )
            TermuxPermissionState.NOT_GRANTED_CAN_REQUEST,
            TermuxPermissionState.DENIED_OPEN_SETTINGS -> TermuxDiagnosticItem(
                id = "run_command_perm",
                title = "2. RUN_COMMAND Permission",
                state = DiagnosticCheckState.ACTION_REQUIRED,
                detail = snap.summary,
                recoveryAction = snap.recoveryAction,
                errorCode = TermuxErrorCode.RUN_COMMAND_PERMISSION_MISSING
            )
        }

        val downstreamState = when {
            inProgress && snap.permissionGranted && snap.isTermuxCompatible && userConsentGranted ->
                DiagnosticCheckState.IN_PROGRESS
            !snap.termuxInstalled || !snap.isTermuxCompatible || !snap.permissionDeclaredInApk ->
                DiagnosticCheckState.FAILED
            else -> DiagnosticCheckState.ACTION_REQUIRED
        }
        val downstreamDetail = when {
            downstreamState == DiagnosticCheckState.IN_PROGRESS -> "Verifying via real Termux RUN_COMMAND..."
            !snap.permissionGranted -> "Requires RUN_COMMAND permission first"
            !userConsentGranted -> "Requires explicit user consent to run Termux commands"
            else -> "Waiting for Verify Now"
        }

        return listOf(
            termuxCheck,
            permCheck,
            TermuxDiagnosticItem("external_apps", "3. External Apps Configuration", downstreamState, downstreamDetail),
            TermuxDiagnosticItem("ffmpeg", "4. FFmpeg Binary & Version", downstreamState, downstreamDetail),
            TermuxDiagnosticItem("python", "5. Python Binary & Version", downstreamState, downstreamDetail),
            TermuxDiagnosticItem("yt_dlp", "6. yt-dlp Binary & Version", downstreamState, downstreamDetail),
            TermuxDiagnosticItem("loopcast_dirs", "7. LoopCast Media Directories", downstreamState, downstreamDetail),
            TermuxDiagnosticItem("storage_rw", "8. Storage Read/Write Test", downstreamState, downstreamDetail),
            TermuxDiagnosticItem("termux_comm", "9. Termux RUN_COMMAND Communication", downstreamState, downstreamDetail),
            TermuxDiagnosticItem("cmd_exec", "10. Live Command Execution Result", downstreamState, downstreamDetail)
        )
    }

    /**
     * Non-duplicating command to enable allow-external-apps = true in ~/.termux/termux.properties.
     * Updates an existing active or commented line in-place instead of appending duplicates.
     */
    fun getExternalAppsFixCommand(): String = """
        mkdir -p ~/.termux && touch ~/.termux/termux.properties
        if grep -Eq '^[[:space:]]*allow-external-apps[[:space:]]*=' ~/.termux/termux.properties; then
          sed -i -E 's/^[[:space:]]*allow-external-apps[[:space:]]*=.*/allow-external-apps = true/' ~/.termux/termux.properties
        elif grep -Eq '^[[:space:]]*#[[:space:]]*allow-external-apps[[:space:]]*=' ~/.termux/termux.properties; then
          sed -i -E 's/^[[:space:]]*#[[:space:]]*allow-external-apps[[:space:]]*=.*/allow-external-apps = true/' ~/.termux/termux.properties
        else
          echo "allow-external-apps = true" >> ~/.termux/termux.properties
        fi
        termux-reload-settings
    """.trimIndent()

    /**
     * Complete idempotent bootstrap script for Termux (no duplicate termux.properties entries).
     */
    fun getBootstrapScript(): String = """
        mkdir -p ~/.termux ~/loopcast/media ~/loopcast/downloads ~/loopcast/recordings ~/loopcast/converted
        touch ~/.termux/termux.properties
        if grep -Eq '^[[:space:]]*allow-external-apps[[:space:]]*=' ~/.termux/termux.properties; then
          sed -i -E 's/^[[:space:]]*allow-external-apps[[:space:]]*=.*/allow-external-apps = true/' ~/.termux/termux.properties
        elif grep -Eq '^[[:space:]]*#[[:space:]]*allow-external-apps[[:space:]]*=' ~/.termux/termux.properties; then
          sed -i -E 's/^[[:space:]]*#[[:space:]]*allow-external-apps[[:space:]]*=.*/allow-external-apps = true/' ~/.termux/termux.properties
        else
          echo "allow-external-apps = true" >> ~/.termux/termux.properties
        fi
        pkg update -y && pkg install -y ffmpeg python
        pip install -U yt-dlp
        termux-setup-storage
        termux-reload-settings
    """.trimIndent()

    companion object {
        // Legacy constant aliases retained so no existing callers break
        const val TERMUX_PACKAGE = TermuxConstants.TERMUX_PACKAGE_NAME
        const val TERMUX_RUN_COMMAND_PERMISSION = TermuxConstants.PERMISSION_RUN_COMMAND
        const val ACTION_RUN_COMMAND = TermuxConstants.ACTION_RUN_COMMAND
        const val TERMUX_RUN_COMMAND_SERVICE = TermuxConstants.RUN_COMMAND_SERVICE_NAME
        const val EXTRA_COMMAND_PATH = TermuxConstants.EXTRA_COMMAND_PATH
        const val EXTRA_ARGUMENTS = TermuxConstants.EXTRA_ARGUMENTS
        const val EXTRA_WORKDIR = TermuxConstants.EXTRA_WORKDIR
        const val EXTRA_BACKGROUND = TermuxConstants.EXTRA_BACKGROUND
        const val EXTRA_PENDING_INTENT = TermuxConstants.EXTRA_PENDING_INTENT
        const val EXTRA_REQUEST_ID = TermuxConstants.EXTRA_REQUEST_ID
        const val TERMUX_BIN = TermuxConstants.TERMUX_BIN
        const val TERMUX_HOME = TermuxConstants.TERMUX_HOME

        /**
         * Strictly static, zero-user-interpolation diagnostic script executed inside Termux.
         * - Echoes verification nonce ($1)
         * - Inspects ONLY the boolean allow-external-apps directive (never outputs private Termux data)
         * - Creates & verifies ~/loopcast/{media,downloads,recordings,converted}
         * - Performs real write, read-back match, and cleanup probe in all 4 directories
         * - Verifies exact executable presence for ffmpeg, python, and yt-dlp
         */
        internal val STATIC_ENV_PROBE_SCRIPT: String = """
            NONCE="${'$'}1"
            echo "NONCE=${'$'}NONCE"
            PROP="${TermuxConstants.TERMUX_PROPERTIES_PATH}"
            EXT_STATE="missing"
            if [ -f "${'$'}PROP" ]; then
              LAST_VAL=${'$'}(grep -E '^[[:space:]]*allow-external-apps[[:space:]]*=' "${'$'}PROP" 2>/dev/null | tail -n 1 | cut -d= -f2 | tr -d '[:space:]' | tr '[:upper:]' '[:lower:]')
              if [ "${'$'}LAST_VAL" = "true" ]; then
                EXT_STATE="true"
              elif [ -n "${'$'}LAST_VAL" ]; then
                EXT_STATE="false"
              fi
            fi
            echo "EXTERNAL_APPS=${'$'}EXT_STATE"
            mkdir -p "${TermuxConstants.LOOPCAST_MEDIA_DIR}" "${TermuxConstants.LOOPCAST_DOWNLOADS_DIR}" "${TermuxConstants.LOOPCAST_RECORDINGS_DIR}" "${TermuxConstants.LOOPCAST_CONVERTED_DIR}" 2>/dev/null || true
            [ -d "${TermuxConstants.LOOPCAST_MEDIA_DIR}" ] && echo "DIR_MEDIA=true" || echo "DIR_MEDIA=false"
            [ -d "${TermuxConstants.LOOPCAST_DOWNLOADS_DIR}" ] && echo "DIR_DOWNLOADS=true" || echo "DIR_DOWNLOADS=false"
            [ -d "${TermuxConstants.LOOPCAST_RECORDINGS_DIR}" ] && echo "DIR_RECORDINGS=true" || echo "DIR_RECORDINGS=false"
            [ -d "${TermuxConstants.LOOPCAST_CONVERTED_DIR}" ] && echo "DIR_CONVERTED=true" || echo "DIR_CONVERTED=false"
            RW_OK="true"
            for D in "${TermuxConstants.LOOPCAST_MEDIA_DIR}" "${TermuxConstants.LOOPCAST_DOWNLOADS_DIR}" "${TermuxConstants.LOOPCAST_RECORDINGS_DIR}" "${TermuxConstants.LOOPCAST_CONVERTED_DIR}"; do
              PROBE="${'$'}D/.loopcast_rw_${'$'}NONCE.tmp"
              if printf '%s' "${'$'}NONCE" > "${'$'}PROBE" 2>/dev/null; then
                READBACK=${'$'}(cat "${'$'}PROBE" 2>/dev/null || true)
                rm -f "${'$'}PROBE" 2>/dev/null || true
                if [ "${'$'}READBACK" != "${'$'}NONCE" ]; then
                  RW_OK="false"
                fi
              else
                RW_OK="false"
              fi
            done
            echo "STORAGE_RW_OK=${'$'}RW_OK"
            [ -d "${TermuxConstants.TERMUX_HOME}/storage" ] && echo "SHARED_STORAGE_LINKED=true" || echo "SHARED_STORAGE_LINKED=false"
            [ -x "${TermuxConstants.FFMPEG_PATH}" ] && echo "FFMPEG_EXISTS=true" || echo "FFMPEG_EXISTS=false"
            [ -x "${TermuxConstants.PYTHON_PATH}" ] && echo "PYTHON_EXISTS=true" || echo "PYTHON_EXISTS=false"
            [ -x "${TermuxConstants.YT_DLP_PATH}" ] && echo "YTDLP_EXISTS=true" || echo "YTDLP_EXISTS=false"
        """.trimIndent()

        fun parseProbeOutput(stdout: String): Map<String, String> {
            val map = mutableMapOf<String, String>()
            stdout.lineSequence().forEach { line ->
                val idx = line.indexOf('=')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim()
                    val value = line.substring(idx + 1).trim()
                    if (key.isNotEmpty()) map[key] = value
                }
            }
            return map
        }

        /**
         * Strictly static, zero-user-interpolation Python extractor executed inside Termux.
         * Invokes real `yt-dlp --dump-single-json --no-playlist --no-warnings -- <url>` using
         * argument arrays (`shell=False`) with strictly isolated stdout/stderr pipes, parses
         * 100% of stdout in Termux memory without Binder truncation, preserves all metadata,
         * formats, and subtitle/automatic-caption track listings, drops megabytes of signed
         * timedtext URLs, and writes a single validated JSON object to stdout.
         */
        internal val STATIC_YTDLP_METADATA_PROBE_PY: String = """
            import json, subprocess, sys

            def _clean_tracks(raw):
                out = {}
                if not isinstance(raw, dict):
                    return out
                for lang, entries in raw.items():
                    if not isinstance(lang, str) or not lang.strip():
                        continue
                    name = ""
                    exts = []
                    if isinstance(entries, list):
                        for item in entries:
                            if not isinstance(item, dict):
                                continue
                            if not name and isinstance(item.get("name"), str) and item["name"].strip():
                                name = item["name"].strip()
                            ext = item.get("ext")
                            if isinstance(ext, str) and ext.strip():
                                e = ext.strip().lower()
                                if e not in exts:
                                    exts.append(e)
                    out[lang.strip()] = {"name": name or lang.strip(), "exts": exts[:6]}
                return out

            def _best_thumb(d):
                t = d.get("thumbnail")
                if isinstance(t, str) and t.strip():
                    return t.strip()
                thumbs = d.get("thumbnails")
                best = None
                best_score = -1
                if isinstance(thumbs, list):
                    for item in thumbs:
                        if not isinstance(item, dict):
                            continue
                        u = item.get("url")
                        if not isinstance(u, str) or not u.startswith(("http://", "https://")):
                            continue
                        w = item.get("width") if isinstance(item.get("width"), (int, float)) else 0
                        h = item.get("height") if isinstance(item.get("height"), (int, float)) else 0
                        p = item.get("preference") if isinstance(item.get("preference"), (int, float)) else 0
                        score = max(0, int(w) * int(h)) + int(p) * 100
                        if best is None or score >= best_score:
                            best = u
                            best_score = score
                return best

            def main():
                if len(sys.argv) < 3:
                    sys.stderr.write("Missing yt-dlp executable path or URL.\n")
                    sys.exit(2)
                ytdlp, url = sys.argv[1], sys.argv[2]
                proc = subprocess.run(
                    [ytdlp, "--dump-single-json", "--no-playlist", "--no-warnings", "--", url],
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                )
                if proc.returncode != 0:
                    err_lines = [ln.strip() for ln in (proc.stderr or "").splitlines() if ln.strip()]
                    msg = err_lines[-1] if err_lines else f"yt-dlp exited with code {proc.returncode}"
                    sys.stderr.write(msg[:400] + "\n")
                    sys.exit(proc.returncode or 1)
                raw = (proc.stdout or "").lstrip("\ufeff").strip()
                if not raw:
                    sys.stderr.write("yt-dlp returned empty stdout.\n")
                    sys.exit(1)
                try:
                    data = json.loads(raw)
                except Exception as exc:
                    sys.stderr.write(f"Invalid JSON from yt-dlp: {type(exc).__name__}\n")
                    sys.exit(1)
                if not isinstance(data, dict):
                    sys.stderr.write("yt-dlp root JSON was not an object.\n")
                    sys.exit(1)
                if not data.get("formats") and isinstance(data.get("entries"), list):
                    for entry in data["entries"]:
                        if isinstance(entry, dict):
                            data = entry
                            break
                formats = []
                for f in (data.get("formats") or []):
                    if not isinstance(f, dict):
                        continue
                    ext = str(f.get("ext") or "mp4").strip().lower()
                    note = f.get("format_note")
                    if ext == "mhtml" or (isinstance(note, str) and note.strip().lower() == "storyboard"):
                        continue
                    vc = str(f.get("vcodec") or "none").strip()
                    ac = str(f.get("acodec") or "none").strip()
                    h = f.get("height")
                    if vc.lower() == "none" and ac.lower() == "none" and not (isinstance(h, (int, float)) and h > 0):
                        continue
                    formats.append({
                        "format_id": str(f.get("format_id") or ""),
                        "ext": ext,
                        "resolution": f.get("resolution"),
                        "width": f.get("width"),
                        "height": h,
                        "fps": f.get("fps"),
                        "vcodec": vc,
                        "acodec": ac,
                        "filesize": f.get("filesize"),
                        "filesize_approx": f.get("filesize_approx"),
                        "tbr": f.get("tbr"),
                        "abr": f.get("abr"),
                        "vbr": f.get("vbr"),
                        "language": f.get("language"),
                        "format_note": note,
                        "audio_channels": f.get("audio_channels"),
                    })
                desc = data.get("description")
                if isinstance(desc, str) and len(desc) > 4000:
                    desc = desc[:4000]
                payload = {
                    "id": data.get("id"),
                    "title": data.get("title") or data.get("fulltitle"),
                    "thumbnail": _best_thumb(data),
                    "duration": data.get("duration"),
                    "description": desc if isinstance(desc, str) else "",
                    "channel": data.get("channel"),
                    "uploader": data.get("uploader"),
                    "channel_id": data.get("channel_id"),
                    "extractor": data.get("extractor") or data.get("extractor_key"),
                    "formats": formats,
                    "subtitles": _clean_tracks(data.get("subtitles")),
                    "automatic_captions": _clean_tracks(data.get("automatic_captions")),
                }
                encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
                if len(encoded.encode("utf-8")) > 80000:
                    payload["description"] = (payload["description"] or "")[:800]
                    encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
                if len(encoded.encode("utf-8")) > 80000:
                    for k, v in payload["automatic_captions"].items():
                        v["exts"] = v["exts"][:2]
                    encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
                if len(encoded.encode("utf-8")) > 80000:
                    payload["formats"] = payload["formats"][-80:]
                    encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
                sys.stdout.write(encoded)

            main()
        """.trimIndent()

        /**
         * Strictly static, allowlisted Termux Python worker that executes yt-dlp with `shell=False`,
         * streams live progress and cancel polling to LoopCast's authenticated 127.0.0.1 bridge,
         * hashes the final file with SHA-256, transfers it into LoopCast's Personal Media Library
         * via HTTP PUT, and removes the Termux staging copy only after LoopCast returns 200 OK.
         */
        val STATIC_YTDLP_DOWNLOAD_WORKER_PY: String = """
            import hashlib, http.client, json, os, select, shutil, socket, subprocess, sys, time, traceback, urllib.parse

            def _parse_num(raw):
                if raw is None:
                    return 0.0
                s = str(raw).strip()
                if not s or s.lower() in ("na", "none", "unknown"):
                    return 0.0
                try:
                    return float(s)
                except Exception:
                    return 0.0

            def _check_bridge_health(host, port, timeout_sec=3.0):
                sock = None
                try:
                    sock = socket.create_connection((host, int(port)), timeout=timeout_sec)
                    sock.settimeout(timeout_sec)
                    req = f"GET /health HTTP/1.1\r\nHost: {host}:{port}\r\nConnection: close\r\n\r\n".encode("ascii")
                    sock.sendall(req)
                    status, body = _read_http_response(sock)
                    if status == 200:
                        return True, f"CONNECTED (HTTP 200: {body.strip()[:160]})"
                    return False, f"UNHEALTHY (HTTP {status}: {body.strip()[:160]})"
                except Exception as exc:
                    return False, f"UNREACHABLE ({type(exc).__name__}: {exc})"
                finally:
                    if sock is not None:
                        try:
                            sock.close()
                        except Exception:
                            pass

            def _post_progress(host, port, task_id, token, payload):
                conn = None
                try:
                    body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
                    conn = http.client.HTTPConnection(host, port, timeout=5)
                    conn.request(
                        "POST",
                        f"/progress/{task_id}",
                        body=body,
                        headers={
                            "Authorization": f"Bearer {token}",
                            "Content-Type": "application/json",
                            "Content-Length": str(len(body)),
                        },
                    )
                    resp = conn.getresponse()
                    raw = resp.read().decode("utf-8", errors="replace")
                    if resp.status == 200 and raw:
                        obj = json.loads(raw)
                        return bool(obj.get("cancel", False))
                except Exception as exc:
                    sys.stderr.write(f"BRIDGE_WARN: progress post failed ({type(exc).__name__}: {exc})\n")
                finally:
                    if conn:
                        try:
                            conn.close()
                        except Exception:
                            pass
                return False

            def _sha256_file(path):
                h = hashlib.sha256()
                with open(path, "rb") as f:
                    while True:
                        chunk = f.read(65536)
                        if not chunk:
                            break
                        h.update(chunk)
                return h.hexdigest()

            def _recv_until(sock, marker=b"\r\n\r\n", initial_buf=b"", max_bytes=65536):
                buf = bytearray(initial_buf)
                while marker not in buf:
                    if len(buf) >= max_bytes:
                        raise ValueError("HTTP response header exceeded maximum allowed size")
                    chunk = sock.recv(4096)
                    if not chunk:
                        break
                    buf.extend(chunk)
                idx = buf.find(marker)
                if idx == -1:
                    return bytes(buf), b""
                return bytes(buf[:idx]), bytes(buf[idx + len(marker):])

            def _parse_http_head(raw_head):
                text = raw_head.decode("iso-8859-1", errors="replace")
                lines = text.split("\r\n")
                if not lines or not lines[0].startswith("HTTP/"):
                    raise http.client.BadStatusLine(lines[0] if lines else "")
                status_parts = lines[0].split(" ", 2)
                if len(status_parts) < 2:
                    raise http.client.BadStatusLine(lines[0])
                status_code = int(status_parts[1])
                headers = {}
                for hline in lines[1:]:
                    if ":" in hline:
                        k, v = hline.split(":", 1)
                        headers[k.strip().lower()] = v.strip()
                return status_code, headers

            def _read_http_response(sock, initial_buf=b""):
                buf = initial_buf
                while True:
                    head_bytes, rest = _recv_until(sock, b"\r\n\r\n", buf)
                    if not head_bytes:
                        raise http.client.RemoteDisconnected("Bridge closed connection without HTTP response")
                    status_code, headers = _parse_http_head(head_bytes)
                    if status_code == 100:
                        buf = rest
                        continue
                    break

                body_chunks = []
                if headers.get("transfer-encoding", "").lower() == "chunked":
                    data = bytearray(rest)
                    while True:
                        while b"\r\n" not in data:
                            more = sock.recv(4096)
                            if not more:
                                break
                            data.extend(more)
                        nl = data.find(b"\r\n")
                        if nl == -1:
                            break
                        size_str = data[:nl].split(b";", 1)[0].strip()
                        chunk_len = int(size_str, 16)
                        del data[:nl + 2]
                        if chunk_len == 0:
                            break
                        while len(data) < chunk_len + 2:
                            more = sock.recv(4096)
                            if not more:
                                break
                            data.extend(more)
                        body_chunks.append(bytes(data[:chunk_len]))
                        del data[:chunk_len + 2]
                elif "content-length" in headers:
                    target_len = max(0, int(headers["content-length"]))
                    body_chunks.append(rest[:target_len])
                    received = len(rest[:target_len])
                    while received < target_len:
                        more = sock.recv(min(65536, target_len - received))
                        if not more:
                            break
                        body_chunks.append(more)
                        received += len(more)
                else:
                    if rest:
                        body_chunks.append(rest)
                    while True:
                        more = sock.recv(65536)
                        if not more:
                            break
                        body_chunks.append(more)

                return status_code, b"".join(body_chunks).decode("utf-8", errors="replace")

            def _try_read_early_error(sock):
                try:
                    sock.settimeout(1.0)
                    raw = sock.recv(8192)
                    if raw and raw.startswith(b"HTTP/"):
                        return _read_http_response(sock, raw)
                except Exception:
                    pass
                return None

            def _upload_file_once(host, port, task_id, token, filepath, title, size, sha, ext, safe_title):
                sock = socket.create_connection((host, int(port)), timeout=15.0)
                sock.settimeout(300.0)
                try:
                    try:
                        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                    except Exception:
                        pass

                    request_headers = (
                        f"PUT /upload/{task_id} HTTP/1.1\r\n"
                        f"Host: {host}:{port}\r\n"
                        f"Authorization: Bearer {token}\r\n"
                        f"Content-Type: application/octet-stream\r\n"
                        f"Content-Length: {size}\r\n"
                        f"Expect: 100-continue\r\n"
                        f"X-File-Ext: {ext}\r\n"
                        f"X-File-Title: {safe_title}\r\n"
                        f"X-File-Sha256: {sha}\r\n"
                        f"X-File-Size: {size}\r\n"
                        f"Connection: close\r\n"
                        f"\r\n"
                    ).encode("utf-8")
                    sock.sendall(request_headers)

                    # Give bridge up to 0.5s to reject pre-flight (auth/storage/cancel) or send 100 Continue
                    readable, _, _ = select.select([sock], [], [], 0.5)
                    if readable:
                        peek_buf = sock.recv(8192)
                        if not peek_buf:
                            raise http.client.RemoteDisconnected("Bridge closed socket during Expect: 100-continue handshake")
                        head_bytes, rest = _recv_until(sock, b"\r\n\r\n", peek_buf)
                        early_status, _ = _parse_http_head(head_bytes)
                        if early_status != 100:
                            # Server rejected upload cleanly before body transfer; return status + JSON body
                            return _read_http_response(sock, head_bytes + b"\r\n\r\n" + rest)

                    # Stream file in 64KB chunks without loading the file into RAM
                    try:
                        with open(filepath, "rb") as f:
                            while True:
                                buf = f.read(65536)
                                if not buf:
                                    break
                                sock.sendall(buf)
                    except (BrokenPipeError, ConnectionResetError):
                        early = _try_read_early_error(sock)
                        if early is not None:
                            return early
                        raise

                    return _read_http_response(sock)
                finally:
                    try:
                        sock.close()
                    except Exception:
                        pass

            def _upload_file(host, port, task_id, token, filepath, title):
                if not filepath:
                    raise FileNotFoundError("final_path is empty or None")
                if not os.path.exists(filepath):
                    raise FileNotFoundError(f"Downloaded file does not exist at final_path: {filepath}")
                if not os.path.isfile(filepath):
                    raise IsADirectoryError(f"final_path is not a regular file: {filepath}")
                if not os.access(filepath, os.R_OK):
                    try:
                        os.chmod(filepath, 0o644)
                    except Exception:
                        pass
                if not os.access(filepath, os.R_OK):
                    raise PermissionError(f"Downloaded file is not readable: {filepath}")

                size = os.path.getsize(filepath)
                if size <= 0:
                    raise ValueError(f"Downloaded file is empty (0 bytes): {filepath}")

                sha = _sha256_file(filepath)
                ext = os.path.splitext(filepath)[1].lstrip(".").lower() or "mp4"
                safe_title = urllib.parse.quote(title or os.path.splitext(os.path.basename(filepath))[0], safe="")

                last_exc = None
                backoff_delays = [0.5, 1.5]
                for attempt in range(3):
                    try:
                        return _upload_file_once(host, port, task_id, token, filepath, title, size, sha, ext, safe_title)
                    except (ConnectionRefusedError, ConnectionResetError, BrokenPipeError, TimeoutError, socket.timeout, http.client.HTTPException, OSError) as exc:
                        last_exc = exc
                        if attempt < len(backoff_delays):
                            time.sleep(backoff_delays[attempt])
                            continue
                        raise
                raise last_exc

            def _emit_bridge_failure(
                summary,
                exc=None,
                tb_text="",
                upload_status=None,
                resp_body=None,
                final_path=None,
                host="127.0.0.1",
                port=0,
                bridge_status=None
            ):
                exists = bool(final_path and os.path.exists(final_path))
                is_file = bool(final_path and os.path.isfile(final_path))
                readable = bool(final_path and os.access(final_path, os.R_OK)) if exists else False
                file_size = os.path.getsize(final_path) if is_file else -1
                if bridge_status is None and port:
                    _, bridge_status = _check_bridge_health(host, port, timeout_sec=2.0)

                exc_type = type(exc).__name__ if exc is not None else "BridgeHttpError"
                exc_msg = str(exc) if exc is not None else (summary or "HTTP error from LoopCast bridge")
                status_str = str(upload_status) if upload_status is not None else "N/A"
                body_str = (resp_body if resp_body is not None else "N/A").strip() or "(empty)"
                path_str = final_path or "None"
                trace_str = (tb_text or "").strip() or "N/A (no Python exception raised)"

                report = (
                    f"BRIDGE_ERROR: {summary}\n"
                    f"ExceptionType: {exc_type}\n"
                    f"ExceptionMessage: {exc_msg}\n"
                    f"UploadHttpStatus: {status_str}\n"
                    f"ServerResponseBody: {body_str}\n"
                    f"FinalPath: {path_str}\n"
                    f"FileExists: {exists} (isFile={is_file})\n"
                    f"FileReadable: {readable}\n"
                    f"FileSizeBytes: {file_size}\n"
                    f"BridgeConnectionStatus: {bridge_status or 'UNKNOWN'}\n"
                    f"CompleteTraceback:\n{trace_str}\n"
                )
                sys.stderr.write(report)
                sys.stderr.flush()

            def _is_media_candidate(name):
                lower = name.lower()
                ignored_suffixes = (
                    ".part", ".ytdl", ".temp", ".tmp",
                    ".jpg", ".jpeg", ".png", ".webp", ".gif",
                    ".vtt", ".srt", ".ass", ".ssa", ".lrc", ".ttml", ".srv1", ".srv2", ".srv3",
                    ".json", ".description", ".txt"
                )
                return not lower.endswith(ignored_suffixes)

            def main():
                if len(sys.argv) < 11:
                    _emit_bridge_failure(
                        f"Missing download worker arguments (got {len(sys.argv) - 1}, expected 10)",
                        exc=ValueError("Invalid worker argument count")
                    )
                    sys.exit(2)
                ytdlp = sys.argv[1]
                task_id = sys.argv[2]
                bridge_url = sys.argv[3]
                token = sys.argv[4]
                url = sys.argv[5]
                fmt_selector = sys.argv[6]
                mode = sys.argv[7]
                merge_fmt = sys.argv[8].strip().lower()
                audio_ext = sys.argv[9].strip().lower()
                title = sys.argv[10]

                parsed = urllib.parse.urlparse(bridge_url)
                host = parsed.hostname or "127.0.0.1"
                port = parsed.port or 0
                if host != "127.0.0.1" or port <= 0 or port > 65535:
                    _emit_bridge_failure(
                        f"Invalid bridge endpoint '{bridge_url}' (must target http://127.0.0.1:<port>)",
                        exc=ValueError(f"Invalid bridge endpoint: {bridge_url}"),
                        host=host,
                        port=port,
                        bridge_status="INVALID_CONFIG"
                    )
                    sys.exit(3)

                # Verify bridge server is reachable BEFORE starting download
                healthy, bridge_status = _check_bridge_health(host, port, timeout_sec=3.0)
                if not healthy:
                    time.sleep(0.4)
                    healthy, bridge_status = _check_bridge_health(host, port, timeout_sec=3.0)
                if not healthy:
                    _emit_bridge_failure(
                        f"LoopCast private library bridge unreachable on {host}:{port} before download ({bridge_status})",
                        exc=ConnectionError(bridge_status),
                        host=host,
                        port=port,
                        bridge_status=bridge_status
                    )
                    sys.exit(6)

                work_root = os.path.expanduser("~/loopcast/downloads")
                job_dir = os.path.join(work_root, f".lc_job_{task_id}")
                os.makedirs(job_dir, exist_ok=True)
                out_tpl = os.path.join(job_dir, "media.%(ext)s")

                cmd = [
                    ytdlp,
                    "--newline",
                    "--no-playlist",
                    "--no-simulate",
                    "--progress",
                    "--continue",
                    "--no-mtime",
                    "--progress-template",
                    "download:LC_PROG|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.eta)s",
                    "--print",
                    "after_move:LC_FINAL:%(filepath)s",
                    "-o", out_tpl,
                    "-f", fmt_selector,
                ]
                ffmpeg_bin = os.path.join(os.path.dirname(ytdlp), "ffmpeg")
                if os.path.isfile(ffmpeg_bin) and os.access(ffmpeg_bin, os.X_OK):
                    cmd.extend(["--ffmpeg-location", ffmpeg_bin])
                if mode == "VIDEO_AUDIO" and merge_fmt:
                    cmd.extend(["--merge-output-format", merge_fmt])
                elif mode == "AUDIO_ONLY" and audio_ext:
                    cmd.extend(["-x", "--audio-format", audio_ext, "--audio-quality", "0"])
                cmd.extend(["--", url])

                _post_progress(host, port, task_id, token, {
                    "stage": "Starting yt-dlp",
                    "percent": 0.0,
                    "downloaded_bytes": 0,
                    "total_bytes": 0,
                    "speed_bps": 0,
                    "eta_sec": -1,
                })

                proc = subprocess.Popen(
                    cmd,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    bufsize=1,
                )

                final_path = None
                last_lines = []
                last_post = 0.0
                cancelled = False
                try:
                    for raw_line in proc.stdout:
                        line = raw_line.strip()
                        if not line:
                            continue
                        if line.startswith("LC_FINAL:"):
                            candidate = line[len("LC_FINAL:"):].strip()
                            if candidate and candidate.lower() not in ("na", "none"):
                                final_path = os.path.abspath(os.path.expanduser(candidate))
                            continue
                        if line.startswith("LC_PROG|"):
                            parts = line.split("|")
                            dl = int(_parse_num(parts[1] if len(parts) > 1 else 0))
                            tot = int(_parse_num(parts[2] if len(parts) > 2 else 0))
                            est = int(_parse_num(parts[3] if len(parts) > 3 else 0))
                            total = tot if tot > 0 else est
                            spd = int(_parse_num(parts[4] if len(parts) > 4 else 0))
                            eta = int(_parse_num(parts[5] if len(parts) > 5 else -1))
                            pct = (dl * 100.0 / total) if total > 0 else 0.0
                            now = time.monotonic()
                            if now - last_post >= 0.35 or pct >= 99.9:
                                last_post = now
                                if _post_progress(host, port, task_id, token, {
                                    "stage": "Downloading",
                                    "percent": min(99.0, max(0.0, pct)),
                                    "downloaded_bytes": dl,
                                    "total_bytes": total,
                                    "speed_bps": spd,
                                    "eta_sec": eta,
                                }):
                                    cancelled = True
                                    proc.terminate()
                                    break
                            continue
                        if "[Merger]" in line or "Merging formats" in line:
                            _post_progress(host, port, task_id, token, {
                                "stage": "Merging Video + Audio (FFmpeg)",
                                "percent": 99.0,
                                "downloaded_bytes": 0,
                                "total_bytes": 0,
                                "speed_bps": 0,
                                "eta_sec": 0,
                            })
                        elif "[ExtractAudio]" in line:
                            _post_progress(host, port, task_id, token, {
                                "stage": "Converting Audio (FFmpeg)",
                                "percent": 99.0,
                                "downloaded_bytes": 0,
                                "total_bytes": 0,
                                "speed_bps": 0,
                                "eta_sec": 0,
                            })
                        last_lines.append(line)
                        if len(last_lines) > 25:
                            last_lines.pop(0)
                    rc = proc.wait()
                finally:
                    if cancelled:
                        shutil.rmtree(job_dir, ignore_errors=True)
                        sys.stderr.write("CANCELLED_BY_USER\n")
                        sys.exit(130)

                if rc != 0:
                    shutil.rmtree(job_dir, ignore_errors=True)
                    tail = "\n".join(last_lines[-8:]) if last_lines else f"yt-dlp exited with code {rc}"
                    sys.stderr.write(tail[:1200] + "\n")
                    sys.exit(rc)

                if not final_path or not os.path.isfile(final_path) or not _is_media_candidate(os.path.basename(final_path)):
                    candidates = [
                        os.path.join(job_dir, name)
                        for name in os.listdir(job_dir)
                        if os.path.isfile(os.path.join(job_dir, name)) and _is_media_candidate(name)
                    ]
                    candidates.sort(key=lambda p: os.path.getsize(p), reverse=True)
                    final_path = candidates[0] if candidates else final_path

                if not final_path or not os.path.isfile(final_path) or os.path.getsize(final_path) <= 0:
                    _emit_bridge_failure(
                        f"Download finished but output media file is missing or empty in {job_dir}",
                        exc=FileNotFoundError(f"No valid media file found in {job_dir} (final_path={final_path})"),
                        final_path=final_path,
                        host=host,
                        port=port
                    )
                    shutil.rmtree(job_dir, ignore_errors=True)
                    sys.exit(4)

                final_size = os.path.getsize(final_path)
                _post_progress(host, port, task_id, token, {
                    "stage": "Transferring to LoopCast Library",
                    "percent": 99.5,
                    "downloaded_bytes": final_size,
                    "total_bytes": final_size,
                    "speed_bps": 0,
                    "eta_sec": 0,
                })

                try:
                    status, resp_body = _upload_file(host, port, task_id, token, final_path, title)
                except Exception as exc:
                    tb_text = traceback.format_exc()
                    _emit_bridge_failure(
                        f"_upload_file failed with {type(exc).__name__}: {exc}",
                        exc=exc,
                        tb_text=tb_text,
                        upload_status=None,
                        resp_body=None,
                        final_path=final_path,
                        host=host,
                        port=port
                    )
                    sys.exit(5)

                if status != 200:
                    server_err = resp_body
                    try:
                        parsed_err = json.loads(resp_body)
                        if isinstance(parsed_err, dict) and parsed_err.get("error"):
                            server_err = parsed_err["error"]
                    except Exception:
                        pass
                    _emit_bridge_failure(
                        f"Bridge upload rejected with HTTP {status}: {server_err}",
                        exc=RuntimeError(f"HTTP {status}: {server_err}"),
                        tb_text="",
                        upload_status=status,
                        resp_body=resp_body,
                        final_path=final_path,
                        host=host,
                        port=port
                    )
                    sys.exit(5)

                shutil.rmtree(job_dir, ignore_errors=True)
                sys.stdout.write(json.dumps({"ok": True, "transferred": True, "final_path": final_path, "bytes": final_size}))

            try:
                main()
            except SystemExit:
                raise
            except Exception as fatal_exc:
                _emit_bridge_failure(
                    f"Unhandled worker exception {type(fatal_exc).__name__}: {fatal_exc}",
                    exc=fatal_exc,
                    tb_text=traceback.format_exc()
                )
                sys.exit(1)
        """.trimIndent()

        /**
         * Strictly static, allowlisted Termux Python worker that pulls a media file or manifest
         * from LoopCast's authenticated `127.0.0.1/outbound/<key>` endpoint in 64KB chunks and
         * writes it atomically into `~/loopcast/media/<destFileName>` (reusing exact-size cached files).
         */
        val STATIC_MEDIA_STAGE_WORKER_PY: String = """
            import http.client, json, os, socket, sys, traceback, urllib.parse

            def _emit_err(summary, exc=None, dest_path="", bridge_status="UNKNOWN"):
                exc_type = type(exc).__name__ if exc is not None else "StageError"
                exc_msg = str(exc) if exc is not None else summary
                sys.stderr.write(
                    f"BRIDGE_ERROR: {summary}\n"
                    f"ExceptionType: {exc_type}\n"
                    f"ExceptionMessage: {exc_msg}\n"
                    f"DestPath: {dest_path}\n"
                    f"BridgeConnectionStatus: {bridge_status}\n"
                    f"CompleteTraceback:\n{traceback.format_exc()}\n"
                )
                sys.stderr.flush()

            def _safe_dest_name(raw_name):
                base = os.path.basename((raw_name or "").replace("\\", "/")).strip()
                if not base or base in (".", "..") or ".." in base:
                    raise ValueError(f"Unsafe stage filename: {raw_name}")
                return base

            def main():
                if len(sys.argv) < 6:
                    _emit_err(f"Missing media stage arguments (got {len(sys.argv) - 1}, expected 5)")
                    sys.exit(2)

                bridge_url = sys.argv[1]
                token = sys.argv[2]
                media_key = sys.argv[3]
                dest_name = _safe_dest_name(sys.argv[4])
                try:
                    expected_size = int(sys.argv[5])
                except Exception:
                    expected_size = -1

                media_dir = os.path.expanduser("~/loopcast/media")
                os.makedirs(media_dir, exist_ok=True)
                dest_path = os.path.join(media_dir, dest_name)

                if expected_size > 0 and os.path.isfile(dest_path):
                    actual_size = os.path.getsize(dest_path)
                    if actual_size == expected_size:
                        try:
                            os.chmod(dest_path, 0o644)
                        except Exception:
                            pass
                        sys.stdout.write(json.dumps({
                            "ok": True,
                            "path": dest_path,
                            "bytes": actual_size,
                            "cached": True
                        }))
                        return

                parsed = urllib.parse.urlparse(bridge_url)
                host = parsed.hostname or "127.0.0.1"
                port = parsed.port or 0
                if host != "127.0.0.1" or port <= 0 or port > 65535:
                    _emit_err(f"Invalid bridge endpoint: {bridge_url}", exc=ValueError(bridge_url), dest_path=dest_path)
                    sys.exit(3)

                part_path = os.path.join(media_dir, f".{dest_name}.part")
                conn = None
                received = 0
                try:
                    conn = http.client.HTTPConnection(host, port, timeout=30)
                    conn.request("GET", f"/outbound/{media_key}", headers={
                        "Authorization": f"Bearer {token}",
                        "Connection": "close",
                    })
                    resp = conn.getresponse()
                    if resp.status != 200:
                        err_body = resp.read(4096).decode("utf-8", errors="replace")
                        _emit_err(
                            f"Outbound media bridge returned HTTP {resp.status}: {err_body}",
                            exc=RuntimeError(f"HTTP {resp.status}: {err_body}"),
                            dest_path=dest_path,
                            bridge_status=f"HTTP_{resp.status}"
                        )
                        sys.exit(5)

                    with open(part_path, "wb") as out_f:
                        while True:
                            chunk = resp.read(65536)
                            if not chunk:
                                break
                            out_f.write(chunk)
                            received += len(chunk)

                    if received <= 0:
                        raise ValueError(f"Staged file is empty (0 bytes) for media_key={media_key}")
                    if expected_size > 0 and received != expected_size:
                        raise IOError(f"Incomplete outbound transfer ({received} of {expected_size} bytes received)")

                    os.replace(part_path, dest_path)
                    try:
                        os.chmod(dest_path, 0o644)
                    except Exception:
                        pass
                    sys.stdout.write(json.dumps({
                        "ok": True,
                        "path": dest_path,
                        "bytes": received,
                        "cached": False
                    }))
                except SystemExit:
                    raise
                except Exception as exc:
                    if os.path.exists(part_path):
                        try:
                            os.remove(part_path)
                        except Exception:
                            pass
                    _emit_err(f"Failed staging media to {dest_path}: {type(exc).__name__}: {exc}", exc=exc, dest_path=dest_path, bridge_status="ERROR")
                    sys.exit(6)
                finally:
                    if conn is not None:
                        try:
                            conn.close()
                        except Exception:
                            pass

            main()
        """.trimIndent()

        /**
         * Strictly static, allowlisted Termux Python launcher for continuous live streams.
         * Spawns FFmpeg in its own detached session (`start_new_session=True`), records PID in
         * `~/loopcast/active_stream.pid`, redirects output to `~/loopcast/stream_<taskId>.log`,
         * monitors startup for ~2.2s to surface immediate input/encoder/RTMP errors immediately,
         * and exits 0 cleanly once the broadcast pipeline is verified running live.
         */
        val STATIC_STREAM_LAUNCHER_PY: String = """
            import json, os, signal, subprocess, sys, time

            def _terminate_existing(pid_file):
                if not os.path.isfile(pid_file):
                    return
                try:
                    with open(pid_file, "r", encoding="utf-8") as f:
                        info = json.load(f)
                    old_pid = int(info.get("pid") or 0)
                except Exception:
                    old_pid = 0
                if old_pid > 1:
                    cmdline = ""
                    try:
                        with open(f"/proc/{old_pid}/cmdline", "rb") as cf:
                            cmdline = cf.read().decode("utf-8", errors="ignore")
                    except Exception:
                        cmdline = ""
                    if "ffmpeg" in cmdline:
                        for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGKILL):
                            try:
                                os.kill(old_pid, sig)
                            except ProcessLookupError:
                                break
                            except Exception:
                                break
                            time.sleep(0.35)
                            try:
                                os.kill(old_pid, 0)
                            except ProcessLookupError:
                                break
                try:
                    os.remove(pid_file)
                except Exception:
                    pass

            def _extract_error_tail(log_path, fallback):
                if not os.path.isfile(log_path):
                    return fallback
                try:
                    with open(log_path, "r", encoding="utf-8", errors="replace") as f:
                        lines = [ln.strip() for ln in f.read().splitlines() if ln.strip()]
                except Exception:
                    return fallback
                # Ignore progress frame= lines when summarizing fatal stderr
                non_prog = [ln for ln in lines if not ln.startswith("frame=")]
                selected = non_prog[-12:] if non_prog else lines[-12:]
                return "\n".join(selected) if selected else fallback

            def main():
                if len(sys.argv) < 4:
                    sys.stderr.write("ERROR: Missing stream launcher arguments.\n")
                    sys.exit(2)

                task_id = sys.argv[1]
                ffmpeg_path = sys.argv[2]
                ff_args = sys.argv[3:]

                root_dir = os.path.expanduser("~/loopcast")
                os.makedirs(root_dir, exist_ok=True)
                pid_file = os.path.join(root_dir, "active_stream.pid")
                log_file = os.path.join(root_dir, f"stream_{task_id}.log")

                _terminate_existing(pid_file)

                log_fh = open(log_file, "w", encoding="utf-8", errors="replace")
                try:
                    proc = subprocess.Popen(
                        [ffmpeg_path] + ff_args,
                        stdin=subprocess.DEVNULL,
                        stdout=log_fh,
                        stderr=subprocess.STDOUT,
                        start_new_session=True,
                        close_fds=True,
                    )
                except Exception as exc:
                    log_fh.close()
                    sys.stderr.write(f"ERROR: Failed to launch FFmpeg ({type(exc).__name__}: {exc})\n")
                    sys.exit(1)

                try:
                    with open(pid_file, "w", encoding="utf-8") as pf:
                        json.dump({"pid": proc.pid, "task_id": task_id, "log_file": log_file}, pf)
                except Exception:
                    pass

                log_fh.close()

                # Verify FFmpeg survives initial input/encoder/RTMP startup (~2.2s)
                deadline = time.monotonic() + 2.2
                rc = None
                while time.monotonic() < deadline:
                    rc = proc.poll()
                    if rc is not None:
                        break
                    time.sleep(0.15)

                if rc is None:
                    sys.stdout.write(json.dumps({
                        "ok": True,
                        "pid": proc.pid,
                        "task_id": task_id,
                        "log_file": log_file,
                        "live": True,
                    }))
                    return

                try:
                    if os.path.isfile(pid_file):
                        with open(pid_file, "r", encoding="utf-8") as pf:
                            info = json.load(pf)
                        if int(info.get("pid") or 0) == proc.pid:
                            os.remove(pid_file)
                except Exception:
                    pass

                tail = _extract_error_tail(log_file, f"FFmpeg exited immediately with code {rc}.")
                sys.stderr.write(tail + "\n")
                sys.exit(rc if rc != 0 else 1)

            main()
        """.trimIndent()

        /**
         * Strictly static, allowlisted Termux Python stopper for LoopCast's active stream PID.
         */
        val STATIC_STREAM_STOP_PY: String = """
            import json, os, signal, subprocess, sys, time

            def main():
                root_dir = os.path.expanduser("~/loopcast")
                pid_file = os.path.join(root_dir, "active_stream.pid")
                stopped = False
                if os.path.isfile(pid_file):
                    try:
                        with open(pid_file, "r", encoding="utf-8") as f:
                            info = json.load(f)
                        pid = int(info.get("pid") or 0)
                    except Exception:
                        pid = 0
                    if pid > 1:
                        cmdline = ""
                        try:
                            with open(f"/proc/{pid}/cmdline", "rb") as cf:
                                cmdline = cf.read().decode("utf-8", errors="ignore")
                        except Exception:
                            cmdline = ""
                        if "ffmpeg" in cmdline:
                            for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGKILL):
                                try:
                                    os.kill(pid, sig)
                                    stopped = True
                                except ProcessLookupError:
                                    stopped = True
                                    break
                                except Exception:
                                    break
                                time.sleep(0.4)
                                try:
                                    os.kill(pid, 0)
                                except ProcessLookupError:
                                    break
                    try:
                        os.remove(pid_file)
                    except Exception:
                        pass

                if not stopped:
                    try:
                        subprocess.run(["pkill", "-INT", "ffmpeg"], check=False)
                    except Exception:
                        pass

                sys.stdout.write(json.dumps({"ok": True, "stopped": stopped}))

            main()
        """.trimIndent()

        fun deliverResult(
            requestId: String,
            exitCode: Int,
            stdout: String,
            stderr: String,
            errCode: Int,
            errMsg: String,
            stdoutOriginalLength: Int? = null,
            stderrOriginalLength: Int? = null
        ) {
            AndroidTermuxCommandTransport.deliverResult(
                requestId = requestId,
                exitCode = exitCode,
                stdout = stdout,
                stderr = stderr,
                errCode = errCode,
                errMsg = errMsg,
                stdoutOriginalLength = stdoutOriginalLength,
                stderrOriginalLength = stderrOriginalLength
            )
        }
    }
}
