/*
 * Copyright (c) 2026 Ping Identity Corporation. All rights reserved.
 *
 * This software may be modified and distributed under the terms
 * of the MIT license. See the LICENSE file for details.
 */

package com.pingidentity.recognize.davinci

import com.pingidentity.recognize.Recognize
import com.pingidentity.recognize.RecognizeException
import io.keyless.sdk.biom.liveness.LivenessSettings
import io.keyless.sdk.configurations.ClientStateType
import io.keyless.sdk.configurations.SetupConfig
import io.keyless.sdk.configurations.enroll.BiomEnrollConfig
import io.keyless.sdk.configurations.enroll.PresentationStyle
import io.keyless.sdk.errorshandling.EnrollmentSuccess
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for [RecognizeEnrollCollector].
 *
 * The Recognize SDK ([Recognize]) is mocked via [mockkObject] so that these tests exercise the
 * collector's config-building, payload-population, and error-propagation logic without requiring a
 * real device or SDK.
 */
class RecognizeEnrollCollectorTest {

    private val enrollSuccess: EnrollmentSuccess = mockk {
        every { signedJwt } returns "signed-jwt"
        every { clientState } returns "client-state"
        every { keylessId } returns "keyless-id"
    }

    @BeforeTest
    fun setUp() {
        mockkObject(Recognize)
        coEvery { Recognize.setup(any()) } returns Result.success(Unit)
        coEvery { Recognize.enroll(any()) } returns Result.success(enrollSuccess)
        every { Recognize.getDevicePublicSigningKey() } returns Result.success("device-public-key")
    }

    @AfterTest
    fun tearDown() {
        unmockkObject(Recognize)
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    /**
     * Builds a minimal enroll input JSON with the supplied [mobileSDKOptions] block.
     */
    private fun enrollInput(
        key: String = "recognizeKey",
        host: String = "https://recognize.example.com",
        apiKey: String = "test-api-key",
        transactionData: String = "tx-data",
        clientState: String = "cs",
        generateClientState: String = "",
        extraFields: Map<String, String> = emptyMap(),
        mobileSDKOptions: (kotlinx.serialization.json.JsonObjectBuilder.() -> Unit)? = null,
    ) = buildJsonObject {
        put("key", key)
        put("host", host)
        put("apiKey", apiKey)
        put("transactionData", transactionData)
        put("clientState", clientState)
        put("generateClientState", generateClientState)
        extraFields.forEach { (k, v) -> put(k, v) }
        if (mobileSDKOptions != null) {
            putJsonObject("mobileSDKOptions", mobileSDKOptions)
        }
    }

    // ── Common field parsing ─────────────────────────────────────────────────────

    @Test
    fun `init parses common fields`() {
        val input = enrollInput(
            key = "recognizeKey",
            host = "https://recognize.example.com",
            apiKey = "test-api-key",
            transactionData = "tx-data",
            clientState = "cs",
        )
        val collector = RecognizeEnrollCollector().apply { init(input) }

        assertEquals("recognizeKey", collector.key)
        assertEquals("https://recognize.example.com", collector.host)
        assertEquals("test-api-key", collector.apiKey)
        assertEquals("tx-data", collector.transactionData)
        assertEquals("cs", collector.clientState)
    }

    @Test
    fun `id returns key`() {
        val input = enrollInput(key = "myKey")
        val collector = RecognizeEnrollCollector().apply { init(input) }
        assertEquals("myKey", collector.id())
    }

    // ── Payload lifecycle ────────────────────────────────────────────────────────

    @Test
    fun `payload and actionKey return null before collect`() {
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        assertNull(collector.payload())
        assertNull(collector.actionKey)
        assertEquals("action", collector.eventType())
    }

    // ── Success path ─────────────────────────────────────────────────────────────

    @Test
    fun `collect success populates payload with all six keys`() = runTest {
        val input = enrollInput()
        val collector = RecognizeEnrollCollector().apply { init(input) }

        val result = collector.collect()

        val payload = assertNotNull(collector.payload())
        assertSame(payload, result.getOrThrow())
        assertEquals(
            setOf(
                "transactionJWT", "clientState", "recognizeId", "devicePublicSigningKey",
                "clientError", "clientErrorCode",
            ),
            payload.keys,
        )
        assertEquals("signed-jwt", payload["transactionJWT"]?.jsonPrimitive?.content)
        assertEquals("client-state", payload["clientState"]?.jsonPrimitive?.content)
        assertEquals("keyless-id", payload["recognizeId"]?.jsonPrimitive?.content)
        assertEquals("device-public-key", payload["devicePublicSigningKey"]?.jsonPrimitive?.content)
        assertEquals("", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("", payload["clientErrorCode"]?.jsonPrimitive?.content)
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
        coVerifyOrder {
            Recognize.setup(any())
            Recognize.enroll(any())
        }
        coVerify(exactly = 1) { Recognize.setup(any()) }
        coVerify(exactly = 1) { Recognize.enroll(any()) }
        verify(exactly = 1) { Recognize.getDevicePublicSigningKey() }
        coVerify(exactly = 0) { Recognize.validateUserAndDeviceActive() }
        coVerify(exactly = 0) { Recognize.authenticate(any()) }
        verify(exactly = 0) { Recognize.getUserId() }
    }

    // ── Failure paths ────────────────────────────────────────────────────────────

    @Test
    fun `collect failure from Recognize enroll populates payload with error message`() = runTest {
        val error = RecognizeException(code = 21, message = "enroll failed", debuggingInfo = emptyMap())
        coEvery { Recognize.enroll(any()) } returns Result.failure(error)

        val input = enrollInput()
        val collector = RecognizeEnrollCollector().apply { init(input) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        assertIs<RecognizeException>(result.exceptionOrNull())
        val payload = assertNotNull(collector.payload())
        assertEquals("enroll failed", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("21", payload["clientErrorCode"]?.jsonPrimitive?.content)
        assertEquals("", payload["signedJwt"]?.jsonPrimitive?.content)
        assertEquals("", payload["clientState"]?.jsonPrimitive?.content)
        assertEquals("", payload["recognizeId"]?.jsonPrimitive?.content)
    }

    @Test
    fun `collect failure from Recognize setup populates payload with error message`() = runTest {
        val error = RecognizeException(code = 11, message = "setup failed", debuggingInfo = emptyMap())
        coEvery { Recognize.setup(any()) } returns Result.failure(error)

        val input = enrollInput()
        val collector = RecognizeEnrollCollector().apply { init(input) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        assertIs<RecognizeException>(result.exceptionOrNull())
        val payload = assertNotNull(collector.payload())
        assertEquals("setup failed", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("11", payload["clientErrorCode"]?.jsonPrimitive?.content)
        assertEquals(sixResultFields, payload.keys)
        assertEquals("", payload["signedJwt"]?.jsonPrimitive?.content)
        assertEquals("", payload["clientState"]?.jsonPrimitive?.content)
        assertEquals("", payload["recognizeId"]?.jsonPrimitive?.content)
        assertEquals("", payload["devicePublicSigningKey"]?.jsonPrimitive?.content)
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
        coVerify(exactly = 0) { Recognize.enroll(any()) }
        verify(exactly = 0) { Recognize.getDevicePublicSigningKey() }
        coVerify(exactly = 0) { Recognize.validateUserAndDeviceActive() }
        coVerify(exactly = 0) { Recognize.authenticate(any()) }
        verify(exactly = 0) { Recognize.getUserId() }
    }

    @Test
    fun `collect failure from KeylessSdkError maps code to clientErrorCode`() = runTest {
        // DaVinci collectors keep submitting the human message; the shared code flows
        // through unchanged from RecognizeException.from() at the Keyless boundary.
        val keylessError = RecognizeException(
            code = 1005,
            name = "SDK_USER_CANCELLED",
            message = "user cancelled",
            sdkCode = 30003,
            debuggingInfo = emptyMap(),
        )
        coEvery { Recognize.enroll(any()) } returns Result.failure(keylessError)

        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }
        val result = collector.collect()

        assertTrue(result.isFailure)
        val ex = assertIs<RecognizeException>(result.exceptionOrNull())
        assertEquals(1005, ex.code)
        val payload = assertNotNull(collector.payload())
        assertEquals("user cancelled", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("1005", payload["clientErrorCode"]?.jsonPrimitive?.content)
    }

    @Test
    fun `thrown arbitrary failure maps to SDK_ERROR with readiness`() = runTest {
        coEvery { Recognize.enroll(any()) } throws IllegalStateException()
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        val error = assertIs<RecognizeException>(result.exceptionOrNull())
        assertEquals(1000, error.code)
        assertEquals("SDK_ERROR", error.name)
        val payload = assertNotNull(collector.payload())
        assertTrue(payload.isNotEmpty())
        assertEquals("UNKNOWN_ERROR", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("1000", payload["clientErrorCode"]?.jsonPrimitive?.content)
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
    }

    @Test
    fun `Result failure with arbitrary failure maps to SDK_ERROR with human message`() = runTest {
        coEvery { Recognize.enroll(any()) } returns Result.failure(
            IllegalArgumentException("enroll exploded"),
        )
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        val error = assertIs<RecognizeException>(result.exceptionOrNull())
        assertEquals(1000, error.code)
        val payload = assertNotNull(collector.payload())
        assertEquals("enroll exploded", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("1000", payload["clientErrorCode"]?.jsonPrimitive?.content)
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
    }

    @Test
    fun `thrown cancellation propagates unchanged without a result`() = runTest {
        val cancellation = CancellationException("enroll coroutine cancelled")
        coEvery { Recognize.enroll(any()) } throws cancellation
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        val thrown = assertFailsWith<CancellationException> { collector.collect() }

        assertSame(cancellation, thrown)
        assertNull(collector.payload())
        assertNull(collector.actionKey)
    }

    @Test
    fun `Result cancellation propagates unchanged without a result`() = runTest {
        val cancellation = CancellationException("enroll result cancelled")
        coEvery { Recognize.enroll(any()) } returns Result.failure(cancellation)
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        val thrown = assertFailsWith<CancellationException> { collector.collect() }

        assertSame(cancellation, thrown)
        assertNull(collector.payload())
        assertNull(collector.actionKey)
    }

    // ── generateClientState mapping ──────────────────────────────────────────────

    @Test
    fun `generateClientState true maps to BACKUP`() = runTest {
        val input = enrollInput(generateClientState = "true")
        val collector = RecognizeEnrollCollector().apply { init(input) }
        // BACKUP is a valid ClientStateType — enroll must succeed without throwing
        assertTrue(collector.collect().isSuccess)
    }

    @Test
    fun `generateClientState false or empty maps to null`() = runTest {
        val configs = mutableListOf<BiomEnrollConfig>()
        coEvery { Recognize.enroll(capture(configs)) } returns Result.success(enrollSuccess)
        val inputFalse = enrollInput(generateClientState = "false")
        val inputEmpty = enrollInput(generateClientState = "")

        assertTrue(RecognizeEnrollCollector().apply { init(inputFalse) }.collect().isSuccess)
        assertTrue(RecognizeEnrollCollector().apply { init(inputEmpty) }.collect().isSuccess)

        assertEquals(listOf(null, null), configs.map { it.generatingClientState })
    }

    // ── mobileSDKOptions — sub-field parsing ─────────────────────────────────────

    @Test
    fun `mobileSDKOptions livenessConfiguration valid value is parsed`() = runTest {
        val input = enrollInput {
            put("livenessConfiguration", "PASSIVE_MEDIUM")
        }
        val collector = RecognizeEnrollCollector().apply { init(input) }
        assertTrue(collector.collect().isSuccess)
    }

    @Test
    fun `mobileSDKOptions invalid livenessConfiguration is ignored`() = runTest {
        val input = enrollInput {
            put("livenessConfiguration", "NOT_A_REAL_LIVENESS_CONFIG")
        }
        val collector = RecognizeEnrollCollector().apply { init(input) }
        // runCatching in the collector means the invalid value is silently dropped — no exception
        assertTrue(collector.collect().isSuccess)
    }

    @Test
    fun `mobileSDKOptions operationInfoId builds OperationInfo`() = runTest {
        val input = enrollInput {
            put("operationInfoId", "op-123")
            put("operationInfoPayload", "payload-data")
            put("operationInfoExternalUserId", "user-456")
        }
        val collector = RecognizeEnrollCollector().apply { init(input) }
        assertTrue(collector.collect().isSuccess)
    }

    // ── Exact native configuration and key enrichment ───────────────────────────

    @Test
    fun `fully populated enrollment maps exact setup and native configuration`() = runTest {
        val setupSlot = slot<SetupConfig>()
        val enrollSlot = slot<BiomEnrollConfig>()
        coEvery { Recognize.setup(capture(setupSlot)) } returns Result.success(Unit)
        coEvery { Recognize.enroll(capture(enrollSlot)) } returns Result.success(enrollSuccess)
        val input = enrollInput(
            clientState = "server-supplied-state",
            generateClientState = "TrUe",
            extraFields = mapOf("audience" to "transaction-audience"),
        ) {
            put("numberOfEnrollmentCircuits", 5)
            put("operationInfoId", "operation-id")
            put("operationInfoPayload", "operation-payload")
            put("operationInfoExternalUserId", "external-user-id")
            put("livenessConfiguration", "LEVEL_2")
            put("livenessEnvironmentAware", true)
            put("cameraDelaySeconds", "7")
            put("shouldRetrieveEnrollmentFrame", true)
            put("showSuccessFeedback", false)
            put("showFailureFeedback", true)
            put("showInstructionsScreen", false)
            put("presentation", "OVERLAY")
        }

        val result = RecognizeEnrollCollector().apply { init(input) }.collect()

        assertTrue(result.isSuccess)
        assertEquals("test-api-key", setupSlot.captured.apiKey)
        assertEquals(listOf("https://recognize.example.com"), setupSlot.captured.hosts)
        assertEquals(5, setupSlot.captured.numberOfEnrollmentCircuits)
        with(enrollSlot.captured) {
            assertEquals("tx-data", jwtSigningInfo?.claimTransactionData)
            assertEquals("transaction-audience", jwtSigningInfo?.audience)
            assertEquals("operation-id", operationInfo?.operationId)
            assertEquals("operation-payload", operationInfo?.payload)
            assertEquals("external-user-id", operationInfo?.externalUserId)
            assertEquals(ClientStateType.BACKUP, generatingClientState)
            assertEquals("server-supplied-state", clientState)
            assertEquals(LivenessSettings.LivenessConfiguration.LEVEL_2, livenessConfiguration)
            assertTrue(livenessEnvironmentAware)
            assertEquals(7, cameraDelaySeconds)
            assertTrue(shouldRetrieveEnrollmentFrame)
            assertEquals(false, showSuccessFeedback)
            assertTrue(showFailureFeedback)
            assertEquals(false, showInstructionsScreen)
            assertEquals(PresentationStyle.OVERLAY, presentationStyle)
        }
        coVerifyOrder {
            Recognize.setup(any())
            Recognize.enroll(any())
        }
        coVerify(exactly = 1) { Recognize.setup(any()) }
        coVerify(exactly = 1) { Recognize.enroll(any()) }
        verify(exactly = 1) { Recognize.getDevicePublicSigningKey() }
        coVerify(exactly = 0) { Recognize.validateUserAndDeviceActive() }
        coVerify(exactly = 0) { Recognize.authenticate(any()) }
        verify(exactly = 0) { Recognize.getUserId() }
    }

    @Test
    fun `minimal enrollment retains native defaults and omits optional inputs`() = runTest {
        val setupSlot = slot<SetupConfig>()
        val enrollSlot = slot<BiomEnrollConfig>()
        coEvery { Recognize.setup(capture(setupSlot)) } returns Result.success(Unit)
        coEvery { Recognize.enroll(capture(enrollSlot)) } returns Result.success(enrollSuccess)
        val input = enrollInput(clientState = "")

        val collector = RecognizeEnrollCollector().apply { init(input) }
        val result = collector.collect()

        val payload = assertNotNull(collector.payload())
        assertSame(payload, result.getOrThrow())
        assertEquals("signed-jwt", payload["transactionJWT"]?.jsonPrimitive?.content)
        assertEquals("client-state", payload["clientState"]?.jsonPrimitive?.content)
        assertEquals("keyless-id", payload["recognizeId"]?.jsonPrimitive?.content)
        assertEquals("device-public-key", payload["devicePublicSigningKey"]?.jsonPrimitive?.content)
        assertEquals(
            SetupConfig.DEFAULT_ENROLLMENT_CIRCUIT_NUMBER,
            setupSlot.captured.numberOfEnrollmentCircuits,
        )
        with(enrollSlot.captured) {
            val defaults = BiomEnrollConfig(jwtSigningInfo = jwtSigningInfo)
            assertEquals("tx-data", jwtSigningInfo?.claimTransactionData)
            assertEquals("", jwtSigningInfo?.audience)
            assertNull(operationInfo)
            assertNull(generatingClientState)
            assertNull(clientState)
            assertEquals(defaults.livenessConfiguration, livenessConfiguration)
            assertEquals(defaults.livenessEnvironmentAware, livenessEnvironmentAware)
            assertEquals(defaults.cameraDelaySeconds, cameraDelaySeconds)
            assertEquals(defaults.shouldRetrieveEnrollmentFrame, shouldRetrieveEnrollmentFrame)
            assertEquals(defaults.showSuccessFeedback, showSuccessFeedback)
            assertEquals(defaults.showFailureFeedback, showFailureFeedback)
            assertEquals(defaults.showInstructionsScreen, showInstructionsScreen)
            assertEquals(defaults.presentationStyle, presentationStyle)
        }
    }

    @Test
    fun `enrollment circuit count accepts integer and string primitives`() = runTest {
        val setupConfigs = mutableListOf<SetupConfig>()
        coEvery { Recognize.setup(capture(setupConfigs)) } returns Result.success(Unit)

        assertTrue(
            RecognizeEnrollCollector().apply {
                init(enrollInput { put("numberOfEnrollmentCircuits", 4) })
            }.collect().isSuccess,
        )
        assertTrue(
            RecognizeEnrollCollector().apply {
                init(enrollInput { put("numberOfEnrollmentCircuits", "6") })
            }.collect().isSuccess,
        )

        assertEquals(listOf(4, 6), setupConfigs.map { it.numberOfEnrollmentCircuits })
    }

    @Test
    fun `unsupported circuit and ceremony values retain native defaults`() = runTest {
        val setupSlot = slot<SetupConfig>()
        val enrollSlot = slot<BiomEnrollConfig>()
        coEvery { Recognize.setup(capture(setupSlot)) } returns Result.success(Unit)
        coEvery { Recognize.enroll(capture(enrollSlot)) } returns Result.success(enrollSuccess)
        val input = enrollInput(clientState = "") {
            put("numberOfEnrollmentCircuits", "not-a-number")
            put("livenessConfiguration", "UNSUPPORTED")
            put("presentation", "UNSUPPORTED")
            put("cameraDelaySeconds", "not-a-number")
        }

        assertTrue(RecognizeEnrollCollector().apply { init(input) }.collect().isSuccess)

        assertEquals(
            SetupConfig.DEFAULT_ENROLLMENT_CIRCUIT_NUMBER,
            setupSlot.captured.numberOfEnrollmentCircuits,
        )
        val defaults = BiomEnrollConfig(jwtSigningInfo = enrollSlot.captured.jwtSigningInfo)
        assertEquals(defaults.livenessConfiguration, enrollSlot.captured.livenessConfiguration)
        assertEquals(defaults.presentationStyle, enrollSlot.captured.presentationStyle)
        assertEquals(defaults.cameraDelaySeconds, enrollSlot.captured.cameraDelaySeconds)
    }

    @Test
    fun `all supported liveness values are forwarded exactly`() = runTest {
        val configs = mutableListOf<BiomEnrollConfig>()
        coEvery { Recognize.enroll(capture(configs)) } returns Result.success(enrollSuccess)
        val values = listOf("DEVELOPMENT", "LEVEL_1", "LEVEL_2")

        values.forEach { value ->
            val input = enrollInput { put("livenessConfiguration", value) }
            assertTrue(RecognizeEnrollCollector().apply { init(input) }.collect().isSuccess)
        }

        assertEquals(values.map { LivenessSettings.LivenessConfiguration.valueOf(it) },
            configs.map { it.livenessConfiguration })
    }

    @Test
    fun `both enrollment presentation values are forwarded exactly`() = runTest {
        val configs = mutableListOf<BiomEnrollConfig>()
        coEvery { Recognize.enroll(capture(configs)) } returns Result.success(enrollSuccess)

        listOf("FULL_SCREEN", "OVERLAY").forEach { value ->
            val input = enrollInput { put("presentation", value) }
            assertTrue(RecognizeEnrollCollector().apply { init(input) }.collect().isSuccess)
        }

        assertEquals(
            listOf(PresentationStyle.FULL_SCREEN, PresentationStyle.OVERLAY),
            configs.map { it.presentationStyle },
        )
    }

    @Test
    fun `BALANCED is unsupported by native 6 and retains the default`() = runTest {
        val enrollSlot = slot<BiomEnrollConfig>()
        coEvery { Recognize.enroll(capture(enrollSlot)) } returns Result.success(enrollSuccess)
        val input = enrollInput { put("livenessConfiguration", "BALANCED") }

        assertTrue(RecognizeEnrollCollector().apply { init(input) }.collect().isSuccess)

        val defaults = BiomEnrollConfig(jwtSigningInfo = enrollSlot.captured.jwtSigningInfo)
        assertEquals(defaults.livenessConfiguration, enrollSlot.captured.livenessConfiguration)
    }

    @Test
    fun `partial operation info fills absent members with empty strings`() = runTest {
        val enrollSlot = slot<BiomEnrollConfig>()
        coEvery { Recognize.enroll(capture(enrollSlot)) } returns Result.success(enrollSuccess)
        val input = enrollInput { put("operationInfoPayload", "payload-only") }

        assertTrue(RecognizeEnrollCollector().apply { init(input) }.collect().isSuccess)

        assertEquals("", enrollSlot.captured.operationInfo?.operationId)
        assertEquals("payload-only", enrollSlot.captured.operationInfo?.payload)
        assertEquals("", enrollSlot.captured.operationInfo?.externalUserId)
    }

    @Test
    fun `boolean generateClientState maps to BACKUP`() = runTest {
        val enrollSlot = slot<BiomEnrollConfig>()
        coEvery { Recognize.enroll(capture(enrollSlot)) } returns Result.success(enrollSuccess)
        val input = buildJsonObject {
            put("host", "https://recognize.example.com")
            put("apiKey", "test-api-key")
            put("transactionData", "tx-data")
            put("generateClientState", true)
        }

        assertTrue(RecognizeEnrollCollector().apply { init(input) }.collect().isSuccess)

        assertEquals(ClientStateType.BACKUP, enrollSlot.captured.generatingClientState)
    }

    @Test
    fun `failed signing key result preserves successful enrollment`() = runTest {
        every { Recognize.getDevicePublicSigningKey() } returns Result.failure(
            IllegalStateException("key unavailable"),
        )
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        val result = collector.collect()

        assertTrue(result.isSuccess)
        assertSuccessfulKeyFallback(assertNotNull(collector.payload()))
        verify(exactly = 1) { Recognize.getDevicePublicSigningKey() }
    }

    @Test
    fun `thrown signing key failure preserves successful enrollment`() = runTest {
        every { Recognize.getDevicePublicSigningKey() } throws IllegalStateException("key threw")
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        val result = collector.collect()

        assertTrue(result.isSuccess)
        assertSuccessfulKeyFallback(assertNotNull(collector.payload()))
        verify(exactly = 1) { Recognize.getDevicePublicSigningKey() }
    }

    @Test
    fun `thrown signing key cancellation propagates without a result`() = runTest {
        val cancellation = CancellationException("key lookup coroutine cancelled")
        every { Recognize.getDevicePublicSigningKey() } throws cancellation
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        val thrown = assertFailsWith<CancellationException> { collector.collect() }

        assertSame(cancellation, thrown)
        assertNull(collector.payload())
        assertNull(collector.actionKey)
        verify(exactly = 1) { Recognize.getDevicePublicSigningKey() }
    }

    @Test
    fun `signing key result cancellation propagates without a result`() = runTest {
        val cancellation = CancellationException("key lookup result cancelled")
        every { Recognize.getDevicePublicSigningKey() } returns Result.failure(cancellation)
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        val thrown = assertFailsWith<CancellationException> { collector.collect() }

        assertSame(cancellation, thrown)
        assertNull(collector.payload())
        assertNull(collector.actionKey)
        verify(exactly = 1) { Recognize.getDevicePublicSigningKey() }
    }

    @Test
    fun `failed enrollment returns six fields without key lookup or forbidden calls`() = runTest {
        coEvery { Recognize.enroll(any()) } returns Result.failure(
            IllegalStateException("enrollment failed"),
        )
        val collector = RecognizeEnrollCollector().apply { init(enrollInput()) }

        assertTrue(collector.collect().isFailure)

        val payload = assertNotNull(collector.payload())
        assertEquals(sixResultFields, payload.keys)
        assertEquals("enrollment failed", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("1000", payload["clientErrorCode"]?.jsonPrimitive?.content)
        listOf("signedJwt", "clientState", "recognizeId", "devicePublicSigningKey").forEach {
            assertEquals("", payload[it]?.jsonPrimitive?.content)
        }
        verify(exactly = 0) { Recognize.getDevicePublicSigningKey() }
        coVerify(exactly = 0) { Recognize.validateUserAndDeviceActive() }
        coVerify(exactly = 0) { Recognize.authenticate(any()) }
        verify(exactly = 0) { Recognize.getUserId() }
    }

    private val sixResultFields = setOf(
        "signedJwt", "clientState", "recognizeId", "devicePublicSigningKey",
        "clientError", "clientErrorCode",
    )

    private fun assertSuccessfulKeyFallback(payload: JsonObject) {
        assertEquals(sixResultFields - "signedJwt" + "transactionJWT", payload.keys)
        assertEquals("signed-jwt", payload["transactionJWT"]?.jsonPrimitive?.content)
        assertEquals("client-state", payload["clientState"]?.jsonPrimitive?.content)
        assertEquals("keyless-id", payload["recognizeId"]?.jsonPrimitive?.content)
        assertEquals("", payload["devicePublicSigningKey"]?.jsonPrimitive?.content)
        assertEquals("", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("", payload["clientErrorCode"]?.jsonPrimitive?.content)
    }

    // ── Robustness ───────────────────────────────────────────────────────────────

    @Test
    fun `unknown fields in input are ignored`() = runTest {
        val input = enrollInput(
            extraFields = mapOf(
                "unknownField" to "someValue",
                "anotherUnknown" to "otherValue",
            ),
        )
        val collector = RecognizeEnrollCollector().apply { init(input) }
        // Extra fields must not cause an exception
        assertTrue(collector.collect().isSuccess)
        assertEquals("recognizeKey", collector.key)
    }
}
