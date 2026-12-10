package com.linuxkiller9000.yank

import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.stream.DeliveryMethod

/** Throwaway diagnostic: prints what the extractor actually sees, so failures are visible. */
class DiagnoseTest {

    @Test
    fun youtube() {
        Sources.init()
        try {
            val service = NewPipe.getServiceByUrl("https://www.youtube.com/watch?v=aqz-KE-bpKQ")
            val extractor = service.getStreamExtractor("https://www.youtube.com/watch?v=aqz-KE-bpKQ")
            extractor.fetchPage()
            println("YT name=${extractor.name} len=${extractor.length}")
            println("YT videoOnly=" + extractor.videoOnlyStreams.take(8).map { "${it.height}p ${it.codec} ${it.deliveryMethod} ${it.format} url=${it.url?.take(60)}" })
            println("YT audio=" + extractor.audioStreams.take(8).map { "${it.codec} ${it.deliveryMethod} ${it.format} kbps=${it.averageBitrate} url=${it.url?.take(60)}" })
            println("YT muxed=" + extractor.videoStreams.take(4).map { "${it.height}p ${it.codec} ${it.deliveryMethod} ${it.format}" })
        } catch (t: Throwable) {
            println("YT FAILED: ${t.javaClass.name}: ${t.message}")
            t.printStackTrace()
        }
    }

    @Test
    fun soundcloud() {
        Sources.init()
        try {
            val url = "https://soundcloud.com/forss/flickermood"
            val service = NewPipe.getServiceByUrl(url)
            val extractor = service.getStreamExtractor(url)
            extractor.fetchPage()
            println("SC name=${extractor.name} len=${extractor.length}")
            val audio = extractor.audioStreams
            println("SC audio count=${audio.size}")
            audio.take(12).forEach {
                println("  SC ${it.format} ${it.deliveryMethod} codec=${it.codec} kbps=${it.averageBitrate} isUrl=${it.isUrl} url=${it.url?.take(80)} manifest=${it.manifestUrl?.take(80)}")
            }
            println("SC hls=${extractor.hlsUrl?.take(120)}")
            println("SC video=${extractor.videoStreams.size} videoOnly=${extractor.videoOnlyStreams.size}")
        } catch (t: Throwable) {
            println("SC FAILED: ${t.javaClass.name}: ${t.message}")
            t.printStackTrace()
        }
    }

    @Test
    fun deliveryMethods() {
        println("methods=" + DeliveryMethod.values().joinToString())
    }
}
