package com.example.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.scanner.DocNaming
import com.example.scanner.DraftPage
import com.example.scanner.PaperSize
import com.example.scanner.PdfQuality
import com.example.scanner.SmartPdfGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

class ScanRepository(
    private val context: Context,
    private val dao: ScannedDocumentDao,
) {
    val documents: Flow<List<ScannedDocument>> = dao.observeAll()

    fun observeDocument(id: String): Flow<ScannedDocument?> = dao.observeById(id)

    val scansDir: File
        get() = File(context.filesDir, "scans").apply { mkdirs() }

    val draftsDir: File
        get() = File(context.cacheDir, "draft_pages").apply { mkdirs() }

    fun createDraftCaptureFile(): File {
        return File(draftsDir, "page_${UUID.randomUUID()}.jpg")
    }

    suspend fun importImageUri(uri: android.net.Uri): File = withContext(Dispatchers.IO) {
        val target = createDraftCaptureFile()
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output)
            }
        } ?: error("Tidak dapat membuka gambar yang dipilih.")
        target
    }

    suspend fun saveDocumentFromDrafts(
        title: String,
        folderName: String,
        docType: String,
        pages: List<DraftPage>,
        paperSize: PaperSize,
        quality: PdfQuality,
        saveCopyToDownloads: Boolean = true,
    ): ScannedDocument = withContext(Dispatchers.IO) {
        val docId = UUID.randomUUID().toString()
        val cleanFolder = folderName.trim()
        val cleanType = docType.trim().lowercase()
        val safeTitle = title.trim().ifEmpty {
            DocNaming.composeDocumentTitle(cleanFolder, cleanType)
        }
        val slugTitle = DocNaming.sanitizeSlug(safeTitle).ifEmpty { docId.take(8) }
        val internalFolder = if (cleanFolder.isNotEmpty()) {
            File(scansDir, DocNaming.sanitizeFolderName(cleanFolder)).apply { mkdirs() }
        } else {
            scansDir
        }
        val pdfFile = File(internalFolder, "${slugTitle}_${docId.take(6)}.pdf")
        val thumbFile = File(scansDir, "${docId}_thumb.jpg")

        val generated = SmartPdfGenerator.generatePdf(
            pages = pages,
            paperSize = paperSize,
            quality = quality,
            outputPdfFile = pdfFile,
            thumbnailOutFile = thumbFile,
        )

        var exportedDevicePath = ""
        if (saveCopyToDownloads) {
            exportedDevicePath = exportPdfToDownloadsFolder(
                srcFile = pdfFile,
                folderName = cleanFolder,
                fileBaseName = slugTitle,
            ).getOrDefault("")
        }

        val dominantFilter = pages.firstOrNull()?.filter?.id ?: "auto"
        val doc = ScannedDocument(
            id = docId,
            title = safeTitle,
            pdfPath = pdfFile.absolutePath,
            thumbnailPath = thumbFile.absolutePath,
            pageCount = generated.pageCount,
            pdfSizeBytes = generated.pdfSizeBytes,
            rawSizeBytes = generated.rawTotalBytes,
            paperSizeId = paperSize.id,
            qualityId = quality.id,
            filterId = dominantFilter,
            createdAt = System.currentTimeMillis(),
            folderName = cleanFolder,
            docType = cleanType,
            devicePath = exportedDevicePath,
        )
        dao.upsert(doc)

        // Clean up temporary draft captures
        pages.forEach { page ->
            runCatching {
                val f = File(page.originalPath)
                if (f.exists() && f.absolutePath.startsWith(draftsDir.absolutePath)) {
                    f.delete()
                }
            }
        }
        doc
    }

    suspend fun renameDocument(id: String, newTitle: String) = withContext(Dispatchers.IO) {
        val cleaned = newTitle.trim()
        if (cleaned.isNotEmpty()) {
            dao.rename(id, cleaned)
        }
    }

    suspend fun moveDocumentToFolder(id: String, newFolder: String) = withContext(Dispatchers.IO) {
        dao.moveToFolder(id, newFolder.trim())
    }

    suspend fun deleteDocument(doc: ScannedDocument) = withContext(Dispatchers.IO) {
        dao.deleteById(doc.id)
        runCatching { File(doc.pdfPath).delete() }
        runCatching { File(doc.thumbnailPath).delete() }
    }

    fun buildShareIntent(doc: ScannedDocument): Intent? {
        val file = File(doc.pdfPath)
        if (!file.exists()) return null
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        val shareName = "${DocNaming.sanitizeSlug(doc.title).ifEmpty { "scan" }}.pdf"
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, shareName)
            putExtra(Intent.EXTRA_TITLE, shareName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildMultiShareIntent(docs: List<ScannedDocument>): Intent? {
        if (docs.isEmpty()) return null
        if (docs.size == 1) return buildShareIntent(docs.first())
        val authority = "${context.packageName}.fileprovider"
        val uris = ArrayList<android.net.Uri>()
        docs.forEach { doc ->
            val f = File(doc.pdfPath)
            if (f.exists()) uris.add(FileProvider.getUriForFile(context, authority, f))
        }
        if (uris.isEmpty()) return null
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_TEXT, "Hasil scan (${uris.size} PDF)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Builds a direct WhatsApp / WhatsApp Business share intent targeting the Admin's JID
     * with one or ALL PDFs pre-attached so the operator only needs to press Send once in WA.
     * Falls back cleanly to a generic chooser if WhatsApp is not installed.
     */
    fun buildWhatsAppAdminShareIntent(
        docs: List<ScannedDocument>,
        adminPhoneNormalized: String,
        folderLabel: String = "",
    ): Intent? {
        val authority = "${context.packageName}.fileprovider"
        val uris = ArrayList<android.net.Uri>()
        docs.forEach { doc ->
            val f = File(doc.pdfPath)
            if (f.exists()) {
                uris.add(FileProvider.getUriForFile(context, authority, f))
            }
        }
        if (uris.isEmpty()) return null

        val caption = when {
            folderLabel.isNotBlank() && docs.size > 1 ->
                "Berkas scan $folderLabel (${docs.size} PDF)"
            docs.size == 1 ->
                "Berkas scan ${docs.first().title}.pdf"
            else ->
                "Hasil scan (${docs.size} PDF)"
        }

        val pm = context.packageManager
        val waPackage = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
        }

        val baseIntent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                putExtra(Intent.EXTRA_TEXT, caption)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "application/pdf"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                putExtra(Intent.EXTRA_TEXT, caption)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        if (waPackage != null) {
            baseIntent.setPackage(waPackage)
            if (adminPhoneNormalized.isNotBlank()) {
                baseIntent.putExtra("jid", "$adminPhoneNormalized@s.whatsapp.net")
            }
            return baseIntent
        }

        // Fallback to standard share sheet when WhatsApp is not installed
        return Intent.createChooser(baseIntent, "Kirim $caption")
    }

    /**
     * Exports the PDF into the device's public Downloads/KopnusScan/<FolderName>/<Title>.pdf
     * using MediaStore (zero storage permission needed on Android 10+).
     */
    suspend fun saveToDownloads(doc: ScannedDocument): Result<String> = withContext(Dispatchers.IO) {
        val srcFile = File(doc.pdfPath)
        if (!srcFile.exists()) return@withContext Result.failure(IllegalStateException("File PDF tidak ditemukan."))
        val slugTitle = DocNaming.sanitizeSlug(doc.title).ifEmpty { "scan" }
        val res = exportPdfToDownloadsFolder(
            srcFile = srcFile,
            folderName = doc.folderName,
            fileBaseName = slugTitle,
        )
        res.onSuccess { savedPath ->
            if (doc.devicePath != savedPath) {
                dao.upsert(doc.copy(devicePath = savedPath))
            }
        }
        res
    }

    private fun exportPdfToDownloadsFolder(
        srcFile: File,
        folderName: String,
        fileBaseName: String,
    ): Result<String> = runCatching {
        val cleanFolder = DocNaming.sanitizeFolderName(folderName)
        val relativeDir = if (cleanFolder.isNotEmpty()) {
            "${Environment.DIRECTORY_DOWNLOADS}/KopnusScan/$cleanFolder"
        } else {
            "${Environment.DIRECTORY_DOWNLOADS}/KopnusScan"
        }
        val cleanBase = fileBaseName.ifEmpty { "scan" }
        val displayName = "$cleanBase.pdf"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                put(MediaStore.Downloads.RELATIVE_PATH, relativeDir)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Gagal membuat file di folder $relativeDir.")
            resolver.openOutputStream(itemUri)?.use { out ->
                FileInputStream(srcFile).use { input -> input.copyTo(out) }
            } ?: error("Gagal menulis PDF.")

            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(itemUri, values, null, null)

            // Read back actual DISPLAY_NAME in case Android added (1) for duplicates
            val actualName = resolver.query(
                itemUri,
                arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else displayName
            } ?: displayName
            "$relativeDir/$actualName"
        } else {
            @Suppress("DEPRECATION")
            val baseDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                if (cleanFolder.isNotEmpty()) "KopnusScan/$cleanFolder" else "KopnusScan",
            ).apply { mkdirs() }
            var dest = File(baseDir, displayName)
            var counter = 2
            while (dest.exists()) {
                dest = File(baseDir, "${cleanBase}-$counter.pdf")
                counter++
            }
            srcFile.copyTo(dest, overwrite = false)
            "$relativeDir/${dest.name}"
        }
    }
}
