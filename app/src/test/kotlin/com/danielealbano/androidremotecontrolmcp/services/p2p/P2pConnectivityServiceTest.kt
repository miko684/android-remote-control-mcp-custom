package com.danielealbano.androidremotecontrolmcp.services.p2p

import com.danielealbano.androidremotecontrolmcp.data.repository.SettingsRepository
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ActionExecutor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class P2pConnectivityServiceTest {
    private val actionExecutor = mockk<ActionExecutor>()
    private val settingsRepository = mockk<SettingsRepository>(relaxed = true)

    @Test
    fun `same request id executes batch only once`() =
        runTest {
            coEvery { actionExecutor.tap(any(), any()) } returns Result.success(Unit)
            val service = P2pConnectivityService(actionExecutor, settingsRepository)
            val actions = Json.parseToJsonElement("""[{"type":"tap","x":10,"y":20}]""").jsonArray

            assertTrue(service.executeBatchTouch("request-1", actions))
            assertTrue(service.executeBatchTouch("request-1", actions))

            coVerify(exactly = 1) { actionExecutor.tap(10f, 20f) }
        }

    @Test
    fun `concurrent fallback waits for the original execution`() =
        runTest {
            coEvery { actionExecutor.tap(any(), any()) } coAnswers {
                delay(50)
                Result.success(Unit)
            }
            val service = P2pConnectivityService(actionExecutor, settingsRepository)
            val actions = Json.parseToJsonElement("""[{"type":"tap","x":10,"y":20}]""").jsonArray

            val first = async { service.executeBatchTouch("request-2", actions) }
            val second = async { service.executeBatchTouch("request-2", actions) }

            assertTrue(first.await())
            assertTrue(second.await())
            coVerify(exactly = 1) { actionExecutor.tap(10f, 20f) }
        }
}
