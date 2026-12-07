package com.rasto.assistant

import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class ProbeTest {
    private fun get(url: String): String = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "RASTO/1.0"); c.connectTimeout = 15000; c.readTimeout = 30000
        val code = c.responseCode
        "HTTP $code " + ((if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "")
    } catch (e: Exception) { "EXC ${e.message}" }

    @Test fun models() {
        for (id in listOf("litert-community/Qwen2.5-1.5B-Instruct", "litert-community/Qwen2.5-0.5B-Instruct", "litert-community/Gemma3-1B-IT",
                "litert-community/gemma-3-270m-it", "litert-community/Qwen3-0.6B", "litert-community/Qwen3-1.7B", "litert-community/Phi-4-mini-instruct")) {
            val r = get("https://huggingface.co/api/models/$id?blobs=true")
            val gated = Regex("\"gated\":([^,}]+)").find(r)?.groupValues?.get(1)
            val files = Regex("\\{\"rfilename\":\"([^\"]+\\.(?:task|litertlm))\"(?:,\"blobId\":\"[^\"]*\")?,\"size\":(\\d+)").findAll(r).map { it.groupValues[1] + "=" + (it.groupValues[2].toLong() / 1_000_000) + "MB" }.toList()
            println("MODEL $id :: ${r.take(12)} gated=$gated files=$files")
        }
        val head = URL("https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/README.md").openConnection() as HttpURLConnection
        println("MODEL download-check README: ${head.responseCode}")
    }
}
