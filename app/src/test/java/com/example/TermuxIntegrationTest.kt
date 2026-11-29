package com.example

import android.app.Activity
import com.example.engine.TermuxBridge
import com.example.engine.TermuxCommandOutput
import com.example.engine.TermuxCommandTransport
import com.example.engine.TermuxConstants
import com.example.engine.TermuxPackageDetails
import com.example.engine.TermuxPermissionManager
import com.example.engine.TermuxPermissionState
import com.example.engine.TermuxSystemProbe
import com.example.model.DiagnosticCheckState
import com.example.model.TermuxErrorCode
import com.example.security.TermuxSecurityPolicy
import com.example.service.TermuxResultReceiver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Comprehensive JVM verification suite covering all 15 Termux integration test scenarios,
 * security policy enforcement, result bundle errCode (-1 = Activity.RESULT_OK) handling,
 * manifest package visibility, and idempotent termux.properties configuration.
 */
class TermuxIntegrationTest {

    private class FakeSystemProbe(
        var termuxPackage: TermuxPackageDetails? = TermuxPackageDetails("com.termux", "0.118.1", 118),
        var serviceResolvable: Boolean = true,
        var permissionDeclaredInApk: Boolean = true,
        var permissionDefinedOnDevice: Boolean = true,
        var permissionGranted: Boolean = true
    ) : TermuxSystemProbe {
        override fun getTermuxPackageInfo(): TermuxPackageDetails? = termuxPackage
        override fun canResolveRunCommandService(): Boolean = serviceResolvable
        override fun isPermissionDeclaredInAppManifest(permission: String): Boolean = permissionDeclaredInApk
        override fun isPermissionDefinedOnDevice(permission: String): Boolean = permissionDefinedOnDevice
        override fun isPermissionGranted(permission: String): Boolean = permissionGranted
    }

    private class RecordingTransport(
        private val handler: (executablePath: String, arguments: List<String>, workDir: String) -> TermuxCommandOutput
    ) : TermuxCommandTransport {
        val dispatched = mutableListOf<Triple<String, List<String>, String>>()

        override suspend fun execute(
            executablePath: String,
            arguments: List<String>,
            workDir: String,
            background: Boolean,
            label: String,
            description: String,
            timeoutMs: Long
        ): TermuxCommandOutput {
            dispatched += Triple(executablePath, arguments, workDir)
            return handler(executablePath, arguments, workDir)
        }
    }

    private fun healthyProbeStdout(
        nonce: String,
        externalApps: String = "true",
        dirMedia: Boolean = true,
        dirDownloads: Boolean = true,
        dirRecordings: Boolean = true,
        dirConverted: Boolean = true,
        storageRwOk: Boolean = true,
        sharedStorageLinked: Boolean = true,
        ffmpegExists: Boolean = true,
        pythonExists: Boolean = true,
        ytdlpExists: Boolean = true
    ): String = """
        NONCE=$nonce
        EXTERNAL_APPS=$externalApps
        DIR_MEDIA=$dirMedia
        DIR_DOWNLOADS=$dirDownloads
        DIR_RECORDINGS=$dirRecordings
        DIR_CONVERTED=$dirConverted
        STORAGE_RW_OK=$storageRwOk
        SHARED_STORAGE_LINKED=$sharedStorageLinked
        FFMPEG_EXISTS=$ffmpegExists
        PYTHON_EXISTS=$pythonExists
        YTDLP_EXISTS=$ytdlpExists
    """.trimIndent()

    @Test
    fun tc01_termuxNotInstalled_reportsFailureAndNeverDispatchesCommands() = runTest {
        val probe = FakeSystemProbe(termuxPackage = null, serviceResolvable = false, permissionGranted = false)
        val transport = RecordingTransport { _, _, _ -> error("Must not dispatch when Termux is missing") }
        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }

        val status = bridge.inspectEnvironment(userConsentGranted = true)

        assertFalse(status.termuxInstalled)
        assertFalse(status.isReadyForStreaming)
        assertFalse(status.isFullyReady)
        assertEquals(TermuxPermissionState.TERMUX_NOT_INSTALLED, status.permissionState)
        assertEquals(TermuxErrorCode.TERMUX_NOT_INSTALLED, status.primaryErrorCode)
        assertTrue(transport.dispatched.isEmpty())
        assertEquals(10, status.checks.size)
        assertEquals(DiagnosticCheckState.FAILED, status.checks[0].state)
    }

    @Test
    fun tc02_incompatibleTermuxBuild_detectsMissingRunCommandService() = runTest {
        val probe = FakeSystemProbe(
            termuxPackage = TermuxPackageDetails("com.termux", "0.101", 101),
            serviceResolvable = false,
            permissionDefinedOnDevice = false,
            permissionGranted = false
        )
        val transport = RecordingTransport { _, _, _ -> error("Must not dispatch to incompatible Termux") }
        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }

        val status = bridge.inspectEnvironment(userConsentGranted = true)

        assertTrue(status.termuxInstalled)
        assertFalse(status.termuxCompatible)
        assertEquals(TermuxPermissionState.TERMUX_INCOMPATIBLE, status.permissionState)
        assertEquals(TermuxErrorCode.TERMUX_INCOMPATIBLE, status.primaryErrorCode)
        assertTrue(transport.dispatched.isEmpty())
    }

    @Test
    fun tc03a_permissionNotDeclaredInApk_showsDeveloperConfigError() = runTest {
        val probe = FakeSystemProbe(permissionDeclaredInApk = false, permissionGranted = false)
        val transport = RecordingTransport { _, _, _ -> error("Must not dispatch") }
        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }

        val status = bridge.inspectEnvironment(userConsentGranted = true)

        assertFalse(status.permissionDeclaredInApk)
        assertEquals(TermuxPermissionState.NOT_DECLARED_IN_APK, status.permissionState)
        assertEquals(TermuxErrorCode.PERMISSION_NOT_DECLARED_IN_APK, status.primaryErrorCode)
        assertEquals(DiagnosticCheckState.FAILED, status.checks[1].state)
    }

    @Test
    fun tc03b_runCommandPermissionMissing_reportsActionRequiredAndDenialSettingsFallback() = runTest {
        val probe = FakeSystemProbe(permissionGranted = false)
        val transport = RecordingTransport { _, _, _ -> error("Must not dispatch without permission") }
        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }

        val initial = bridge.inspectEnvironment(userConsentGranted = true, hasRequestedOnce = false, shouldShowRationale = false)
        assertEquals(TermuxPermissionState.NOT_GRANTED_CAN_REQUEST, initial.permissionState)
        assertEquals(DiagnosticCheckState.ACTION_REQUIRED, initial.checks[1].state)
        assertFalse(initial.isFullyReady)

        val afterDenial = bridge.inspectEnvironment(userConsentGranted = true, hasRequestedOnce = true, shouldShowRationale = false)
        assertEquals(TermuxPermissionState.DENIED_OPEN_SETTINGS, afterDenial.permissionState)
        assertNotNull(afterDenial.primaryRecoveryInstruction)
        assertTrue(transport.dispatched.isEmpty())
    }

    @Test
    fun tc04_tc06_tc07_tc08_tc09_tc10_tc11_tc12_tc13_fullRealVerificationPasses10Of10() = runTest {
        val probe = FakeSystemProbe(permissionGranted = true)
        val transport = RecordingTransport { execPath, args, _ ->
            when (execPath) {
                TermuxConstants.SH_PATH -> {
                    val nonce = args.last()
                    TermuxCommandOutput(
                        executed = true,
                        exitCode = 0,
                        stdout = healthyProbeStdout(nonce = nonce),
                        stderr = "",
                        durationMs = 145L
                    )
                }
                TermuxConstants.FFMPEG_PATH -> {
                    if (args == listOf("-version")) {
                        TermuxCommandOutput(
                            executed = true,
                            exitCode = 0,
                            stdout = "ffmpeg version 7.1 Copyright (c) 2000-2024 the FFmpeg developers",
                            stderr = ""
                        )
                    } else {
                        TermuxCommandOutput(
                            executed = true,
                            exitCode = 0,
                            stdout = " V..... libx264  V..... h264_mediacodec  A..... aac",
                            stderr = ""
                        )
                    }
                }
                TermuxConstants.PYTHON_PATH -> TermuxCommandOutput(
                    executed = true,
                    exitCode = 0,
                    stdout = "Python 3.12.7",
                    stderr = ""
                )
                TermuxConstants.YT_DLP_PATH -> TermuxCommandOutput(
                    executed = true,
                    exitCode = 0,
                    stdout = "2026.01.15",
                    stderr = ""
                )
                else -> error("Unexpected executable: $execPath")
            }
        }

        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }
        val status = bridge.inspectEnvironment(userConsentGranted = true)

        assertTrue(status.isReadyForStreaming)
        assertTrue(status.isFullyReady)
        assertEquals(10, status.passedCheckCount)
        assertEquals(10, status.totalCheckCount)
        assertTrue(status.checks.all { it.state == DiagnosticCheckState.VERIFIED })
        assertTrue(status.ffmpegVersion!!.contains("ffmpeg version 7.1"))
        assertEquals("Python 3.12.7", status.pythonVersion)
        assertEquals("2026.01.15", status.ytdlpVersion)
        assertTrue(status.directoriesVerified)
        assertTrue(status.storageReadWriteVerified)
        assertTrue(status.communicationVerified)
        assertTrue(status.commandExecutionVerified)
        assertTrue(status.detectedEncoders.contains("h264_mediacodec"))

        // Verify exact executable paths were invoked
        val invokedPaths = transport.dispatched.map { it.first }
        assertTrue(invokedPaths.contains(TermuxConstants.FFMPEG_PATH))
        assertTrue(invokedPaths.contains(TermuxConstants.PYTHON_PATH))
        assertTrue(invokedPaths.contains(TermuxConstants.YT_DLP_PATH))
    }

    @Test
    fun tc05_externalAppsDisabled_reportsTimeoutOrDisabledAndBlocksReadyStatus() = runTest {
        val probe = FakeSystemProbe(permissionGranted = true)
        val timeoutTransport = RecordingTransport { _, _, _ ->
            TermuxCommandOutput(
                executed = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errorCode = TermuxErrorCode.COMMAND_TIMEOUT,
                errorMessage = "Timed out waiting for Termux RUN_COMMAND response.",
                recoveryAction = "Enable allow-external-apps = true in ~/.termux/termux.properties."
            )
        }
        val bridge = TermuxBridge(TermuxPermissionManager(probe), timeoutTransport) { true }
        val status = bridge.inspectEnvironment(userConsentGranted = true)

        assertFalse(status.externalAppsEnabled)
        assertFalse(status.communicationVerified)
        assertFalse(status.isReadyForStreaming)
        assertFalse(status.isFullyReady)
        assertEquals(TermuxErrorCode.COMMAND_TIMEOUT, status.primaryErrorCode)
        assertEquals(DiagnosticCheckState.ACTION_REQUIRED, status.checks[2].state)
        assertEquals(DiagnosticCheckState.FAILED, status.checks[8].state)
    }

    @Test
    fun tc07_tc08_tc09_missingBinaries_neverClaimFullSuccess() = runTest {
        val probe = FakeSystemProbe(permissionGranted = true)
        val transport = RecordingTransport { execPath, args, _ ->
            when (execPath) {
                TermuxConstants.SH_PATH -> TermuxCommandOutput(
                    executed = true,
                    exitCode = 0,
                    stdout = healthyProbeStdout(
                        nonce = args.last(),
                        ffmpegExists = true,
                        pythonExists = false,
                        ytdlpExists = false
                    ),
                    stderr = ""
                )
                TermuxConstants.FFMPEG_PATH -> TermuxCommandOutput(
                    executed = true,
                    exitCode = 0,
                    stdout = "ffmpeg version 7.1\nlibx264",
                    stderr = ""
                )
                else -> error("Should not invoke missing binary $execPath")
            }
        }

        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }
        val status = bridge.inspectEnvironment(userConsentGranted = true)

        assertTrue(status.ffmpegAvailable)
        assertFalse(status.pythonAvailable)
        assertFalse(status.ytdlpAvailable)
        assertTrue(status.isReadyForStreaming) // FFmpeg + dirs + storage + comm OK
        assertFalse(status.isFullyReady) // Missing Python & yt-dlp -> NEVER fully ready!
        assertEquals(DiagnosticCheckState.FAILED, status.checks.first { it.id == "python" }.state)
        assertEquals(DiagnosticCheckState.FAILED, status.checks.first { it.id == "yt_dlp" }.state)
    }

    @Test
    fun tc13_storageReadWriteFailure_marksStorageAndDirectoriesFailed() = runTest {
        val probe = FakeSystemProbe(permissionGranted = true)
        val transport = RecordingTransport { execPath, args, _ ->
            when (execPath) {
                TermuxConstants.SH_PATH -> TermuxCommandOutput(
                    executed = true,
                    exitCode = 0,
                    stdout = healthyProbeStdout(
                        nonce = args.last(),
                        dirRecordings = false,
                        storageRwOk = false
                    ),
                    stderr = ""
                )
                TermuxConstants.FFMPEG_PATH -> TermuxCommandOutput(true, 0, "ffmpeg version 7.1", "")
                TermuxConstants.PYTHON_PATH -> TermuxCommandOutput(true, 0, "Python 3.12.7", "")
                TermuxConstants.YT_DLP_PATH -> TermuxCommandOutput(true, 0, "2026.01.15", "")
                else -> error("Unexpected $execPath")
            }
        }

        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }
        val status = bridge.inspectEnvironment(userConsentGranted = true)

        assertFalse(status.directoriesVerified)
        assertFalse(status.storageReadWriteVerified)
        assertFalse(status.isReadyForStreaming)
        assertFalse(status.isFullyReady)
        assertEquals(DiagnosticCheckState.FAILED, status.checks.first { it.id == "loopcast_dirs" }.state)
        assertEquals(DiagnosticCheckState.FAILED, status.checks.first { it.id == "storage_rw" }.state)
    }

    @Test
    fun tc14_appResumeRechecksPermissionStateAccurately() = runTest {
        val probe = FakeSystemProbe(permissionGranted = false)
        val transport = RecordingTransport { _, _, _ -> error("No command expected during quick refresh") }
        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }

        val beforeSettings = bridge.inspectEnvironment(userConsentGranted = true, hasRequestedOnce = true)
        assertFalse(beforeSettings.runCommandPermissionGranted)
        assertEquals(TermuxPermissionState.DENIED_OPEN_SETTINGS, beforeSettings.permissionState)

        // Simulate user enabling RUN_COMMAND in Android Settings and returning to LoopCast
        probe.permissionGranted = true
        val afterReturn = bridge.buildQuickPermissionRefreshStatus(
            previous = beforeSettings,
            userConsentGranted = true,
            hasRequestedOnce = true,
            shouldShowRationale = false
        )
        assertTrue(afterReturn.runCommandPermissionGranted)
        assertEquals(TermuxPermissionState.GRANTED, afterReturn.permissionState)
        assertEquals(DiagnosticCheckState.VERIFIED, afterReturn.checks[1].state)
        // Downstream checks must NOT falsely flip to green before real Verify Now runs!
        assertFalse(afterReturn.isFullyReady)
    }

    @Test
    fun tc15_manifestContainsRunCommandPermissionAndAndroid11Queries() {
        val manifestFile = File("src/main/AndroidManifest.xml")
        assertTrue("Manifest file must exist at ${manifestFile.absolutePath}", manifestFile.exists())
        val xml = manifestFile.readText()
        assertTrue(xml.contains("android:name=\"com.termux.permission.RUN_COMMAND\""))
        assertTrue(xml.contains("<queries>"))
        assertTrue(xml.contains("<package android:name=\"com.termux\" />"))
        assertTrue(xml.contains("<action android:name=\"com.termux.RUN_COMMAND\" />"))
    }

    @Test
    fun resultReceiver_treatsActivityResultOkMinusOneAsInternalSuccess() {
        assertTrue(TermuxResultReceiver.isInternalSuccess(Activity.RESULT_OK, ""))
        assertTrue(TermuxResultReceiver.isInternalSuccess(-1, ""))
        assertTrue(TermuxResultReceiver.isInternalSuccess(0, ""))
        assertFalse(TermuxResultReceiver.isInternalSuccess(1, "Permission denied"))
        assertFalse(TermuxResultReceiver.isInternalSuccess(2, "Executable not found"))
    }

    @Test
    fun securityPolicy_blocksArbitraryCommandsUnconsentedRunsAndPathTraversal() {
        // Consent required
        val noConsent = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.FFMPEG_PATH,
            arguments = listOf("-version"),
            workDir = TermuxConstants.TERMUX_HOME,
            userConsentGranted = false
        )
        assertTrue(noConsent is TermuxSecurityPolicy.ValidationResult.Rejected)

        // Arbitrary shell command blocked
        val arbitraryShell = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.SH_PATH,
            arguments = listOf("-c", "rm -rf ~"),
            workDir = TermuxConstants.TERMUX_HOME,
            userConsentGranted = true,
            isInternalDiagnosticScript = false
        )
        assertTrue(arbitraryShell is TermuxSecurityPolicy.ValidationResult.Rejected)

        // Arbitrary python -c blocked
        val arbitraryPy = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = listOf("-c", "import os; os.system('id')"),
            workDir = TermuxConstants.TERMUX_HOME,
            userConsentGranted = true
        )
        assertTrue(arbitraryPy is TermuxSecurityPolicy.ValidationResult.Rejected)

        // Path traversal & private ~/.termux access blocked
        assertFalse(TermuxSecurityPolicy.isValidTermuxWorkDir("/data/data/com.termux/files/home/../usr"))
        assertFalse(TermuxSecurityPolicy.isSafeLoopCastFilePath("/data/data/com.termux/files/home/.termux/termux.properties"))
        assertFalse(TermuxSecurityPolicy.isSafeLoopCastFilePath("/data/data/com.termux/files/home/loopcast/../../etc/passwd"))
        assertTrue(TermuxSecurityPolicy.isSafeLoopCastFilePath("/data/data/com.termux/files/home/loopcast/media/clip.mp4"))

        // Approved FFmpeg command passes
        val approvedFfmpeg = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.FFMPEG_PATH,
            arguments = listOf("-version"),
            workDir = TermuxConstants.LOOPCAST_ROOT_DIR,
            userConsentGranted = true
        )
        assertTrue(approvedFfmpeg is TermuxSecurityPolicy.ValidationResult.Valid)
    }

    @Test
    fun externalAppsFixCommand_usesIdempotentInPlaceUpdateWithoutDuplicates() {
        val probe = FakeSystemProbe()
        val transport = RecordingTransport { _, _, _ -> error("unused") }
        val bridge = TermuxBridge(TermuxPermissionManager(probe), transport) { true }
        val cmd = bridge.getExternalAppsFixCommand()
        assertTrue(cmd.contains("allow-external-apps = true"))
        assertTrue(cmd.contains("sed -i -E"))
        assertTrue(cmd.contains("termux-reload-settings"))
    }
}
