package com.radium.inkwell.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourceImportLinksTest {
    private val origin = "https://source.skylark.run"
    private val file = "/sources/27e68a05-5034-4777-a132-8e55ac256de1.json"

    @Test fun deferredLinksSurviveRecreationAndAreHandledInOrder() {
        val links = PendingSourceLinks()
        listOf("A", "B", "A", "C").forEach(links::add)
        val restored = PendingSourceLinks().apply { links.snapshot().forEach(::add) }
        restored.handled("B")
        assertEquals("A", restored.first)
        restored.handled("A")
        restored.handled("A")
        assertEquals(listOf("B", "C"), restored.snapshot())
        restored.handled("B")
        restored.handled("C")
        assertNull(restored.first)
    }

    @Test fun officialSourceFilesCanAutomaticallyOpenPreview() {
        assertTrue(isTrustedSourceImport(origin + file, origin))
        assertFalse(isTrustedSourceImport(origin + file, ""))
        assertFalse(isTrustedSourceImport(origin + ".example" + file, origin))
        assertFalse(isTrustedSourceImport(origin + file + "?download=1", origin))
        assertFalse(isTrustedSourceImport(origin + "/api/config", origin))
    }

    @Test fun otherWebLinksCanBePrefilledButInvalidCodesAreRejected() {
        val url = "https://sources.example/collection.json?version=1"
        assertEquals(url, parseSourceImportUrl(" $url ")?.toString())
        assertFalse(isTrustedSourceImport(url, origin))
        assertNull(parseSourceImportUrl("file:///sources.json"))
        assertNull(parseSourceImportUrl("https://user:password@sources.example/collection.json"))
        assertNull(parseSourceImportUrl(url + "#fragment"))
    }
}
