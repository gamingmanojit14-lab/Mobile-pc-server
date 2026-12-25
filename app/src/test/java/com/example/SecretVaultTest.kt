package com.example

import com.example.security.FaceBiometricMatcher
import com.example.security.FaceDescriptor
import com.example.security.FaceIdTemplate
import com.example.security.SecretVaultManager
import com.example.security.VaultAuthResult
import com.example.security.VaultCredentialStore
import com.example.security.VaultLockType
import com.example.storage.PersonalMediaStorageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecretVaultTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryVaultStore : VaultCredentialStore {
        val data = mutableMapOf<String, String>()
        override fun readRecord(key: String): String? = data[key]
        override fun writeRecord(key: String, value: String?) {
            if (value == null) data.remove(key) else data[key] = value
        }
    }

    @Test
    fun `PIN password and pattern locks store salted hashes never plaintext`() {
        val store = InMemoryVaultStore()
        val manager = SecretVaultManager(store = store, iterationCount = 1000)

        // PIN setup & verify
        assertEquals(VaultAuthResult.Success, manager.setupOrUpdateVaultLock(VaultLockType.PIN, "2580"))
        assertFalse(store.data.values.any { it.contains("2580") })
        manager.lockAll()
        assertFalse(manager.state.value.isVaultUnlocked)
        assertTrue(manager.unlockVault("0000") is VaultAuthResult.WrongCredential)
        assertEquals(VaultAuthResult.Success, manager.unlockVault("2580"))
        assertTrue(manager.state.value.isVaultUnlocked)

        // Password change & verify
        assertEquals(VaultAuthResult.Success, manager.setupOrUpdateVaultLock(VaultLockType.PASSWORD, "MySecret#42"))
        assertFalse(store.data.values.any { it.contains("MySecret#42") })
        manager.lockAll()
        assertEquals(VaultAuthResult.Success, manager.unlockVault("MySecret#42"))

        // Pattern change & verify
        assertEquals(VaultAuthResult.Success, manager.setupOrUpdateVaultLock(VaultLockType.PATTERN, "0-1-2-5-8"))
        assertFalse(store.data.values.any { it.contains("0-1-2-5-8") })
        manager.lockAll()
        assertEquals(VaultAuthResult.Success, manager.unlockVault("0-1-2-5-8"))
    }

    @Test
    fun `failed attempts trigger cooldown lockout and block bypass until timer expires`() {
        val store = InMemoryVaultStore()
        var now = 100_000L
        val manager = SecretVaultManager(store = store, clockMs = { now }, iterationCount = 1000)

        assertEquals(VaultAuthResult.Success, manager.setupOrUpdateVaultLock(VaultLockType.PIN, "4321"))
        manager.lockAll()

        repeat(3) {
            val res = manager.unlockVault("1111")
            assertTrue("Expected WrongCredential on attempt ${it + 1}", res is VaultAuthResult.WrongCredential)
        }
        val fourth = manager.unlockVault("1111")
        assertTrue(fourth is VaultAuthResult.LockedOut)

        // Even the correct PIN is blocked during cooldown
        assertTrue(manager.unlockVault("4321") is VaultAuthResult.LockedOut)

        // After 31 seconds cooldown expires and correct PIN works
        now += 31_000L
        assertEquals(VaultAuthResult.Success, manager.unlockVault("4321"))
    }

    @Test
    fun `four wrong attempts hard lock vault when Face ID is enrolled until Face ID unlocks it`() {
        val store = InMemoryVaultStore()
        var now = 100_000L
        val manager = SecretVaultManager(store = store, clockMs = { now }, iterationCount = 1000)

        assertEquals(VaultAuthResult.Success, manager.setupOrUpdateVaultLock(VaultLockType.PIN, "2468"))
        assertEquals(VaultAuthResult.Success, manager.setupOrUpdateHiddenLock(VaultLockType.PIN, "9753", unlockImmediately = false))

        val sample = FaceDescriptor(
            geometric = FloatArray(FaceBiometricMatcher.GEOMETRIC_DIM) { i -> 0.5f + i * 0.02f },
            appearance = FloatArray(FaceBiometricMatcher.APPEARANCE_DIM) { i -> if (i % 2 == 0) 0.125f else -0.125f }
        )
        val template = FaceBiometricMatcher.buildTemplate(List(8) { sample }, nowMs = now)
        assertNotNull(template)
        manager.saveFaceIdTemplate(template!!)
        assertTrue(manager.state.value.isFaceIdConfigured)
        assertFalse(manager.state.value.isHardLocked)

        manager.lockAll()

        // First 3 wrong attempts return WrongCredential
        repeat(3) {
            val res = manager.unlockVault("0000", inputType = VaultLockType.PIN)
            assertTrue("Expected WrongCredential on attempt ${it + 1}", res is VaultAuthResult.WrongCredential)
            assertFalse(manager.state.value.isHardLocked)
        }

        // 4th wrong attempt triggers persistent HardLocked
        val fourth = manager.unlockVault("0000", inputType = VaultLockType.PIN)
        assertTrue(fourth is VaultAuthResult.HardLocked)
        assertTrue(manager.state.value.isHardLocked)

        // Even after waiting hours, BOTH Password 1 and Password 2 remain blocked
        now += 3_600_000L
        assertTrue(manager.unlockVault("2468", inputType = VaultLockType.PIN) is VaultAuthResult.HardLocked)
        assertTrue(manager.unlockVault("9753", inputType = VaultLockType.PIN) is VaultAuthResult.HardLocked)

        // Face ID recovery clears hard-lock and unlocks normal Vault ONLY (Hidden Section stays locked)
        assertEquals(VaultAuthResult.Success, manager.unlockVaultByFaceId())
        assertFalse(manager.state.value.isHardLocked)
        assertTrue(manager.state.value.isVaultUnlocked)
        assertFalse(manager.state.value.isHiddenUnlocked)

        // Removing Face ID clears any hard-lock state safely
        manager.lockAll()
        repeat(4) { manager.unlockVault("0000", inputType = VaultLockType.PIN) }
        assertTrue(manager.state.value.isHardLocked)
        manager.removeFaceIdTemplate()
        assertFalse(manager.state.value.isFaceIdConfigured)
        assertFalse(manager.state.value.isHardLocked)
    }

    @Test
    fun `face biometric template serializes cleanly and rejects differing descriptors`() {
        val baseGeo = FloatArray(FaceBiometricMatcher.GEOMETRIC_DIM) { i -> 0.4f + i * 0.03f }
        val baseApp = FloatArray(FaceBiometricMatcher.APPEARANCE_DIM) { i -> if (i < 32) 0.125f else -0.125f }
        val enrolled = FaceBiometricMatcher.buildTemplate(
            samples = List(8) { FaceDescriptor(baseGeo.copyOf(), baseApp.copyOf()) },
            nowMs = 123_456L
        )
        assertNotNull(enrolled)

        // JSON round-trip
        val decoded = FaceIdTemplate.fromJson(enrolled!!.toJson())
        assertNotNull(decoded)
        assertEquals(8, decoded!!.sampleCount)
        assertEquals(123_456L, decoded.enrolledAtMs)

        // Identical live descriptor matches
        val matchScore = FaceBiometricMatcher.compare(decoded, FaceDescriptor(baseGeo.copyOf(), baseApp.copyOf()))
        assertTrue(matchScore.isMatch)

        // Significantly different descriptor is rejected
        val otherGeo = FloatArray(FaceBiometricMatcher.GEOMETRIC_DIM) { i -> 1.4f - i * 0.04f }
        val otherApp = FloatArray(FaceBiometricMatcher.APPEARANCE_DIM) { i -> if (i < 32) -0.125f else 0.125f }
        val rejectScore = FaceBiometricMatcher.compare(decoded, FaceDescriptor(otherGeo, otherApp))
        assertFalse(rejectScore.isMatch)
    }

    @Test
    fun `inner hidden section requires vault unlock and independent pattern lock`() {
        val store = InMemoryVaultStore()
        val manager = SecretVaultManager(store = store, iterationCount = 1000)

        // Cannot configure hidden section while vault is locked
        assertTrue(manager.setupOrUpdateHiddenPattern("0-3-6-7") is VaultAuthResult.ValidationError)

        assertEquals(VaultAuthResult.Success, manager.setupOrUpdateVaultLock(VaultLockType.PIN, "1357"))
        assertTrue(manager.state.value.isVaultUnlocked)
        assertTrue(manager.setupOrUpdateHiddenPattern("0-3-6-7", unlockImmediately = false) is VaultAuthResult.Success)
        assertFalse(manager.state.value.isHiddenUnlocked)

        // Short pattern rejected
        assertTrue(manager.setupOrUpdateHiddenPattern("0-1-2") is VaultAuthResult.ValidationError)

        // Wrong pattern denied, right pattern unlocks
        assertTrue(manager.unlockHiddenSection("2-5-8-7") is VaultAuthResult.WrongCredential)
        assertEquals(VaultAuthResult.Success, manager.unlockHiddenSection("0-3-6-7"))
        assertTrue(manager.state.value.isHiddenUnlocked)

        // Locking outer vault also locks inner hidden section
        manager.lockAll()
        assertFalse(manager.state.value.isVaultUnlocked)
        assertFalse(manager.state.value.isHiddenUnlocked)
        assertTrue(manager.unlockHiddenSection("0-3-6-7") is VaultAuthResult.ValidationError)

        // Re-unlocking outer vault keeps inner hidden section locked
        assertEquals(VaultAuthResult.Success, manager.unlockVault("1357"))
        assertTrue(manager.state.value.isVaultUnlocked)
        assertFalse(manager.state.value.isHiddenUnlocked)

        // Entering Password 2 (Hidden Lock) directly on the Secret Vault lock screen opens BOTH Vault + Hidden Section
        manager.lockAll()
        assertEquals(VaultAuthResult.Success, manager.unlockVault("0-3-6-7", inputType = VaultLockType.PATTERN))
        assertTrue(manager.state.value.isVaultUnlocked)
        assertTrue(manager.state.value.isHiddenUnlocked)

        // Reject setting identical PIN for both locks
        assertTrue(manager.setupOrUpdateHiddenLock(VaultLockType.PIN, "1357") is VaultAuthResult.ValidationError)

        // Same-type dual PIN: 1357 opens normal Vault only, 9876 opens Vault + Hidden Section
        assertEquals(VaultAuthResult.Success, manager.setupOrUpdateHiddenLock(VaultLockType.PIN, "9876", unlockImmediately = false))
        manager.lockAll()
        assertEquals(VaultAuthResult.Success, manager.unlockVault("1357", inputType = VaultLockType.PIN))
        assertTrue(manager.state.value.isVaultUnlocked)
        assertFalse(manager.state.value.isHiddenUnlocked)
        manager.lockAll()
        assertEquals(VaultAuthResult.Success, manager.unlockVault("9876", inputType = VaultLockType.PIN))
        assertTrue(manager.state.value.isVaultUnlocked)
        assertTrue(manager.state.value.isHiddenUnlocked)
    }

    @Test
    fun `storage manager moves files cleanly between library vault and hidden folders with nomedia`() {
        val root = tempFolder.newFolder("files")
        val storage = PersonalMediaStorageManager(
            libraryDir = File(root, PersonalMediaStorageManager.LIBRARY_DIR_NAME),
            tempStagingDir = File(root, PersonalMediaStorageManager.TEMP_STAGING_DIR_NAME),
            availableBytesProvider = { 500_000_000L },
            totalBytesProvider = { 1_000_000_000L },
            androidMediaProbe = null
        )

        assertTrue(File(storage.vaultDir, ".nomedia").exists())
        assertTrue(File(storage.hiddenDir, ".nomedia").exists())

        val source = File(storage.libraryDir, "sample_clip.mp4")
        source.writeBytes(ByteArray(32))

        // Library -> Vault
        val vaulted = storage.moveToVaultDirectory(source.absolutePath, "Sample Clip").getOrNull()
        assertNotNull(vaulted)
        assertFalse(source.exists())
        assertTrue(vaulted!!.exists())
        assertTrue(storage.isVaultFile(vaulted.absolutePath))
        assertTrue(storage.isManagedLibraryFile(vaulted.absolutePath))

        // Vault -> Hidden
        val hidden = storage.moveToHiddenDirectory(vaulted.absolutePath, "Sample Clip").getOrNull()
        assertNotNull(hidden)
        assertFalse(vaulted.exists())
        assertTrue(hidden!!.exists())
        assertTrue(storage.isHiddenFile(hidden.absolutePath))

        // Rename inside hidden stays inside hidden
        val renamed = storage.renameLibraryFile(hidden.absolutePath, "Renamed Secret").getOrNull()
        assertNotNull(renamed)
        assertTrue(storage.isHiddenFile(renamed!!.absolutePath))
        assertTrue(renamed.name.contains("Renamed", ignoreCase = true))
        assertTrue(renamed.name.contains("Secret", ignoreCase = true))

        // Hidden -> Vault -> Library
        val backInVault = storage.moveToVaultDirectory(renamed.absolutePath, "Renamed Secret").getOrNull()!!
        val restored = storage.restoreToLibraryDirectory(backInVault.absolutePath, "Renamed Secret").getOrNull()!!
        assertTrue(restored.exists())
        assertFalse(storage.isVaultFile(restored.absolutePath))
        assertFalse(storage.isHiddenFile(restored.absolutePath))

        // Reject path traversal outside managed storage
        val outside = File(tempFolder.root, "outside.mp4").apply { writeBytes(ByteArray(32)) }
        assertTrue(storage.moveToVaultDirectory(outside.absolutePath, "outside").isFailure)
        assertFalse(storage.deleteLibraryFile(outside.absolutePath))
        assertTrue(outside.exists())
    }
}
