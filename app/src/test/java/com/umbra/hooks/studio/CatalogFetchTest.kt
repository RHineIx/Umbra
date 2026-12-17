package com.umbra.hooks.studio

import androidx.compose.material3.SnackbarDuration
import com.umbra.hooks.ui.snackbarDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CatalogFetchTest {

    @Test fun cacheBustingAppendsUniqueQuery() {
        val url = "https://raw.githubusercontent.com/RHineIx/Umbra-Configs/main/catalog.json"
        assertEquals("$url?_=123", cacheBustedUrl(url, 123))
        assertNotEquals(cacheBustedUrl(url, 123), cacheBustedUrl(url, 124))
    }

    @Test fun cacheBustingKeepsExistingQuery() {
        assertEquals(
            "https://example.com/catalog.json?v=1&_=123",
            cacheBustedUrl("https://example.com/catalog.json?v=1", 123),
        )
    }

    @Test fun snackbarDurationScalesWithLength() {
        assertEquals(SnackbarDuration.Short, snackbarDuration("Saved."))
        assertEquals(
            SnackbarDuration.Long,
            snackbarDuration("An identical configuration already exists in the library."),
        )
    }
}
