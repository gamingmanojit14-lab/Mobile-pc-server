package com.example.engine

import android.app.Activity

/**
 * Official Termux RUN_COMMAND API constants and verified executable/workspace paths.
 * Matches Termux v0.109+ / termux-shared TermuxConstants specification.
 */
object TermuxConstants {
    const val TERMUX_PACKAGE_NAME = "com.termux"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val RUN_COMMAND_SERVICE_NAME = "com.termux.app.RunCommandService"

    // Official RUN_COMMAND_SERVICE Intent extras
    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
    const val EXTRA_COMMAND_DESCRIPTION = "com.termux.RUN_COMMAND_COMMAND_DESCRIPTION"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

    // Official TERMUX_SERVICE PendingIntent result bundle keys
    const val EXTRA_PLUGIN_RESULT_BUNDLE = "result"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT = "stdout"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT_ORIGINAL_LENGTH = "stdout_original_length"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_STDERR = "stderr"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_STDERR_ORIGINAL_LENGTH = "stderr_original_length"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE = "exitCode"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_ERR = "err"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG = "errmsg"

    // Termux Errno.ERRNO_SUCCESS equals Activity.RESULT_OK (-1)
    const val ERRNO_SUCCESS = Activity.RESULT_OK

    // LoopCast internal correlation extra on our private PendingIntent
    const val EXTRA_REQUEST_ID = "loopcast_termux_request_id"

    // Official Termux filesystem paths
    const val TERMUX_FILES_ROOT = "/data/data/com.termux/files"
    const val TERMUX_BIN = "$TERMUX_FILES_ROOT/usr/bin"
    const val TERMUX_HOME = "$TERMUX_FILES_ROOT/home"
    const val TERMUX_PROPERTIES_PATH = "$TERMUX_HOME/.termux/termux.properties"

    // Exact Termux executables
    const val FFMPEG_PATH = "$TERMUX_BIN/ffmpeg"
    const val PYTHON_PATH = "$TERMUX_BIN/python"
    const val YT_DLP_PATH = "$TERMUX_BIN/yt-dlp"
    const val PIP_PATH = "$TERMUX_BIN/pip"
    const val PKILL_PATH = "$TERMUX_BIN/pkill"
    const val SH_PATH = "$TERMUX_BIN/sh"

    // Required LoopCast Termux workspace directories
    const val LOOPCAST_ROOT_DIR = "$TERMUX_HOME/loopcast"
    const val LOOPCAST_MEDIA_DIR = "$LOOPCAST_ROOT_DIR/media"
    const val LOOPCAST_DOWNLOADS_DIR = "$LOOPCAST_ROOT_DIR/downloads"
    const val LOOPCAST_RECORDINGS_DIR = "$LOOPCAST_ROOT_DIR/recordings"
    const val LOOPCAST_CONVERTED_DIR = "$LOOPCAST_ROOT_DIR/converted"

    val REQUIRED_LOOPCAST_DIRS: List<String> = listOf(
        LOOPCAST_MEDIA_DIR,
        LOOPCAST_DOWNLOADS_DIR,
        LOOPCAST_RECORDINGS_DIR,
        LOOPCAST_CONVERTED_DIR
    )

    // F-Droid distribution page (recommended Termux source; Play Store build is outdated)
    const val TERMUX_FDROID_URL = "https://f-droid.org/en/packages/com.termux/"
}
