package com.example

import android.app.Application
import com.example.data.pdf.PdfBoxInitializer
import com.example.data.security.ProtectedPdfPreferences
import com.example.data.security.ProtectedSessionManager
import com.example.update.UpdateNotificationHelper
import com.example.update.UpdatePushCoordinator

/**
 * Copyright © 2026 Ishant Kohli. All rights reserved.
 * Application entry point initializing local on-device PDFBox resources and release push channels.
 */
class PdfAioApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PdfBoxInitializer.ensureInitialized(this)
        ProtectedPdfPreferences.ensureLoaded(this)
        Thread {
            runCatching { ProtectedSessionManager.sweepOrphanedSessionFiles(this) }
        }.start()
        UpdateNotificationHelper.createNotificationChannel(this)
        UpdatePushCoordinator.ensureTopicSubscribed(this)
    }
}
