package com.kilon.agentvscreen.api

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.0.4: the port the user may pick in the app keeps its whole fallback span clear of the app's own ranges. */
@RunWith(RobolectricTestRunner::class)
class CustomPortTest {
    @Test fun defaultAndOrdinaryPortsAreAllowed() {
        assertNull(ApiConfig.portProblem(ApiConfig.DEFAULT_PORT))
        assertNull(ApiConfig.portProblem(8080))
        assertNull(ApiConfig.portProblem(ApiConfig.MAX_PORT))
    }

    @Test fun outOfRangeIsRefused() {
        assertNotNull(ApiConfig.portProblem(80))
        assertNotNull(ApiConfig.portProblem(1023))
        assertNotNull(ApiConfig.portProblem(ApiConfig.MAX_PORT + 1))
    }

    @Test fun spanMayNotTouchTheInternalOrPublicRanges() {
        // 18766..18775 reaches the first internal port.
        assertNotNull(ApiConfig.portProblem(ApiConfig.INTERNAL_BASE - ApiConfig.PORT_SPAN + 1))
        assertNull(ApiConfig.portProblem(ApiConfig.INTERNAL_BASE - ApiConfig.PORT_SPAN))
        assertNotNull(ApiConfig.portProblem(PublicServer.DEFAULT_PORT))
        assertNotNull(ApiConfig.portProblem(PublicServer.DEFAULT_PORT + PublicServer.PORT_SPAN - 1))
        assertNull(ApiConfig.portProblem(PublicServer.DEFAULT_PORT + PublicServer.PORT_SPAN))
    }
}
