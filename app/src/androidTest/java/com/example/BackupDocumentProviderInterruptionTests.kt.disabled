package com.example

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.test.mock.MockContentResolver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.security.DeferredCountingOutputStream
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException
import java.io.IOException

/** Exercises the same ContentResolver/ContentProvider output-stream boundary used by SAF. */
@RunWith(AndroidJUnit4::class)
class BackupDocumentProviderInterruptionTests {
    @Test
    fun providerClosingPipeDuringLargeBackupWritePropagatesFailure() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val authority = "com.example.backup.interruption.test"
        val provider = InterruptingDocumentProvider()
        provider.attachInfo(context, ProviderInfo().apply {
            this.authority = authority
            exported = false
            grantUriPermissions = true
        })
        val resolver = MockContentResolver(context).apply { addProvider(authority, provider) }
        val uri = Uri.parse("content://$authority/destination.daleelbak")
        val destination = DeferredCountingOutputStream {
            resolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException("provider returned no output stream")
        }

        val failure = runCatching {
            destination.use { output -> output.write(ByteArray(4 * 1024 * 1024) { 0x6d.toByte() }) }
        }.exceptionOrNull()

        assertTrue("A ContentProvider that closes its pipe must fail the backup write, not report success.", failure is IOException)
        assertTrue("The interrupted pipe must have accepted only a prefix before it was closed.", provider.bytesReadByConsumer in 1..256)
    }
}

private class InterruptingDocumentProvider : ContentProvider() {
    @Volatile var bytesReadByConsumer: Int = 0
        private set

    override fun onCreate(): Boolean = true
    override fun getType(uri: Uri): String = "application/octet-stream"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        Thread {
            ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use { input ->
                val buffer = ByteArray(256)
                val count = runCatching { input.read(buffer) }.getOrDefault(-1)
                bytesReadByConsumer = count.coerceAtLeast(0)
                // Closing the read end deliberately simulates a document provider disappearing mid-write.
            }
        }.start()
        return pipe[1]
    }
}
