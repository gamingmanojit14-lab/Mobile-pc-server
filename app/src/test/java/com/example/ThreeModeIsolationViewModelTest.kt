package com.example

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LoopCastDatabase
import com.example.data.local.StudioTaskEntity
import com.example.model.OperatingMode
import com.example.model.TaskStatus
import com.example.model.TaskType
import com.example.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThreeModeIsolationViewModelTest {

    @Before
    fun setupMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDownMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `profile updates for built-in and pc modes preserve termux configuration untouched`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = ViewModelStore()
        val vm = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        )[StudioViewModel::class.java]

        try {
            vm.updateSettings {
                it.copy(
                    termuxWorkDir = "/data/data/com.termux/files/home/custom_loopcast",
                    termuxExternalExecutionConsent = true
                )
            }
            delay(200)

            vm.updateBuiltInProfile {
                it.copy(preferredResolution = "720p", hardwareAccelEnabled = false)
            }
            vm.updatePcServerProfile {
                it.copy(requirePcApproval = false, useTls = true)
            }

            val updated = withTimeout(5000) {
                vm.repository.settings.first {
                    it.builtInProfile.preferredResolution == "720p" && it.pcServerProfile.useTls
                }
            }
            // Termux profile & permissions remain completely preserved
            assertEquals("/data/data/com.termux/files/home/custom_loopcast", updated.termuxWorkDir)
            assertTrue(updated.termuxExternalExecutionConsent)
            assertEquals("/data/data/com.termux/files/home/custom_loopcast", updated.termuxProfile.workDir)
            assertEquals(false, updated.builtInProfile.hardwareAccelEnabled)
            assertEquals(false, updated.pcServerProfile.requirePcApproval)
        } finally {
            store.clear()
        }
    }

    @Test
    fun `mode switch warns when active task exists and confirms switch cleanly`(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = ViewModelStore()
        val vm = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        )[StudioViewModel::class.java]
        LoopCastDatabase.getInstance(app)

        try {
            vm.updateSettings { it.copy(operatingMode = OperatingMode.MOBILE_ONLY) }
            delay(150)

            val activeTask = StudioTaskEntity(
                taskId = "task_active_switch_test",
                engineDevice = OperatingMode.MOBILE_ONLY.name,
                taskType = TaskType.DOWNLOAD.name,
                status = TaskStatus.RUNNING.name,
                title = "Active Termux Download"
            )
            vm.repository.upsertTask(activeTask)
            // Wait until StateFlow collects the newly inserted active task
            withTimeout(5000) {
                vm.localTasks.first { list -> list.any { it.taskId == activeTask.taskId } }
            }

            vm.requestOperatingModeChange(OperatingMode.BUILT_IN_ANDROID)
            val guard = vm.pendingModeSwitch.value
            assertNotNull("Expected mode switch guard when task is active", guard)
            assertEquals(OperatingMode.BUILT_IN_ANDROID, guard!!.targetMode)
            assertTrue(guard.activeTasksSummary.any { it.contains("Active Termux Download") })

            // Dismiss preserves existing mode
            vm.dismissPendingModeSwitch()
            assertNull(vm.pendingModeSwitch.value)
            assertEquals(OperatingMode.MOBILE_ONLY, vm.settings.value.operatingMode)

            // Request again and confirm switching while keeping history/media preserved
            vm.requestOperatingModeChange(OperatingMode.BUILT_IN_ANDROID)
            assertNotNull(vm.pendingModeSwitch.value)
            vm.confirmOperatingModeChange(stopActiveTasksFirst = true)

            val switched = withTimeout(5000) {
                vm.repository.settings.first { it.operatingMode == OperatingMode.BUILT_IN_ANDROID }
            }
            assertEquals(OperatingMode.BUILT_IN_ANDROID, switched.operatingMode)
            // Clean up task row
            vm.repository.updateTaskState(activeTask.taskId, TaskStatus.CANCELLED.name, 0f, "done")
        } finally {
            store.clear()
        }
    }
}
