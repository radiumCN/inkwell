package com.radium.inkwell.translation;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;

interface ITranslationEngine {
    Bundle translate(in ParcelFileDescriptor model, long downloadId, String prompt, int maxTokens);
}
