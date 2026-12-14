package com.ambient.tv.data.local

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TvheadendConfigurationChangesTest {
    @Test fun initialSnapshotRelevantChangesAndDisposal() = runTest {
        val storage = memoryPreferences()
        var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        val observed = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "registerOnSharedPreferenceChangeListener" -> {
                    listener = args!![0] as SharedPreferences.OnSharedPreferenceChangeListener
                    null
                }
                "unregisterOnSharedPreferenceChangeListener" -> {
                    assertSame(listener, args!![0])
                    listener = null
                    null
                }
                else -> method.invoke(storage, *(args ?: emptyArray()))
            }
        } as SharedPreferences
        val preferences = AppPreferences(observed)
        val states = mutableListOf<Boolean>()
        val job = launch {
            preferences.tvheadendConfigurationChanges().collect {
                states.add(preferences.isTvheadendConfigured)
            }
        }
        runCurrent()
        assertNotNull(listener)
        assertEquals(listOf(false), states)

        storage.edit().putString("unrelated", "value").commit()
        listener!!.onSharedPreferenceChanged(observed, "unrelated")
        runCurrent()
        assertEquals(listOf(false), states)

        storage.edit().putBoolean("tvh_enabled", true).putString("tvh_host", "nas.local").commit()
        listener!!.onSharedPreferenceChanged(observed, "tvh_host")
        runCurrent()
        assertEquals(listOf(false, true), states)

        storage.edit().putString("tvh_login_state", "REJECTED").commit()
        listener!!.onSharedPreferenceChanged(observed, "tvh_login_state")
        runCurrent()
        assertEquals(listOf(false, true, false), states)

        storage.edit().remove("tvh_login_state").commit()
        listener!!.onSharedPreferenceChanged(observed, "tvh_login_state")
        runCurrent()
        assertEquals(listOf(false, true, false, true), states)

        storage.edit().clear().commit()
        listener!!.onSharedPreferenceChanged(observed, null)
        runCurrent()
        assertEquals(listOf(false, true, false, true, false), states)
        job.cancelAndJoin()
        assertNull(listener)
    }
}
