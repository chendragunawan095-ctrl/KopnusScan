package com.example.scanner

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin PDF 1.4 writer that embeds true JPEG (/Filter /DCTDecode) image streams
 * directly into PDF XObjects.
 *
 * Unlike Android's built-in PdfDocument (which often balloons bitmaps into multi-MB
 * Flate-compressed RGB streams), direct DCTDecode embedding keeps PDFs remarkably small
 * (often 80–280 KB per crisp A4 page) while retaining razor-sharp readability.
 */
object SmartPdfGenerator {

    data class PageImageData(
        val jpegBytes: ByteArray,
        val widthPx: Int,
        val heightPx: Int,
        val pageWidthPt: Float,
        val pageHeightPt: Float,
        val drawX: Float,
        val drawY: Float,
        val drawW: Float,
        val drawH: Float,
    )

    data class GeneratedPdfResult(
        val pdfFile: File,
        val pdfSizeBytes: Long,
        val pageCount: Int,
        val rawTotalBytes: Long,
    )

    /**
     * Generates a compact, high-quality multi-page PDF from the draft scan pages.
     * Also saves a crisp thumbnail image of page 1 to [thumbnailOutFile].
     */
    fun generatePdf(
        pages: List<DraftPage>,
        paperSize: PaperSize,
        quality: PdfQuality,
        outputPdfFile: File,
        thumbnailOutFile: File,
    ): GeneratedPdfResult {
        require(pages.isNotEmpty()) { "Tidak ada halaman untuk disimpan." }
        outputPdfFile.parentFile?.mkdirs()
        thumbnailOutFile.parentFile?.mkdirs()

        val encodedPages = ArrayList<PageImageData>(pages.size)
        var rawTotal = 0L

        pages.forEachIndexed { index, page ->
            val srcFile = File(page.originalPath)
            rawTotal += max(page.rawSizeBytes, srcFile.length())

            val loaded = DocumentEnhancer.loadOrientedBitmap(
                srcFile,
                maxLongEdge = quality.maxLongEdgePx + 400,
            ) ?: error("Gagal membaca halaman ${index + 1}")

            val warped = DocumentEnhancer.warpPerspective(
                src = loaded,
                quad = page.quad,
                rotationDegrees = page.rotationDegrees,
                maxLongEdge = quality.maxLongEdgePx,
            )
            if (warped !== loaded) loaded.recycle()

            val enhanced = DocumentEnhancer.enhance(
                src = warped,
                filter = page.filter,
                brightness = page.brightness,
                contrast = page.contrast,
            )
            if (enhanced !== warped) warped.recycle()

            // Save neat page-1 thumbnail for the library grid
            if (index == 0) {
                saveThumbnail(enhanced, thumbnailOutFile)
            }

            val jpegQuality = if (page.filter.isMonochrome) {
                quality.jpegQualityMono
            } else {
                quality.jpegQualityColor
            }

            val jpegStream = ByteArrayOutputStream(64 * 1024)
            enhanced.compress(Bitmap.CompressFormat.JPEG, jpegQuality, jpegStream)
            val jpegBytes = jpegStream.toByteArray()

            val imgW = enhanced.width
            val imgH = enhanced.height
            enhanced.recycle()

            // Determine PDF page geometry (in PostScript points, 72 pt = 1 inch)
            val (pageW, pageH, margin) = if (paperSize == PaperSize.AUTO) {
                val longPt = 842f
                val scale = longPt / max(imgW, imgH).toFloat()
                Triple(imgW * scale, imgH * scale, 0f)
            } else {
                val isLandscape = imgW > imgH
                val pw = (if (isLandscape) paperSize.heightPt else paperSize.widthPt).toFloat()
                val ph = (if (isLandscape) paperSize.widthPt else paperSize.heightPt).toFloat()
                Triple(pw, ph, 18f)
            }

            val availW = max(10f, pageW - margin * 2f)
            val availH = max(10f, pageH - margin * 2f)
            val fitScale = min(availW / imgW.toFloat(), availH / imgH.toFloat())
            val drawW = imgW * fitScale
            val drawH = imgH * fitScale
            val drawX = (pageW - drawW) * 0.5f
            val drawY = (pageH - drawH) * 0.5f

            encodedPages.add(
                PageImageData(
                    jpegBytes = jpegBytes,
                    widthPx = imgW,
                    heightPx = imgH,
                    pageWidthPt = pageW,
                    pageHeightPt = pageH,
                    drawX = drawX,
                    drawY = drawY,
                    drawW = drawW,
                    drawH = drawH,
                ),
            )
        }

        writePdfFile(encodedPages, outputPdfFile)

        return GeneratedPdfResult(
            pdfFile = outputPdfFile,
            pdfSizeBytes = outputPdfFile.length(),
            pageCount = encodedPages.size,
            rawTotalBytes = max(rawTotal, outputPdfFile.length()),
        )
    }

    /**
     * Estimates final PDF file size in bytes without re-encoding all full-res pages.
     */
    fun estimatePdfSizeBytes(
        pages: List<DraftPage>,
        quality: PdfQuality,
    ): Long {
        if (pages.isEmpty()) return 0L
        var total = 2400L // PDF headers/xref overhead
        for (page in pages) {
            val baseKb = when (quality) {
                PdfQuality.COMPACT -> when (page.filter) {
                    ScanFilter.BW_SHARP -> 72L
                    ScanFilter.GRAYSCALE -> 95L
                    ScanFilter.AUTO -> 125L
                    ScanFilter.MAGIC_COLOR -> 155L
                    ScanFilter.ORIGINAL -> 185L
                }
                PdfQuality.BALANCED -> when (page.filter) {
                    ScanFilter.BW_SHARP -> 115L
                    ScanFilter.GRAYSCALE -> 150L
                    ScanFilter.AUTO -> 210L
                    ScanFilter.MAGIC_COLOR -> 265L
                    ScanFilter.ORIGINAL -> 330L
                }
                PdfQuality.HIGH -> when (page.filter) {
                    ScanFilter.BW_SHARP -> 195L
                    ScanFilter.GRAYSCALE -> 260L
                    ScanFilter.AUTO -> 360L
                    ScanFilter.MAGIC_COLOR -> 470L
                    ScanFilter.ORIGINAL -> 580L
                }
            }
            total += baseKb * 1024L
        }
        return total
    }

    private fun saveThumbnail(bitmap: Bitmap, outFile: File) {
        val targetMax = 520
        val scale = min(1f, targetMax.toFloat() / max(bitmap.width, bitmap.height).toFloat())
        val thumb = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                max(1, (bitmap.width * scale).roundToInt()),
                max(1, (bitmap.height * scale).roundToInt()),
                true,
            )
        } else {
            bitmap
        }
        FileOutputStream(outFile).use { fos ->
            thumb.compress(Bitmap.CompressFormat.JPEG, 78, fos)
        }
        if (thumb !== bitmap) thumb.recycle()
    }

    private fun writePdfFile(pages: List<PageImageData>, outputFile: File) {
        val out = ByteArrayOutputStream(128 * 1024)
        val offsets = ArrayList<Long>()

        fun writeAscii(s: String) {
            out.write(s.toByteArray(StandardCharsets.US_ASCII))
        }

        // Object numbering:
        // 1 = Catalog
        // 2 = Pages
        // For page i (0-based):
        //   pageObj = 3 + i * 3
        //   contentObj = 4 + i * 3
        //   imageObj = 5 + i * 3
        val totalObjects = 2 + pages.size * 3

        writeAscii("%PDF-1.4\n")
        // Binary marker comment per PDF specification
        out.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

        // Obj 1: Catalog
        offsets.add(out.size().toLong())
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        // Obj 2: Pages
        offsets.add(out.size().toLong())
        val kids = pages.indices.joinToString(" ") { "${3 + it * 3} 0 R" }
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [ $kids ] /Count ${pages.size} >>\nendobj\n")

        pages.forEachIndexed { i, page ->
            val pageObj = 3 + i * 3
            val contentObj = 4 + i * 3
            val imgObj = 5 + i * 3
            val imgName = "Im${i + 1}"

            // Page object
            offsets.add(out.size().toLong())
            writeAscii(
                "$pageObj 0 obj\n" +
                    "<< /Type /Page /Parent 2 0 R " +
                    "/MediaBox [ 0 0 ${fmt(page.pageWidthPt)} ${fmt(page.pageHeightPt)} ] " +
                    "/Resources << /XObject << /$imgName $imgObj 0 R >> >> " +
                    "/Contents $contentObj 0 R >>\n" +
                    "endobj\n",
            )

            // Content stream drawing the image cleanly onto white page canvas
            val streamText = "q\n" +
                "${fmt(page.drawW)} 0 0 ${fmt(page.drawH)} ${fmt(page.drawX)} ${fmt(page.drawY)} cm\n" +
                "/$imgName Do\n" +
                "Q\n"
            val streamBytes = streamText.toByteArray(StandardCharsets.US_ASCII)
            offsets.add(out.size().toLong())
            writeAscii("$contentObj 0 obj\n<< /Length ${streamBytes.size} >>\nstream\n")
            out.write(streamBytes)
            writeAscii("endstream\nendobj\n")

            // JPEG Image XObject (direct DCTDecode — no bloating!)
            offsets.add(out.size().toLong())
            writeAscii(
                "$imgObj 0 obj\n" +
                    "<< /Type /XObject /Subtype /Image " +
                    "/Width ${page.widthPx} /Height ${page.heightPx} " +
                    "/ColorSpace /DeviceRGB /BitsPerComponent 8 " +
                    "/Filter /DCTDecode /Length ${page.jpegBytes.size} >>\n" +
                    "stream\n",
            )
            out.write(page.jpegBytes)
            writeAscii("\nendstream\nendobj\n")
        }

        // Cross-reference table
        val xrefOffset = out.size().toLong()
        writeAscii("xref\n0 ${totalObjects + 1}\n")
        writeAscii("0000000000 65535 f \n")
        for (offset in offsets) {
            writeAscii(String.format(java.util.Locale.US, "%010d 00000 n \n", offset))
        }

        // Trailer
        writeAscii(
            "trailer\n" +
                "<< /Size ${totalObjects + 1} /Root 1 0 R >>\n" +
                "startxref\n" +
                "$xrefOffset\n" +
                "%%EOF\n",
        )

        FileOutputStream(outputFile).use { fos ->
            out.writeTo(fos)
            fos.flush()
        }
    }

    private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.2f", v)
}
