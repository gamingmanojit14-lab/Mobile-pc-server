package com.example.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

enum class TermuxPermissionState {
    TERMUX_NOT_INSTALLED,
    TERMUX_INCOMPATIBLE,
    NOT_DECLARED_IN_APK,
    GRANTED,
    NOT_GRANTED_CAN_REQUEST,
    DENIED_OPEN_SETTINGS
}

data class TermuxPermissionSnapshot(
    val termuxInstalled: Boolean,
    val termuxVersionName: String?,
    val termuxVersionCode: Long?,
    val runCommandServiceResolvable: Boolean,
    val permissionDeclaredInApk: Boolean,
    val permissionDefinedByTermux: Boolean,
    val permissionGranted: Boolean,
    val state: TermuxPermissionState,
    val summary: String,
    val recoveryAction: String?
) {
    val isTermuxCompatible: Boolean
        get() = termuxInstalled && runCommandServiceResolvable && permissionDefinedByTermux
}

/**
 * Abstraction over Android PackageManager & ContextCompat permission queries
 * so all Android 11+ visibility and permission states are cleanly verifiable and unit-testable.
 */
interface TermuxSystemProbe {
    fun getTermuxPackageInfo(): TermuxPackageDetails?
    fun canResolveRunCommandService(): Boolean
    fun isPermissionDeclaredInAppManifest(permission: String): Boolean
    fun isPermissionDefinedOnDevice(permission: String): Boolean
    fun isPermissionGranted(permission: String): Boolean
}

data class TermuxPackageDetails(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long
)

class AndroidTermuxSystemProbe(private val context: Context) : TermuxSystemProbe {

    override fun getTermuxPackageInfo(): TermuxPackageDetails? {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    TermuxConstants.TERMUX_PACKAGE_NAME,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(TermuxConstants.TERMUX_PACKAGE_NAME, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            TermuxPackageDetails(
                packageName = info.packageName,
                versionName = info.versionName,
                versionCode = code
            )
        }.getOrNull()
    }

    override fun canResolveRunCommandService(): Boolean {
        return runCatching {
            val intent = Intent(TermuxConstants.ACTION_RUN_COMMAND).apply {
                setClassName(
                    TermuxConstants.TERMUX_PACKAGE_NAME,
                    TermuxConstants.RUN_COMMAND_SERVICE_NAME
                )
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.resolveService(
                    intent,
                    PackageManager.ResolveInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.resolveService(intent, 0)
            }
            resolved != null
        }.getOrDefault(false)
    }

    override fun isPermissionDeclaredInAppManifest(permission: String): Boolean {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_PERMISSIONS
                )
            }
            info.requestedPermissions?.contains(permission) == true
        }.getOrDefault(false)
    }

    override fun isPermissionDefinedOnDevice(permission: String): Boolean {
        return runCatching {
            context.packageManager.getPermissionInfo(permission, 0) != null
        }.getOrDefault(false)
    }

    override fun isPermissionGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Complete Android permission & Termux package-visibility manager.
 * Never reports permission granted without real verification and clearly detects
 * missing manifest declarations vs user denial vs incompatible Termux builds.
 */
class TermuxPermissionManager(
    private val probe: TermuxSystemProbe
) {
    constructor(context: Context) : this(AndroidTermuxSystemProbe(context))

    fun inspect(
        hasRequestedOnce: Boolean = false,
        shouldShowRationale: Boolean = false
    ): TermuxPermissionSnapshot {
        val declaredInApk = probe.isPermissionDeclaredInAppManifest(TermuxConstants.PERMISSION_RUN_COMMAND)
        val termuxPkg = probe.getTermuxPackageInfo()
        val termuxInstalled = termuxPkg != null
        val serviceResolvable = if (termuxInstalled) probe.canResolveRunCommandService() else false
        val permissionDefined = probe.isPermissionDefinedOnDevice(TermuxConstants.PERMISSION_RUN_COMMAND)
        val granted = declaredInApk && termuxInstalled && permissionDefined &&
            probe.isPermissionGranted(TermuxConstants.PERMISSION_RUN_COMMAND)

        if (!declaredInApk) {
            return TermuxPermissionSnapshot(
                termuxInstalled = termuxInstalled,
                termuxVersionName = termuxPkg?.versionName,
                termuxVersionCode = termuxPkg?.versionCode,
                runCommandServiceResolvable = serviceResolvable,
                permissionDeclaredInApk = false,
                permissionDefinedByTermux = permissionDefined,
                permissionGranted = false,
                state = TermuxPermissionState.NOT_DECLARED_IN_APK,
                summary = "Developer configuration error: ${TermuxConstants.PERMISSION_RUN_COMMAND} is not declared in this installed APK.",
                recoveryAction = "Rebuild and reinstall LoopCast Studio with <uses-permission android:name=\"com.termux.permission.RUN_COMMAND\" /> in the merged manifest."
            )
        }

        if (!termuxInstalled) {
            return TermuxPermissionSnapshot(
                termuxInstalled = false,
                termuxVersionName = null,
                termuxVersionCode = null,
                runCommandServiceResolvable = false,
                permissionDeclaredInApk = true,
                permissionDefinedByTermux = permissionDefined,
                permissionGranted = false,
                state = TermuxPermissionState.TERMUX_NOT_INSTALLED,
                summary = "Termux (${TermuxConstants.TERMUX_PACKAGE_NAME}) is not installed on this device.",
                recoveryAction = "Install Termux v0.118+ from F-Droid or GitHub Releases (do not use the outdated Google Play build), open Termux once, then tap Verify Now."
            )
        }

        if (!serviceResolvable || !permissionDefined) {
            val verLabel = termuxPkg.versionName ?: "unknown"
            return TermuxPermissionSnapshot(
                termuxInstalled = true,
                termuxVersionName = termuxPkg.versionName,
                termuxVersionCode = termuxPkg.versionCode,
                runCommandServiceResolvable = serviceResolvable,
                permissionDeclaredInApk = true,
                permissionDefinedByTermux = permissionDefined,
                permissionGranted = false,
                state = TermuxPermissionState.TERMUX_INCOMPATIBLE,
                summary = "Incompatible Termux installation detected (version $verLabel). RunCommandService or RUN_COMMAND permission definition is unavailable.",
                recoveryAction = "Uninstall the outdated/Play Store Termux app and install the latest official Termux build from F-Droid (v0.118+)."
            )
        }

        if (granted) {
            return TermuxPermissionSnapshot(
                termuxInstalled = true,
                termuxVersionName = termuxPkg.versionName,
                termuxVersionCode = termuxPkg.versionCode,
                runCommandServiceResolvable = true,
                permissionDeclaredInApk = true,
                permissionDefinedByTermux = true,
                permissionGranted = true,
                state = TermuxPermissionState.GRANTED,
                summary = "RUN_COMMAND permission verified and granted.",
                recoveryAction = null
            )
        }

        val permanentlyDeniedOrSettingsNeeded = hasRequestedOnce && !shouldShowRationale
        return if (permanentlyDeniedOrSettingsNeeded) {
            TermuxPermissionSnapshot(
                termuxInstalled = true,
                termuxVersionName = termuxPkg.versionName,
                termuxVersionCode = termuxPkg.versionCode,
                runCommandServiceResolvable = true,
                permissionDeclaredInApk = true,
                permissionDefinedByTermux = true,
                permissionGranted = false,
                state = TermuxPermissionState.DENIED_OPEN_SETTINGS,
                summary = "RUN_COMMAND permission denied or restricted by Android. Enable it in App Info -> Permissions -> Additional permissions.",
                recoveryAction = "Tap 'Open App Settings' -> Permissions -> Additional permissions -> enable 'Run commands in Termux environment', then return to LoopCast."
            )
        } else {
            TermuxPermissionSnapshot(
                termuxInstalled = true,
                termuxVersionName = termuxPkg.versionName,
                termuxVersionCode = termuxPkg.versionCode,
                runCommandServiceResolvable = true,
                permissionDeclaredInApk = true,
                permissionDefinedByTermux = true,
                permissionGranted = false,
                state = TermuxPermissionState.NOT_GRANTED_CAN_REQUEST,
                summary = "RUN_COMMAND permission is declared but not granted yet.",
                recoveryAction = "Tap 'Grant Permission' and allow 'Run commands in Termux environment' (or enable it under App Info -> Permissions -> Additional permissions)."
            )
        }
    }

    companion object {
        fun buildAppPermissionSettingsIntent(context: Context): Intent {
            return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun buildOpenTermuxOrInstallIntent(context: Context): Intent {
            return context.packageManager.getLaunchIntentForPackage(TermuxConstants.TERMUX_PACKAGE_NAME)
                ?: Intent(Intent.ACTION_VIEW, Uri.parse(TermuxConstants.TERMUX_FDROID_URL)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
        }

        fun buildFdroidTermuxIntent(): Intent {
            return Intent(Intent.ACTION_VIEW, Uri.parse(TermuxConstants.TERMUX_FDROID_URL)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
