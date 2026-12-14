/*
 * Copyright (c) 2026 Ping Identity Corporation. All rights reserved.
 *
 * This software may be modified and distributed under the terms
 * of the MIT license. See the LICENSE file for details.
 */

package com.pingidentity.recognize.davinci

import com.pingidentity.recognize.Recognize
import io.mockk.confirmVerified
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Tests for strict action dispatch and invalid-operation reporting by [RecognizeCollector]. */
class RecognizeCollectorTest {

    @BeforeTest
    fun setUp() {
        mockkObject(Recognize)
    }

    @AfterTest
    fun tearDown() {
        unmockkObject(Recognize)
    }

    private fun input(
        action: JsonElement? = null,
        extraFields: JsonObjectBuilder.() -> Unit = {},
    ) = buildJsonObject {
        put("key", "recognize")
        put("host", "https://recognize.example.com")
        put("apiKey", "api-key-123")
        action?.let { put("action", it) }
        extraFields()
    }

    @Test
    fun `ENROLL action returns initialized RecognizeEnrollCollector`() {
        val result = RecognizeCollector().init(input(JsonPrimitive("ENROLL")))

        assertIs<RecognizeEnrollCollector>(result)
        assertEquals("recognize", result.key)
        assertEquals("https://recognize.example.com", result.host)
        assertEquals("api-key-123", result.apiKey)
        confirmVerified(Recognize)
    }

    @Test
    fun `AUTHENTICATE action returns initialized RecognizeAuthenticateCollector`() {
        val result = RecognizeCollector().init(input(JsonPrimitive("AUTHENTICATE")))

        assertIs<RecognizeAuthenticateCollector>(result)
        assertEquals("recognize", result.key)
        assertEquals("https://recognize.example.com", result.host)
        assertEquals("api-key-123", result.apiKey)
        confirmVerified(Recognize)
    }

    @Test
    fun `invalid actions return reportable 1002 without selecting a ceremony or calling Recognize`() = runTest {
        val invalidInputs = listOf(
            "missing" to input(),
            "empty" to input(JsonPrimitive("")),
            "whitespace" to input(JsonPrimitive("   ")),
            "unknown" to input(JsonPrimitive("UNKNOWN")),
            "case-mismatched" to input(JsonPrimitive("enroll")),
            "explicit null" to input(JsonNull),
            "number" to input(JsonPrimitive(42)),
            "boolean" to input(JsonPrimitive(true)),
            "object" to input(buildJsonObject { put("value", "ENROLL") }),
            "array" to input(buildJsonArray { add(JsonPrimitive("ENROLL")) }),
            "operationType only" to input {
                put("operationType", "ENROLL")
            },
        )

        invalidInputs.forEach { (description, input) ->
            val collector = RecognizeCollector().init(input)

            assertIs<RecognizeCollector>(collector, description)
            val payload = assertNotNull(collector.payload(), description)
            assertTrue(payload.isNotEmpty(), description)
            assertTrue(
                payload["clientError"]?.jsonPrimitive?.content?.isNotBlank() == true,
                description,
            )
            assertEquals("1002", payload["clientErrorCode"]?.jsonPrimitive?.content, description)
            assertEquals("recognize", collector.actionKey, description)
            assertEquals("action", collector.eventType(), description)

            val result = collector.collect()
            assertTrue(result.isFailure, description)
            assertEquals("1002", collector.payload()?.get("clientErrorCode")?.jsonPrimitive?.content)
            assertEquals("recognize", collector.actionKey, description)
            confirmVerified(Recognize)
        }
    }
}
