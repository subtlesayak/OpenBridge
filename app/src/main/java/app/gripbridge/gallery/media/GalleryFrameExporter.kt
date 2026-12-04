package app.gripbridge.gallery.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import app.gripbridge.gallery.media.GalleryDerivedMedia.checkActive
import app.gripbridge.gallery.media.history.ImportHistoryDraft
import app.gripbridge.gallery.media.history.ImportProvenance
import app.gripbridge.gallery.protocol.GalleryMediaPage
import java.io.File
import java.util.UUID

/** Decode one frame using the original rather than the preview stream. */
internal object GalleryFrameExporter {
    fun supports(media:GalleryMediaPage.Media) = media.size>0 && GalleryHttpMedia.supportsProxy(media)

    fun save(context:Context, media:GalleryMediaPage.Media, positionMs:Long, cameraName:String,
        http:GalleryHttpMedia, cancelled:()->Boolean, published:(String)->Unit):MediaImportTransaction.Result {
        require(supports(media) && positionMs in 0..Int.MAX_VALUE.toLong())
        checkActive(cancelled)
        val scratch=File.createTempFile("opengrip-frame-", ".jpg",context.cacheDir)
        try {
            GalleryClipDataSource(http,media,original=true).use { source ->
                MediaMetadataRetriever().use { reader ->
                    reader.setDataSource(source)
                    val width=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: error("No video width")
                    val height=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: error("No video height")
                    val rotation=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val duration=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: error("No video duration")
                    check(width>0 && height>0 && duration>0 && positionMs<=duration)
                    checkActive(cancelled)
                    val frame=checkNotNull(reader.getFrameAtTime(positionMs*1_000,MediaMetadataRetriever.OPTION_CLOSEST))
                    try {
                        val rotated=rotation==90 || rotation==270
                        check(frame.width==(if(rotated)height else width) && frame.height==(if(rotated)width else height))
                        checkActive(cancelled)
                        scratch.outputStream().buffered().use { check(frame.compress(Bitmap.CompressFormat.JPEG,95,it)) }
                    } finally {
                        frame.recycle()
                    }
                }
            }
            checkActive(cancelled)
            val id=UUID.randomUUID().toString()
            val name=media.name.substringBeforeLast('.').take(130)+"-frame-"+positionMs+"ms.jpg"
            val item=MediaImportTransaction.Item(id,name,scratch.length())
            return GalleryDerivedMedia.publish(context,scratch,item,cancelled,{ uri ->
                ImportHistoryDraft(id,uri,name,item.bytes,System.currentTimeMillis(),
                    ImportProvenance.FRAME_FROM_ORIGINAL,cameraModel=cameraName,videoSource=media.name,framePositionMs=positionMs)
            },published)
        } finally {
            scratch.delete()
        }
    }

}
