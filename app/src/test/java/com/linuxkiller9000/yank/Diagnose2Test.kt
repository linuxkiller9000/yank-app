package com.linuxkiller9000.yank

import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe

class Diagnose2Test {
    @Test
    fun soundcloudFull() {
        Sources.init()
        val url = "https://soundcloud.com/forss/flickermood"
        val ex = NewPipe.getServiceByUrl(url).getStreamExtractor(url)
        ex.fetchPage()
        val first = ex.audioStreams.first()
        println("FULLURL=${first.url}")
        println("ID=${first.id} formatId=${first.formatId} itag=${first.itagItem}")
        val reply = Net.get(first.url!!, mapOf("User-Agent" to Net.MOBILE_UA, "Range" to "bytes=0-2047"), 20000)
        println("STATUS=${reply.code} len=${reply.body.length}")
        println("BODYHEAD=" + reply.body.take(300).replace("\n", "\\n"))
        val target = java.io.File.createTempFile("sc", ".bin")
        val n = runCatching { Net.download(first.url!!, mapOf("User-Agent" to Net.MOBILE_UA), target, { _, _ -> }) }.getOrElse { -1L }
        println("DOWNLOADED=$n bytes head=" + target.readBytes().take(16).joinToString(" ") { b -> "%02x".format(b) })
    }
}
