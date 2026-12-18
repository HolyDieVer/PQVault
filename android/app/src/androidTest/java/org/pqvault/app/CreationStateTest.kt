package org.pqvault.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CreationStateTest {
    // Isolated application files: never touches the application's actual vault.
    private class FixtureApplication(context: Context, private val directory: File) : Application() {
        init { attachBaseContext(context) }
        override fun getFilesDir(): File = directory
        override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
    }

    @Test fun aFileCreatedAfterTheLockedStateWasCapturedIsOpenedWithoutReplacement() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "creation-fixture-${System.nanoTime()}").apply { mkdirs() }
        val vm = VaultViewModel(FixtureApplication(context, directory))
        assertFalse(vm.ui.value.hasVault)
        val password = "creation-test-only-master"
        val source = PqcTestVaultNative.create(password.toByteArray())
        try {
            NativeBridge.upsert(source, "{\"id\":\"55555555-5555-4555-8555-555555555555\",\"title\":\"Creation fixture\",\"username\":\"synthetic\",\"password\":\"test-only\",\"url\":\"\",\"notes\":\"\",\"category\":null,\"created_at\":1,\"modified_at\":1}")
            val before = NativeBridge.save(source)
            val file = File(directory, "vault.pqv").apply { PqcTestVaultNative.writeFixture(directory, before) }
            InstrumentationRegistry.getInstrumentation().runOnMainSync { vm.selectLegacy(); vm.unlock(password.toByteArray()) }
            val opened = runBlocking { withTimeout(30_000) { vm.ui.first { it.screen == Screen.Entries } } }
            assertTrue(opened.entries.any { it.title == "Creation fixture" })
            assertTrue(before.contentEquals(file.readBytes()))
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { vm.lock() }
            NativeBridge.close(source)
            directory.deleteRecursively()
        }
    }
}
