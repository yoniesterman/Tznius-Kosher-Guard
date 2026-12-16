package com.example.vpn

import java.nio.ByteBuffer

data class ParsedDnsPacket(
    val isIpv6: Boolean,
    val ipHeaderLength: Int,
    val sourceIp: ByteArray,
    val destIp: ByteArray,
    val sourcePort: Int,
    val destPort: Int,
    val dnsPayload: ByteArray,
    val queryDomain: String,
    val queryType: Int
)

object DnsPacketCodec {

    private const val PROTOCOL_TCP = 6
    private const val PROTOCOL_UDP = 17
    private const val DNS_PORT = 53

    fun parseDnsUdpPacket(packet: ByteArray, length: Int): ParsedDnsPacket? {
        if (length < 28) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F

        return when (version) {
            4 -> parseIpv4Udp(packet, length)
            6 -> parseIpv6Udp(packet, length)
            else -> null
        }
    }

    /**
     * If Android's DnsResolver probes our local DNS IP over TCP (e.g. port 853 DoT or port 53 TCP),
     * return an immediate TCP RST so Android does not hang waiting for a TCP timeout before using UDP 53.
     */
    fun buildTcpRstIfTcpSyn(packet: ByteArray, length: Int): ByteArray? {
        if (length < 40) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        return when (version) {
            4 -> buildIpv4TcpRst(packet, length)
            6 -> buildIpv6TcpRst(packet, length)
            else -> null
        }
    }

    private fun buildIpv4TcpRst(packet: ByteArray, length: Int): ByteArray? {
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 20) return null
        if ((packet[9].toInt() and 0xFF) != PROTOCOL_TCP) return null

        val flags = packet[ihl + 13].toInt() and 0xFF
        val isRst = (flags and 0x04) != 0
        if (isRst) return null

        val srcIp = packet.copyOfRange(12, 16)
        val dstIp = packet.copyOfRange(16, 20)
        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        val seqNum = ByteBuffer.wrap(packet, ihl + 4, 4).int

        val totalLen = 40
        val out = ByteArray(totalLen)
        val buf = ByteBuffer.wrap(out)

        // IPv4 Header
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort(0.toShort())
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(PROTOCOL_TCP.toByte())
        buf.putShort(0.toShort())
        buf.put(dstIp)
        buf.put(srcIp)

        val ipChecksum = computeChecksum(out, 0, 20)
        out[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        out[11] = (ipChecksum and 0xFF).toByte()

        // TCP Header (RST + ACK)
        buf.putShort(dstPort.toShort())
        buf.putShort(srcPort.toShort())
        buf.putInt(0)
        buf.putInt(seqNum + 1)
        buf.put(0x50.toByte()) // Data offset 5 (20 bytes)
        buf.put(0x14.toByte()) // RST | ACK
        buf.putShort(0.toShort())
        buf.putShort(0.toShort()) // Checksum placeholder
        buf.putShort(0.toShort())

        val tcpChecksum = computeIpv4TransportChecksum(dstIp, srcIp, PROTOCOL_TCP, out, 20, 20)
        out[36] = ((tcpChecksum ushr 8) and 0xFF).toByte()
        out[37] = (tcpChecksum and 0xFF).toByte()
        return out
    }

    private fun buildIpv6TcpRst(packet: ByteArray, length: Int): ByteArray? {
        if (length < 60) return null
        if ((packet[6].toInt() and 0xFF) != PROTOCOL_TCP) return null

        val flags = packet[40 + 13].toInt() and 0xFF
        if ((flags and 0x04) != 0) return null

        val srcIp = packet.copyOfRange(8, 24)
        val dstIp = packet.copyOfRange(24, 40)
        val srcPort = ((packet[40].toInt() and 0xFF) shl 8) or (packet[41].toInt() and 0xFF)
        val dstPort = ((packet[42].toInt() and 0xFF) shl 8) or (packet[43].toInt() and 0xFF)
        val seqNum = ByteBuffer.wrap(packet, 44, 4).int

        val out = ByteArray(60)
        val buf = ByteBuffer.wrap(out)

        buf.putInt(0x60000000)
        buf.putShort(20.toShort())
        buf.put(PROTOCOL_TCP.toByte())
        buf.put(64.toByte())
        buf.put(dstIp)
        buf.put(srcIp)

        buf.putShort(dstPort.toShort())
        buf.putShort(srcPort.toShort())
        buf.putInt(0)
        buf.putInt(seqNum + 1)
        buf.put(0x50.toByte())
        buf.put(0x14.toByte())
        buf.putShort(0.toShort())
        buf.putShort(0.toShort())
        buf.putShort(0.toShort())

        val tcpChecksum = computeIpv6TransportChecksum(dstIp, srcIp, PROTOCOL_TCP, out, 40, 20)
        out[56] = ((tcpChecksum ushr 8) and 0xFF).toByte()
        out[57] = (tcpChecksum and 0xFF).toByte()
        return out
    }

    private fun parseIpv4Udp(packet: ByteArray, length: Int): ParsedDnsPacket? {
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 8) return null
        val protocol = packet[9].toInt() and 0xFF
        if (protocol != PROTOCOL_UDP) return null

        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        if (dstPort != DNS_PORT) return null

        val udpLen = ((packet[ihl + 4].toInt() and 0xFF) shl 8) or (packet[ihl + 5].toInt() and 0xFF)
        val dnsStart = ihl + 8
        val dnsLen = (udpLen - 8).coerceAtMost(length - dnsStart)
        if (dnsLen < 12) return null

        val dnsPayload = packet.copyOfRange(dnsStart, dnsStart + dnsLen)
        val (domain, qType) = extractQueryInfo(dnsPayload) ?: return null

        return ParsedDnsPacket(
            isIpv6 = false,
            ipHeaderLength = ihl,
            sourceIp = packet.copyOfRange(12, 16),
            destIp = packet.copyOfRange(16, 20),
            sourcePort = srcPort,
            destPort = dstPort,
            dnsPayload = dnsPayload,
            queryDomain = domain,
            queryType = qType
        )
    }

    private fun parseIpv6Udp(packet: ByteArray, length: Int): ParsedDnsPacket? {
        if (length < 48) return null
        val nextHeader = packet[6].toInt() and 0xFF
        if (nextHeader != PROTOCOL_UDP) return null

        val ihl = 40
        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        if (dstPort != DNS_PORT) return null

        val udpLen = ((packet[ihl + 4].toInt() and 0xFF) shl 8) or (packet[ihl + 5].toInt() and 0xFF)
        val dnsStart = ihl + 8
        val dnsLen = (udpLen - 8).coerceAtMost(length - dnsStart)
        if (dnsLen < 12) return null

        val dnsPayload = packet.copyOfRange(dnsStart, dnsStart + dnsLen)
        val (domain, qType) = extractQueryInfo(dnsPayload) ?: return null

        return ParsedDnsPacket(
            isIpv6 = true,
            ipHeaderLength = ihl,
            sourceIp = packet.copyOfRange(8, 24),
            destIp = packet.copyOfRange(24, 40),
            sourcePort = srcPort,
            destPort = dstPort,
            dnsPayload = dnsPayload,
            queryDomain = domain,
            queryType = qType
        )
    }

    fun extractQueryDomain(dnsPayload: ByteArray): String? = extractQueryInfo(dnsPayload)?.first

    private fun extractQueryInfo(dnsPayload: ByteArray): Pair<String, Int>? {
        if (dnsPayload.size < 13) return null
        val qdCount = ((dnsPayload[4].toInt() and 0xFF) shl 8) or (dnsPayload[5].toInt() and 0xFF)
        if (qdCount < 1) return null

        var offset = 12
        val labels = mutableListOf<String>()
        while (offset < dnsPayload.size) {
            val len = dnsPayload[offset].toInt() and 0xFF
            if (len == 0) {
                offset++
                break
            }
            if ((len and 0xC0) == 0xC0) {
                offset += 2
                break
            }
            offset++
            if (offset + len > dnsPayload.size) return null
            labels.add(String(dnsPayload, offset, len, Charsets.US_ASCII))
            offset += len
        }
        if (labels.isEmpty()) return null
        val qType = if (offset + 2 <= dnsPayload.size) {
            ((dnsPayload[offset].toInt() and 0xFF) shl 8) or (dnsPayload[offset + 1].toInt() and 0xFF)
        } else {
            1
        }
        return labels.joinToString(".") to qType
    }

    fun buildNxDomainResponse(queryPayload: ByteArray): ByteArray = buildErrorResponse(queryPayload, rcode = 3)

    fun buildServFailResponse(queryPayload: ByteArray): ByteArray = buildErrorResponse(queryPayload, rcode = 2)

    private fun buildErrorResponse(queryPayload: ByteArray, rcode: Int): ByteArray {
        val response = queryPayload.copyOf()
        if (response.size >= 12) {
            val rd = response[2].toInt() and 0x01
            response[2] = (0x80 or rd).toByte()
            response[3] = (0x80 or (rcode and 0x0F)).toByte()
            response[6] = 0
            response[7] = 0
            response[8] = 0
            response[9] = 0
            response[10] = 0
            response[11] = 0
        }
        return response
    }

    fun rewriteTransactionId(cachedDnsResponse: ByteArray, queryPayload: ByteArray): ByteArray {
        val copy = cachedDnsResponse.copyOf()
        if (copy.size >= 2 && queryPayload.size >= 2) {
            copy[0] = queryPayload[0]
            copy[1] = queryPayload[1]
        }
        return copy
    }

    fun buildResponseIpPacket(request: ParsedDnsPacket, dnsResponse: ByteArray): ByteArray {
        return if (request.isIpv6) {
            buildIpv6UdpResponse(request, dnsResponse)
        } else {
            buildIpv4UdpResponse(request, dnsResponse)
        }
    }

    private fun buildIpv4UdpResponse(request: ParsedDnsPacket, dnsResponse: ByteArray): ByteArray {
        val ipHeaderLen = 20
        val udpLen = 8 + dnsResponse.size
        val totalLen = ipHeaderLen + udpLen
        val out = ByteArray(totalLen)
        val buf = ByteBuffer.wrap(out)

        // IPv4 Header (swap source and dest IP)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort(0.toShort())
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(PROTOCOL_UDP.toByte())
        buf.putShort(0.toShort())
        buf.put(request.destIp)
        buf.put(request.sourceIp)

        val ipChecksum = computeChecksum(out, 0, ipHeaderLen)
        out[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        out[11] = (ipChecksum and 0xFF).toByte()

        // UDP Header (swap source and dest ports)
        buf.putShort(request.destPort.toShort())
        buf.putShort(request.sourcePort.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0.toShort())
        buf.put(dnsResponse)

        // Compute proper RFC 768 UDP checksum for strict Pixel/Linux TUN validation
        val udpChecksum = computeIpv4TransportChecksum(
            srcIp = request.destIp,
            dstIp = request.sourceIp,
            protocol = PROTOCOL_UDP,
            packet = out,
            transportOffset = ipHeaderLen,
            transportLen = udpLen
        )
        out[ipHeaderLen + 6] = ((udpChecksum ushr 8) and 0xFF).toByte()
        out[ipHeaderLen + 7] = (udpChecksum and 0xFF).toByte()

        return out
    }

    private fun buildIpv6UdpResponse(request: ParsedDnsPacket, dnsResponse: ByteArray): ByteArray {
        val ipHeaderLen = 40
        val udpLen = 8 + dnsResponse.size
        val out = ByteArray(ipHeaderLen + udpLen)
        val buf = ByteBuffer.wrap(out)

        buf.putInt(0x60000000)
        buf.putShort(udpLen.toShort())
        buf.put(PROTOCOL_UDP.toByte())
        buf.put(64.toByte())
        buf.put(request.destIp)
        buf.put(request.sourceIp)

        buf.putShort(request.destPort.toShort())
        buf.putShort(request.sourcePort.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0.toShort())
        buf.put(dnsResponse)

        val udpChecksum = computeIpv6TransportChecksum(
            srcIp = request.destIp,
            dstIp = request.sourceIp,
            protocol = PROTOCOL_UDP,
            packet = out,
            transportOffset = ipHeaderLen,
            transportLen = udpLen
        )
        out[ipHeaderLen + 6] = ((udpChecksum ushr 8) and 0xFF).toByte()
        out[ipHeaderLen + 7] = (udpChecksum and 0xFF).toByte()

        return out
    }

    private fun computeChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun computeIpv4TransportChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        protocol: Int,
        packet: ByteArray,
        transportOffset: Int,
        transportLen: Int
    ): Int {
        var sum = 0L
        fun addBytes(arr: ByteArray, off: Int, len: Int) {
            var i = off
            while (i + 1 < off + len) {
                sum += ((arr[i].toInt() and 0xFF) shl 8) or (arr[i + 1].toInt() and 0xFF)
                i += 2
            }
            if (i < off + len) {
                sum += (arr[i].toInt() and 0xFF) shl 8
            }
        }
        addBytes(srcIp, 0, 4)
        addBytes(dstIp, 0, 4)
        sum += protocol
        sum += transportLen and 0xFFFF
        addBytes(packet, transportOffset, transportLen)
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val result = (sum.inv() and 0xFFFF).toInt()
        return if (result == 0) 0xFFFF else result
    }

    private fun computeIpv6TransportChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        protocol: Int,
        packet: ByteArray,
        transportOffset: Int,
        transportLen: Int
    ): Int {
        var sum = 0L
        fun addBytes(arr: ByteArray, off: Int, len: Int) {
            var i = off
            while (i + 1 < off + len) {
                sum += ((arr[i].toInt() and 0xFF) shl 8) or (arr[i + 1].toInt() and 0xFF)
                i += 2
            }
            if (i < off + len) {
                sum += (arr[i].toInt() and 0xFF) shl 8
            }
        }
        addBytes(srcIp, 0, 16)
        addBytes(dstIp, 0, 16)
        sum += (transportLen ushr 16) and 0xFFFF
        sum += transportLen and 0xFFFF
        sum += protocol
        addBytes(packet, transportOffset, transportLen)
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val result = (sum.inv() and 0xFFFF).toInt()
        return if (result == 0) 0xFFFF else result
    }
}
