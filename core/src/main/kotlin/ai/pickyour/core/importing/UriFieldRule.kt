package ai.pickyour.core.importing

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * Why a uri value was refused. A reason names the rule that fired and never carries the value, so a
 * caller cannot learn from a refusal which part of a value it got right.
 */
enum class UriRuleRejection {
    MALFORMED, DISALLOWED_SCHEME, EMBEDDED_CREDENTIALS, PROHIBITED_DESTINATION;

    /** One fixed sentence per reason, with no fragment of the refused value. */
    fun message(): String = when (this) {
        MALFORMED -> "value is not a well-formed absolute uri"
        DISALLOWED_SCHEME -> "value does not use the https scheme"
        EMBEDDED_CREDENTIALS -> "value carries credentials in its authority"
        PROHIBITED_DESTINATION -> "value names a destination this client refuses"
    }
}

sealed interface UriRuleDecision {
    /** The value is usable as metadata. Carrying it authorizes no fetch, opening or redirect. */
    class Accepted internal constructor(val uri: URI) : UriRuleDecision {
        // A uri can carry a private query parameter; rendering it must not disclose that.
        override fun toString(): String = "UriRuleDecision.Accepted"
    }

    data class Refused(val reason: UriRuleRejection) : UriRuleDecision
}

/**
 * The rule the client applies to a uri field value it accepts or presents: scheme, embedded
 * credentials and destination. A pure check over one string: no DNS, no socket, no redirect, no
 * WebView, no Android intent and no App Link association. This is not the allowlisted navigation
 * boundary of this repository, and it is not a second allowlist: a value this rule accepts is still
 * only metadata a caller may present, never permission to open it.
 *
 * The prohibited destination list is a code-local constant of the standard special-use literals,
 * decided without resolving any name. Its exact membership is provisory until accepted
 * architecture and measured load name their own; the list lives in one place so it can be replaced
 * in one edit.
 */
class UriFieldRule(
    private val maxUriChars: Int = MAX_URI_CHARS,
    private val prohibitedNames: Set<String> = PROHIBITED_NAMES,
) {
    init {
        require(maxUriChars in 1..65_536)
        // A name is a whole host name, so a dotted name is the ordinary case; the guard refuses
        // only names that cannot be one.
        require(prohibitedNames.none { name ->
            name.isBlank() ||
                name.any { char -> char.code !in 33..126 } ||
                name.startsWith('.') || name.endsWith('.') || name.contains("..")
        })
    }

    fun inspect(raw: String): UriRuleDecision {
        // Refuse ambiguous display and control characters before parsing, as the repository's
        // other uri readers do. A raw value is ASCII; anything else must already be percent-encoded.
        if (raw.length > maxUriChars || raw.isEmpty() ||
            raw.any { it.code !in 33..126 || it == '\\' }) return UriRuleDecision.Refused(UriRuleRejection.MALFORMED)
        val uri = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            // The parser's refusal is not the last word: a literal address it will not register is
            // still a broken destination, and that is the more useful refusal to name.
            return UriRuleDecision.Refused(
                if (prohibitedLiteralInText(raw)) UriRuleRejection.PROHIBITED_DESTINATION
                else UriRuleRejection.MALFORMED,
            )
        }
        if (uri.isOpaque || !uri.scheme.equals("https", ignoreCase = true)) {
            return UriRuleDecision.Refused(UriRuleRejection.DISALLOWED_SCHEME)
        }
        val authority = uri.rawAuthority
        // Only an authority component can carry credentials: an @ in a path, query, fragment or
        // opaque value is outside this boundary, exactly as the repository's existing authority
        // check records. The authority text decides it, not the parsed userinfo alone, because
        // java.net.URI registers some userinfo-shaped authorities as registry authorities, where
        // rawUserInfo is null and the raw authority still carries the @.
        if (authority != null && authority.contains('@')) {
            return UriRuleDecision.Refused(UriRuleRejection.EMBEDDED_CREDENTIALS)
        }
        // A percent-encoded authority delimiter or an absent authority is a parser disagreement,
        // not a destination.
        if (authority == null || authority.contains('%')) {
            return UriRuleDecision.Refused(UriRuleRejection.MALFORMED)
        }
        val host = hostOf(uri)
        if (host == null) {
            // A host the parser will not register is asked of the text, because a literal address
            // with an out-of-range octet names a destination even when the parser declines to read it.
            return UriRuleDecision.Refused(
                if (prohibitedLiteralInText(raw)) UriRuleRejection.PROHIBITED_DESTINATION
                else UriRuleRejection.MALFORMED,
            )
        }
        // A name's absolute form ends in one dot, so the question is asked of the name under it:
        // "example.com." is an ordinary name a person may mean, and "localhost." is still
        // localhost. The refusal always names the rule that fired, never a leftover spelling.
        val name = host.removeSuffix(".")
        if (name in prohibitedNames || isProhibitedLiteral(host)) {
            return UriRuleDecision.Refused(UriRuleRejection.PROHIBITED_DESTINATION)
        }
        return UriRuleDecision.Accepted(uri)
    }

    private fun hostOf(uri: URI): String? {
        val host = uri.host ?: return null
        return host.lowercase(Locale.ROOT).removeSurrounding("[", "]")
    }

    /** The authority text of a raw value, read without the parser. */
    private fun literalAuthorityOf(raw: String): String? {
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd < 0) return null
        var rest = raw.substring(schemeEnd + 3)
        // The boundary of the authority comes first: an @ in a path, query or fragment is never
        // userinfo, exactly as this repository's own authority check records.
        val boundary = rest.indexOfFirst { char -> char == '/' || char == '?' || char == '#' }
        if (boundary >= 0) rest = rest.substring(0, boundary)
        val at = rest.lastIndexOf('@')
        if (at >= 0) rest = rest.substring(at + 1)
        return rest.ifEmpty { null }
    }

    private fun prohibitedLiteralInText(raw: String): Boolean {
        val literal = literalAuthorityOf(raw) ?: return false
        return isProhibitedLiteral(literal)
    }

    /**
     * Literal special-use blocks, decided from the text of the host: no name is ever resolved, so a
     * public name pointing at a private address is out of this rule's question.
     */
    private fun isProhibitedLiteral(host: String): Boolean {
        // A trailing dot is a name's absolute form and never a host of its own: one is stripped
        // and the question is asked of what is left, so "example.com." is an ordinary name while
        // "localhost." and "127.0.0.1." still name what they spell without it. A second dot is
        // not a host a value can carry, so it is refused rather than read.
        val named = host.removeSuffix(".")
        if (named.endsWith('.')) return true
        if (named.isEmpty()) return true // a host that is only its own dot names no destination
        // The brackets of a literal are decoration: the text of it decides, wherever it came from.
        val bare = named.lowercase(Locale.ROOT).removeSurrounding("[", "]")
        val dotted = bare.split('.')
        if (dotted.size == 4 && dotted.all { part -> part.isNotEmpty() && part.all { char -> char in '0'..'9' } }) {
            // Four all-digit labels is a broken literal address, never a name a person means, and
            // the address is read in decimal here. A label of any length is read: leading zeros
            // are stripped first, so 10.0.0.00001 is 10.0.0.1 and 0010.0.0.1 is 10.0.0.1.
            if (refusedLiteral(dotted.map { part -> paddedOctet(part, 10) ?: return true })) return true
            // A label with a leading zero is also an octal octet to an old resolver, so a host
            // with one is read a second way, label by label (a label without a leading zero stays
            // decimal): 012.0.0.1 is decimal 12.0.0.1 and octal 10.0.0.1. A reading that is not a
            // number, such as an octal 8 or 9, is skipped. Either reading refusing is
            // enough, because a value is refused whenever one reader could reach a destination
            // this client refuses. Nothing accepted today becomes refused by a reading that agrees.
            if (dotted.any { part -> part.length > 1 && part[0] == '0' }) {
                val octal = dotted.map { part ->
                    paddedOctet(part, if (part.length > 1 && part[0] == '0') 8 else 10)
                }
                if (octal.all { value -> value != null } && refusedLiteral(octal.filterNotNull())) {
                    return true
                }
            }
            return false
        }
        // A numeric host that is not four decimal labels is a shorthand spelling of a literal
        // address: 127.1, 2130706433, 0177.0.0.1 and 0x7f.0.0.1 all name loopback. The spelling is
        // decoded and the same family question is asked of it, so the answer cannot depend on
        // whether a parser registered the host or read it as a registry name.
        val quad = numericShorthand(bare)
        if (quad == bare) return true // a shorthand whose own octets are out of range
        if (quad != null) return isProhibitedLiteral(quad)
        // A single colon is a port separator and never a literal: the name under it is asked the
        // question again without the port, so "example.invalid:9443" is the name it was before
        // this file ever read the text of an authority.
        val addressed = if (bare.count { char -> char == ':' } == 1) bare.substringBeforeLast(':') else bare
        if (addressed != bare) return isProhibitedLiteral(addressed)
        if (!addressed.contains(':')) return false
        // An IPv6 literal is asked the question of the address it decodes to, never of the text
        // it was written in: "::1", "0:0:0:0:0:0:0:1" and "::ffff:127.0.0.1" are three spellings
        // of the same loopback. A literal that does not decode to exactly eight groups is a
        // spelling this client cannot read, and it is refused rather than guessed at.
        val groups = ipv6Groups(bare) ?: return true
        if (groups.all { group -> group == 0 }) return true // the unspecified address
        if (groups.subList(0, 6).all { group -> group == 0 } && groups[6] == 0 && groups[7] == 1) {
            return true // loopback
        }
        when (groups[0]) {
            in 0xfc00..0xfdff, // unique-local
            in 0xfe80..0xfebf, // link-local
            in 0xff00..0xffff, // multicast
            -> return true
        }
        // An IPv4-mapped, IPv4-translated or IPv4-compatible address names the same place as the
        // IPv4 address in its last 32 bits, so that address is asked the same question.
        val embedded = embeddedIpv4(groups) ?: return false
        // When the address carries its IPv4 in the low 32 bits, a dotted tail is that same address
        // written out, so the tail is asked the question as it is written too: the quad decoder
        // reads a leading-zero label in decimal, while a resolver reads it in octal, so
        // "::ffff:012.0.0.1" names 10.0.0.1 there. A tail on any other address is bits of a public
        // value rather than a destination of its own, so the spelling never decides the answer.
        if (embedded.inLowQuad) {
            val dottedTail = bare.substringAfterLast(':')
            if (dottedTail.contains('.') && isProhibitedLiteral(dottedTail)) return true
        }
        return isProhibitedLiteral(embedded.address)
    }

    /**
     * True when a decoded dotted quad names a destination this client refuses. An octet above 255
     * is a broken literal address rather than a name, so it is refused with the rest.
     */
    private fun refusedLiteral(octets: List<Int>): Boolean {
        if (octets.any { octet -> octet > 255 }) return true
        return when (octets[0]) {
            0 -> true // "this host"
            10 -> true // private-use
            100 -> octets[1] in 64..127 // carrier-grade translation
            127 -> true // loopback
            169 -> octets[1] == 254 // link-local
            172 -> octets[1] in 16..31 // private-use
            192 -> octets[1] == 168 // private-use
            // 224.0.0.0/4, 240.0.0.0/4 and 255.255.255.255 are addresses this process may name,
            // not destinations a client's value may carry. The list remains provisory: an
            // accepted architecture and measured load can move this arm, in one edit.
            in 224..255 -> true
            else -> false
        }
    }

    /**
     * The eight 16-bit groups an IPv6 literal spells, or null when the text is not one. An "::"
     * (at most one) stands for the run of zero groups that pads the address to eight; a group is
     * one to four hexadecimal digits; and a dotted-quad tail counts as the two groups it spells.
     */
    private fun ipv6Groups(bare: String): List<Int>? {
        if (bare.isEmpty()) return null
        val halves = bare.split("::")
        if (halves.size > 2) return null
        val head = groupsOf(halves[0]) ?: return null
        val tail = groupsOf(if (halves.size == 2) halves[1] else null) ?: return null
        val spelled = head.size + tail.size
        val zeroRun = if (halves.size == 2) 8 - spelled else 0
        // Without an "::" the address must spell all eight groups itself; with one, the zero run
        // it stands for must be at least one group.
        if (spelled > 8 || zeroRun < 0 || (halves.size == 2 && zeroRun == 0)) return null
        if (halves.size == 1 && spelled != 8) return null
        return head + List(zeroRun) { 0 } + tail
    }

    /** The groups one side of an address spells, where a dotted tail counts as two groups. */
    private fun groupsOf(side: String?): List<Int>? {
        if (side == null || side.isEmpty()) return emptyList()
        val labels = side.split(':')
        val groups = ArrayList<Int>(labels.size + 1)
        labels.forEachIndexed { index, label ->
            if (label.isEmpty()) return null
            if (label.contains('.')) {
                // Only the last group of an address may be a dotted quad: a dotted label
                // anywhere else is a spelling this client cannot read.
                if (index != labels.lastIndex) return null
                val quad = dottedGroups(label) ?: return null
                groups.add(quad.first)
                groups.add(quad.second)
            } else {
                if (label.length > 4 || label.any { char -> char !in '0'..'9' && char !in 'a'..'f' }) {
                    return null
                }
                groups.add(label.toInt(16))
            }
        }
        return groups
    }

    /** The two 16-bit groups a dotted-quad tail spells, or null when it is not one. */
    private fun dottedGroups(text: String): Pair<Int, Int>? {
        val labels = text.split('.')
        if (labels.size != 4 || labels.any { part ->
                part.isEmpty() || part.length > 3 || part.any { char -> char !in '0'..'9' }
            }) {
            return null
        }
        val octets = labels.map { part -> part.toInt() }
        if (octets.any { octet -> octet > 255 }) return null
        return (octets[0] shl 8 or octets[1]) to (octets[2] shl 8 or octets[3])
    }

    /** An embedded IPv4 address, and whether it sits in the low 32 bits of the literal. */
    private data class EmbeddedIpv4(val address: String, val inLowQuad: Boolean)

    /**
     * The dotted IPv4 address an IPv6 address embeds, or null when the address embeds no IPv4.
     * Five spellings are read, and each asks the IPv4 question of the address it names: the
     * IPv4-mapped form (::ffff:a.b.c.d, groups zero but for 0xffff), the IPv4-translated form
     * (::ffff:0:a.b.c.d), the deprecated IPv4-compatible form (::a.b.c.d), the NAT64 form
     * (64:ff9b::a.b.c.d) and the 6to4 form (2002:AABB:CCDD::/48). The flag says where the
     * address sits: the first four carry it in the low 32 bits, which is also what a dotted tail
     * spells, and 6to4 carries it in the two groups after its prefix. Teredo is not read: its
     * client address is obfuscated with a XOR, so the text does not name the IPv4 and this rule
     * decides from the text alone.
     */
    private fun embeddedIpv4(groups: List<Int>): EmbeddedIpv4? {
        if (groups.size != 8) return null
        val mapped = groups.subList(0, 5).all { group -> group == 0 } && groups[5] == 0xffff
        val translated = groups.subList(0, 4).all { group -> group == 0 } &&
            groups[4] == 0xffff && groups[5] == 0
        val compatible = groups.subList(0, 6).all { group -> group == 0 }
        val nat64 = groups[0] == 0x0064 && groups[1] == 0xff9b &&
            groups.subList(2, 6).all { group -> group == 0 }
        val lowQuadForm = mapped || translated || compatible || nat64
        val sixToFour = groups[0] == 0x2002
        if (!lowQuadForm && !sixToFour) return null
        val low = if (sixToFour && !lowQuadForm) {
            groups[1].toLong() shl 16 or groups[2].toLong()
        } else {
            groups[6].toLong() shl 16 or groups[7].toLong()
        }
        val address = listOf(
            low ushr 24, low shr 16 and 0xffL, low shr 8 and 0xffL, low and 0xffL,
        ).joinToString(".") { part -> part.toInt().toString() }
        return EmbeddedIpv4(address, lowQuadForm)
    }

    /**
     * The dotted quad a numeric host spells, or null when the host is not a numeric address.
     * One label is the whole address written as one number, and an old resolver reads it in
     * decimal, in hexadecimal after a 0x or 0X prefix it strips, or in octal after a leading
     * zero (2130706433, 0x7f000001 and 017700000001 are the same loopback). A shorter dotted
     * form has its missing octets in the middle and the last label at the low end, exactly as a
     * resolver reads it, so 127.1 is loopback and not 127.1.0.0. Four decimal labels are the
     * caller's own branch and never come here.
     */
    private fun numericShorthand(host: String): String? {
        if (host.isEmpty() || host.contains(':')) return null
        val labels = host.split('.')
        if (labels.any { label -> label.isEmpty() }) return null
        if (labels.size == 1) {
            // One label is the whole address written as one number. toLongOrNull does not read a
            // radix prefix, so "0x7f000001" and "0X7F000001" are stripped first; a leading zero
            // is octal to an old resolver, so 017700000001 is read the same way it is written.
            val label = labels[0]
            val hex = label.startsWith("0x", ignoreCase = true)
            val digits = if (hex) label.substring(2) else label
            val radix = when {
                hex -> 16
                label.length > 1 && label[0] == '0' -> 8
                else -> 10
            }
            val value = digits.toLongOrNull(radix) ?: return null
            if (value > 0xffffffffL) return null
            return listOf(value ushr 24, value shr 16 and 0xffL, value shr 8 and 0xffL, value and 0xffL)
                .joinToString(".") { part -> part.toInt().toString() }
        }
        val octets = labels.map { label -> literalOctet(label) ?: return null }
        val padded = when (labels.size) {
            2 -> listOf(octets[0], 0, 0, octets[1])
            3 -> listOf(octets[0], octets[1], 0, octets[2])
            4 -> octets
            else -> return null
        }
        return padded.joinToString(".")
    }

    /**
     * The octet one all-digit label spells in [radix] once its leading zeros are stripped, so a
     * zero-padded label is read as the number it spells. A label that spells more than three
     * digits is out of range and answers 256, which every caller refuses; a digit the radix does
     * not have (a 9 in octal) answers null, because that reading is not a number.
     */
    private fun paddedOctet(part: String, radix: Int): Int? {
        val digits = part.trimStart('0')
        if (digits.isEmpty()) return 0
        if (digits.length > 3) return 256
        return digits.toIntOrNull(radix)
    }

    /** The octet one dotted label spells in decimal, octal or hexadecimal, or null for a name. */
    private fun literalOctet(part: String): Int? {
        if (part.length > 4) return null
        val hex = part.length > 1 && part.startsWith("0x")
        val octal = part.length > 1 && part[0] == '0'
        val text = if (hex) part.substring(2) else if (octal) part.substring(1) else part
        return text.toIntOrNull(if (hex) 16 else if (octal) 8 else 10)
    }

    companion object {
        /** The same bound this repository already uses for a preview component uri. */
        const val MAX_URI_CHARS = 4096

        /** Names that never leave the client as a destination, with no resolution involved. */
        val PROHIBITED_NAMES: Set<String> = setOf("localhost", "ip6-localhost", "ip6-loopback")
    }
}