package com.lumina.cleaner.domain.motion

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import java.io.InputStream
import java.util.Locale

data class ParsedMediaMetadata(
    val isMotionPhoto: Boolean,
    val videoOffset: Long = 0L,
    val videoLength: Long = 0L,
    val isHdr: Boolean = false
)

typealias MotionPhotoMetadata = ParsedMediaMetadata

/**
 * Mundru 实况照片与 HDR 动态范围元数据解析器 (MotionPhotoParser)
 * 品牌释义：Mundru 源自格陵兰语（Greenlandic），意为「擦掉 / 擦除」。
 * 零依赖架构：基于原生 XMP 与 MP4 局部切片嗅探，毫秒级解析主流厂商实况相片与 HDR 动态范围。
 *
 * 支持厂商：Google Pixel、华为/荣耀、小米、vivo/iQOO、OPPO/一加、三星
 * 特性：
 * - 非 JPEG/HEIF 格式（PNG/GIF/WebP/BMP）秒级跳过 EXIF 与尾部 MP4 扫描；
 * - 尾部扫描采用可复用 64KB 分块滑窗（跨块保留完整 MP4 头），彻底消除 512KB LOS 大数组垃圾与 GC 尖峰。
 */
object MotionPhotoParser {

    internal const val TAIL_SCAN_LIMIT_BYTES = 8 * 1024 * 1024L
    internal const val TAIL_CHUNK_BYTES = 64 * 1024
    private const val FTYP_HEADER_BYTES = 16
    private const val OVERLAP_BYTES = FTYP_HEADER_BYTES - 1
    private val itemTagPattern = Regex("""<(?:rdf:li|rdf:Description|Container:Item)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val semanticPattern = attributePattern("Item:Semantic")
    private val lengthPattern = attributePattern("Item:Length")
    private val offsetPattern = attributePattern(
        "(?:(?:GCamera|Camera|HwMicroVideo|Huawei|vivo|OPPO|OnePlus|Xiaomi|Samsung):)?(?:MicroVideoOffset|LivePhotoVideoOffset)"
    )
    private val hdrHint = Regex(
        """\b(?:ultra[ _-]?hdr|pro[ _-]?xdr|hdr10|hlg|gain[ _-]?map|hdr_?gm|hdr[ _-]gain[ _-]map|hdrgainmap[a-z0-9_]*)\b""",
        RegexOption.IGNORE_CASE
    )

    internal fun hasHdrHint(vararg metadata: String?): Boolean =
        metadata.any { it != null && hdrHint.containsMatchIn(it) }
    private val videoBrands = setOf("isom", "iso2", "iso4", "iso5", "iso6", "mp41", "mp42", "avc1", "hvc1", "hev1", "M4V ", "qt  ", "MSNV", "3gp4", "3gp5", "dash")
        .map { brand -> brand.fold(0L) { value, character -> (value shl 8) or character.code.toLong() } }
        .toSet()

    fun allocateScratchBuffer(): ByteArray = ByteArray(TAIL_CHUNK_BYTES)

    internal fun canContainMotionPhotoTail(displayName: String?): Boolean {
        if (displayName.isNullOrBlank()) return true
        val lower = displayName.lowercase(Locale.ROOT)
        return !(lower.endsWith(".png") ||
            lower.endsWith(".gif") ||
            lower.endsWith(".webp") ||
            lower.endsWith(".bmp") ||
            lower.endsWith(".svg"))
    }

    fun parse(
        context: Context,
        uri: Uri,
        displayName: String? = null,
        scratchBuffer: ByteArray? = null
    ): ParsedMediaMetadata {
        if (!canContainMotionPhotoTail(displayName)) return ParsedMediaMetadata(false)
        var hdr = false
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { file ->
                val length = file.length
                ParcelFileDescriptor.AutoCloseInputStream(file.parcelFileDescriptor).use stream@{ input ->
                    input.channel.position(file.startOffset)
                    val exif = try {
                        ExifInterface(input)
                    } catch (_: Exception) {
                        null
                    }
                    val xmp = exif?.getAttribute(ExifInterface.TAG_XMP)
                    hdr = hasHdrHint(
                        xmp,
                        exif?.getAttribute(ExifInterface.TAG_SOFTWARE),
                        exif?.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION),
                        exif?.getAttribute(ExifInterface.TAG_USER_COMMENT)
                    )

                    if (length < FTYP_HEADER_BYTES) return@stream ParsedMediaMetadata(false, isHdr = hdr)
                    val videoLength = xmp?.let(::extractMotionPhotoLength)
                    if (videoLength != null && videoLength in FTYP_HEADER_BYTES.toLong() until length) {
                        val offset = length - videoLength
                        input.channel.position(file.startOffset + offset)
                        val header = ByteArray(FTYP_HEADER_BYTES)
                        if (readHeader(input, header) && isVideoFileType(header, 0, videoLength)) {
                            return@stream ParsedMediaMetadata(true, offset, videoLength, hdr)
                        }
                    }
                    input.channel.position(file.startOffset)
                    findMp4FtypInTailStream(input, length, scratchBuffer)?.copy(isHdr = hdr)
                        ?: ParsedMediaMetadata(false, isHdr = hdr)
                }
            } ?: ParsedMediaMetadata(false)
        } catch (_: Exception) {
            ParsedMediaMetadata(false, isHdr = hdr)
        }
    }

    internal fun extractMotionPhotoLength(xmp: String): Long? {
        for (match in itemTagPattern.findAll(xmp)) {
            val tag = match.value
            val semantic = extractAttribute(tag, semanticPattern)
            val length = extractAttribute(tag, lengthPattern)?.toLongOrNull()
            if (length != null && length > 0 &&
                (semantic.equals("MotionPhoto", ignoreCase = true) ||
                    semantic.equals("MotionPhotoVideo", ignoreCase = true))
            ) {
                return length
            }
        }
        return extractAttribute(xmp, offsetPattern)?.toLongOrNull()
    }

    private fun attributePattern(name: String): Regex =
        Regex("""(?<![\w:-])$name\s*=\s*(?:"([^"]+)"|'([^']+)')""", RegexOption.IGNORE_CASE)

    private fun extractAttribute(tag: String, pattern: Regex): String? {
        val match = pattern.find(tag) ?: return null
        return match.groups[1]?.value ?: match.groups[2]?.value
    }

    private fun readHeader(input: InputStream, header: ByteArray): Boolean {
        var offset = 0
        while (offset < header.size) {
            val count = input.read(header, offset, header.size - offset)
            if (count <= 0) return false
            offset += count
        }
        return true
    }

    private fun uint32(buffer: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in offset until offset + 4) value = (value shl 8) or (buffer[i].toLong() and 255)
        return value
    }

    private fun isVideoFileType(buffer: ByteArray, offset: Int, remaining: Long): Boolean {
        if (uint32(buffer, offset + 4) != 0x66747970L) return false // ftyp
        val boxSize = uint32(buffer, offset)
        return boxSize in FTYP_HEADER_BYTES.toLong()..remaining &&
            boxSize % 4L == 0L && uint32(buffer, offset + 8) in videoBrands
    }

    /**
     * 纯 JVM 可单测的尾部滑窗 MP4 "ftyp" 探测器：
     * - 仅使用单块 64KB 缓冲（可跨多张照片复用），避免每次分配 512KB LOS 对象；
     * - 保留头部跨块重叠，校验 box 大小和品牌。
     */
    internal fun findMp4FtypInTailStream(
        input: InputStream,
        fileLength: Long,
        scratchBuffer: ByteArray? = null
    ): ParsedMediaMetadata? {
        if (fileLength < 1024L) return null
        val searchSize = minOf(fileLength, TAIL_SCAN_LIMIT_BYTES)
        val skipSize = fileLength - searchSize
        if (skipSize > 0L) {
            var remaining = skipSize
            while (remaining > 0L) {
                val skipped = input.skip(remaining)
                if (skipped <= 0L) {
                    if (input.read() < 0) return null
                    remaining--
                } else {
                    remaining -= skipped
                }
            }
        }

        val buffer = if (scratchBuffer != null && scratchBuffer.size >= OVERLAP_BYTES + 16) {
            scratchBuffer
        } else {
            ByteArray(minOf(searchSize, TAIL_CHUNK_BYTES.toLong()).toInt().coerceAtLeast(OVERLAP_BYTES + 16))
        }

        var carry = 0
        var windowFileOffset = skipSize
        var remainingToRead = searchSize
        val maxVideoLength = (fileLength * 0.9).toLong()

        while (remainingToRead > 0L) {
            val space = buffer.size - carry
            val toRead = minOf(space.toLong(), remainingToRead).toInt()
            val bytesRead = input.read(buffer, carry, toRead)
            if (bytesRead <= 0) break
            remainingToRead -= bytesRead

            val validLen = carry + bytesRead
            for (i in 0..validLen - FTYP_HEADER_BYTES) {
                if (buffer[i + 4] != 'f'.code.toByte()) continue
                val videoStart = windowFileOffset + i
                val videoLength = fileLength - videoStart
                if (videoLength in 1024L until maxVideoLength && isVideoFileType(buffer, i, videoLength)) {
                    return ParsedMediaMetadata(true, videoStart, videoLength)
                }
            }

            if (validLen > OVERLAP_BYTES) {
                val consumed = validLen - OVERLAP_BYTES
                System.arraycopy(buffer, consumed, buffer, 0, OVERLAP_BYTES)
                windowFileOffset += consumed
                carry = OVERLAP_BYTES
            } else {
                carry = validLen
            }
        }
        return null
    }
}
