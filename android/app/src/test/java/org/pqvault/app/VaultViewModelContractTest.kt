package org.pqvault.app

import android.app.Application
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class VaultViewModelContractTest {
    @Test fun ioInjectionRetainsThePublicAndroidFactoryAndExistingNativeOverloads() {
        val application = Application::class.java
        val password = PasswordNative::class.java
        val persistence = VaultPersistenceNative::class.java
        for (parameters in listOf(
            arrayOf(application), arrayOf(application, password), arrayOf(application, password, persistence),
            arrayOf(application, password, persistence, CoroutineDispatcher::class.java),
        )) {
            assertTrue(Modifier.isPublic(VaultViewModel::class.java.getConstructor(*parameters).modifiers))
        }
    }
}
