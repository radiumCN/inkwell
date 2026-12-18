package com.radium.inkwell.translationengine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelStagingTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun onlyModelCopiesInTheEngineCacheRootAreRemoved() {
        val cache = temp.newFolder("cache")
        val interrupted = ModelStaging.create(cache).apply { writeText("partial") }
        val previous = cache.resolve("translation-model-123.gguf").apply { writeText("complete") }
        val model = temp.newFolder("downloads").resolve(previous.name).apply { writeText("user model") }
        val other = cache.resolve("translation-model-custom.gguf").apply { writeText("other model") }
        val nested = ModelStaging.create(temp.newFolder("cache", "other"))
        val folder = cache.resolve("translation-model-456.gguf").apply { mkdir() }

        repeat(2) { ModelStaging.pruneOrphans(cache) }

        assertFalse(interrupted.exists())
        assertFalse(previous.exists())
        assertTrue(model.isFile)
        assertTrue(other.isFile)
        assertTrue(nested.isFile)
        assertTrue(folder.isDirectory)
    }
}
