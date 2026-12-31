package org.melodist.data.download

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioMetadataWriter {
    private const val TAG = "AudioMetadataWriter"
    private const val MAX_FLAC_BLOCK_LENGTH = 0xFFFFFF

    data class MetadataPayload(
        val title: String,
        val artist: String,
        val album: String,
        val lyrics: String? = null,
        val coverBytes: ByteArray? = null,
        val coverMime: String = "image/jpeg",
    )

    /**
     * 将元数据（信息、专辑封面原图、双语歌词）直接内嵌写入音频文件
     */
    fun writeMetadata(
        audioFile: File,
        payload: MetadataPayload,
    ): Boolean {
        if (!audioFile.exists() || !audioFile.isFile || audioFile.length() <= 0L) {
            return false
        }

        val ext = audioFile.extension.lowercase()
        return try {
            when (ext) {
                "flac" -> {
                    writeFlacMetadata(audioFile, payload)
                }

                "mp3" -> {
                    writeMp3Metadata(audioFile, payload)
                }

                "mp4", "m4a" -> {
                    writeMp4Metadata(audioFile, payload)
                }

                else -> {
                    if (isMp3Stream(audioFile)) {
                        writeMp3Metadata(audioFile, payload)
                    } else if (isFlacStream(audioFile)) {
                        writeFlacMetadata(audioFile, payload)
                    } else if (isMp4Stream(audioFile)) {
                        writeMp4Metadata(audioFile, payload)
                    } else {
                        Log.i(TAG, "Unsupported container format: $ext for tag embedding")
                        true
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write metadata for ${audioFile.name}", e)
            false
        }
    }

    private fun isFlacStream(file: File): Boolean =
        try {
            FileInputStream(file).use { fis ->
                val magic = ByteArray(4)
                if (fis.read(magic) == 4) {
                    magic[0] == 'f'.code.toByte() &&
                        magic[1] == 'L'.code.toByte() &&
                        magic[2] == 'a'.code.toByte() &&
                        magic[3] == 'C'.code.toByte()
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Failed to read FLAC header for ${file.name}", e)
            false
        }

    private fun isMp3Stream(file: File): Boolean =
        try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(3)
                if (fis.read(header) == 3) {
                    (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) ||
                        (header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0)
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Failed to read MP3 header for ${file.name}", e)
            false
        }

    private fun isMp4Stream(file: File): Boolean =
        try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(8)
                if (fis.read(header) == 8) {
                    header[4] == 'f'.code.toByte() &&
                        header[5] == 't'.code.toByte() &&
                        header[6] == 'y'.code.toByte() &&
                        header[7] == 'p'.code.toByte()
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Failed to read MP4 header for ${file.name}", e)
            false
        }

    // FLAC Vorbis Comment & Picture Block 写入

    private fun writeFlacMetadata(
        file: File,
        payload: MetadataPayload,
    ): Boolean {
        val tempFile = File(file.parentFile, "${file.name}.meta_tmp")
        try {
            FileInputStream(file).use { fis ->
                // 校验 fLaC 魔数
                val magic = ByteArray(4)
                if (fis.read(magic) != 4 || String(magic, Charsets.US_ASCII) != "fLaC") {
                    Log.w(TAG, "Not a valid FLAC stream: ${file.name}")
                    return false
                }

                // 读取现有 block，提取必须保留的 STREAMINFO 与其他非 VORBIS/PICTURE 块
                var streamInfoBlock: ByteArray? = null
                val otherBlocks = mutableListOf<ByteArray>()

                var isLast = false
                while (!isLast) {
                    val header = ByteArray(4)
                    if (!readExact(fis, header, 4)) {
                        Log.w(TAG, "Truncated FLAC metadata header in ${file.name}")
                        return false
                    }
                    isLast = (header[0].toInt() and 0x80) != 0
                    val blockType = header[0].toInt() and 0x7F
                    val length =
                        ((header[1].toInt() and 0xFF) shl 16) or
                            ((header[2].toInt() and 0xFF) shl 8) or
                            (header[3].toInt() and 0xFF)

                    val data = ByteArray(length)
                    if (!readExact(fis, data, length)) {
                        Log.w(TAG, "Truncated FLAC metadata block (type=$blockType, expected=$length) in ${file.name}")
                        return false
                    }

                    when (blockType) {
                        0 -> {
                            streamInfoBlock = data
                        }

                        // STREAMINFO
                        4, 6 -> {
                            // 旧的 VORBIS_COMMENT 或 PICTURE，丢弃替换为最新
                        }

                        else -> {
                            // 保留其他元数据块（如 SEEKTABLE）
                            val fullBlock = ByteArray(4 + length)
                            System.arraycopy(header, 0, fullBlock, 0, 4)
                            fullBlock[0] = (fullBlock[0].toInt() and 0x7F).toByte() // 先清空 isLast
                            System.arraycopy(data, 0, fullBlock, 4, length)
                            otherBlocks.add(fullBlock)
                        }
                    }
                }

                if (streamInfoBlock == null) {
                    Log.w(TAG, "STREAMINFO block missing in ${file.name}")
                    return false
                }

                val vorbisBlockData = buildFlacVorbisComment(payload)
                if (vorbisBlockData.size > MAX_FLAC_BLOCK_LENGTH) {
                    Log.w(TAG, "FLAC Vorbis comment block exceeds 24-bit limit: ${vorbisBlockData.size}")
                    return false
                }
                val rawPictureBlockData = payload.coverBytes?.let { buildFlacPictureBlock(it, payload.coverMime) }
                val pictureBlockData =
                    if (rawPictureBlockData != null && rawPictureBlockData.size > MAX_FLAC_BLOCK_LENGTH) {
                        Log.w(TAG, "Skipping oversized FLAC picture block (${rawPictureBlockData.size} bytes > $MAX_FLAC_BLOCK_LENGTH)")
                        null
                    } else {
                        rawPictureBlockData
                    }

                // 组装所有元数据块
                val blocksToWrite = mutableListOf<ByteArray>()

                // STREAMINFO
                blocksToWrite.add(makeFlacBlock(0, streamInfoBlock))
                // 其他块
                blocksToWrite.addAll(otherBlocks)
                // VORBIS_COMMENT
                blocksToWrite.add(makeFlacBlock(4, vorbisBlockData))
                // PICTURE
                if (pictureBlockData != null) {
                    blocksToWrite.add(makeFlacBlock(6, pictureBlockData))
                }

                // 标记最后一个 block 的 isLast bit
                if (blocksToWrite.isNotEmpty()) {
                    val lastIdx = blocksToWrite.lastIndex
                    val lastBlock = blocksToWrite[lastIdx]
                    lastBlock[0] = (lastBlock[0].toInt() or 0x80).toByte()
                }

                // 写入临时文件并拼接后续音频数据帧
                FileOutputStream(tempFile).use { fos ->
                    fos.write("fLaC".toByteArray(Charsets.US_ASCII))
                    for (b in blocksToWrite) {
                        fos.write(b)
                    }

                    // 复制纯音频数据
                    val buf = ByteArray(64 * 1024)
                    var bytesRead: Int
                    var audioBytesCopied = 0L
                    while (fis.read(buf).also { bytesRead = it } != -1) {
                        fos.write(buf, 0, bytesRead)
                        audioBytesCopied += bytesRead
                    }
                    if (audioBytesCopied <= 0L) {
                        Log.w(TAG, "No FLAC audio frames copied for ${file.name}")
                        if (tempFile.exists()) tempFile.delete()
                        return false
                    }
                }
            }

            if (tempFile.exists() && tempFile.length() > 0L) {
                FlacTailSanitizer.sanitize(tempFile)
                return replaceFileAtomically(file, tempFile)
            }
            if (tempFile.exists()) tempFile.delete()
            return false
        } catch (e: Exception) {
            Log.w(TAG, "Error writing FLAC tags", e)
            tempFile.delete()
            return false
        }
    }

    private fun makeFlacBlock(
        type: Int,
        data: ByteArray,
    ): ByteArray {
        val len = data.size
        require(len <= MAX_FLAC_BLOCK_LENGTH) { "FLAC metadata block length exceeds 24-bit limit: $len" }
        val block = ByteArray(4 + len)
        block[0] = (type and 0x7F).toByte()
        block[1] = ((len shr 16) and 0xFF).toByte()
        block[2] = ((len shr 8) and 0xFF).toByte()
        block[3] = (len and 0xFF).toByte()
        System.arraycopy(data, 0, block, 4, len)
        return block
    }

    private fun buildFlacVorbisComment(payload: MetadataPayload): ByteArray {
        val comments = mutableListOf<String>()
        if (payload.title.isNotBlank()) comments.add("TITLE=${payload.title}")
        if (payload.artist.isNotBlank()) comments.add("ARTIST=${payload.artist}")
        if (payload.album.isNotBlank()) comments.add("ALBUM=${payload.album}")
        if (!payload.lyrics.isNullOrBlank()) comments.add("LYRICS=${payload.lyrics}")
        comments.add("ENCODER=Melodist")

        val vendor = "Melodist FLAC Writer".toByteArray(Charsets.UTF_8)
        val baos = ByteArrayOutputStream()

        // 32-bit little-endian vendor length + vendor
        baos.write(
            ByteBuffer
                .allocate(4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(vendor.size)
                .array(),
        )
        baos.write(vendor)

        // 32-bit little-endian user comment count
        baos.write(
            ByteBuffer
                .allocate(4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(comments.size)
                .array(),
        )

        for (c in comments) {
            val cBytes = c.toByteArray(Charsets.UTF_8)
            baos.write(
                ByteBuffer
                    .allocate(4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(cBytes.size)
                    .array(),
            )
            baos.write(cBytes)
        }

        return baos.toByteArray()
    }

    private fun buildFlacPictureBlock(
        coverBytes: ByteArray,
        mimeType: String,
    ): ByteArray {
        val mimeBytes = mimeType.toByteArray(Charsets.US_ASCII)
        val descBytes = ByteArray(0)

        val baos = ByteArrayOutputStream()
        val bb = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)

        // picture type = 3 (Front cover)
        bb.putInt(3)
        // mime length
        bb.putInt(mimeBytes.size)
        baos.write(bb.array(), 0, 8)
        baos.write(mimeBytes)

        bb.clear()
        // description length
        bb.putInt(descBytes.size)
        // width, height, depth, colors (0 = unset)
        bb.putInt(0)
        bb.putInt(0)
        bb.putInt(24)
        bb.putInt(0)
        // picture data length
        bb.putInt(coverBytes.size)
        baos.write(bb.array(), 0, 24)
        baos.write(coverBytes)

        return baos.toByteArray()
    }

    // MP3 ID3v2.3 规范写入 (兼容所有设备与播放器)

    private fun writeMp3Metadata(
        file: File,
        payload: MetadataPayload,
    ): Boolean {
        val tempFile = File(file.parentFile, "${file.name}.meta_tmp")
        try {
            FileInputStream(file).use { fis ->
                // 检测是否存在旧 ID3v2 头部
                val head = ByteArray(10)
                var oldId3Size = 0L
                if (fis.read(head) == 10) {
                    if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                        // 计算 syncsafe 尺寸
                        val s0 = head[6].toInt() and 0x7F
                        val s1 = head[7].toInt() and 0x7F
                        val s2 = head[8].toInt() and 0x7F
                        val s3 = head[9].toInt() and 0x7F
                        val tagBodySize = (s0 shl 21) or (s1 shl 14) or (s2 shl 7) or s3
                        oldId3Size = 10L + tagBodySize
                        // 跳过旧 ID3v2
                        fis.skip(tagBodySize.toLong())
                    } else {
                        // 无旧 ID3v2，重新从文件头读取
                        fis.channel.position(0)
                    }
                } else {
                    fis.channel.position(0)
                }

                // 生成新 ID3v2.3 标签二进制
                val newId3Block = buildId3v23Tag(payload)

                // 写入临时文件
                FileOutputStream(tempFile).use { fos ->
                    fos.write(newId3Block)

                    // 复制纯音频帧
                    val buf = ByteArray(64 * 1024)
                    var bytesRead: Int
                    while (fis.read(buf).also { bytesRead = it } != -1) {
                        fos.write(buf, 0, bytesRead)
                    }
                }
            }

            if (tempFile.exists() && tempFile.length() > 0L) {
                return replaceFileAtomically(file, tempFile)
            }
            if (tempFile.exists()) tempFile.delete()
            return false
        } catch (e: Exception) {
            Log.w(TAG, "Error writing MP3 tags", e)
            tempFile.delete()
            return false
        }
    }

    private fun buildId3v23Tag(payload: MetadataPayload): ByteArray {
        val framesBaos = ByteArrayOutputStream()

        // TIT2 (Title)
        if (payload.title.isNotBlank()) {
            framesBaos.write(buildTextFrame("TIT2", payload.title))
        }
        // TPE1 (Artist)
        if (payload.artist.isNotBlank()) {
            framesBaos.write(buildTextFrame("TPE1", payload.artist))
        }
        // TALB (Album)
        if (payload.album.isNotBlank()) {
            framesBaos.write(buildTextFrame("TALB", payload.album))
        }
        // USLT (Lyrics)
        if (!payload.lyrics.isNullOrBlank()) {
            framesBaos.write(buildLyricsFrame(payload.lyrics))
        }
        // APIC (Cover Picture)
        if (payload.coverBytes != null && payload.coverBytes.isNotEmpty()) {
            framesBaos.write(buildPictureFrame(payload.coverBytes, payload.coverMime))
        }

        val frameBytes = framesBaos.toByteArray()
        val tagSize = frameBytes.size

        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 0x03 // v2.3
        header[4] = 0x00
        header[5] = 0x00 // flags
        // syncsafe size (7-bit per byte)
        header[6] = ((tagSize shr 21) and 0x7F).toByte()
        header[7] = ((tagSize shr 14) and 0x7F).toByte()
        header[8] = ((tagSize shr 7) and 0x7F).toByte()
        header[9] = (tagSize and 0x7F).toByte()

        val fullTag = ByteArray(10 + tagSize)
        System.arraycopy(header, 0, fullTag, 0, 10)
        System.arraycopy(frameBytes, 0, fullTag, 10, tagSize)
        return fullTag
    }

    private fun buildTextFrame(
        frameId: String,
        text: String,
    ): ByteArray {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        val dataLen = 1 + textBytes.size // 1 字节 encoding (0x03 = UTF-8)

        val baos = ByteArrayOutputStream()
        baos.write(frameId.toByteArray(Charsets.US_ASCII))
        baos.write(
            ByteBuffer
                .allocate(4)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(dataLen)
                .array(),
        )
        baos.write(byteArrayOf(0x00, 0x00)) // flags
        baos.write(0x03) // UTF-8
        baos.write(textBytes)
        return baos.toByteArray()
    }

    private fun buildLyricsFrame(lyricsText: String): ByteArray {
        val textBytes = lyricsText.toByteArray(Charsets.UTF_8)
        // 1 字节 encoding (0x03) + 3 字节 lang ("chi") + 1 字节 desc terminator (0x00) + text
        val dataLen = 1 + 3 + 1 + textBytes.size

        val baos = ByteArrayOutputStream()
        baos.write("USLT".toByteArray(Charsets.US_ASCII))
        baos.write(
            ByteBuffer
                .allocate(4)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(dataLen)
                .array(),
        )
        baos.write(byteArrayOf(0x00, 0x00)) // flags
        baos.write(0x03) // encoding UTF-8
        baos.write("chi".toByteArray(Charsets.US_ASCII)) // language
        baos.write(0x00) // content descriptor terminator
        baos.write(textBytes)
        return baos.toByteArray()
    }

    private fun buildPictureFrame(
        coverBytes: ByteArray,
        mimeType: String,
    ): ByteArray {
        val mimeBytes = mimeType.toByteArray(Charsets.US_ASCII)
        // 1 字节 encoding (0x00 = ISO-8859-1) + mimeBytes + 1 字节 0x00 + 1 字节 picType (0x03) + 1 字节 desc null (0x00) + pictureBytes
        val dataLen = 1 + mimeBytes.size + 1 + 1 + 1 + coverBytes.size

        val baos = ByteArrayOutputStream()
        baos.write("APIC".toByteArray(Charsets.US_ASCII))
        baos.write(
            ByteBuffer
                .allocate(4)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(dataLen)
                .array(),
        )
        baos.write(byteArrayOf(0x00, 0x00)) // flags
        baos.write(0x00) // encoding
        baos.write(mimeBytes)
        baos.write(0x00) // mime terminator
        baos.write(0x03) // picture type: 0x03 = Cover (front)
        baos.write(0x00) // desc terminator
        baos.write(coverBytes)
        return baos.toByteArray()
    }

    private data class Mp4BoxSpan(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Int,
    )

    private fun writeMp4Metadata(
        audioFile: File,
        payload: MetadataPayload,
    ): Boolean {
        val tempFile = File(audioFile.parentFile, "${audioFile.name}.tmp")
        try {
            val fileLength = audioFile.length()
            val topBoxes = parseTopLevelMp4Boxes(audioFile, fileLength)
            val moovBox = topBoxes.firstOrNull { it.type == "moov" } ?: return false
            val mdatBox = topBoxes.firstOrNull { it.type == "mdat" }
            if (moovBox.size > Int.MAX_VALUE / 2) return false

            val oldMoov = ByteArray(moovBox.size.toInt())
            java.io.RandomAccessFile(audioFile, "r").use { raf ->
                raf.seek(moovBox.offset)
                raf.readFully(oldMoov)
            }

            val metaBox = buildMp4MetaBox(payload)
            val newMoov = rebuildMoovBox(oldMoov, moovBox.headerSize, metaBox) ?: return false
            val delta = newMoov.size.toLong() - moovBox.size

            // faststart 布局中 moov 位于 mdat 之前，moov 变长会后移 mdat，需同步修正 stco/co64
            val moovEndOffset = moovBox.offset + moovBox.size
            if (mdatBox != null && moovBox.offset < mdatBox.offset && delta != 0L) {
                if (!shiftMoovChunkOffsets(newMoov, 8, newMoov.size, delta, moovEndOffset)) {
                    return false
                }
            }

            FileInputStream(audioFile).use { fis ->
                FileOutputStream(tempFile).use { fos ->
                    if (!copyStreamExact(fis, fos, moovBox.offset)) return false
                    val skipped = skipFully(fis, moovBox.size)
                    if (skipped != moovBox.size) return false
                    fos.write(newMoov)
                    val tailBytes = fileLength - moovEndOffset
                    if (tailBytes > 0L && !copyStreamExact(fis, fos, tailBytes)) {
                        return false
                    }
                }
            }

            return replaceFileAtomically(audioFile, tempFile)
        } catch (e: Exception) {
            Log.w(TAG, "Error writing MP4 tags", e)
            if (tempFile.exists()) tempFile.delete()
            return false
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private fun replaceFileAtomically(
        original: File,
        temp: File,
    ): Boolean {
        if (!temp.exists() || temp.length() <= 0L) {
            if (temp.exists()) temp.delete()
            return false
        }
        // POSIX/Android 同目录 renameTo 支持原子覆盖，优先直接替换避免先删原文件
        if (temp.renameTo(original)) {
            return true
        }
        val backup = File(original.parentFile, "${original.name}.meta_bak")
        if (backup.exists()) backup.delete()
        if (!original.renameTo(backup)) {
            Log.w(TAG, "Failed to move original file to backup before replacement: ${original.name}")
            temp.delete()
            return false
        }
        return try {
            val replaced =
                temp.renameTo(original) ||
                    run {
                        temp.copyTo(original, overwrite = true)
                        original.exists() && original.length() == temp.length()
                    }
            if (replaced) {
                if (temp.exists()) temp.delete()
                backup.delete()
                true
            } else {
                restoreBackup(backup, original)
                temp.delete()
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to replace file with temp metadata file: ${original.name}", e)
            restoreBackup(backup, original)
            temp.delete()
            false
        }
    }

    private fun restoreBackup(
        backup: File,
        original: File,
    ) {
        if (!backup.exists()) return
        if (original.exists() && !original.delete()) {
            Log.w(TAG, "Failed to remove partial file before restoring backup: ${original.name}")
        }
        if (!backup.renameTo(original)) {
            try {
                backup.copyTo(original, overwrite = true)
                backup.delete()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to restore backup file: ${backup.name}", e)
            }
        }
    }

    private fun parseTopLevelMp4Boxes(
        file: File,
        fileLength: Long,
    ): List<Mp4BoxSpan> {
        val boxes = mutableListOf<Mp4BoxSpan>()
        val header = ByteArray(16)
        java.io.RandomAccessFile(file, "r").use { raf ->
            var offset = 0L
            while (offset + 8 <= fileLength) {
                raf.seek(offset)
                raf.readFully(header, 0, 8)
                val size32 = readUInt32(header, 0)
                val type = String(header, 4, 4, Charsets.ISO_8859_1)
                var headerSize = 8
                val boxSize =
                    when (size32) {
                        0L -> {
                            fileLength - offset
                        }

                        1L -> {
                            if (offset + 16 > fileLength) break
                            raf.readFully(header, 8, 8)
                            headerSize = 16
                            readInt64(header, 8)
                        }

                        else -> {
                            size32
                        }
                    }
                if (boxSize < headerSize || offset + boxSize > fileLength) break
                boxes.add(Mp4BoxSpan(type, offset, boxSize, headerSize))
                offset += boxSize
            }
        }
        return boxes
    }

    private fun rebuildMoovBox(
        oldMoov: ByteArray,
        moovHeaderSize: Int,
        metaBox: ByteArray,
    ): ByteArray? {
        val payloadBaos = ByteArrayOutputStream()
        var udtaFound = false
        var pos = moovHeaderSize
        while (pos + 8 <= oldMoov.size) {
            val childSize = readUInt32(oldMoov, pos).toInt()
            if (childSize < 8 || pos + childSize > oldMoov.size) return null
            val childType = String(oldMoov, pos + 4, 4, Charsets.ISO_8859_1)
            if (childType == "udta") {
                udtaFound = true
                val newUdta = rebuildUdtaBox(oldMoov, pos, childSize, metaBox) ?: return null
                payloadBaos.write(newUdta)
            } else {
                payloadBaos.write(oldMoov, pos, childSize)
            }
            pos += childSize
        }
        if (!udtaFound) {
            payloadBaos.write(wrapMp4Box("udta", metaBox))
        }
        return wrapMp4Box("moov", payloadBaos.toByteArray())
    }

    private fun rebuildUdtaBox(
        moovBytes: ByteArray,
        udtaStart: Int,
        udtaSize: Int,
        metaBox: ByteArray,
    ): ByteArray? {
        val payloadBaos = ByteArrayOutputStream()
        var pos = udtaStart + 8
        val end = udtaStart + udtaSize
        while (pos + 8 <= end) {
            val childSize = readUInt32(moovBytes, pos).toInt()
            if (childSize < 8 || pos + childSize > end) return null
            val childType = String(moovBytes, pos + 4, 4, Charsets.ISO_8859_1)
            if (childType != "meta") {
                payloadBaos.write(moovBytes, pos, childSize)
            }
            pos += childSize
        }
        payloadBaos.write(metaBox)
        return wrapMp4Box("udta", payloadBaos.toByteArray())
    }

    private fun buildMp4MetaBox(payload: MetadataPayload): ByteArray {
        val hdlrPayload = ByteArrayOutputStream()
        hdlrPayload.write(byteArrayOf(0, 0, 0, 0)) // version + flags
        hdlrPayload.write(byteArrayOf(0, 0, 0, 0)) // pre_defined
        hdlrPayload.write("mdir".toByteArray(Charsets.US_ASCII))
        hdlrPayload.write(ByteArray(12)) // reserved
        hdlrPayload.write(0) // name terminator
        val hdlrBox = wrapMp4Box("hdlr", hdlrPayload.toByteArray())

        val ilstPayload = ByteArrayOutputStream()
        if (payload.title.isNotBlank()) {
            ilstPayload.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte()), payload.title))
        }
        if (payload.artist.isNotBlank()) {
            ilstPayload.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte()), payload.artist))
        }
        if (payload.album.isNotBlank()) {
            ilstPayload.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 'b'.code.toByte()), payload.album))
        }
        if (!payload.lyrics.isNullOrBlank()) {
            ilstPayload.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()), payload.lyrics))
        }
        if (payload.coverBytes != null && payload.coverBytes.isNotEmpty()) {
            val isPng =
                payload.coverMime.contains("png", ignoreCase = true) ||
                    (
                        payload.coverBytes.size >= 4 &&
                            payload.coverBytes[0] == 0x89.toByte() &&
                            payload.coverBytes[1] == 'P'.code.toByte()
                    )
            val dataType = if (isPng) 14 else 13
            ilstPayload.write(buildMp4DataItem("covr".toByteArray(Charsets.US_ASCII), dataType, payload.coverBytes))
        }
        val ilstBox = wrapMp4Box("ilst", ilstPayload.toByteArray())

        val metaPayload = ByteArrayOutputStream()
        metaPayload.write(byteArrayOf(0, 0, 0, 0)) // FullBox version + flags
        metaPayload.write(hdlrBox)
        metaPayload.write(ilstBox)
        return wrapMp4Box("meta", metaPayload.toByteArray())
    }

    private fun buildMp4TextItem(
        keyBytes: ByteArray,
        text: String,
    ): ByteArray = buildMp4DataItem(keyBytes, 1, text.toByteArray(Charsets.UTF_8))

    private fun buildMp4DataItem(
        keyBytes: ByteArray,
        dataType: Int,
        valueBytes: ByteArray,
    ): ByteArray {
        val dataPayload = ByteBuffer.allocate(8 + valueBytes.size).order(ByteOrder.BIG_ENDIAN)
        dataPayload.putInt(dataType)
        dataPayload.putInt(0)
        dataPayload.put(valueBytes)
        val dataBox = wrapMp4Box("data", dataPayload.array())
        val itemSize = 8 + dataBox.size
        val item = ByteBuffer.allocate(itemSize).order(ByteOrder.BIG_ENDIAN)
        item.putInt(itemSize)
        item.put(keyBytes)
        item.put(dataBox)
        return item.array()
    }

    private fun wrapMp4Box(
        type: String,
        payload: ByteArray,
    ): ByteArray {
        val size = 8 + payload.size
        val out = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
        out.putInt(size)
        out.put(type.toByteArray(Charsets.ISO_8859_1))
        out.put(payload)
        return out.array()
    }

    private fun shiftMoovChunkOffsets(
        moov: ByteArray,
        start: Int,
        end: Int,
        delta: Long,
        minOffsetToShift: Long,
    ): Boolean {
        var pos = start
        while (pos + 8 <= end) {
            val boxSizeLong = readUInt32(moov, pos)
            if (boxSizeLong < 8L || boxSizeLong > (end - pos).toLong()) return false
            val boxSize = boxSizeLong.toInt()
            val type = String(moov, pos + 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "trak", "mdia", "minf", "stbl" -> {
                    if (!shiftMoovChunkOffsets(moov, pos + 8, pos + boxSize, delta, minOffsetToShift)) return false
                }

                "stco" -> {
                    if (boxSize < 16) return false
                    val entryCount = readUInt32(moov, pos + 12)
                    if (entryCount > (boxSize - 16).toLong() / 4L) return false
                    val count = entryCount.toInt()
                    for (i in 0 until count) {
                        val entryPos = pos + 16 + i * 4
                        val oldVal = readUInt32(moov, entryPos)
                        if (oldVal >= minOffsetToShift) {
                            val newVal = oldVal + delta
                            if (newVal < 0L || newVal > 0xFFFFFFFFL) return false
                            writeInt32(moov, entryPos, newVal.toInt())
                        }
                    }
                }

                "co64" -> {
                    if (boxSize < 16) return false
                    val entryCount = readUInt32(moov, pos + 12)
                    if (entryCount > (boxSize - 16).toLong() / 8L) return false
                    val count = entryCount.toInt()
                    for (i in 0 until count) {
                        val entryPos = pos + 16 + i * 8
                        val oldVal = readInt64(moov, entryPos)
                        if (oldVal >= minOffsetToShift) {
                            val newVal = oldVal + delta
                            if (newVal < 0L) return false
                            writeInt64(moov, entryPos, newVal)
                        }
                    }
                }
            }
            pos += boxSize
        }
        return true
    }

    private fun readExact(
        fis: FileInputStream,
        buf: ByteArray,
        expectedBytes: Int,
    ): Boolean {
        var totalRead = 0
        while (totalRead < expectedBytes) {
            val read = fis.read(buf, totalRead, expectedBytes - totalRead)
            if (read <= 0) return false
            totalRead += read
        }
        return true
    }

    private fun copyStreamExact(
        fis: FileInputStream,
        fos: FileOutputStream,
        totalBytes: Long,
    ): Boolean {
        val buf = ByteArray(65536)
        var remaining = totalBytes
        while (remaining > 0L) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val read = fis.read(buf, 0, toRead)
            if (read <= 0) return false
            fos.write(buf, 0, read)
            remaining -= read
        }
        return true
    }

    private fun skipFully(
        fis: FileInputStream,
        bytesToSkip: Long,
    ): Long {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = fis.skip(remaining)
            if (skipped <= 0L) {
                if (fis.read() == -1) break
                remaining -= 1L
            } else {
                remaining -= skipped
            }
        }
        return bytesToSkip - remaining
    }

    private fun readUInt32(
        buf: ByteArray,
        offset: Int,
    ): Long =
        ((buf[offset].toLong() and 0xFF) shl 24) or
            ((buf[offset + 1].toLong() and 0xFF) shl 16) or
            ((buf[offset + 2].toLong() and 0xFF) shl 8) or
            (buf[offset + 3].toLong() and 0xFF)

    private fun readInt64(
        buf: ByteArray,
        offset: Int,
    ): Long =
        ByteBuffer
            .wrap(buf, offset, 8)
            .order(ByteOrder.BIG_ENDIAN)
            .long

    private fun writeInt32(
        buf: ByteArray,
        offset: Int,
        value: Int,
    ) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }

    private fun writeInt64(
        buf: ByteArray,
        offset: Int,
        value: Long,
    ) {
        ByteBuffer
            .wrap(buf, offset, 8)
            .order(ByteOrder.BIG_ENDIAN)
            .putLong(value)
    }
}
