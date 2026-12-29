package com.example

import android.app.Application
import com.example.data.KopnusDatabase
import com.example.data.ScanRepository
import com.example.data.UserPreferences

class KopnusScanApp : Application() {
    lateinit var scanRepository: ScanRepository
        private set

    lateinit var userPreferences: UserPreferences
        private set

    override fun onCreate() {
        super.onCreate()
        val db = KopnusDatabase.getInstance(this)
        scanRepository = ScanRepository(this, db.documentDao())
        userPreferences = UserPreferences(this)
    }
}
