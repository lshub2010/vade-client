// Vade Android adaptation of Kyant 2.0.2: use the Android actual directly (no expect/actual in this module).
package com.kyant.backdrop.catalog.utils

import kotlinx.coroutines.android.awaitFrame as androidAwaitFrame

suspend fun awaitFrame() {
    androidAwaitFrame()
}
