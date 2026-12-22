package com.srf.statusupdater

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

class ScreenCapturePermissionActivity : Activity() {
    companion object {
        private const val REQ_CODE = 7711
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_CODE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CODE && resultCode == RESULT_OK && data != null) {
            val svcIntent = Intent(this, OcrCaptureService::class.java).apply {
                putExtra(OcrCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(OcrCaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
            Toast.makeText(this, "OCR TikTok aktif — mulai scroll pesanan.", Toast.LENGTH_SHORT).show()
        } else {
            OrderCollector.setMessage("Izin OCR dibatalkan.")
        }
        finish()
    }
}
