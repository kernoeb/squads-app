package com.squads.app.calling.signaling

import kotlin.random.Random

enum class LineRole(
    val label: String,
    val streamPrefix: String,
) {
    MAIN_AUDIO("main-audio", "mainAudio"),
    MAIN_VIDEO("main-video", "mainVideo"),
    SCREEN_SHARE("applicationsharing-video", "applicationsharingVideo"),
    DATA("data", "data"),
}

data class SdpAttribute(
    val name: String,
    val value: String? = null,
) {
    fun render(): String = if (value != null) "a=$name:$value" else "a=$name"
}

data class SdpSession(
    var version: String = "0",
    var origin: String = "",
    var name: String = "-",
    var connection: String? = null,
    val bandwidths: MutableList<String> = mutableListOf(),
    var timing: String = "0 0",
    val attributes: MutableList<SdpAttribute> = mutableListOf(),
)

data class SdpMedia(
    var kind: String,
    var port: String,
    var proto: String,
    val formats: MutableList<String>,
    var connection: String? = null,
    val bandwidths: MutableList<String> = mutableListOf(),
    val attributes: MutableList<SdpAttribute> = mutableListOf(),
) {
    fun values(name: String): List<String> = attributes.filter { it.name == name }.mapNotNull { it.value }

    fun value(name: String): String? = attributes.firstOrNull { it.name == name }?.value

    fun has(name: String): Boolean = attributes.any { it.name == name }

    fun mid(): String? = value("mid")

    fun direction(): String? = attributes.firstOrNull { it.name in DIRECTIONS }?.name

    fun rtpmap(): Map<String, String> =
        values("rtpmap")
            .mapNotNull { raw ->
                val idx = raw.indexOf(' ')
                if (idx <= 0) null else raw.substring(0, idx) to raw.substring(idx + 1)
            }.toMap()
}

data class SdpDocument(
    val session: SdpSession,
    val media: MutableList<SdpMedia>,
)

data class SignaledLine(
    val browserMids: List<String>,
    val role: LineRole,
)

data class SignaledOffer(
    val sdp: String,
    val lines: List<SignaledLine>,
)

data class RemoteOffer(
    val browserSdp: String,
    val lines: List<SignaledLine>,
)

private val DIRECTIONS = setOf("sendrecv", "sendonly", "recvonly", "inactive")

/**
 * Bidirectional SDP translator between standard WebRTC SDP and Microsoft Teams
 * `application/sdp-ngc-1.0`, ported from `rusty-teams/crates/calling/src/{sdp,candidates}.rs`.
 */
object NgcSdpTranslator {
    private const val TEAMS_RED_PAYLOAD = "97"
    private const val SIGNALED_PORT = "1234"
    private const val SIGNALED_PROTO = "RTP/SAVP"
    private const val SESSION_BANDWIDTH = "CT:4000"
    private const val PLACEHOLDER_CANDIDATE = "1755259772 1 UDP 2122197247 10.10.10.10 1234 typ host"
    private const val PLACEHOLDER_CANDIDATE_TAIL = " 1234 typ host"
    private const val PLACEHOLDER_CONNECTION = "IN IP4 10.10.10.10"
    private const val BROWSER_PORT = "9"
    private const val BROWSER_PROTO = "UDP/TLS/RTP/SAVPF"
    private const val BROWSER_CONNECTION = "IN IP4 0.0.0.0"
    private const val BROWSER_RTCP = "9 IN IP4 0.0.0.0"
    private const val BROWSER_DATA_PROTO = "UDP/DTLS/SCTP"
    private const val BROWSER_DATA_FORMAT = "webrtc-datachannel"
    private const val SCTP_PORT = "5000"
    private const val SCTP_MAX_MESSAGE_SIZE = "262144"
    private const val SSRC_RANGE_SIZE = 100L
    private const val LAYERS_ALLOCATION = "http://www.webrtc.org/experiments/rtp-hdrext/video-layers-allocation00"
    private const val NOT_ADVERTISED_SUFFIX = "-non-advertised"

    private val BACKSLASHED_EXTENSIONS =
        setOf(
            "http://www.webrtc.org/experiments/rtp-hdrext/abs-send-time",
            "http://www.ietf.org/id/draft-holmer-rmcat-transport-wide-cc-extensions-01",
        )
    private val DROPPED_EXTENSIONS = setOf("http://www.webrtc.org/experiments/rtp-hdrext/playout-delay")
    private val OFFERED_VIDEO_CODECS = setOf("h264", "av1")
    private val TEAMS_ONLY_ATTRIBUTES =
        setOf("x-multi-stream", "x-signaling-fb", "x-ssrc-range", "x-source-streamid", "x-data-protocol", "label")
    private val TRANSPORT_ATTRIBUTES = listOf("setup", "ice-ufrag", "ice-pwd", "fingerprint", "ice-options")
    private val ANSWER_TRANSPORT_ATTRIBUTES = listOf("setup", "ice-ufrag", "ice-pwd", "fingerprint")

    private val OPUS_SEND_QUALITY =
        listOf(
            "maxaveragebitrate" to "40000",
            "maxplaybackrate" to "48000",
            "useinbandfec" to "1",
        )
    private val OPUS_RECEIVE_FULLBAND =
        listOf(
            "maxplaybackrate" to "48000",
            "sprop-maxcapturerate" to "48000",
        )

    private fun randomSsrc(): Long = (Random.nextLong(1_000_000L, 2_000_000_000L) and 0x7FFFFFFFL)

    /**
     * Renumbers WebRTC's audio RED payload (63) to Teams' expected payload type 97
     * BEFORE calling setLocalDescription on the PeerConnection.
     */
    fun withTeamsRedPayload(sdp: String): String {
        val newline = if ("\r\n" in sdp) "\r\n" else "\n"
        val lines = sdp.split(newline).toMutableList()
        if (lines.any { it.startsWith("a=rtpmap:$TEAMS_RED_PAYLOAD ") }) return sdp
        val start = lines.indexOfFirst { it.startsWith("m=audio ") }
        if (start < 0) return sdp
        val end =
            (start + 1 until lines.size)
                .firstOrNull { lines[it].startsWith("m=") }
                ?: lines.size
        val redPayload =
            (start until end)
                .firstNotNullOfOrNull { idx ->
                    val line = lines[idx]
                    if (!line.startsWith("a=rtpmap:")) return@firstNotNullOfOrNull null
                    val rest = line.removePrefix("a=rtpmap:")
                    val sp = rest.indexOf(' ')
                    if (sp <= 0) return@firstNotNullOfOrNull null
                    val pt = rest.substring(0, sp)
                    val enc = rest.substring(sp + 1)
                    if (enc.equals("red/48000/2", ignoreCase = true)) pt else null
                } ?: return sdp

        val mParts = lines[start].split(' ').mapIndexed { i, part -> if (i >= 3 && part == redPayload) TEAMS_RED_PAYLOAD else part }
        lines[start] = mParts.joinToString(" ")
        for (idx in (start + 1) until end) {
            for (prefix in listOf("a=rtpmap:", "a=fmtp:", "a=rtcp-fb:")) {
                val target = "$prefix$redPayload "
                if (lines[idx].startsWith(target)) {
                    lines[idx] = "$prefix$TEAMS_RED_PAYLOAD ${lines[idx].removePrefix(target)}"
                }
            }
        }
        return lines.joinToString(newline)
    }

    fun parse(text: String): SdpDocument {
        val session = SdpSession()
        val media = mutableListOf<SdpMedia>()
        for (raw in text.split('\n')) {
            val line = raw.trimEnd('\r')
            if (line.isEmpty()) continue
            val eq = line.indexOf('=')
            require(eq > 0) { "SDP line without '=': $line" }
            val kind = line.substring(0, eq)
            val value = line.substring(eq + 1)
            if (kind == "m") {
                val parts = value.split(' ')
                require(parts.size >= 3) { "Short m-line: $line" }
                media +=
                    SdpMedia(
                        kind = parts[0],
                        port = parts[1],
                        proto = parts[2],
                        formats = parts.drop(3).toMutableList(),
                    )
                continue
            }
            val current = media.lastOrNull()
            if (current == null) {
                when (kind) {
                    "v" -> session.version = value
                    "o" -> session.origin = value
                    "s" -> session.name = value
                    "c" -> session.connection = value
                    "b" -> session.bandwidths += value
                    "t" -> session.timing = value
                    "a" -> session.attributes += parseAttribute(value)
                }
            } else {
                when (kind) {
                    "c" -> current.connection = value
                    "b" -> current.bandwidths += value
                    "a" -> current.attributes += parseAttribute(value)
                }
            }
        }
        return SdpDocument(session, media)
    }

    private fun parseAttribute(raw: String): SdpAttribute {
        val colon = raw.indexOf(':')
        return if (colon >= 0) {
            SdpAttribute(raw.substring(0, colon), raw.substring(colon + 1))
        } else {
            SdpAttribute(raw, null)
        }
    }

    fun write(doc: SdpDocument): String {
        val lines = mutableListOf<String>()
        val s = doc.session
        lines += "v=${s.version}"
        lines += "o=${s.origin}"
        lines += "s=${s.name}"
        s.connection?.let { lines += "c=$it" }
        s.bandwidths.forEach { lines += "b=$it" }
        lines += "t=${s.timing}"
        s.attributes.sortedBy { sessionRank(it.name) }.forEach { lines += it.render() }

        for (m in doc.media) {
            val header = listOf(m.kind, m.port, m.proto) + m.formats
            lines += "m=${header.joinToString(" ")}"
            m.connection?.let { lines += "c=$it" }
            m.bandwidths.forEach { lines += "b=$it" }
            m.attributes.sortedBy { mediaRank(it.name) }.forEach { lines += it.render() }
        }
        return lines.joinToString("\r\n") + "\r\n"
    }

    fun toTeamsOffer(
        browserSdp: String,
        screenShareMids: Set<String> = emptySet(),
        ssrcGenerator: () -> Long = ::randomSsrc,
    ): SignaledOffer {
        val browser = parse(browserSdp)
        browser.media.forEach(::keepOfferedVideoCodecs)
        return signal(browser, screenShareMids, ssrcGenerator)
    }

    fun toTeamsAnswer(
        browserAnswerSdp: String,
        remote: RemoteOffer,
        ssrcGenerator: () -> Long = ::randomSsrc,
    ): SignaledOffer {
        val screenMids =
            remote.lines
                .filter { it.role == LineRole.SCREEN_SHARE }
                .flatMap { it.browserMids }
                .toSet()
        val browser = parse(browserAnswerSdp)
        return signal(browser, screenMids, ssrcGenerator)
    }

    /** Extracts `mid -> x-source-streamid` from a Teams SDP answer for `applyChannelParameters` subscriptions. */
    fun extractStreamIds(
        teamsSdp: String,
        offer: SignaledOffer,
    ): Map<String, Long> {
        val doc = parse(teamsSdp)
        val out = LinkedHashMap<String, Long>()
        doc.media.zip(offer.lines).forEach { (media, line) ->
            val streamId = media.value("x-source-streamid")?.trim()?.toLongOrNull() ?: return@forEach
            val mid = line.browserMids.lastOrNull() ?: media.mid() ?: return@forEach
            out[mid] = streamId
        }
        return out
    }

    private fun keepOfferedVideoCodecs(media: SdpMedia) {
        if (media.kind != "video" || media.port == "0") return
        val rtpmap = media.rtpmap()

        fun codec(pt: String): String? = rtpmap[pt]?.substringBefore('/')?.lowercase()
        val primary = media.formats.filter { codec(it) in OFFERED_VIDEO_CODECS }.toSet()
        if (primary.isEmpty()) return
        val apt =
            media
                .values("fmtp")
                .mapNotNull { value ->
                    val sp = value.indexOf(' ')
                    if (sp <= 0) return@mapNotNull null
                    val pt = value.substring(0, sp)
                    val repaired =
                        value
                            .substring(sp + 1)
                            .split(';')
                            .firstNotNullOfOrNull { p -> p.trim().takeIf { it.startsWith("apt=") }?.removePrefix("apt=") }
                    if (repaired != null) pt to repaired else null
                }.toMap()
        val kept =
            media.formats
                .filter { pt ->
                    pt in primary || (codec(pt) == "rtx" && apt[pt] in primary)
                }.toSet()
        media.formats.retainAll(kept)
        media.attributes.retainAll { attr ->
            when (attr.name) {
                "rtpmap", "fmtp", "rtcp-fb" -> {
                    val pt = attr.value?.substringBefore(' ')
                    pt == null || pt == "*" || pt in kept
                }
                else -> true
            }
        }
    }

    private fun signal(
        browser: SdpDocument,
        screenShareMids: Set<String>,
        ssrcGenerator: () -> Long,
    ): SignaledOffer {
        val cname =
            browser.media
                .asSequence()
                .flatMap { it.values("ssrc").asSequence() }
                .firstNotNullOfOrNull { v ->
                    val idx = v.indexOf(" cname:")
                    if (idx >= 0) v.substring(idx + 7) else null
                } ?: "%08x%08x".format(ssrcGenerator(), ssrcGenerator())

        val lines = mutableListOf<SignaledLine>()
        val signaledMedia = mutableListOf<SdpMedia>()
        for (source in browser.media) {
            val mid = source.mid().orEmpty()
            val role =
                when {
                    source.kind == "audio" -> LineRole.MAIN_AUDIO
                    source.kind == "application" -> LineRole.DATA
                    mid in screenShareMids -> LineRole.SCREEN_SHARE
                    else -> LineRole.MAIN_VIDEO
                }
            val isFirst = signaledMedia.isEmpty()
            val signaled =
                when {
                    source.port == "0" -> signalRejectedLine(source, role)
                    role == LineRole.DATA -> signalDataLine(source, ssrcGenerator)
                    else -> signalRtpLine(source, role, cname, isFirst, ssrcGenerator)
                }
            signaledMedia += signaled
            lines += SignaledLine(browserMids = listOf(mid), role = role)
        }

        val session =
            browser.session.copy(
                bandwidths = mutableListOf(SESSION_BANDWIDTH),
                attributes =
                    browser.session.attributes
                        .map { attr ->
                            when {
                                attr.name == "msid-semantic" -> SdpAttribute("msid-semantic", " WMS *")
                                attr.name == "group" && attr.value?.startsWith("BUNDLE") == true -> {
                                    val activeMids = signaledMedia.filter { it.port != "0" }.mapNotNull { it.mid() }
                                    SdpAttribute("group", "BUNDLE ${activeMids.joinToString(" ")}")
                                }
                                else -> attr
                            }
                        }.toMutableList(),
            )
        return SignaledOffer(sdp = write(SdpDocument(session, signaledMedia)), lines = lines)
    }

    private fun signalRejectedLine(
        source: SdpMedia,
        role: LineRole,
    ): SdpMedia =
        SdpMedia(
            kind = if (role == LineRole.DATA) "x-data" else source.kind,
            port = "0",
            proto = SIGNALED_PROTO,
            formats = source.formats.toMutableList(),
            connection = PLACEHOLDER_CONNECTION,
            attributes =
                mutableListOf(
                    SdpAttribute("mid", source.mid().orEmpty()),
                    SdpAttribute("inactive", null),
                    SdpAttribute("label", role.label),
                ),
        )

    private fun signalDataLine(
        source: SdpMedia,
        ssrcGenerator: () -> Long,
    ): SdpMedia {
        val ssrc = ssrcGenerator()
        val attrs =
            mutableListOf(
                SdpAttribute("x-data-protocol", "sctp"),
                SdpAttribute("x-ssrc-range", "$ssrc-$ssrc"),
                SdpAttribute("rtpmap", "127 x-data/90000"),
                SdpAttribute("rtpmap", "126 rtx/90000"),
                SdpAttribute("fmtp", "126 apt=127"),
                SdpAttribute("sendrecv", null),
                SdpAttribute("rtcp-mux", null),
                SdpAttribute("label", LineRole.DATA.label),
            )
        attrs.addAll(source.attributes)
        return SdpMedia(
            kind = "x-data",
            port = SIGNALED_PORT,
            proto = SIGNALED_PROTO,
            formats = mutableListOf("127", "126"),
            connection = PLACEHOLDER_CONNECTION,
            attributes = attrs,
        )
    }

    private fun signalRtpLine(
        source: SdpMedia,
        role: LineRole,
        cname: String,
        carriesCandidate: Boolean,
        ssrcGenerator: () -> Long,
    ): SdpMedia {
        val rtpmap = source.rtpmap()
        val mid = source.mid().orEmpty()
        val attrs = mutableListOf<SdpAttribute>()
        attrs +=
            SdpAttribute(
                "x-signaling-fb",
                if (role == LineRole.MAIN_AUDIO) "* x-message app recv:dsh" else "* x-message app send:src recv:src,vc",
            )

        val browserSsrcs = source.values("ssrc").mapNotNull { it.substringBefore(' ').toLongOrNull() }
        val receiveOnly = source.direction() == "recvonly"
        val range: Pair<Long, Long>
        val ssrcLines: List<SdpAttribute>
        val copyGroups: Boolean
        when {
            browserSsrcs.isNotEmpty() -> {
                val first = browserSsrcs.first()
                range = first to first
                ssrcLines = source.values("ssrc").map { SdpAttribute("ssrc", rewriteSsrcMsid(it, mid)) }
                copyGroups = true
            }
            receiveOnly && role != LineRole.MAIN_AUDIO -> {
                range = 1L to 1L
                ssrcLines = listOf(SdpAttribute("ssrc", "1 cname:$cname"))
                copyGroups = false
            }
            else -> {
                val base = ssrcGenerator()
                range = base to base
                ssrcLines = listOf(SdpAttribute("ssrc", "$base cname:$cname"))
                copyGroups = false
            }
        }
        attrs += SdpAttribute("x-ssrc-range", "${range.first}-${range.second}")

        val isVideo = source.kind == "video"
        val fmtpList = mutableListOf<Pair<Int, SdpAttribute>>()
        for (attr in source.attributes) {
            val v = attr.value.orEmpty()
            when (attr.name) {
                "ssrc", "ssrc-group", "rid", "simulcast", "rtcp-xr", "rtcp-fb", "candidate", "end-of-candidates" -> Unit
                "rtpmap" -> attrs += SdpAttribute("rtpmap", signalRtpmap(v))
                "fmtp" -> {
                    val pt = v.substringBefore(' ')
                    val pos = source.formats.indexOf(pt).let { if (it < 0) Int.MAX_VALUE else it }
                    val isOpus = rtpmap[pt]?.lowercase()?.startsWith("opus/") == true
                    val cleaned =
                        when {
                            isVideo -> withoutFmtpParameter(v.replace(";sps-pps-idr-in-keyframe=1", ""), "x-google-start-bitrate")
                            isOpus -> withFmtpParameters(v, OPUS_RECEIVE_FULLBAND)
                            else -> v
                        }
                    fmtpList += pos to SdpAttribute("fmtp", cleaned)
                }
                "rtcp" -> attrs += SdpAttribute("rtcp", SIGNALED_PORT)
                "extmap" -> signalExtmap(v)?.let { attrs += SdpAttribute("extmap", it) }
                else -> attrs += attr
            }
        }
        fmtpList.sortedBy { it.first }.forEach { attrs += it.second }
        attrs.addAll(source.attributes.filter { it.name == "rtcp-fb" })
        if (carriesCandidate) {
            attrs += SdpAttribute("candidate", PLACEHOLDER_CANDIDATE)
        }
        attrs.addAll(ssrcLines)
        if (copyGroups) {
            attrs.addAll(source.attributes.filter { it.name == "ssrc-group" })
        }
        attrs += SdpAttribute("label", role.label)
        if (!source.has("rtcp-mux")) {
            attrs += SdpAttribute("rtcp-mux", null)
        }
        return SdpMedia(
            kind = source.kind,
            port = SIGNALED_PORT,
            proto = SIGNALED_PROTO,
            formats = source.formats.toMutableList(),
            connection = PLACEHOLDER_CONNECTION,
            bandwidths = source.bandwidths.toMutableList(),
            attributes = attrs,
        )
    }

    /** Translates a Teams SDP answer back into standard WebRTC SDP matching [browserOfferSdp]. */
    fun toBrowserAnswer(
        teamsSdp: String,
        offer: SignaledOffer,
        browserOfferSdp: String,
    ): String {
        val answer = parse(teamsSdp)
        val browserOffer = parse(browserOfferSdp)
        require(answer.media.size == offer.lines.size) {
            "Answer has ${answer.media.size} m-lines, offer signaled ${offer.lines.size}"
        }
        val offeredByMid = browserOffer.media.mapNotNull { m -> m.mid()?.let { it to m } }.toMap()
        val media = mutableListOf<SdpMedia>()
        answer.media.zip(offer.lines).forEachIndexed { index, (teamsLine, signaled) ->
            signaled.browserMids.forEachIndexed { streamIdx, browserMid ->
                val offeredLine =
                    offeredByMid[browserMid]
                        ?: throw IllegalArgumentException("Offer has no mid $browserMid")
                val section =
                    if (signaled.role == LineRole.DATA) {
                        browserDataLine(teamsLine, offeredLine, answer.session)
                    } else {
                        browserRtpLine(
                            teamsLine = teamsLine,
                            offered = offeredLine,
                            role = signaled.role,
                            streamIndex = streamIdx.toLong(),
                            carriesCandidates = index == 0,
                            session = answer.session,
                        )
                    }
                media += section
            }
        }
        val sessionAttrs =
            answer.session.attributes
                .filter { it.name.startsWith("x-") }
                .toMutableList()
        sessionAttrs += SdpAttribute("extmap-allow-mixed", null)
        sessionAttrs += SdpAttribute("msid-semantic", " WMS *")
        sessionAttrs += SdpAttribute("group", bundleGroup(media))
        val session = answer.session.copy(attributes = sessionAttrs)
        return write(SdpDocument(session, media))
    }

    /** Translates an incoming Teams SDP offer into standard WebRTC SDP. */
    fun fromTeamsOffer(teamsSdp: String): RemoteOffer {
        val teams = parse(teamsSdp)
        val media = mutableListOf<SdpMedia>()
        val lines = mutableListOf<SignaledLine>()
        teams.media.forEachIndexed { index, source ->
            val role = roleOfTeamsLine(source)
            val mid = source.mid() ?: index.toString()
            val converted =
                if (role == LineRole.DATA) {
                    browserDataFromTeams(source, mid, teams.session)
                } else {
                    browserRtpFromTeams(
                        source = source,
                        mid = mid,
                        role = role,
                        carriesCandidate = index == 0,
                        session = teams.session,
                    )
                }
            media += converted
            lines += SignaledLine(browserMids = listOf(mid), role = role)
        }
        val sessionAttrs =
            teams.session.attributes
                .filter { it.name == "extmap-allow-mixed" || it.name == "msid-semantic" }
                .toMutableList()
        sessionAttrs += SdpAttribute("group", bundleGroup(media))
        val session =
            teams.session.copy(
                connection = null,
                bandwidths = mutableListOf(),
                attributes = sessionAttrs,
            )
        return RemoteOffer(browserSdp = write(SdpDocument(session, media)), lines = lines)
    }

    /** Replaces placeholder transport/candidates in a Teams SDP with gathered WebRTC ICE candidates. */
    fun withCandidates(
        teamsSdp: String,
        browserCandidates: List<String>,
        isOffer: Boolean,
    ): String {
        val doc = parse(teamsSdp)
        val ufrag = doc.media.firstOrNull()?.value("ice-ufrag")
        val converted =
            browserCandidates
                .filter { cand ->
                    val candUfrag = candidateUfrag(cand)
                    ufrag == null || candUfrag == null || candUfrag == ufrag
                }.mapNotNull(::teamsCandidate)
        val defaultAddr = defaultAddress(converted) ?: return teamsSdp
        val conn = if (':' in defaultAddr.first) "IN IP6 ${defaultAddr.first}" else "IN IP4 ${defaultAddr.first}"
        if (doc.session.connection != null) {
            doc.session.connection = conn
        }
        for (m in doc.media) {
            if (m.port == "0") continue
            m.port = defaultAddr.second
            m.connection = conn
            val carried = m.attributes.any { it.name == "candidate" }
            val next = mutableListOf<SdpAttribute>()
            for (attr in m.attributes) {
                when (attr.name) {
                    "candidate" -> Unit
                    "rtcp" -> if (isOffer) next += SdpAttribute("rtcp", defaultAddr.second)
                    else -> next += attr
                }
            }
            if (carried) {
                val pos = next.indexOfFirst { it.name == "ssrc" || it.name == "label" }.let { if (it < 0) next.size else it }
                converted.forEachIndexed { idx, c -> next.add(pos + idx, SdpAttribute("candidate", c)) }
            }
            m.attributes.clear()
            m.attributes.addAll(next)
        }
        return write(doc)
    }

    fun teamsCandidate(browser: String): String? {
        val line = browser.trim().removePrefix("a=").removePrefix("candidate:")
        val tokens = line.split(Regex("\\s+"))
        if (tokens.size < 8 || tokens[6] != "typ") return null
        val foundation = tokens[0]
        val component = tokens[1]
        val protoRaw = tokens[2].lowercase()
        val priority = tokens[3]
        val address = tokens[4]
        val port = tokens[5]
        val kind = tokens[7]
        if (address.endsWith(".local")) return null

        val related = mutableListOf<String>()
        var tcpType: String? = null
        var i = 8
        while (i + 1 < tokens.size) {
            when (tokens[i]) {
                "raddr", "rport" -> related += "${tokens[i]} ${tokens[i + 1]}"
                "tcptype" -> tcpType = tokens[i + 1]
            }
            i += 2
        }
        val transport =
            when {
                protoRaw == "udp" -> "UDP"
                protoRaw == "tcp" && tcpType == "active" -> "TCP-ACT"
                protoRaw == "tcp" && tcpType == "passive" -> "TCP-PASS"
                protoRaw == "tcp" && tcpType == "so" -> "TCP-SO"
                else -> return null
            }
        val base = "$foundation $component $transport $priority $address $port typ $kind"
        return if (related.isEmpty()) base else "$base ${related.joinToString(" ")}"
    }

    fun browserCandidate(value: String): String {
        val parts = value.split(' ').toMutableList()
        val mturnIdx = parts.indexOf("MTURNID")
        if (mturnIdx >= 0) {
            parts.subList(mturnIdx, parts.size).clear()
        }
        val tcpType =
            when (parts.getOrNull(2)?.lowercase()) {
                "tcp-pass" -> "passive"
                "tcp-act" -> "active"
                "tcp-so" -> "so"
                else -> null
            }
        if (tcpType != null) parts[2] = "tcp"
        val base = parts.joinToString(" ")
        return if (tcpType != null) "$base tcptype $tcpType" else base
    }

    // ─── Internal helpers ────────────────────────────────────────────

    private fun browserRtpLine(
        teamsLine: SdpMedia,
        offered: SdpMedia,
        role: LineRole,
        streamIndex: Long,
        carriesCandidates: Boolean,
        session: SdpSession,
    ): SdpMedia {
        val offeredCodecs =
            offered
                .rtpmap()
                .values
                .mapNotNull { enc ->
                    val slash = enc.indexOf('/')
                    if (slash <= 0) null else enc.substring(0, slash).lowercase() to enc.substring(slash + 1)
                }.toMap()
        val answerRtpmap = teamsLine.rtpmap()
        val kept =
            teamsLine.formats.filter { pt ->
                answerRtpmap[pt]?.substringBefore('/')?.lowercase() in offeredCodecs
            }
        val keptSet = kept.toSet()

        fun codecPayload(codec: String): String? = kept.firstOrNull { pt -> answerRtpmap[pt]?.lowercase()?.startsWith("$codec/") == true }

        val attrs = mutableListOf<SdpAttribute>()
        teamsLine.values("x-source-streamid").forEach { attrs += SdpAttribute("x-source-streamid", it) }
        for (v in teamsLine.values("rtpmap")) {
            val pt = v.substringBefore(' ')
            if (pt !in keptSet) continue
            val enc = answerRtpmap[pt].orEmpty()
            val name = enc.substringBefore('/')
            val offeredRest = offeredCodecs[name.lowercase()]
            val rewritten = if (offeredRest != null && name.equals("red", ignoreCase = true)) "$pt red/$offeredRest" else v
            attrs += SdpAttribute("rtpmap", rewritten)
        }
        val fmtpPayloads = mutableSetOf<String>()
        for (v in teamsLine.values("fmtp")) {
            val pt = v.substringBefore(' ')
            if (pt !in keptSet) continue
            val cleaned = v.split(';').filterNot { it.startsWith("rtx-time=") }.joinToString(";")
            val isOpus = codecPayload("opus") == pt
            fmtpPayloads += pt
            attrs += SdpAttribute("fmtp", if (isOpus) withFmtpParameters(cleaned, OPUS_SEND_QUALITY) else cleaned)
        }
        codecPayload("opus")?.takeIf { it !in fmtpPayloads }?.let { opusPt ->
            attrs += SdpAttribute("fmtp", withFmtpParameters("$opusPt usedtx=1", OPUS_SEND_QUALITY))
        }
        val redPt = codecPayload("red")
        val opusPt = codecPayload("opus")
        if (redPt != null && opusPt != null && redPt !in fmtpPayloads) {
            attrs += SdpAttribute("fmtp", "$redPt $opusPt/$opusPt")
        }
        teamsLine.values("rtcp").forEach { attrs += SdpAttribute("rtcp", it) }
        val answerFb = teamsLine.values("rtcp-fb").filterNot { "x-message" in it }
        if (answerFb.isEmpty() && !teamsLine.has("rtcp-fb")) {
            offered.values("rtcp-fb").filter { it.substringBefore(' ') in keptSet }.forEach { attrs += SdpAttribute("rtcp-fb", it) }
        } else {
            answerFb.forEach { attrs += SdpAttribute("rtcp-fb", it) }
        }
        teamsLine.values("extmap").forEach {
            attrs += SdpAttribute("extmap", it.replace('\\', '/').replace(NOT_ADVERTISED_SUFFIX, ""))
        }
        attrs.addAll(transportAttributes(teamsLine, session, ANSWER_TRANSPORT_ATTRIBUTES))
        attrs += SdpAttribute("mid", offered.mid().orEmpty())
        teamsLine.values("ptime").forEach { attrs += SdpAttribute("ptime", it) }
        teamsLine.direction()?.let { attrs += SdpAttribute(it, null) }
        if (carriesCandidates) {
            (teamsLine.values("candidate") + teamsLine.values("x-candidate-ipv6")).forEach {
                attrs += SdpAttribute("candidate", browserCandidate(it))
            }
        }
        attrs.addAll(streamSsrcAttributes(teamsLine, streamIndex, role))
        attrs += SdpAttribute("rtcp-mux", null)
        if (teamsLine.has("rtcp-rsize")) attrs += SdpAttribute("rtcp-rsize", null)

        val formats = if (kept.isEmpty() && teamsLine.port == "0") offered.formats.take(1) else kept
        return SdpMedia(
            kind = offered.kind,
            port = teamsLine.port,
            proto = offered.proto,
            formats = formats.toMutableList(),
            connection = teamsLine.connection ?: session.connection,
            bandwidths = teamsLine.bandwidths.toMutableList(),
            attributes = attrs,
        )
    }

    private fun browserDataLine(
        teamsLine: SdpMedia,
        offered: SdpMedia,
        session: SdpSession,
    ): SdpMedia {
        val attrs = mutableListOf<SdpAttribute>()
        teamsLine.values("x-source-streamid").forEach { attrs += SdpAttribute("x-source-streamid", it) }
        attrs.addAll(transportAttributes(teamsLine, session, ANSWER_TRANSPORT_ATTRIBUTES))
        attrs += SdpAttribute("mid", offered.mid().orEmpty())
        offered.values("sctp-port").forEach { attrs += SdpAttribute("sctp-port", it) }
        return SdpMedia(
            kind = offered.kind,
            port = teamsLine.port,
            proto = offered.proto,
            formats = offered.formats.toMutableList(),
            connection = teamsLine.connection ?: session.connection,
            attributes = attrs,
        )
    }

    private fun browserDataFromTeams(
        source: SdpMedia,
        mid: String,
        session: SdpSession,
    ): SdpMedia {
        val attrs = transportAttributes(source, session, TRANSPORT_ATTRIBUTES).toMutableList()
        attrs += SdpAttribute("mid", mid)
        attrs += SdpAttribute("sctp-port", SCTP_PORT)
        attrs += SdpAttribute("max-message-size", SCTP_MAX_MESSAGE_SIZE)
        return SdpMedia(
            kind = "application",
            port = BROWSER_PORT,
            proto = BROWSER_DATA_PROTO,
            formats = mutableListOf(BROWSER_DATA_FORMAT),
            connection = BROWSER_CONNECTION,
            attributes = attrs,
        )
    }

    private fun browserRtpFromTeams(
        source: SdpMedia,
        mid: String,
        role: LineRole,
        carriesCandidate: Boolean,
        session: SdpSession,
    ): SdpMedia {
        val rtpmap = source.rtpmap()
        val attrs = mutableListOf<SdpAttribute>()
        val expandedFb = mutableListOf<SdpAttribute>()
        var signalsSsrc = false
        val ssrcGroups = mutableListOf<SdpAttribute>()

        for (attr in source.attributes) {
            val v = attr.value.orEmpty()
            when {
                attr.name in TEAMS_ONLY_ATTRIBUTES -> Unit
                attr.name == "x-candidate-ipv6" -> if (carriesCandidate) attrs += SdpAttribute("candidate", browserCandidate(v))
                attr.name.startsWith("x-") -> Unit
                attr.name == "mid" || attr.name == "rtcp-mux" -> Unit
                attr.name in TRANSPORT_ATTRIBUTES -> Unit
                attr.name == "candidate" -> {
                    if (carriesCandidate && PLACEHOLDER_CANDIDATE_TAIL !in v) {
                        attrs += SdpAttribute("candidate", browserCandidate(v))
                    }
                }
                attr.name == "ssrc" -> {
                    if ("fake_attribute" !in v && !v.startsWith("1 ")) {
                        signalsSsrc = true
                        attrs += attr
                    }
                }
                attr.name == "ssrc-group" -> ssrcGroups += attr
                attr.name == "rtcp" -> attrs += SdpAttribute("rtcp", BROWSER_RTCP)
                attr.name == "rtpmap" -> attrs += SdpAttribute("rtpmap", browserRtpmap(v))
                attr.name == "extmap" -> attrs += SdpAttribute("extmap", v.replace('\\', '/').replace(NOT_ADVERTISED_SUFFIX, ""))
                attr.name == "rtcp-fb" -> {
                    if (v.startsWith("* ")) {
                        val kind = v.removePrefix("* ")
                        source.formats
                            .filterNot { pt -> rtpmap[pt]?.startsWith("rtx/") == true }
                            .forEach { pt -> expandedFb += SdpAttribute("rtcp-fb", "$pt $kind") }
                    } else {
                        attrs += attr
                    }
                }
                else -> attrs += attr
            }
        }
        attrs.addAll(expandedFb)
        attrs.addAll(transportAttributes(source, session, TRANSPORT_ATTRIBUTES))
        attrs += SdpAttribute("mid", mid)
        if (signalsSsrc) {
            attrs.addAll(ssrcGroups)
        } else {
            attrs.addAll(streamSsrcAttributes(source, 0L, role))
        }
        attrs += SdpAttribute("rtcp-mux", null)
        return SdpMedia(
            kind = source.kind,
            port = if (source.port == "0") "0" else BROWSER_PORT,
            proto = BROWSER_PROTO,
            formats = source.formats.toMutableList(),
            connection = BROWSER_CONNECTION,
            attributes = attrs,
        )
    }

    private fun transportAttributes(
        line: SdpMedia,
        session: SdpSession,
        names: List<String>,
    ): List<SdpAttribute> =
        names.mapNotNull { name ->
            line.attributes.firstOrNull { it.name == name }
                ?: session.attributes.firstOrNull { it.name == name }
        }

    private fun streamSsrcAttributes(
        teamsLine: SdpMedia,
        streamIndex: Long,
        role: LineRole,
    ): List<SdpAttribute> {
        val offset = streamIndex * SSRC_RANGE_SIZE
        val fid = teamsLine.value("ssrc-group")?.takeIf { it.startsWith("FID ") }?.removePrefix("FID ")
        val primary: Long?
        val rtx: Long?
        if (fid != null) {
            val parts = fid.split(' ').mapNotNull { it.toLongOrNull() }
            primary = parts.getOrNull(0)?.plus(offset)
            rtx = parts.getOrNull(1)?.plus(offset)
        } else {
            primary =
                teamsLine
                    .value("x-ssrc-range")
                    ?.substringBefore('-')
                    ?.toLongOrNull()
                    ?.plus(offset)
            rtx = null
        }
        if (primary == null) return emptyList()
        val stream = "${role.streamPrefix}-$primary"
        val out = mutableListOf<SdpAttribute>()
        for (ssrc in listOfNotNull(primary, rtx)) {
            out += SdpAttribute("ssrc", "$ssrc cname:teams$primary")
            out += SdpAttribute("ssrc", "$ssrc msid:$stream $stream")
        }
        if (rtx != null) out += SdpAttribute("ssrc-group", "FID $primary $rtx")
        return out
    }

    private fun bundleGroup(media: List<SdpMedia>): String {
        val mids = media.filter { it.port != "0" }.mapNotNull { it.mid() }
        return "BUNDLE ${mids.joinToString(" ")}"
    }

    private fun roleOfTeamsLine(line: SdpMedia): LineRole =
        when (line.value("label")) {
            "main-audio" -> LineRole.MAIN_AUDIO
            "main-video" -> LineRole.MAIN_VIDEO
            "applicationsharing-video" -> LineRole.SCREEN_SHARE
            "data" -> LineRole.DATA
            else ->
                when (line.kind) {
                    "audio" -> LineRole.MAIN_AUDIO
                    "x-data", "application" -> LineRole.DATA
                    else -> LineRole.MAIN_VIDEO
                }
        }

    private fun rewriteSsrcMsid(
        value: String,
        mid: String,
    ): String {
        val idx = value.indexOf(" msid:")
        if (idx < 0) return value
        val ssrc = value.substring(0, idx)
        val stream = value.substring(idx + 6).substringBefore(' ').ifEmpty { "-" }
        return "$ssrc msid:$stream $mid"
    }

    private fun signalRtpmap(value: String): String {
        val sp = value.indexOf(' ')
        if (sp <= 0) return value
        val pt = value.substring(0, sp)
        val enc = value.substring(sp + 1)
        return if (enc.equals("red/48000/2", ignoreCase = true)) "$pt RED/8000" else value
    }

    private fun browserRtpmap(value: String): String {
        val sp = value.indexOf(' ')
        if (sp <= 0) return value
        val pt = value.substring(0, sp)
        val enc = value.substring(sp + 1)
        return if (enc.equals("red/8000", ignoreCase = true)) "$pt red/48000/2" else value
    }

    private fun signalExtmap(value: String): String? {
        val sp = value.indexOf(' ')
        if (sp <= 0) return null
        val id = value.substring(0, sp)
        val uri = value.substring(sp + 1)
        return when {
            uri in DROPPED_EXTENSIONS -> null
            uri in BACKSLASHED_EXTENSIONS -> "$id ${uri.replace('/', '\\')}"
            uri == LAYERS_ALLOCATION -> "$id $uri$NOT_ADVERTISED_SUFFIX"
            else -> value
        }
    }

    private fun withoutFmtpParameter(
        fmtp: String,
        name: String,
    ): String {
        val sp = fmtp.indexOf(' ')
        if (sp <= 0) return fmtp
        val pt = fmtp.substring(0, sp)
        val kept = fmtp.substring(sp + 1).split(';').filter { it.substringBefore('=') != name }
        return "$pt ${kept.joinToString(";")}"
    }

    private fun withFmtpParameters(
        fmtp: String,
        parameters: List<Pair<String, String>>,
    ): String {
        var value = fmtp
        for ((name, setting) in parameters) {
            val exists = value.split(' ', ';').any { it.substringBefore('=') == name }
            if (exists) continue
            val sep =
                if (value.endsWith(' ')) {
                    ""
                } else if (' ' in value) {
                    ";"
                } else {
                    " "
                }
            value = "$value$sep$name=$setting"
        }
        return value
    }

    private fun candidateUfrag(browser: String): String? {
        val tokens = browser.split(Regex("\\s+"))
        val idx = tokens.indexOf("ufrag")
        return if (idx >= 0 && idx + 1 < tokens.size) tokens[idx + 1] else null
    }

    private fun defaultAddress(candidates: List<String>): Pair<String, String>? =
        candidates
            .mapNotNull { cand ->
                val t = cand.split(Regex("\\s+"))
                if (t.size < 8 || t[1] != "1") return@mapNotNull null
                val protoRank = if (t[2] == "UDP") 0 else 1
                val kindRank =
                    when (t[7]) {
                        "relay" -> 0
                        "srflx" -> 1
                        else -> 2
                    }
                Triple(protoRank * 10 + kindRank, t[4], t[5])
            }.minByOrNull { it.first }
            ?.let { it.second to it.third }

    private fun sessionRank(name: String): Int =
        when (name) {
            "x-mediabw" -> 0
            "extmap-allow-mixed" -> 1
            "msid-semantic" -> 2
            "group" -> 3
            else -> 99
        }

    private fun mediaRank(name: String): Int =
        when (name) {
            "x-multi-stream" -> 0
            "x-data-protocol" -> 1
            "x-signaling-fb" -> 2
            "x-ssrc-range" -> 3
            "x-source-streamid" -> 4
            "rtpmap" -> 10
            "fmtp" -> 11
            "rtcp" -> 12
            "rtcp-fb" -> 13
            "extmap" -> 14
            "extmap-allow-mixed" -> 15
            "setup" -> 16
            "mid" -> 17
            "msid" -> 18
            "ptime" -> 19
            "maxptime" -> 20
            "sendrecv", "sendonly", "recvonly", "inactive" -> 21
            "ice-ufrag" -> 22
            "ice-pwd" -> 23
            "fingerprint" -> 24
            "candidate" -> 25
            "end-of-candidates" -> 26
            "ice-options" -> 27
            "ssrc" -> 28
            "ssrc-group" -> 29
            "rtcp-mux" -> 30
            "rtcp-rsize" -> 31
            "rid" -> 32
            "simulcast" -> 33
            "label" -> 34
            "sctp-port" -> 35
            "max-message-size" -> 36
            else -> 99
        }
}
