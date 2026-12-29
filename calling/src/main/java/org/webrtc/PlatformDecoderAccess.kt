package org.webrtc

// In stream-webrtc 1.3.10 the Android software factory is package-private.
// The public SoftwareVideoDecoderFactory only offers native codecs (no AVC here).
internal fun platformDecoderFactory(context: EglBase.Context): VideoDecoderFactory = PlatformSoftwareVideoDecoderFactory(context)
