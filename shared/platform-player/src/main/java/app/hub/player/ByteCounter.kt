package app.hub.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.atomic.AtomicLong

/**
 * Counts the bytes a player's data source brings in, into [total]: the data rate in the playback
 * log comes from it. [networkOnly]: a stream's bytes only, not a file's on the device (the TV app's
 * recording is read back from a file, and that isn't the connection's speed).
 */
@OptIn(UnstableApi::class)
class ByteCounter(private val total: AtomicLong, private val networkOnly: Boolean = true) : TransferListener {
    // A transfer starting, ending or being set up moves no bytes, so only one of these does anything.
    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (isNetwork || !networkOnly) total.addAndGet(bytesTransferred.toLong())
    }
    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
}
