package com.fdbase.mobile.core.toneir

import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.model.ToneIrValidationResult

interface ToneIrValidator {
    fun validate(document: ToneIrDocument): ToneIrValidationResult
}
