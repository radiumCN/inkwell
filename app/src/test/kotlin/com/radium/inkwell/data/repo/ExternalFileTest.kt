package com.radium.inkwell.data.repo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalFileTest {
    @Test fun jsonAttachmentsAreSourcesEvenWhenSentAsPlainText() {
        for (type in listOf("text/plain", "application/octet-stream", "*/*", null)) {
            assertEquals(ExternalFile.Source, identifyExternalFile("来源.12.Json", "123", type))
            assertEquals(ExternalFile.Source, identifyExternalFile(null, "primary:Download/来源.JSON", type))
        }
    }

    @Test fun namedBooksKeepTheirFormatAndOriginalTitle() {
        for (extension in listOf("txt", "TXT", "epub", "mobi", "azw", "azw3")) {
            val name = "河岸.上卷.$extension"
            assertEquals(ExternalFile.Book(name), identifyExternalFile(name, "101", "application/octet-stream"))
            assertEquals(ExternalFile.Book(name), identifyExternalFile(null, "primary:Books/$name", null))
        }
    }

    @Test fun missingExtensionUsesMimeTypeAndCanFallBackToTheProvider() {
        for (type in listOf("application/json", "text/json", "application/x-json", "APPLICATION/JSON; charset=utf-8")) {
            assertEquals(ExternalFile.Source, identifyExternalFile(null, "101", type))
        }
        assertEquals(ExternalFile.Source, identifyExternalFile("附件", "101", "*/*") { "application/json" })
        for (type in listOf("text/plain", "text/txt", "application/txt")) {
            assertEquals(ExternalFile.Book("河岸.txt"), identifyExternalFile("河岸", "101", type))
        }
        assertEquals(ExternalFile.Book("导入书籍.epub"), identifyExternalFile(null, "42", "application/epub+zip"))
        assertEquals(ExternalFile.Book("河岸.azw3"), identifyExternalFile("河岸", "42", null) { "application/vnd.amazon.ebook" })
    }

    @Test fun unsupportedAttachmentsDoNotBecomeBooksOrSources() {
        assertNull(identifyExternalFile("附件.json.zip", "101", "application/json"))
        assertNull(identifyExternalFile("说明.pdf", "file.txt", "text/plain"))
        assertNull(identifyExternalFile(null, "101", "application/octet-stream"))
        assertNull(identifyExternalFile(null, "附件.bin", "*/*"))
    }
}
