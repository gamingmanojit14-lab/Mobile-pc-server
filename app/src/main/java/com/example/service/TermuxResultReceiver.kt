package com.example.service

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.engine.TermuxBridge
import com.example.engine.TermuxConstants

/**
 * Receives real execution results (stdout, stderr, exitCode, err, errmsg) from Termux
 * RunCommandService via our private, non-exported PendingIntent callback.
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = runCatching {
            intent.getStringExtra(TermuxConstants.EXTRA_REQUEST_ID)
        }.getOrNull() ?: return

        val parsed = runCatching {
            val resultBundle = intent.getBundleExtra(TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE)
            if (resultBundle == null) {
                TermuxBridge.deliverResult(
                    requestId = requestId,
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    errCode = 1,
                    errMsg = "Termux callback arrived without a valid 'result' bundle."
                )
                return
            }

            val stdout = resultBundle.getString(TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT).orEmpty()
            val stderr = resultBundle.getString(TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE_STDERR).orEmpty()
            val stdoutOriginalLength = readOptionalIntExtra(
                resultBundle,
                TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT_ORIGINAL_LENGTH
            )
            val stderrOriginalLength = readOptionalIntExtra(
                resultBundle,
                TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE_STDERR_ORIGINAL_LENGTH
            )
            val exitCode = resultBundle.getInt(TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE, -1)
            val hasErrKey = resultBundle.containsKey(TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE_ERR)
            val errCode = if (hasErrKey) {
                resultBundle.getInt(
                    TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE_ERR,
                    TermuxConstants.ERRNO_SUCCESS
                )
            } else {
                TermuxConstants.ERRNO_SUCCESS
            }
            val errMsg = resultBundle.getString(TermuxConstants.EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG).orEmpty()

            TermuxBridge.deliverResult(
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
        parsed.onFailure { err ->
            TermuxBridge.deliverResult(
                requestId = requestId,
                exitCode = -1,
                stdout = "",
                stderr = "",
                errCode = 1,
                errMsg = "Failed to parse Termux callback bundle (${err::class.java.simpleName}): ${err.message.orEmpty()}"
            )
        }
    }

    companion object {
        /**
         * Official Termux ResultSender sets `err` to Activity.RESULT_OK (-1) when no internal
         * Termux/Android error occurred. Older builds may omit `err` or send 0 with an empty errmsg.
         */
        fun isInternalSuccess(errCode: Int, errMsg: String): Boolean {
            return errCode == Activity.RESULT_OK || (errCode == 0 && errMsg.isBlank())
        }

        /**
         * Termux ResultSender stores *_original_length as a String in official termux-shared builds,
         * while some forks/tests may store an Int or Long. Parse both safely.
         */
        @Suppress("DEPRECATION")
        internal fun readOptionalIntExtra(bundle: android.os.Bundle, key: String): Int? {
            if (!bundle.containsKey(key)) return null
            return parseOptionalInt(bundle.get(key))
        }

        internal fun parseOptionalInt(raw: Any?): Int? {
            return when (raw) {
                is Int -> raw
                is Long -> raw.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                is String -> raw.trim().toIntOrNull()
                else -> null
            }
        }
    }
}
