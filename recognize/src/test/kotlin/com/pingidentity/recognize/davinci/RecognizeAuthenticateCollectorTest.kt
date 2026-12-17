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
import io.keyless.sdk.configurations.PresentationStyle
import io.keyless.sdk.configurations.SetupConfig
import io.keyless.sdk.configurations.auth.BiomAuthConfig
import io.keyless.sdk.errorshandling.AuthenticationSuccess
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
 * Tests for [RecognizeAuthenticateCollector].
 *
 * The Recognize SDK ([Recognize]) is mocked via [mockkObject] so that these tests exercise the
 * collector's config-building, payload-population, and error-propagation logic without requiring a
 * real device or SDK.
 *
 * Notable regression coverage:
 * - Auth reads `"presentationStyle"` from `mobileSDKOptions`, not `"presentation"` (enroll uses
 *   `"presentation"`).
 * - Auth reads the correctly spelled `"shouldRetrieveAuthenticationFrame"` and ignores the legacy
 *   `"shouldRetriveAuthenticationFrame"` typo.
 */
class RecognizeAuthenticateCollectorTest {

    private val authSuccess: AuthenticationSuccess = mockk {
        every { signedJwt } returns "signed-jwt"
        every { clientState } returns "client-state"
    }

    @BeforeTest
    fun setUp() {
        mockkObject(Recognize)
        coEvery { Recognize.setup(any()) } returns Result.success(Unit)
        coEvery { Recognize.authenticate(any()) } returns Result.success(authSuccess)
    }

    @AfterTest
    fun tearDown() {
        unmockkObject(Recognize)
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    /**
     * Builds a minimal authenticate input JSON with the supplied [mobileSDKOptions] block.
     */
    private fun authInput(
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
        val input = authInput(
            key = "recognizeKey",
            host = "https://recognize.example.com",
            apiKey = "test-api-key",
            transactionData = "tx-data",
            clientState = "cs",
        )
        val collector = RecognizeAuthenticateCollector().apply { init(input) }

        assertEquals("recognizeKey", collector.key)
        assertEquals("https://recognize.example.com", collector.host)
        assertEquals("test-api-key", collector.apiKey)
        assertEquals("tx-data", collector.transactionData)
        assertEquals("cs", collector.clientState)
    }

    @Test
    fun `id returns key`() {
        val input = authInput(key = "myKey")
        val collector = RecognizeAuthenticateCollector().apply { init(input) }
        assertEquals("myKey", collector.id())
    }

    // ── Payload lifecycle ────────────────────────────────────────────────────────

    @Test
    fun `payload and actionKey return null before collect`() {
        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }

        assertNull(collector.payload())
        assertNull(collector.actionKey)
        assertEquals("action", collector.eventType())
    }

    // ── Success path ─────────────────────────────────────────────────────────────

    @Test
    fun `collect success populates payload with all six keys`() = runTest {
        val input = authInput()
        val collector = RecognizeAuthenticateCollector().apply { init(input) }

        val result = collector.collect()

        val payload = assertNotNull(collector.payload())
        assertSame(payload, result.getOrThrow())
        assertEquals(
            setOf(
                "signedJwt", "clientState", "recognizeId", "devicePublicSigningKey",
                "clientError", "clientErrorCode",
            ),
            payload.keys,
        )
        assertEquals("signed-jwt", payload["signedJwt"]?.jsonPrimitive?.content)
        assertEquals("client-state", payload["clientState"]?.jsonPrimitive?.content)
        assertEquals("", payload["recognizeId"]?.jsonPrimitive?.content)
        assertEquals("", payload["devicePublicSigningKey"]?.jsonPrimitive?.content)
        assertEquals("", payload["clientError"]?.jsonPrimitive?.content)
        assertEquals("", payload["clientErrorCode"]?.jsonPrimitive?.content)
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
    }

    // ── Failure paths ────────────────────────────────────────────────────────────

    @Test
    fun `collect failure from Recognize authenticate populates payload with error message`() = runTest {
        val error = RecognizeException(code = 21, message = "auth failed", debuggingInfo = emptyMap())
        coEvery { Recognize.authenticate(any()) } returns Result.failure(error)

        val input = authInput()
        val collector = RecognizeAuthenticateCollector().apply { init(input) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        assertIs<RecognizeException>(result.exceptionOrNull())
        val payload = assertNotNull(collector.payload())
        assertFailurePayload(payload, "auth failed", "21")
    }

    @Test
    fun `collect failure from Recognize setup populates payload with error message`() = runTest {
        val error = RecognizeException(code = 11, message = "setup failed", debuggingInfo = emptyMap())
        coEvery { Recognize.setup(any()) } returns Result.failure(error)

        val input = authInput()
        val collector = RecognizeAuthenticateCollector().apply { init(input) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        assertIs<RecognizeException>(result.exceptionOrNull())
        val payload = assertNotNull(collector.payload())
        assertFailurePayload(payload, "setup failed", "11")
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
        coVerify(exactly = 0) { Recognize.authenticate(any()) }
    }

    @Test
    fun `collect failure from KeylessSdkError maps code to clientErrorCode`() = runTest {
        // DaVinci collectors keep submitting the human message; the shared code flows
        // through unchanged from RecognizeException.from() at the Keyless boundary.
        val keylessError = RecognizeException(
            code = 4002,
            name = "BIOM_GENUINE_PRESENCE_NOT_ESTABLISHED",
            message = "liveness failed",
            sdkCode = 30000,
            debuggingInfo = emptyMap(),
        )
        coEvery { Recognize.authenticate(any()) } returns Result.failure(keylessError)

        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }
        val result = collector.collect()

        assertTrue(result.isFailure)
        val ex = assertIs<RecognizeException>(result.exceptionOrNull())
        assertEquals(4002, ex.code)
        val payload = assertNotNull(collector.payload())
        assertFailurePayload(payload, "liveness failed", "4002")
    }

    @Test
    fun `native user cancellation remains a reportable 1005 result`() = runTest {
        val error = RecognizeException(
            code = 1005,
            name = "SDK_USER_CANCELLED",
            message = "user cancelled",
            sdkCode = 30003,
            debuggingInfo = emptyMap(),
        )
        coEvery { Recognize.authenticate(any()) } returns Result.failure(error)
        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        assertSame(error, result.exceptionOrNull())
        val payload = assertNotNull(collector.payload())
        assertFailurePayload(payload, "user cancelled", "1005")
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
    }

    @Test
    fun `thrown arbitrary failure maps to SDK_ERROR with readiness`() = runTest {
        coEvery { Recognize.authenticate(any()) } throws IllegalStateException("auth exploded")
        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        val error = assertIs<RecognizeException>(result.exceptionOrNull())
        assertEquals(1000, error.code)
        assertEquals("SDK_ERROR", error.name)
        val payload = assertNotNull(collector.payload())
        assertFailurePayload(payload, "auth exploded", "1000")
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
    }

    @Test
    fun `Result failure with arbitrary failure maps to SDK_ERROR with fallback message`() = runTest {
        coEvery { Recognize.authenticate(any()) } returns Result.failure(IllegalArgumentException())
        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }

        val result = collector.collect()

        assertTrue(result.isFailure)
        val error = assertIs<RecognizeException>(result.exceptionOrNull())
        assertEquals(1000, error.code)
        val payload = assertNotNull(collector.payload())
        assertFailurePayload(payload, "UNKNOWN_ERROR", "1000")
        assertEquals("recognize", collector.actionKey)
        assertEquals("action", collector.eventType())
    }

    @Test
    fun `thrown cancellation propagates unchanged without a result`() = runTest {
        val cancellation = CancellationException("auth coroutine cancelled")
        coEvery { Recognize.authenticate(any()) } throws cancellation
        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }

        val thrown = assertFailsWith<CancellationException> { collector.collect() }

        assertSame(cancellation, thrown)
        assertNull(collector.payload())
        assertNull(collector.actionKey)
    }

    @Test
    fun `Result cancellation propagates unchanged without a result`() = runTest {
        val cancellation = CancellationException("auth result cancelled")
        coEvery { Recognize.authenticate(any()) } returns Result.failure(cancellation)
        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }

        val thrown = assertFailsWith<CancellationException> { collector.collect() }

        assertSame(cancellation, thrown)
        assertNull(collector.payload())
        assertNull(collector.actionKey)
    }

    // ── Exact native configuration ───────────────────────────────────────────────

    @Test
    fun `fully populated authentication maps exact setup and native configuration`() = runTest {
        val setupSlot = slot<SetupConfig>()
        val authSlot = slot<BiomAuthConfig>()
        coEvery { Recognize.setup(capture(setupSlot)) } returns Result.success(Unit)
        coEvery { Recognize.authenticate(capture(authSlot)) } returns Result.success(authSuccess)
        val input = authInput(
            clientState = "must-not-trigger-local-recovery",
            generateClientState = "TrUe",
            extraFields = mapOf("audience" to "transaction-audience"),
        ) {
            put("operationInfoId", "operation-id")
            put("operationInfoPayload", "operation-payload")
            put("operationInfoExternalUserId", "external-user-id")
            put("livenessConfiguration", "LEVEL_2")
            put("livenessEnvironmentAware", true)
            put("cameraDelaySeconds", "7")
            put("showSuccessFeedback", false)
            put("presentationStyle", "CAMERA_PREVIEW")
            put("shouldRetrieveAuthenticationFrame", true)
        }

        val result = RecognizeAuthenticateCollector().apply { init(input) }.collect()

        assertTrue(result.isSuccess)
        assertEquals("test-api-key", setupSlot.captured.apiKey)
        assertEquals(listOf("https://recognize.example.com"), setupSlot.captured.hosts)
        assertEquals(
            SetupConfig.DEFAULT_ENROLLMENT_CIRCUIT_NUMBER,
            setupSlot.captured.numberOfEnrollmentCircuits,
        )
        with(authSlot.captured) {
            val defaults = BiomAuthConfig(jwtSigningInfo = jwtSigningInfo)
            assertEquals("tx-data", jwtSigningInfo?.claimTransactionData)
            assertEquals("transaction-audience", jwtSigningInfo?.audience)
            assertEquals("operation-id", operationInfo?.operationId)
            assertEquals("operation-payload", operationInfo?.payload)
            assertEquals("external-user-id", operationInfo?.externalUserId)
            assertEquals(ClientStateType.BACKUP, generatingClientState)
            assertEquals(LivenessSettings.LivenessConfiguration.LEVEL_2, livenessConfiguration)
            assertTrue(livenessEnvironmentAware)
            assertEquals(7, cameraDelaySeconds)
            assertEquals(false, showSuccessFeedback)
            assertEquals(PresentationStyle.CAMERA_PREVIEW, presentationStyle)
            assertTrue(shouldRetrieveAuthenticationFrame)
            assertEquals(defaults.dynamicLinkingInfo, dynamicLinkingInfo)
            assertEquals(defaults.deviceToRevoke, deviceToRevoke)
            assertEquals(defaults.shouldRetrieveSecretIDs, shouldRetrieveSecretIDs)
        }
        coVerifyOrder {
            Recognize.setup(any())
            Recognize.authenticate(any())
        }
        coVerify(exactly = 1) { Recognize.setup(any()) }
        coVerify(exactly = 1) { Recognize.authenticate(any()) }
        assertAuthenticationOnlyInteractions()
    }

    @Test
    fun `minimal authentication retains native defaults and does not generate state`() = runTest {
        val setupSlot = slot<SetupConfig>()
        val authSlot = slot<BiomAuthConfig>()
        coEvery { Recognize.setup(capture(setupSlot)) } returns Result.success(Unit)
        coEvery { Recognize.authenticate(capture(authSlot)) } returns Result.success(authSuccess)
        val collector = RecognizeAuthenticateCollector().apply {
            init(authInput(clientState = "server-state-is-not-an-auth-input"))
        }

        val result = collector.collect()

        val payload = assertNotNull(collector.payload())
        assertSame(payload, result.getOrThrow())
        assertEquals(sixResultFields, payload.keys)
        assertEquals("signed-jwt", payload["signedJwt"]?.jsonPrimitive?.content)
        assertEquals("client-state", payload["clientState"]?.jsonPrimitive?.content)
        assertEquals("test-api-key", setupSlot.captured.apiKey)
        assertEquals(listOf("https://recognize.example.com"), setupSlot.captured.hosts)
        with(authSlot.captured) {
            val defaults = BiomAuthConfig(jwtSigningInfo = jwtSigningInfo)
            assertEquals("tx-data", jwtSigningInfo?.claimTransactionData)
            assertEquals("", jwtSigningInfo?.audience)
            assertNull(operationInfo)
            assertNull(generatingClientState)
            assertEquals(defaults.livenessConfiguration, livenessConfiguration)
            assertEquals(defaults.livenessEnvironmentAware, livenessEnvironmentAware)
            assertEquals(0, cameraDelaySeconds)
            assertEquals(defaults.cameraDelaySeconds, cameraDelaySeconds)
            assertEquals(defaults.showSuccessFeedback, showSuccessFeedback)
            assertEquals(defaults.presentationStyle, presentationStyle)
            assertEquals(defaults.shouldRetrieveAuthenticationFrame, shouldRetrieveAuthenticationFrame)
            assertEquals(defaults.dynamicLinkingInfo, dynamicLinkingInfo)
            assertEquals(defaults.deviceToRevoke, deviceToRevoke)
            assertEquals(defaults.shouldRetrieveSecretIDs, shouldRetrieveSecretIDs)
        }
        assertAuthenticationOnlyInteractions()
    }

    @Test
    fun `partial operation info fills absent members with empty strings`() = runTest {
        val authSlot = slot<BiomAuthConfig>()
        coEvery { Recognize.authenticate(capture(authSlot)) } returns Result.success(authSuccess)
        val input = authInput { put("operationInfoPayload", "payload-only") }

        assertTrue(RecognizeAuthenticateCollector().apply { init(input) }.collect().isSuccess)

        assertEquals("", authSlot.captured.operationInfo?.operationId)
        assertEquals("payload-only", authSlot.captured.operationInfo?.payload)
        assertEquals("", authSlot.captured.operationInfo?.externalUserId)
    }

    @Test
    fun `blank audience uses native constructor without an explicit audience`() = runTest {
        val authSlot = slot<BiomAuthConfig>()
        coEvery { Recognize.authenticate(capture(authSlot)) } returns Result.success(authSuccess)
        val input = authInput(extraFields = mapOf("audience" to "  "))

        assertTrue(RecognizeAuthenticateCollector().apply { init(input) }.collect().isSuccess)

        assertEquals("", authSlot.captured.jwtSigningInfo?.audience)
    }

    @Test
    fun `all supported authentication liveness values are forwarded exactly`() = runTest {
        val configs = mutableListOf<BiomAuthConfig>()
        coEvery { Recognize.authenticate(capture(configs)) } returns Result.success(authSuccess)
        val values = listOf("DEVELOPMENT", "LEVEL_1", "LEVEL_2")

        values.forEach { value ->
            val input = authInput { put("livenessConfiguration", value) }
            assertTrue(RecognizeAuthenticateCollector().apply { init(input) }.collect().isSuccess)
        }

        assertEquals(
            values.map { LivenessSettings.LivenessConfiguration.valueOf(it) },
            configs.map { it.livenessConfiguration },
        )
    }

    @Test
    fun `unsupported liveness and presentation values retain native defaults`() = runTest {
        val authSlot = slot<BiomAuthConfig>()
        coEvery { Recognize.authenticate(capture(authSlot)) } returns Result.success(authSuccess)
        val input = authInput {
            put("livenessConfiguration", "BALANCED")
            put("presentationStyle", "UNSUPPORTED")
            put("cameraDelaySeconds", "not-a-number")
        }

        assertTrue(RecognizeAuthenticateCollector().apply { init(input) }.collect().isSuccess)

        val defaults = BiomAuthConfig(jwtSigningInfo = authSlot.captured.jwtSigningInfo)
        assertEquals(defaults.livenessConfiguration, authSlot.captured.livenessConfiguration)
        assertEquals(defaults.presentationStyle, authSlot.captured.presentationStyle)
        assertEquals(defaults.cameraDelaySeconds, authSlot.captured.cameraDelaySeconds)
    }

    @Test
    fun `both authentication presentation values are forwarded exactly`() = runTest {
        val configs = mutableListOf<BiomAuthConfig>()
        coEvery { Recognize.authenticate(capture(configs)) } returns Result.success(authSuccess)

        listOf("CAMERA_PREVIEW", "NO_CAMERA_PREVIEW").forEach { value ->
            val input = authInput { put("presentationStyle", value) }
            assertTrue(RecognizeAuthenticateCollector().apply { init(input) }.collect().isSuccess)
        }

        assertEquals(
            listOf(PresentationStyle.CAMERA_PREVIEW, PresentationStyle.NO_CAMERA_PREVIEW),
            configs.map { it.presentationStyle },
        )
    }

    @Test
    fun `correct authentication frame key accepts Boolean and string primitives`() = runTest {
        val configs = mutableListOf<BiomAuthConfig>()
        coEvery { Recognize.authenticate(capture(configs)) } returns Result.success(authSuccess)

        assertTrue(
            RecognizeAuthenticateCollector().apply {
                init(authInput { put("shouldRetrieveAuthenticationFrame", true) })
            }.collect().isSuccess,
        )
        assertTrue(
            RecognizeAuthenticateCollector().apply {
                init(authInput { put("shouldRetrieveAuthenticationFrame", "true") })
            }.collect().isSuccess,
        )
        assertTrue(
            RecognizeAuthenticateCollector().apply {
                init(authInput { put("shouldRetrieveAuthenticationFrame", "false") })
            }.collect().isSuccess,
        )

        assertEquals(listOf(true, true, false), configs.map { it.shouldRetrieveAuthenticationFrame })
    }

    @Test
    fun `legacy authentication frame typo is ignored without fallback`() = runTest {
        val configs = mutableListOf<BiomAuthConfig>()
        coEvery { Recognize.authenticate(capture(configs)) } returns Result.success(authSuccess)
        val nativeDefault = BiomAuthConfig().shouldRetrieveAuthenticationFrame

        assertTrue(
            RecognizeAuthenticateCollector().apply {
                init(authInput { put("shouldRetriveAuthenticationFrame", !nativeDefault) })
            }.collect().isSuccess,
        )
        assertTrue(
            RecognizeAuthenticateCollector().apply {
                init(authInput {
                    put("shouldRetriveAuthenticationFrame", true)
                    put("shouldRetrieveAuthenticationFrame", false)
                })
            }.collect().isSuccess,
        )

        assertEquals(nativeDefault, configs[0].shouldRetrieveAuthenticationFrame)
        assertEquals(false, configs[1].shouldRetrieveAuthenticationFrame)
    }

    @Test
    fun `state generation is explicit case insensitive and never forced`() = runTest {
        val configs = mutableListOf<BiomAuthConfig>()
        coEvery { Recognize.authenticate(capture(configs)) } returns Result.success(authSuccess)

        listOf("true", "TrUe", "false", "").forEach { value ->
            assertTrue(
                RecognizeAuthenticateCollector().apply {
                    init(authInput(generateClientState = value))
                }.collect().isSuccess,
            )
        }
        val booleanInput = buildJsonObject {
            put("host", "https://recognize.example.com")
            put("apiKey", "test-api-key")
            put("transactionData", "tx-data")
            put("generateClientState", true)
        }
        assertTrue(RecognizeAuthenticateCollector().apply { init(booleanInput) }.collect().isSuccess)

        assertEquals(
            listOf(
                ClientStateType.BACKUP,
                ClientStateType.BACKUP,
                null,
                null,
                ClientStateType.BACKUP,
            ),
            configs.map { it.generatingClientState },
        )
        verify(exactly = 0) { Recognize.getDevicePublicSigningKey() }
        verify(exactly = 0) { Recognize.getUserId() }
    }

    // ── Authentication-only failures and short-circuiting ────────────────────────

    @Test
    fun `locally unenrolled 3003 returns six fields without enrollment fallback`() = runTest {
        val error = RecognizeException(
            code = 3003,
            message = "device is not enrolled",
            debuggingInfo = emptyMap(),
        )
        coEvery { Recognize.authenticate(any()) } returns Result.failure(error)
        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }

        val result = collector.collect()

        assertSame(error, result.exceptionOrNull())
        assertFailurePayload(assertNotNull(collector.payload()), "device is not enrolled", "3003")
        assertEquals("recognize", collector.actionKey)
        assertAuthenticationOnlyInteractions(expectedAuthenticateCalls = 1)
        coVerify(exactly = 0) { Recognize.enroll(any()) }
        coVerify(exactly = 0) { Recognize.validateUserAndDeviceActive() }
    }

    @Test
    fun `thrown setup failure returns six fields and prevents all fallback work`() = runTest {
        coEvery { Recognize.setup(any()) } throws IllegalStateException("setup exploded")
        val collector = RecognizeAuthenticateCollector().apply { init(authInput()) }

        val result = collector.collect()

        assertEquals(1000, assertIs<RecognizeException>(result.exceptionOrNull()).code)
        assertFailurePayload(assertNotNull(collector.payload()), "setup exploded", "1000")
        coVerify(exactly = 1) { Recognize.setup(any()) }
        coVerify(exactly = 0) { Recognize.authenticate(any()) }
        assertAuthenticationOnlyInteractions(expectedAuthenticateCalls = 0)
    }

    private val sixResultFields = setOf(
        "signedJwt", "clientState", "recognizeId", "devicePublicSigningKey",
        "clientError", "clientErrorCode",
    )

    private fun assertFailurePayload(payload: JsonObject, message: String, code: String) {
        assertEquals(sixResultFields, payload.keys)
        listOf("signedJwt", "clientState", "recognizeId", "devicePublicSigningKey").forEach {
            assertEquals("", payload[it]?.jsonPrimitive?.content)
        }
        assertEquals(message, payload["clientError"]?.jsonPrimitive?.content)
        assertEquals(code, payload["clientErrorCode"]?.jsonPrimitive?.content)
    }

    private fun assertAuthenticationOnlyInteractions(expectedAuthenticateCalls: Int = 1) {
        coVerify(exactly = expectedAuthenticateCalls) { Recognize.authenticate(any()) }
        coVerify(exactly = 0) { Recognize.validateUserAndDeviceActive() }
        coVerify(exactly = 0) { Recognize.enroll(any()) }
        verify(exactly = 0) { Recognize.getUserId() }
        verify(exactly = 0) { Recognize.getDevicePublicSigningKey() }
    }

    // ── Robustness ───────────────────────────────────────────────────────────────

    @Test
    fun `unknown fields in input are ignored`() = runTest {
        val input = authInput(
            extraFields = mapOf(
                "unknownField" to "someValue",
                "anotherUnknown" to "otherValue",
            ),
        )
        val collector = RecognizeAuthenticateCollector().apply { init(input) }

        assertTrue(collector.collect().isSuccess)
        assertEquals("recognizeKey", collector.key)
    }
}
