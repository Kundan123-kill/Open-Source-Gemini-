package com.example.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Xml
import androidx.core.content.FileProvider
import com.example.model.PendingAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

object AttachmentUtils {

    private const val MAX_FILE_BYTES = 20L * 1024L * 1024L
    private const val MAX_IMAGE_DIM = 1280

    fun createCameraImageUri(context: Context): Pair<Uri, File> {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "cam_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return uri to file
    }

    suspend fun processImageUri(context: Context, uri: Uri): Result<PendingAttachment> =
        withContext(Dispatchers.IO) {
            try {
                val name = queryDisplayName(context, uri) ?: "image_${System.currentTimeMillis()}.jpg"
                val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                val bitmap = decodeScaledBitmap(context, uri, MAX_IMAGE_DIM)
                    ?: return@withContext Result.failure(IllegalArgumentException("Could not decode image."))
                val dir = File(context.filesDir, "nexa_attachments").apply { mkdirs() }
                val outFile = File(dir, "att_${UUID.randomUUID().toString().take(12)}.jpg")
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 88, fos)
                }
                bitmap.recycle()
                Result.success(
                    PendingAttachment(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        mimeType = mime,
                        sizeBytes = outFile.length(),
                        localPath = outFile.absolutePath,
                        isImage = true
                    )
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun processCameraFile(file: File): Result<PendingAttachment> =
        withContext(Dispatchers.IO) {
            try {
                val bitmap = decodeScaledBitmapFromFile(file, MAX_IMAGE_DIM)
                    ?: return@withContext Result.failure(IllegalArgumentException("Captured photo was empty."))
                val dir = file.parentFile?.parentFile?.let { File(it, "nexa_attachments") } ?: file.parentFile
                dir?.mkdirs()
                val outFile = File(dir, "cam_${UUID.randomUUID().toString().take(12)}.jpg")
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 88, fos)
                }
                bitmap.recycle()
                Result.success(
                    PendingAttachment(
                        id = UUID.randomUUID().toString(),
                        name = "Camera photo",
                        mimeType = "image/jpeg",
                        sizeBytes = outFile.length(),
                        localPath = outFile.absolutePath,
                        isImage = true
                    )
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun processDocumentUri(context: Context, uri: Uri): Result<List<PendingAttachment>> =
        withContext(Dispatchers.IO) {
            try {
                val resolver = context.contentResolver
                val name = queryDisplayName(context, uri) ?: "document"
                val mime = resolver.getType(uri) ?: guessMimeFromName(name)
                val size = querySizeBytes(context, uri)
                if (size > MAX_FILE_BYTES) {
                    return@withContext Result.failure(
                        IllegalArgumentException("File exceeds 20 MB limit ($name).")
                    )
                }

                when {
                    mime.startsWith("image/") -> {
                        val att = processImageUri(context, uri).getOrThrow()
                        Result.success(listOf(att))
                    }
                    mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true) -> {
                        val pfd = resolver.openFileDescriptor(uri, "r")
                            ?: return@withContext Result.failure(IllegalArgumentException("Unable to open PDF."))
                        val results = mutableListOf<PendingAttachment>()
                        pfd.use { fd ->
                            PdfRenderer(fd).use { renderer ->
                                val pageCount = renderer.pageCount.coerceAtMost(4)
                                val dir = File(context.filesDir, "nexa_attachments").apply { mkdirs() }
                                for (i in 0 until pageCount) {
                                    renderer.openPage(i).use { page ->
                                        val scale = 1.5f
                                        val w = (page.width * scale).toInt().coerceIn(400, 1400)
                                        val h = (page.height * scale).toInt().coerceIn(400, 1800)
                                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                        bmp.eraseColor(android.graphics.Color.WHITE)
                                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        val outFile = File(dir, "pdf_${UUID.randomUUID().toString().take(10)}_p${i + 1}.jpg")
                                        FileOutputStream(outFile).use { fos ->
                                            bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos)
                                        }
                                        bmp.recycle()
                                        results.add(
                                            PendingAttachment(
                                                id = UUID.randomUUID().toString(),
                                                name = "$name (Page ${i + 1}/${renderer.pageCount})",
                                                mimeType = "image/jpeg",
                                                sizeBytes = outFile.length(),
                                                localPath = outFile.absolutePath,
                                                isImage = true
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        if (results.isEmpty()) {
                            Result.failure(IllegalArgumentException("PDF contained no readable pages."))
                        } else {
                            Result.success(results)
                        }
                    }
                    name.endsWith(".docx", ignoreCase = true) ||
                        mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                        val text = resolver.openInputStream(uri)?.use { extractDocxText(it) }.orEmpty()
                        if (text.isBlank()) {
                            return@withContext Result.failure(IllegalArgumentException("Could not extract text from DOCX."))
                        }
                        val saved = saveTextFileCopy(context, name, text)
                        Result.success(
                            listOf(
                                PendingAttachment(
                                    id = UUID.randomUUID().toString(),
                                    name = name,
                                    mimeType = mime,
                                    sizeBytes = size,
                                    localPath = saved.absolutePath,
                                    extractedText = text.take(18000),
                                    isImage = false
                                )
                            )
                        )
                    }
                    else -> {
                        val text = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                        val saved = saveTextFileCopy(context, name, text)
                        Result.success(
                            listOf(
                                PendingAttachment(
                                    id = UUID.randomUUID().toString(),
                                    name = name,
                                    mimeType = mime,
                                    sizeBytes = size,
                                    localPath = saved.absolutePath,
                                    extractedText = text.take(18000),
                                    isImage = false
                                )
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun saveGeneratedBitmap(context: Context, bitmap: Bitmap): String =
        withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "nexa_generated").apply { mkdirs() }
            val outFile = File(dir, "nexa_img_${System.currentTimeMillis()}.png")
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            outFile.absolutePath
        }

    suspend fun saveImageToGallery(context: Context, localPath: String, title: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val src = File(localPath)
                if (!src.exists()) return@withContext Result.failure(IllegalStateException("Image file missing."))
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "${title.take(30).replace(Regex("[^a-zA-Z0-9_]"), "_")}_${System.currentTimeMillis()}.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Nexa")
                    }
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext Result.failure(IllegalStateException("Could not create MediaStore entry."))
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { input -> input.copyTo(out) }
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    fun shareFile(context: Context, localPath: String, mimeType: String, chooserTitle: String) {
        val file = File(localPath)
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }

    fun shareText(context: Context, text: String, chooserTitle: String = "Share") {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }

    fun loadBitmapFromPath(path: String): Bitmap? = try {
        BitmapFactory.decodeFile(path)
    } catch (_: Exception) {
        null
    }

    private fun saveTextFileCopy(context: Context, name: String, content: String): File {
        val dir = File(context.filesDir, "nexa_attachments").apply { mkdirs() }
        val safe = name.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40)
        val file = File(dir, "doc_${UUID.randomUUID().toString().take(8)}_$safe.txt")
        file.writeText(content.take(20000))
        return file
    }

    private fun extractDocxText(stream: java.io.InputStream): String {
        val sb = StringBuilder()
        ZipInputStream(stream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val parser = Xml.newPullParser()
                    parser.setInput(zis, "UTF-8")
                    var event = parser.eventType
                    while (event != XmlPullParser.END_DOCUMENT) {
                        if (event == XmlPullParser.START_TAG && parser.name == "t") {
                            sb.append(parser.nextText())
                        } else if (event == XmlPullParser.END_TAG && parser.name == "p") {
                            sb.append("\n")
                        }
                        event = parser.next()
                    }
                    break
                }
                entry = zis.nextEntry
            }
        }
        return sb.toString().trim()
    }

    private fun decodeScaledBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val sample = calculateSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun decodeScaledBitmapFromFile(file: File, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val sample = calculateSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun calculateSampleSize(w: Int, h: Int, maxDim: Int): Int {
        var sample = 1
        val largest = maxOf(w, h)
        while (largest / sample > maxDim) {
            sample *= 2
        }
        return sample
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)
            }
        }
        return null
    }

    private fun querySizeBytes(context: Context, uri: Uri): Long {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0) return c.getLong(idx)
            }
        }
        return 0L
    }

    private fun guessMimeFromName(name: String): String = when {
        name.endsWith(".pdf", true) -> "application/pdf"
        name.endsWith(".csv", true) -> "text/csv"
        name.endsWith(".txt", true) -> "text/plain"
        name.endsWith(".md", true) -> "text/markdown"
        name.endsWith(".json", true) -> "application/json"
        else -> "text/plain"
    }
}
