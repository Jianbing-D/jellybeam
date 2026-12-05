package tv.jellybeam.player.iso

import android.util.SparseArray
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.Ac3Reader
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.DtsReader
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import java.io.ByteArrayOutputStream

/** Blu-ray HDMV PMT stream types not mapped by Media3's default MPEG-TS table. */
internal const val HDMV_STREAM_TYPE_AC3 = 0x81
internal const val HDMV_STREAM_TYPE_DTS = 0x82
internal const val HDMV_STREAM_TYPE_TRUEHD = 0x83
internal const val HDMV_STREAM_TYPE_EAC3 = 0x84
internal const val HDMV_STREAM_TYPE_DTS_HD_HRA = 0x85
internal const val HDMV_STREAM_TYPE_DTS_HD_MA = 0x86
internal const val HDMV_STREAM_TYPE_PGS = 0x90

/** Larger PCR search window for 60-90 Mbps 4K UHD Blu-ray streams so duration & seek succeed. */
private const val BLURAY_TIMESTAMP_SEARCH_BYTES = 2 * 1024 * 1024

/** Matches Media3's DefaultTsPayloadReaderFactory DTS-HD extension header scratch size (4096 bytes). */
private const val DTS_HD_HEADER_SCRATCH_SIZE = 4096

/** PGS segment type byte for END_OF_DISPLAY_SET (triggers emitting one complete display set). */
private const val PGS_SEGMENT_END_OF_DISPLAY_SET = 0x80

/** Defensive cap on a single PGS display set so malformed streams cannot grow unbounded. */
private const val PGS_MAX_DISPLAY_SET_BYTES = 512 * 1024

/**
 * Reassembles Blu-ray HDMV PGS PES packets (stream type `0x90`) into complete Display Sets
 * ending at an `0x80` END_OF_DISPLAY_SET segment so Media3's [androidx.media3.extractor.text.pgs.PgsParser]
 * renders them natively.
 */
@OptIn(UnstableApi::class)
internal class BlurayPgsReader(
    private val language: String?,
    private val streamLanguagesByPid: () -> Map<Int, String?> = { emptyMap() },
) : ElementaryStreamReader {
    private var output: TrackOutput? = null
    private val displaySetBuffer = ByteArrayOutputStream(8192)
    private var currentSampleTimeUs: Long = C.TIME_UNSET
    private var packetActive = false
    private var pendingSegmentHeaderBytes = 0
    private val segmentHeader = ByteArray(3)
    private var currentSegmentType = -1
    private var currentSegmentRemaining = 0

    override fun seek() {
        displaySetBuffer.reset()
        currentSampleTimeUs = C.TIME_UNSET
        packetActive = false
        pendingSegmentHeaderBytes = 0
        currentSegmentType = -1
        currentSegmentRemaining = 0
    }

    override fun createTracks(
        extractorOutput: ExtractorOutput,
        idGenerator: TsPayloadReader.TrackIdGenerator,
    ) {
        idGenerator.generateNewId()
        val trackId = idGenerator.trackId
        val resolvedLanguage = language?.takeIf { it.isNotBlank() }
            ?: streamLanguagesByPid()[trackId]?.takeIf { it.isNotBlank() }
        val trackOutput = extractorOutput.track(trackId, C.TRACK_TYPE_TEXT)
        trackOutput.format(
            Format.Builder()
                .setId(idGenerator.formatId)
                .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                .setSampleMimeType(MimeTypes.APPLICATION_PGS)
                .setLanguage(resolvedLanguage)
                .build(),
        )
        output = trackOutput
    }

    override fun packetStarted(pesTimeUs: Long, flags: Int) {
        if ((flags and TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR) == 0) {
            return
        }
        packetActive = true
        if (pesTimeUs != C.TIME_UNSET) {
            currentSampleTimeUs = pesTimeUs
        }
    }

    override fun consume(data: ParsableByteArray) {
        if (!packetActive) return
        val out = output ?: return

        while (data.bytesLeft() > 0) {
            if (currentSegmentRemaining == 0) {
                // Read the 3-byte PGS segment header: [type: u8][length: u16 BE].
                val needed = 3 - pendingSegmentHeaderBytes
                val take = minOf(needed, data.bytesLeft())
                data.readBytes(segmentHeader, pendingSegmentHeaderBytes, take)
                pendingSegmentHeaderBytes += take
                if (pendingSegmentHeaderBytes < 3) return

                currentSegmentType = segmentHeader[0].toInt() and 0xFF
                currentSegmentRemaining =
                    ((segmentHeader[1].toInt() and 0xFF) shl 8) or (segmentHeader[2].toInt() and 0xFF)
                pendingSegmentHeaderBytes = 0

                if (displaySetBuffer.size() + 3 + currentSegmentRemaining > PGS_MAX_DISPLAY_SET_BYTES) {
                    displaySetBuffer.reset()
                }
                displaySetBuffer.write(segmentHeader, 0, 3)

                if (currentSegmentRemaining == 0 && currentSegmentType == PGS_SEGMENT_END_OF_DISPLAY_SET) {
                    emitDisplaySet(out)
                    currentSegmentType = -1
                }
            } else {
                val take = minOf(currentSegmentRemaining, data.bytesLeft())
                val offset = data.position
                val raw = data.data
                if (displaySetBuffer.size() + take <= PGS_MAX_DISPLAY_SET_BYTES) {
                    displaySetBuffer.write(raw, offset, take)
                }
                data.skipBytes(take)
                currentSegmentRemaining -= take
                if (currentSegmentRemaining == 0) {
                    val finishedType = currentSegmentType
                    currentSegmentType = -1
                    if (finishedType == PGS_SEGMENT_END_OF_DISPLAY_SET) {
                        emitDisplaySet(out)
                    }
                }
            }
        }
    }

    override fun packetFinished() {
        // Complete display sets are emitted immediately when an 0x80 END segment completes.
        // If a single PES carried a display set without a trailing END segment, leave it buffered
        // for the following PES packets of the same display set.
        packetActive = false
    }

    private fun emitDisplaySet(trackOutput: TrackOutput) {
        val bytes = displaySetBuffer.toByteArray()
        displaySetBuffer.reset()
        if (bytes.isEmpty() || currentSampleTimeUs == C.TIME_UNSET) return
        val sample = ParsableByteArray(bytes)
        trackOutput.sampleData(sample, bytes.size)
        trackOutput.sampleMetadata(
            currentSampleTimeUs,
            C.BUFFER_FLAG_KEY_FRAME,
            bytes.size,
            0,
            null,
        )
    }
}

/**
 * Wraps an [ElementaryStreamReader] so that if the PMT omits an ISO-639 language descriptor
 * (common in Blu-ray M2TS, where languages live in the MPLS STN_table), we still enrich the
 * emitted track format from [streamLanguagesByPid] keyed by the track's elementary PID.
 */
@OptIn(UnstableApi::class)
private class PidLanguageEnrichingOutput(
    private val delegate: ExtractorOutput,
    private val streamLanguagesByPid: () -> Map<Int, String?>,
) : ExtractorOutput by delegate {
    override fun track(id: Int, type: Int): TrackOutput {
        val real = delegate.track(id, type)
        val mplsLang = streamLanguagesByPid()[id]?.takeIf { it.isNotBlank() } ?: return real
        return object : TrackOutput by real {
            override fun format(format: Format) {
                val enriched = if (format.language.isNullOrBlank()) {
                    format.buildUpon().setLanguage(mplsLang).build()
                } else {
                    format
                }
                real.format(enriched)
            }
        }
    }
}

/**
 * Wraps a [TsPayloadReader] to apply MPLS PID -> language enrichment on its [ExtractorOutput].
 */
@OptIn(UnstableApi::class)
private class LanguageEnrichingPayloadReader(
    private val delegate: TsPayloadReader,
    private val streamLanguagesByPid: () -> Map<Int, String?>,
) : TsPayloadReader by delegate {
    override fun init(
        timestampAdjuster: TimestampAdjuster,
        extractorOutput: ExtractorOutput,
        idGenerator: TsPayloadReader.TrackIdGenerator,
    ) {
        delegate.init(
            timestampAdjuster,
            PidLanguageEnrichingOutput(extractorOutput, streamLanguagesByPid),
            idGenerator,
        )
    }
}

/**
 * [TsPayloadReader.Factory] tailored to Blu-ray HDMV M2TS streams: enables HDMV DTS (`0x82`),
 * maps Blu-ray DTS-HD HRA/MA (`0x85`/`0x86`) to [DtsReader] instead of SCTE-35 splice info,
 * maps Blu-ray TrueHD+AC-3 core (`0x83`) and E-AC-3 (`0x84`) to [Ac3Reader], and wires HDMV
 * PGS subtitles (`0x90`) through [BlurayPgsReader].
 */
@OptIn(UnstableApi::class)
internal class BlurayTsPayloadReaderFactory(
    private val streamLanguagesByPid: () -> Map<Int, String?> = { emptyMap() },
) : TsPayloadReader.Factory {
    private val delegate = DefaultTsPayloadReaderFactory(
        DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS or
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES,
    )

    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> =
        delegate.createInitialPayloadReaders()

    override fun createPayloadReader(
        streamType: Int,
        esInfo: TsPayloadReader.EsInfo,
    ): TsPayloadReader? {
        val reader: TsPayloadReader? = when (streamType) {
            HDMV_STREAM_TYPE_TRUEHD,
            HDMV_STREAM_TYPE_EAC3,
            -> PesReader(Ac3Reader(esInfo.language, esInfo.roleFlags, MimeTypes.VIDEO_MP2T))

            HDMV_STREAM_TYPE_DTS_HD_HRA,
            HDMV_STREAM_TYPE_DTS_HD_MA,
            -> PesReader(
                DtsReader(
                    esInfo.language,
                    esInfo.roleFlags,
                    DTS_HD_HEADER_SCRATCH_SIZE,
                    MimeTypes.VIDEO_MP2T,
                ),
            )

            HDMV_STREAM_TYPE_PGS -> PesReader(BlurayPgsReader(esInfo.language, streamLanguagesByPid))

            else -> delegate.createPayloadReader(streamType, esInfo)
        }
        return reader?.let { LanguageEnrichingPayloadReader(it, streamLanguagesByPid) }
    }
}

/**
 * Creates a [TsExtractor] configured for virtual Blu-ray ISO M2TS streams (192->188 stripped).
 */
@OptIn(UnstableApi::class)
internal fun createBlurayTsExtractor(
    subtitleParserFactory: SubtitleParser.Factory,
    streamLanguagesByPid: () -> Map<Int, String?> = { emptyMap() },
): TsExtractor = TsExtractor(
    TsExtractor.MODE_SINGLE_PMT,
    /* extractorFlags = */ 0,
    subtitleParserFactory,
    TimestampAdjuster(0),
    BlurayTsPayloadReaderFactory(streamLanguagesByPid),
    BLURAY_TIMESTAMP_SEARCH_BYTES,
)
