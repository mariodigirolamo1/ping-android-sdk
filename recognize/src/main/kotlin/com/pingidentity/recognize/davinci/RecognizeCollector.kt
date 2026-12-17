/*
 * Copyright (c) 2026 Ping Identity Corporation. All rights reserved.
 *
 * This software may be modified and distributed under the terms
 * of the MIT license. See the LICENSE file for details.
 */

package com.pingidentity.recognize.davinci

import com.pingidentity.davinci.plugin.Collector
import com.pingidentity.recognize.RecognizeException
import com.pingidentity.recognize.SharedErrorCode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Factory [Collector] for Recognize operations in DaVinci workflows.
 *
 * Reads the exact JSON-string `action` discriminator from the server JSON and returns a fully
 * initialised concrete collector for `"ENROLL"` or `"AUTHENTICATE"`. Any other input returns
 * this collector with an already-completed shared `1002` failure and performs no SDK work.
 */
class RecognizeCollector : AbstractRecognizeCollector() {

    private val invalidOperationException = RecognizeException(
        code = SharedErrorCode.SDK_INVALID_CONFIGURATION.code,
        name = SharedErrorCode.SDK_INVALID_CONFIGURATION.name,
        message = "Invalid or unsupported Recognize action",
        debuggingInfo = emptyMap(),
    )

    /**
     * Reads `action` from [input] and returns the appropriate concrete collector,
     * fully initialised via [AbstractRecognizeCollector.init]. Invalid or missing actions
     * initialise the common fields and the established error result slots on this collector.
     */
    override fun init(input: JsonObject): Collector<JsonObject> {
        val action = (input["action"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content

        return when (action) {
            "ENROLL" -> RecognizeEnrollCollector().apply { init(input) }
            "AUTHENTICATE" -> RecognizeAuthenticateCollector().apply { init(input) }
            else -> {
                super.init(input)
                result = buildJsonObject {
                    put("signedJwt", "")
                    put("clientState", "")
                    put("recognizeId", "")
                    put("devicePublicSigningKey", "")
                    put("clientError", invalidOperationException.message)
                    put("clientErrorCode", invalidOperationException.code.toString())
                }
                this
            }
        }
    }

    /** Preserves the synchronously-created invalid-operation failure without any SDK calls. */
    override suspend fun collect(): Result<JsonObject> = Result.failure(invalidOperationException)
}
