package com.hallan.hotmanager

import android.content.Context
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/** Opens Google's built-in QR scanner (no camera permission needed; it comes with Google Play services). */
object QrScan {
    fun scan(c: Context, ok: (String) -> Unit, fail: (String) -> Unit) {
        try {
            val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
            GmsBarcodeScanning.getClient(c, opts).startScan()
                .addOnSuccessListener { ok(it.rawValue ?: "") }
                .addOnCanceledListener { fail("") }
                .addOnFailureListener { fail(it.message ?: "Scanner not available") }
        } catch (e: Exception) { fail(e.message ?: "Scanner not available") }
    }
}
