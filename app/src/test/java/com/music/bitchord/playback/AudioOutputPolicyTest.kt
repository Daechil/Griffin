package com.music.bitchord.playback

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.music.bitchord.data.settings.OutputPcmMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputPolicyTest {
    @Test
    fun floatRequiresPreferredUsbRouteAndAdvertisedSupport() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun floatFallsBackOnSpeakerEvenWhenRequested() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = false,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun floatFallsBackWhenUsbDoesNotAdvertiseIt() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun pcm16NeverRequestsFloat() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun routeAwarePhoneIsAlwaysCappedAt16Bit() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun routeAwareUsbAllowsFloatWhenAdvertised() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun routeAwareBluetoothAllowsFloatOnlyWhenAdvertised() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun bluetoothHiResCodecEnablesFloatRegardlessOfRequestedMode() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = false,
                bluetoothCodecBitDepth = 24,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = false,
                bluetoothCodecBitDepth = 16,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = true,
                bluetoothCodecBitDepth = 24,
            ),
        )
    }

    @Test
    fun routeAwarePcm16AlwaysReturnsFalse() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun samsungVendorFlacDecoderIsBlockedForFloatOutput() {
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.sec.flac.decoder"))
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("OMX.SEC.FLAC.Decoder"))
        assertFalse(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.android.flac.decoder"))
    }

    @OptIn(UnstableApi::class)
    @Test
    fun ac4TriesPlatformDecoderForAtmos() {
        var delegated = false
        val selector = withoutUnreliablePlatformDecoders(MediaCodecSelector { mime, _, _ ->
            delegated = mime == MimeTypes.AUDIO_AC4
            emptyList()
        })
        selector.getDecoderInfos(MimeTypes.AUDIO_AC4, false, false)
        assertTrue(delegated)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun flacUsesFfmpegLazilyWhenSupportedWithoutCallingDelegate() {
        var flacProbeCalls = 0
        var delegateCalled = false
        val delegate = MediaCodecSelector { _, _, _ ->
            delegateCalled = true
            emptyList()
        }

        val selector = withoutUnreliablePlatformDecoders(
            selector = delegate,
            alacSupported = { false },
            ac4Supported = { false },
            flacSupported = {
                flacProbeCalls++
                true
            },
        )

        assertEquals(0, flacProbeCalls)
        val result = selector.getDecoderInfos(MimeTypes.AUDIO_FLAC, false, false)
        assertTrue(result.isEmpty())
        assertEquals(1, flacProbeCalls)
        assertFalse(delegateCalled)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun flacDelegatesToPlatformSelectorWhenFfmpegUnavailable() {
        var delegateArgs: Triple<String, Boolean, Boolean>? = null
        val delegate = MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
            delegateArgs = Triple(mimeType, requiresSecure, requiresTunneling)
            emptyList()
        }

        val selector = withoutUnreliablePlatformDecoders(
            selector = delegate,
            alacSupported = { true },
            ac4Supported = { true },
            flacSupported = { false },
        )

        val result = selector.getDecoderInfos(MimeTypes.AUDIO_FLAC, true, false)
        assertTrue(result.isEmpty())
        assertEquals(Triple(MimeTypes.AUDIO_FLAC, true, false), delegateArgs)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun alacAndFlacStayFfmpegFirstWhileAc4DelegatesToPlatform() {
        val delegatedMimes = mutableListOf<String>()
        val delegate = MediaCodecSelector { mimeType, _, _ ->
            delegatedMimes += mimeType
            emptyList()
        }

        val selector = withoutUnreliablePlatformDecoders(
            selector = delegate,
            alacSupported = { true },
            flacSupported = { true },
        )

        assertTrue(selector.getDecoderInfos(MimeTypes.AUDIO_ALAC, false, false).isEmpty())
        assertTrue(selector.getDecoderInfos(MimeTypes.AUDIO_FLAC, false, false).isEmpty())
        selector.getDecoderInfos(MimeTypes.AUDIO_AC4, false, false)

        assertEquals(listOf(MimeTypes.AUDIO_AC4), delegatedMimes)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun alacDelegatesToPlatformSelectorWhenFfmpegUnavailable() {
        var delegateArgs: Triple<String, Boolean, Boolean>? = null
        val delegate = MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
            delegateArgs = Triple(mimeType, requiresSecure, requiresTunneling)
            emptyList()
        }

        val selector = withoutUnreliablePlatformDecoders(
            selector = delegate,
            alacSupported = { false },
            ac4Supported = { true },
            flacSupported = { true },
        )

        val result = selector.getDecoderInfos(MimeTypes.AUDIO_ALAC, false, false)
        assertTrue(result.isEmpty())
        assertEquals(Triple(MimeTypes.AUDIO_ALAC, false, false), delegateArgs)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun otherMimeTypesDelegateWithoutProbingFfmpegDecoders() {
        var probeCalls = 0
        var delegateMime: String? = null
        val delegate = MediaCodecSelector { mimeType, _, _ ->
            delegateMime = mimeType
            emptyList()
        }

        val selector = withoutUnreliablePlatformDecoders(
            selector = delegate,
            alacSupported = {
                probeCalls++
                true
            },
            ac4Supported = {
                probeCalls++
                true
            },
            flacSupported = {
                probeCalls++
                true
            },
        )

        selector.getDecoderInfos(MimeTypes.AUDIO_OPUS, false, false)
        assertEquals(MimeTypes.AUDIO_OPUS, delegateMime)
        assertEquals(0, probeCalls)
    }
}
