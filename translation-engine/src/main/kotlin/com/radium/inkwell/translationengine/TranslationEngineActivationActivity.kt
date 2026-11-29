package com.radium.inkwell.translationengine

import android.app.Activity
import android.os.Bundle

class TranslationEngineActivationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_OK)
        finish()
    }
}
