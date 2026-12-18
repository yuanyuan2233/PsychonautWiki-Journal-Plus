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
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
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
        var declaredLengthHint = -1L
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                val declaredLength = afd.length
                if (declaredLength > safeMax) {
                    throw BackupFileTooLargeException(
                        "Backup file size ($declaredLength bytes) exceeds limit ($safeMax bytes)"
                    )
                }
                if (declaredLength > 0L) {
                    declaredLengthHint = declaredLength
                }
            }
        }.onFailure { err ->
            if (err is BackupFileTooLargeException) throw err
        }

        val input = context.contentResolver.openInputStream(uri)
            ?: throw FileNotFoundException("Unable to open input stream for URI: $uri")
        return input.use { stream ->
            val bounded = BoundedByteInputStream(stream, safeMax)
            val initialCapacity = if (declaredLengthHint > 0L) {
                declaredLengthHint.coerceIn(1024L, MAX_PREALLOC_CHARS).toInt()
            } else {
                16 * 1024
            }
            val sb = StringBuilder(initialCapacity)
            val charBuffer = CharArray(16 * 1024)
            InputStreamReader(bounded, Charsets.UTF_8).use { reader ->
                while (true) {
                    val readChars = reader.read(charBuffer)
                    if (readChars < 0) break
                    sb.append(charBuffer, 0, readChars)
                }
            }
            sb.toString()
        }
    }

    private class BoundedByteInputStream(
        input: InputStream,
        private val maxBytes: Long
    ) : FilterInputStream(input) {
        private var totalBytesRead = 0L

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) {
                totalBytesRead++
                checkLimit()
            }
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                totalBytesRead += count
                checkLimit()
            }
            return count
        }

        private fun checkLimit() {
            if (totalBytesRead > maxBytes) {
                throw BackupFileTooLargeException(
                    "Backup stream exceeds limit ($maxBytes bytes)"
                )
            }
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
        private const val MAX_PREALLOC_CHARS: Long = 1024L * 1024L
    }
}