package com.radium.inkwell.update

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Test

/** Exercises the same archive parser used before an in-app update install. */
class InstalledAppAuthenticityTest {

    @Test
    fun targetApkArchiveSignatureIsReadable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        InstalledAppAuthenticity(context).verify(File(context.applicationInfo.sourceDir))
    }
}
