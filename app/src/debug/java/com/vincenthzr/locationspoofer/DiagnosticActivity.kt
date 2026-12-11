package com.vincenthzr.locationspoofer

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/** Keeps lengthy debug instrumentation visible to the OEM process manager. */
class DiagnosticActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            text = "ColorOS 17 兼容性测试进行中"
            setPadding(32, 64, 32, 32)
        })
    }
}
