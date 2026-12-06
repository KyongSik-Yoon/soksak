package com.voicerewriter

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of [PcLink] that decide what is sent and where; the daemon's side is `daemon/`. */
class PcLinkTest {
    private val paired = Settings(pcHost = "100.68.1.2", pcCode = "abcde-fgh23")

    @Test fun `nothing is sent by default or without an address and a code`() {
        assertEquals(PcLink.OFF, PcLink.mode(Settings()))
        assertEquals(PcLink.OFF, PcLink.mode(Settings(pcSend = PcLink.BOTH)))
        assertEquals(PcLink.OFF, PcLink.mode(Settings(pcSend = PcLink.BOTH, pcHost = "100.68.1.2")))
        assertEquals(PcLink.OFF, PcLink.mode(Settings(pcSend = PcLink.PC_ONLY, pcCode = "ABCDEFGH23")))
        assertEquals(PcLink.OFF, PcLink.mode(Settings(pcSend = PcLink.BOTH, pcHost = "h", pcCode = " - ")))
        assertEquals(PcLink.OFF, PcLink.mode(paired))
        assertFalse(PcLink.configured(Settings()))
    }

    @Test fun `a paired phone sends in the mode it was set to`() {
        assertTrue(PcLink.configured(paired))
        assertEquals(PcLink.BOTH, PcLink.mode(paired.copy(pcSend = PcLink.BOTH)))
        assertEquals(PcLink.PC_ONLY, PcLink.mode(paired.copy(pcSend = PcLink.PC_ONLY)))
        assertEquals(PcLink.OFF, PcLink.mode(paired.copy(pcSend = "something else")))
    }

    @Test fun `the menu cycles through every mode`() {
        assertEquals(PcLink.BOTH, PcLink.next(PcLink.OFF))
        assertEquals(PcLink.PC_ONLY, PcLink.next(PcLink.BOTH))
        assertEquals(PcLink.OFF, PcLink.next(PcLink.PC_ONLY))
    }

    @Test fun `the request carries the code and the byte length`() {
        val text = "GitLab에 MR 올려줘."
        val expected = "SOKSAK/1 ABCDEFGH23 ${text.toByteArray().size}\n$text".toByteArray()
        assertArrayEquals(expected, PcLink.request("abcde-fgh23", text, type = false))
        assertArrayEquals("SOKSAK/1 ABCDEFGH23 0\n".toByteArray(), PcLink.request(" ABCDE FGH23 ", "", type = false))
        // The same bytes daemon/src/lib.rs spells out in its own test.
        assertArrayEquals("SOKSAK/1 ABCDEFGH23 2\nhi".toByteArray(), PcLink.request("ABCDEFGH23", "hi", type = false))
        assertArrayEquals("SOKSAK/1 ABCDEFGH23 2 type\nhi".toByteArray(), PcLink.request("ABCDEFGH23", "hi", type = true))
        assertArrayEquals("SOKSAK/1 ABCDEFGH23 2 type enter\nhi".toByteArray(), PcLink.request("ABCDEFGH23", "hi", type = true, enter = true))
        // type 없이 enter만 true인 경우에는 enter 플래그를 보내지 않는다.
        assertArrayEquals("SOKSAK/1 ABCDEFGH23 2\nhi".toByteArray(), PcLink.request("ABCDEFGH23", "hi", type = false, enter = true))
    }

    @Test fun `addresses with and without a port`() {
        assertEquals("100.68.1.2" to PcLink.DEFAULT_PORT, PcLink.address(" 100.68.1.2 "))
        assertEquals("100.68.1.2" to 5000, PcLink.address("100.68.1.2:5000"))
        assertEquals("my-pc" to PcLink.DEFAULT_PORT, PcLink.address("my-pc"))
        assertEquals("fd7a:115c:a1e0::1" to PcLink.DEFAULT_PORT, PcLink.address("fd7a:115c:a1e0::1"))
        assertEquals("fd7a:115c:a1e0::1" to 5000, PcLink.address("[fd7a:115c:a1e0::1]:5000"))
        assertNull(PcLink.address(""))
        assertNull(PcLink.address("100.68.1.2:port"))
        assertNull(PcLink.address("100.68.1.2:0"))
        assertNull(PcLink.address("100.68.1.2:70000"))
        assertNull(PcLink.address("my pc"))
        assertNull(PcLink.address("100.68.1.2\t48620"))
        assertNull(PcLink.address("http://100.64.0.1:48620"))
        assertNull(PcLink.address("https://my-pc"))
        assertNull(PcLink.address("100.64.0.1/path"))
        assertNull(PcLink.address(":5000"))
    }

    @Test fun `replies from the daemon`() {
        assertEquals(PcLink.Outcome(), PcLink.outcome("OK"))
        assertTrue(PcLink.outcome("OK").ok)
        // Typing was asked for and the PC only copied: still delivered.
        assertEquals(PcLink.Outcome(clipboardOnly = true), PcLink.outcome("OK clipboard"))
        assertTrue(PcLink.outcome("OK clipboard").ok)
        // Typing + Enter was asked for and the PC only typed: still delivered.
        assertEquals(PcLink.Outcome(typedOnly = true), PcLink.outcome("OK typed"))
        assertTrue(PcLink.outcome("OK typed").ok)
        assertEquals("PC refused the pairing code", PcLink.outcome("ERR code").error)
        assertEquals("PC could not copy the text", PcLink.outcome("ERR copy").error)
        assertEquals("PC could not type the text", PcLink.outcome("ERR type").error)
        assertEquals("PC could not press Enter", PcLink.outcome("ERR enter").error)
        assertEquals("PC timed out", PcLink.outcome("ERR timeout").error)
        assertEquals("Text is too long for PC", PcLink.outcome("ERR too long").error)
        assertEquals("PC is busy; try again", PcLink.outcome("ERR busy").error)
        assertEquals("Too many wrong codes; wait a moment", PcLink.outcome("ERR rate_limit").error)
        assertEquals("PC rejected the request", PcLink.outcome("ERR header").error)
        assertEquals("PC rejected the request", PcLink.outcome("ERR version").error)
        assertEquals("PC rejected the request", PcLink.outcome("ERR utf-8").error)
        assertEquals("PC could not copy the text", PcLink.outcome("ERR wl-copy").error)
        assertEquals("PC not reachable", PcLink.outcome(null).error)
    }

    /** A stand-in daemon: takes one request, answers [reply], and hands back what it received. */
    private fun fakeDaemon(reply: String): Pair<Int, java.util.concurrent.Future<String>> {
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
        val got = java.util.concurrent.Executors.newSingleThreadExecutor().submit<String> {
            server.use { it.accept().use { so ->
                val input = so.getInputStream()
                val header = StringBuilder()
                while (true) { val b = input.read(); if (b < 0 || b == '\n'.code) break; header.append(b.toChar()) }
                val body = input.readNBytes(header.toString().split(' ')[2].toInt())
                so.getOutputStream().apply { write(reply.toByteArray()); flush() }
                header.toString() + "\n" + String(body)
            } }
        }
        return server.localPort to got
    }

    @Test fun `send delivers the text over a socket and reads the answer`() {
        val (port, got) = fakeDaemon("OK\n")
        val sent = kotlinx.coroutines.runBlocking { PcLink.send("127.0.0.1:$port", "abcde-fgh23", "테스트 text", type = false) }
        assertEquals(PcLink.Outcome(), sent)
        assertEquals("SOKSAK/1 ABCDEFGH23 ${"테스트 text".toByteArray().size}\n테스트 text", got.get())
    }

    @Test fun `asking for typing reaches the daemon and its refusal comes back`() {
        val (port, got) = fakeDaemon("OK clipboard\n")
        val sent = kotlinx.coroutines.runBlocking { PcLink.send("127.0.0.1:$port", "abcde-fgh23", "hi", type = true) }
        assertEquals(PcLink.Outcome(clipboardOnly = true), sent)
        assertEquals("SOKSAK/1 ABCDEFGH23 2 type\nhi", got.get())
    }

    @Test fun `asking for enter reaches the daemon and typed-only reply is parsed`() {
        val (port, got) = fakeDaemon("OK typed\n")
        val sent = kotlinx.coroutines.runBlocking {
            PcLink.send("127.0.0.1:$port", "abcde-fgh23", "hi", type = true, enter = true)
        }
        assertEquals(PcLink.Outcome(typedOnly = true), sent)
        assertEquals("SOKSAK/1 ABCDEFGH23 2 type enter\nhi", got.get())
    }

    @Test fun `timeout closes the active socket so late delivery cannot happen`() {
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
        val closedByClient = java.util.concurrent.Executors.newSingleThreadExecutor().submit<Boolean> {
            server.use { srv ->
                srv.accept().use { so ->
                    so.soTimeout = 2000
                    val input = so.getInputStream()
                    // 헤더와 본문을 읽은 뒤 응답을 보내지 않고 대기 → 클라이언트 타임아웃 시 EOF(-1) 수신 확인
                    val header = StringBuilder()
                    while (true) {
                        val b = input.read()
                        if (b < 0 || b == '\n'.code) break
                        header.append(b.toChar())
                    }
                    input.readNBytes(header.toString().split(' ')[2].toInt())
                    input.read() == -1
                }
            }
        }
        val sent = kotlinx.coroutines.runBlocking {
            PcLink.sendWithTimeouts(
                host = "127.0.0.1:${server.localPort}",
                code = "ABCDEFGH23",
                text = "hi",
                type = false,
                connectMs = 1000,
                replyMs = 5000,
                sendMs = 180L,
            )
        }
        assertEquals("PC not reachable", sent.error)
        assertTrue(closedByClient.get(3, java.util.concurrent.TimeUnit.SECONDS))
    }

    @Test fun `parsePairUri parses valid soksak pair links and rejects invalid ones`() {
        assertEquals(
            PcLink.PairInfo(host = "100.64.0.1:48620", code = "ABCDEFGH23", name = ""),
            PcLink.parsePairUri("soksak://pair?host=100.64.0.1:48620&code=abcde-fgh23"),
        )
        assertEquals(
            PcLink.PairInfo(host = "[fd7a:115c:a1e0::1]:48620", code = "ABCDEFGH23", name = ""),
            PcLink.parsePairUri("soksak://pair?host=[fd7a:115c:a1e0::1]:48620&code=ABCDEFGH23"),
        )
        assertEquals(
            PcLink.PairInfo(host = "100.64.0.2:48620", code = "ABCDEF23", name = "Work Laptop"),
            PcLink.parsePairUri("soksak://pair?host=100.64.0.2%3A48620&code=abcd-ef23&name=Work%20Laptop"),
        )
        assertNull(PcLink.parsePairUri("https://pair?host=100.64.0.1:48620&code=ABCDEFGH23"))
        assertNull(PcLink.parsePairUri("soksak://other?host=100.64.0.1:48620&code=ABCDEFGH23"))
        assertNull(PcLink.parsePairUri("soksak://pair?host=100.64.0.1:48620"))
        assertNull(PcLink.parsePairUri("soksak://pair?code=ABCDEFGH23"))
        assertNull(PcLink.parsePairUri("soksak://pair?host=http://100.64.0.1:48620&code=ABCDEFGH23"))
        assertNull(PcLink.parsePairUri("soksak://pair?host=100.64.0.1:48620&code=---"))
        assertNull(PcLink.parsePairUri("soksak://pair?host=100.64.0.1%ZZ&code=ABCDEFGH23"))
    }

    @Test fun `profiles serialize parse select cycle and stay backwards compatible`() {
        val list = listOf(
            PcProfile(id = "p1", name = "Home", host = "100.64.0.1:48620", code = "abcde-11111", type = true, enter = true),
            PcProfile(id = "p2", name = "Work", host = "100.64.0.2:48620", code = "fghjk-22222", type = false, enter = false),
        )
        val encoded = PcLink.encodeProfiles(list)
        val decoded = PcLink.parseProfiles(encoded)
        assertEquals(2, decoded.size)
        assertEquals(list[0].copy(code = "ABCDE11111"), decoded[0])
        assertEquals(list[1].copy(code = "FGHJK22222"), decoded[1])
        assertEquals(emptyList<PcProfile>(), PcLink.parseProfiles(""))
        assertEquals(emptyList<PcProfile>(), PcLink.parseProfiles("not json"))

        // 프로필 선택 시 하위 호환 단일 필드가 함께 동기화된다.
        val base = Settings(pcSend = PcLink.BOTH, pcProfiles = encoded, pcActiveProfile = "p1")
        val s1 = PcLink.selectProfile(base, "p1")
        assertEquals("100.64.0.1:48620", s1.pcHost)
        assertEquals("ABCDE11111", s1.pcCode)
        assertTrue(s1.pcType)
        assertTrue(s1.pcEnter)

        // 다음 프로필 전환
        val s2 = PcLink.nextProfile(s1)
        assertEquals("p2", s2.pcActiveProfile)
        assertEquals("100.64.0.2:48620", s2.pcHost)
        assertEquals("FGHJK22222", s2.pcCode)
        assertFalse(s2.pcType)
        assertFalse(s2.pcEnter)

        // 다시 순환하면 p1으로 복귀
        assertEquals("p1", PcLink.nextProfile(s2).pcActiveProfile)

        // 활성 프로필 삭제 시 남은 프로필로 자동 전환
        val afterDel = PcLink.deleteProfile(s1, "p1")
        assertEquals(1, PcLink.parseProfiles(afterDel.pcProfiles).size)
        assertEquals("p2", afterDel.pcActiveProfile)
        assertEquals("100.64.0.2:48620", afterDel.pcHost)

        // 기존 단일 PC 설정이 있는 상태에서 새 PC를 딥링크 페어링하면 기존 PC도 프로필로 보존된다.
        val legacy = Settings(pcHost = "100.64.0.10:48620", pcCode = "OLDCD-12345", pcType = true)
        val pairedSecond = PcLink.applyPairInfo(legacy, PcLink.PairInfo("100.64.0.20:48620", "NEWCD67890", "Lab"))
        val migrated = PcLink.parseProfiles(pairedSecond.pcProfiles)
        assertEquals(2, migrated.size)
        assertEquals("100.64.0.20:48620", pairedSecond.pcHost)
        assertEquals("NEWCD67890", pairedSecond.pcCode)
        assertEquals("Lab", PcLink.activeProfile(pairedSecond)?.name)
    }

    @Test fun `a refused code comes back as an error`() {
        val (port, _) = fakeDaemon("ERR code\n")
        val sent = kotlinx.coroutines.runBlocking { PcLink.send("127.0.0.1:$port", "WRONG", "x", type = false) }
        assertEquals("PC refused the pairing code", sent.error)
    }

    /** Against a real soksak-daemon: `SOKSAK_TEST_DAEMON=host:port SOKSAK_TEST_CODE=… ./gradlew …`. */
    @Test fun `send reaches a real daemon when one is given`() {
        val addr = System.getenv("SOKSAK_TEST_DAEMON")
        org.junit.Assume.assumeTrue(addr != null)
        // Asks for typing: the daemon under test must not allow it, so nothing is typed here.
        val sent = kotlinx.coroutines.runBlocking { PcLink.send(addr!!, System.getenv("SOKSAK_TEST_CODE").orEmpty(), "앱에서 보낸 글 — from PcLink.kt", type = true) }
        assertEquals(PcLink.Outcome(clipboardOnly = true), sent)
    }

    @Test fun `readReplyLine enforces byte ceiling and handles CRLF and EOF`() {
        assertEquals("OK", PcLink.readReplyLine("OK\n".byteInputStream()))
        assertEquals("OK clipboard", PcLink.readReplyLine("OK clipboard\r\n".byteInputStream()))
        assertEquals("OK typed", PcLink.readReplyLine("OK typed".byteInputStream()))
        assertNull(PcLink.readReplyLine(ByteArray(0).inputStream()))
        // 응답 길이 상한을 초과하는 개행 없는 스트림은 무제한 읽기 대신 null로 차단한다.
        val oversized = ("A".repeat(PcLink.MAX_REPLY_BYTES + 16) + "\n").byteInputStream()
        assertNull(PcLink.readReplyLine(oversized))
        assertNull(PcLink.readReplyLine("123456789\n".byteInputStream(), maxBytes = 8))
        assertEquals("12345678", PcLink.readReplyLine("12345678\n".byteInputStream(), maxBytes = 8))
    }

    @Test fun `every message shown has a Korean translation`() {
        val shown = PcLink.MODES.map { PcLink.label(it) } + listOf(true, false).map { PcLink.actionLabel(it) } + listOf(
            "PC not reachable",
            "PC refused the pairing code",
            "PC could not copy the text",
            "PC could not type the text",
            "PC could not press Enter",
            "PC timed out",
            "Text is too long for PC",
            "PC is busy; try again",
            "Too many wrong codes; wait a moment",
            "PC rejected the request",
            "PC address is not valid",
        )
        for (s in shown) assertTrue(s, I18n.KO.containsKey(s))
    }
}
