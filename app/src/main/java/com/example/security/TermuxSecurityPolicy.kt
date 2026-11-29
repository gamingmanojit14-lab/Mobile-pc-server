package com.example.security

import com.example.engine.TermuxConstants

/**
 * Security policy governing all Termux RUN_COMMAND invocations from LoopCast Studio.
 *
 * Guarantees:
 * - Only explicitly allowlisted Termux executables can be invoked.
 * - Arbitrary shell commands from untrusted inputs are never executed.
 * - Arguments are passed strictly as argument arrays and validated against null bytes / invalid paths.
 * - Sensitive Termux configuration files (~/.termux) are never exposed or modified directly.
 * - Explicit user consent is required before any external command execution occurs.
 */
object TermuxSecurityPolicy {

    private val ALLOWED_PUBLIC_EXECUTABLES = setOf(
        TermuxConstants.FFMPEG_PATH,
        TermuxConstants.PYTHON_PATH,
        TermuxConstants.YT_DLP_PATH,
        TermuxConstants.PIP_PATH,
        TermuxConstants.PKILL_PATH
    )

    private val ALLOWED_STOP_TARGETS = setOf("ffmpeg", "yt-dlp")

    sealed class ValidationResult {
        data object Valid : ValidationResult()
        data class Rejected(val reason: String) : ValidationResult()
    }

    fun validateApprovedCommand(
        executablePath: String,
        arguments: List<String>,
        workDir: String,
        userConsentGranted: Boolean,
        isInternalDiagnosticScript: Boolean = false,
        isInternalMetadataProbe: Boolean = false,
        isInternalDownloadWorker: Boolean = false,
        isInternalMediaStager: Boolean = false,
        isInternalStreamLauncher: Boolean = false,
        isInternalStreamStopper: Boolean = false
    ): ValidationResult {
        if (!userConsentGranted) {
            return ValidationResult.Rejected(
                "Explicit user consent is required before LoopCast can execute commands in Termux."
            )
        }

        if (executablePath.isBlank() || executablePath.contains('\u0000') || executablePath.contains("..")) {
            return ValidationResult.Rejected("Invalid executable path.")
        }

        val isInternalPython = isInternalMetadataProbe ||
            isInternalDownloadWorker ||
            isInternalMediaStager ||
            isInternalStreamLauncher ||
            isInternalStreamStopper

        if (isInternalDiagnosticScript) {
            if (executablePath != TermuxConstants.SH_PATH) {
                return ValidationResult.Rejected("Internal diagnostic probe must use ${TermuxConstants.SH_PATH}.")
            }
        } else if (isInternalPython) {
            if (executablePath != TermuxConstants.PYTHON_PATH) {
                return ValidationResult.Rejected("Internal Termux worker must use ${TermuxConstants.PYTHON_PATH}.")
            }
        } else if (executablePath !in ALLOWED_PUBLIC_EXECUTABLES) {
            return ValidationResult.Rejected(
                "Blocked unapproved executable '$executablePath'. Only LoopCast allowlisted Termux binaries are permitted."
            )
        }

        if (!isValidTermuxWorkDir(workDir)) {
            return ValidationResult.Rejected(
                "Blocked unsafe working directory '$workDir'. Must reside inside ${TermuxConstants.TERMUX_HOME}."
            )
        }

        if (arguments.any { it.contains('\u0000') }) {
            return ValidationResult.Rejected("Command arguments contain illegal null bytes.")
        }

        // Strict operation-specific allowlists for management tools
        when (executablePath) {
            TermuxConstants.PKILL_PATH -> {
                if (arguments.size != 2 || arguments[0] != "-INT" || arguments[1] !in ALLOWED_STOP_TARGETS) {
                    return ValidationResult.Rejected(
                        "pkill is strictly restricted to stopping managed ffmpeg or yt-dlp processes."
                    )
                }
            }
            TermuxConstants.PIP_PATH -> {
                val allowed = listOf("install", "-U", "yt-dlp")
                if (arguments != allowed) {
                    return ValidationResult.Rejected(
                        "pip is strictly restricted to updating yt-dlp."
                    )
                }
            }
            TermuxConstants.PYTHON_PATH -> {
                if (isInternalMetadataProbe) {
                    val validStaticProbe = arguments.size == 4 &&
                        arguments[0] == "-c" &&
                        arguments[1] == com.example.engine.TermuxBridge.STATIC_YTDLP_METADATA_PROBE_PY &&
                        arguments[2] == TermuxConstants.YT_DLP_PATH &&
                        InputValidator.isValidDownloadUrl(arguments[3])
                    if (!validStaticProbe) {
                        return ValidationResult.Rejected(
                            "Blocked invalid metadata probe arguments. Only LoopCast's static yt-dlp extractor with a validated URL is permitted."
                        )
                    }
                } else if (isInternalDownloadWorker) {
                    val allowedModes = setOf("VIDEO_AUDIO", "VIDEO_ONLY", "AUDIO_ONLY")
                    val allowedMerge = setOf("", "mp4", "mkv", "webm")
                    val allowedAudioExt = setOf("", "m4a", "mp3", "opus")
                    val validWorker = arguments.size == 12 &&
                        arguments[0] == "-c" &&
                        arguments[1] == com.example.engine.TermuxBridge.STATIC_YTDLP_DOWNLOAD_WORKER_PY &&
                        arguments[2] == TermuxConstants.YT_DLP_PATH &&
                        arguments[3].matches(Regex("^[A-Za-z0-9_-]{1,64}$")) &&
                        arguments[4].matches(Regex("^http://127\\.0\\.0\\.1:\\d{2,5}$")) &&
                        arguments[5].matches(Regex("^[0-9a-fA-F]{64}$")) &&
                        InputValidator.isValidDownloadUrl(arguments[6]) &&
                        arguments[7].isNotBlank() &&
                        arguments[7].length <= 160 &&
                        arguments[7].matches(Regex("^[A-Za-z0-9_+\\[\\]=<>./,:^*~?!() -]+$")) &&
                        arguments[8] in allowedModes &&
                        arguments[9] in allowedMerge &&
                        arguments[10] in allowedAudioExt &&
                        arguments[11].length <= 240
                    if (!validWorker) {
                        return ValidationResult.Rejected(
                            "Blocked invalid download worker arguments. Only LoopCast's static yt-dlp worker targeting 127.0.0.1 is permitted."
                        )
                    }
                } else if (isInternalMediaStager) {
                    val validStager = arguments.size == 7 &&
                        arguments[0] == "-c" &&
                        arguments[1] == com.example.engine.TermuxBridge.STATIC_MEDIA_STAGE_WORKER_PY &&
                        arguments[2].matches(Regex("^http://127\\.0\\.0\\.1:\\d{2,5}$")) &&
                        arguments[3].matches(Regex("^[0-9a-fA-F]{64}$")) &&
                        arguments[4].matches(Regex("^[A-Za-z0-9_-]{1,64}$")) &&
                        arguments[5].matches(Regex("^[A-Za-z0-9._()-]{1,180}$")) &&
                        !arguments[5].contains("..") &&
                        arguments[6].matches(Regex("^-?\\d{1,15}$"))
                    if (!validStager) {
                        return ValidationResult.Rejected(
                            "Blocked invalid media stager arguments. Only LoopCast's static stager targeting 127.0.0.1 is permitted."
                        )
                    }
                } else if (isInternalStreamLauncher) {
                    val ffArgs = arguments.drop(4)
                    val targetArg = ffArgs.lastOrNull().orEmpty()
                    val hasValidTarget = InputValidator.isValidRtmpUrl(targetArg) || (
                        targetArg.startsWith("[f=flv") &&
                            !targetArg.contains("..") &&
                            (targetArg.contains("rtmp://", ignoreCase = true) ||
                                targetArg.contains("rtmps://", ignoreCase = true))
                        )
                    val validLauncher = arguments.size >= 6 &&
                        arguments[0] == "-c" &&
                        arguments[1] == com.example.engine.TermuxBridge.STATIC_STREAM_LAUNCHER_PY &&
                        arguments[2].matches(Regex("^[A-Za-z0-9_-]{1,64}$")) &&
                        arguments[3] == TermuxConstants.FFMPEG_PATH &&
                        ffArgs.none { it.contains('\u0000') || it.contains('\n') || it.contains('\r') } &&
                        ffArgs.contains("-i") &&
                        hasValidTarget
                    if (!validLauncher) {
                        return ValidationResult.Rejected(
                            "Blocked invalid stream launcher arguments. Only LoopCast's static FFmpeg RTMP launcher is permitted."
                        )
                    }
                } else if (isInternalStreamStopper) {
                    val validStopper = arguments.size == 2 &&
                        arguments[0] == "-c" &&
                        arguments[1] == com.example.engine.TermuxBridge.STATIC_STREAM_STOP_PY
                    if (!validStopper) {
                        return ValidationResult.Rejected(
                            "Blocked invalid stream stopper arguments."
                        )
                    }
                } else {
                    // Only version check is permitted directly unless an approved LoopCast script path is provided
                    val isVersionCheck = arguments == listOf("--version")
                    val isApprovedScript = arguments.isNotEmpty() &&
                        isSafeLoopCastFilePath(arguments.first()) &&
                        arguments.first().startsWith("${TermuxConstants.LOOPCAST_ROOT_DIR}/")
                    if (!isVersionCheck && !isApprovedScript) {
                        return ValidationResult.Rejected(
                            "Direct Python execution is restricted to version checks and approved LoopCast scripts."
                        )
                    }
                }
            }
        }

        return ValidationResult.Valid
    }

    fun isValidTermuxWorkDir(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000') || trimmed.contains('\n') || trimmed.contains('\r')) {
            return false
        }
        val segments = trimmed.split('/')
        if (segments.any { it == ".." }) return false
        return trimmed == TermuxConstants.TERMUX_HOME ||
            trimmed.startsWith("${TermuxConstants.TERMUX_HOME}/")
    }

    fun isSafeLoopCastFilePath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty() || trimmed.length > 1024) return false
        if (trimmed.contains('\u0000') || trimmed.contains('\n') || trimmed.contains('\r')) return false
        if (trimmed.split('/').any { it == ".." }) return false
        // Never allow targeting Termux private configuration or SSH/key directories
        val forbiddenPrefixes = listOf(
            "${TermuxConstants.TERMUX_HOME}/.termux",
            "${TermuxConstants.TERMUX_HOME}/.ssh",
            "/data/data/com.termux/files/usr/etc"
        )
        if (forbiddenPrefixes.any { trimmed == it || trimmed.startsWith("$it/") }) {
            return false
        }
        return trimmed.startsWith("/") && !trimmed.startsWith("/proc/") && !trimmed.startsWith("/sys/")
    }

    fun sanitizeTermuxWorkspaceDir(candidate: String): String {
        val cleaned = candidate.trim().trimEnd('/')
        return if (isValidTermuxWorkDir(cleaned) && !cleaned.startsWith("${TermuxConstants.TERMUX_HOME}/.termux")) {
            cleaned
        } else {
            TermuxConstants.LOOPCAST_ROOT_DIR
        }
    }
}
