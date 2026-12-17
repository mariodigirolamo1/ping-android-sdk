/*
 * Copyright (c) 2026 Ping Identity Corporation. All rights reserved.
 *
 * This software may be modified and distributed under the terms
 * of the MIT license. See the LICENSE file for details.
 */

package com.pingidentity.samples.pingsampleapp.davinci.collector

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.pingidentity.recognize.davinci.AbstractRecognizeCollector

@Composable
fun RecognizeCollector(collector: Any, onNext: () -> Unit) {
    if (collector is AbstractRecognizeCollector) {
        LaunchedEffect(collector) {
            collector.collect()
            onNext()
        }
    }
}
