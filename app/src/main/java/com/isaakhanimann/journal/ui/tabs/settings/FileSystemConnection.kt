/*
 * Copyright (c) 2022. Isaak Hanimann.
 * This file is part of PsychonautWiki Journal.
 *
 * PsychonautWiki Journal is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * PsychonautWiki Journal is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with PsychonautWiki Journal.  If not, see https://www.gnu.org/licenses/gpl-3.0.en.html.
 */

package com.isaakhanimann.journal.ui.tabs.settings

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

class BackupFileTooLargeException(message: String) : IOException(message)

@Singleton
class FileSystemConnection @Inject constructor(
    @ApplicationContext private val context: Context
) {
    @Throws(IOException::class, SecurityException::class)
    fun getTextFromUri(uri: Uri, maxBytes: Long = DEFAULT_MAX_IMPORT_BYTES): String {
        return try {
            readTextFromUriOnce(uri, maxBytes)
        } catch (e: BackupFileTooLargeException) {
            throw e
        } catch (e: IOException) {
            try {
                Thread.sleep(150)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
            readTextFromUriOnce(uri, maxBytes)
        }
    }

    private fun readTextFromUriOnce(uri: Uri, maxBytes: Long): String {
        val safeMax = maxBytes.coerceAtLeast(1024L)
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                val declaredLength = afd.length
                if (declaredLength > safeMax) {
                    throw BackupFileTooLargeException(
                        "Backup file size ($declaredLength bytes) exceeds limit ($safeMax bytes)"
                    )
                }
            }
        }.onFailure { err ->
            if (err is BackupFileTooLargeException) throw err
        }

        val input = context.contentResolver.openInputStream(uri)
            ?: throw FileNotFoundException("Unable to open input stream for URI: $uri")
        return input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > safeMax) {
                    throw BackupFileTooLargeException(
                        "Backup stream exceeds limit ($safeMax bytes)"
                    )
                }
                out.write(buffer, 0, read)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    @Throws(IOException::class, SecurityException::class)
    fun saveTextInUri(uri: Uri, text: String) {
        val output = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Unable to open output stream for URI: $uri")
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(text)
            writer.flush()
        }
    }

    companion object {
        const val DEFAULT_MAX_IMPORT_BYTES: Long = 128L * 1024L * 1024L
    }
}