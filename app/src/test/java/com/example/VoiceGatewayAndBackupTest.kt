package com.example

import com.example.model.TtsProviderMode
import com.example.services.GatewayResult
import com.example.services.VoiceGatewayClient
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class VoiceGatewayAndBackupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `gateway url validation rejects malformed and insecure urls with explicit unavailable result`() = runBlocking {
        val client = buildClient { request ->
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"token":"tok"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }

        assertEquals(GatewayResult.Unconfigured, client.fetchElevenLabsSttToken("", "en-US"))

        val httpResult = client.fetchElevenLabsSttToken("http://insecure.example.com", "en-US")
        assertTrue(httpResult is GatewayResult.Unavailable)
        assertTrue((httpResult as GatewayResult.Unavailable).message.contains("HTTPS", ignoreCase = true))

        val malformedResult = client.fetchElevenLabsSttToken("not a valid url", "en-US")
        assertTrue(malformedResult is GatewayResult.Unavailable)

        assertFalse(client.isValidSttWebSocketUrl("ws://insecure.example.com/rt"))
        assertFalse(client.isValidSttWebSocketUrl("https://wrong-scheme.example.com"))
        assertFalse(client.isValidSttWebSocketUrl("wss://"))
        assertTrue(client.isValidSttWebSocketUrl("wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=abc"))
    }

    @Test
    fun `stt token endpoint rejects insecure ws or non-wss wsUrl from gateway response`() = runBlocking {
        val insecureClient = buildClient { request ->
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"token":"tok_123","wsUrl":"ws://attacker.example.com/stt"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }

        val rejected = insecureClient.fetchElevenLabsSttToken("https://gw.example.com", "en-US")
        assertTrue(rejected is GatewayResult.Unavailable)
        assertTrue((rejected as GatewayResult.Unavailable).message.contains("wss://", ignoreCase = true))

        val secureClient = buildClient { request ->
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"token":"tok_123","wsUrl":"wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=tok_123"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }

        val accepted = secureClient.fetchElevenLabsSttToken("https://gw.example.com", "en-US")
        assertTrue(accepted is GatewayResult.Success)
        assertEquals(
            "wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=tok_123",
            (accepted as GatewayResult.Success).value.wsUrl
        )
    }

    @Test
    fun `tts endpoint rejects non-audio content type and empty audio without writing target file`() = runBlocking {
        val target = File(tempFolder.newFolder("tts_gw"), "out.mp3")

        val htmlClient = buildClient { request ->
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "text/html; charset=utf-8")
                .body("<html>Captive Portal</html>".toResponseBody("text/html".toMediaType()))
                .build()
        }
        val htmlResult = htmlClient.streamTtsAudioToFile(
            "https://gw.example.com",
            TtsProviderMode.ELEVENLABS,
            "Hello",
            "en-US",
            0.95f,
            target
        )
        assertTrue(htmlResult is GatewayResult.Unavailable)
        assertFalse("Non-audio response must never be written to MP3 file", target.exists())

        val emptyAudioClient = buildClient { request ->
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "audio/mpeg")
                .body(ByteArray(0).toResponseBody("audio/mpeg".toMediaType()))
                .build()
        }
        val emptyResult = emptyAudioClient.streamTtsAudioToFile(
            "https://gw.example.com",
            TtsProviderMode.FISH_AUDIO,
            "Hello",
            "en-US",
            0.95f,
            target
        )
        assertTrue(emptyResult is GatewayResult.Unavailable)
        assertFalse("Empty audio response must not leave an empty MP3 file", target.exists())
    }

    @Test
    fun `tts accepts audio stream with app check header and enforces requireUserAuth contract`() = runBlocking {
        val target = File(tempFolder.newFolder("tts_auth"), "valid.mp3")
        var capturedAppCheck: String? = null
        var capturedAuth: String? = null
        var callCount = 0

        val unauthenticatedClient = buildClient(
            appCheckToken = "app-check-tok",
            idToken = null,
            requireUserAuth = true
        ) { request ->
            callCount++
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
        }
        val authMissing = unauthenticatedClient.streamTtsAudioToFile(
            "https://gw.example.com",
            TtsProviderMode.ELEVENLABS,
            "Hello",
            "en-US",
            0.95f,
            target
        )
        assertTrue(authMissing is GatewayResult.Unavailable)
        assertEquals(0, callCount)

        val authedClient = buildClient(
            appCheckToken = "app-check-tok",
            idToken = "firebase-id-tok",
            requireUserAuth = true
        ) { request ->
            capturedAppCheck = request.header("X-Firebase-AppCheck")
            capturedAuth = request.header("Authorization")
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "audio/mpeg")
                .body(byteArrayOf(0x49, 0x44, 0x33, 0x04).toResponseBody("audio/mpeg".toMediaType()))
                .build()
        }
        val success = authedClient.streamTtsAudioToFile(
            "https://gw.example.com",
            TtsProviderMode.ELEVENLABS,
            "Hello",
            "en-US",
            0.95f,
            target
        )
        assertTrue(success is GatewayResult.Success)
        assertTrue(target.exists() && target.length() == 4L)
        assertEquals("app-check-tok", capturedAppCheck)
        assertEquals("Bearer firebase-id-tok", capturedAuth)
    }

    @Test
    fun `backup rules disable auto backup and exclude Room database and DataStore from cloud and device transfer`() {
        val appMainDir = resolveAppMainDir()
        val manifestFile = File(appMainDir, "AndroidManifest.xml")
        val backupRulesFile = File(appMainDir, "res/xml/backup_rules.xml")
        val dataExtractionFile = File(appMainDir, "res/xml/data_extraction_rules.xml")

        assertTrue(manifestFile.exists())
        assertTrue(backupRulesFile.exists())
        assertTrue(dataExtractionFile.exists())

        val dbf = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val manifestDoc = dbf.newDocumentBuilder().parse(manifestFile)
        val appNode = manifestDoc.getElementsByTagName("application").item(0)
        val allowBackup = appNode.attributes.getNamedItemNS("http://schemas.android.com/apk/res/android", "allowBackup")?.nodeValue
        assertEquals("false", allowBackup)

        val backupDoc = dbf.newDocumentBuilder().parse(backupRulesFile)
        val legacyExcludes = (0 until backupDoc.getElementsByTagName("exclude").length).map { i ->
            val el = backupDoc.getElementsByTagName("exclude").item(i).attributes
            el.getNamedItem("domain")?.nodeValue to el.getNamedItem("path")?.nodeValue
        }
        assertTrue(legacyExcludes.contains("database" to "."))
        assertTrue(legacyExcludes.contains("file" to "."))
        assertTrue(legacyExcludes.contains("sharedpref" to "."))

        val extractionDoc = dbf.newDocumentBuilder().parse(dataExtractionFile)
        val cloudBackupEl = extractionDoc.getElementsByTagName("cloud-backup").item(0)
        val deviceTransferEl = extractionDoc.getElementsByTagName("device-transfer").item(0)
        assertTrue(cloudBackupEl != null)
        assertTrue(deviceTransferEl != null)

        fun excludesIn(parent: org.w3c.dom.Node): Set<Pair<String?, String?>> {
            val children = parent.childNodes
            val out = mutableSetOf<Pair<String?, String?>>()
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n.nodeName == "exclude") {
                    val attrs = n.attributes
                    out.add(attrs.getNamedItem("domain")?.nodeValue to attrs.getNamedItem("path")?.nodeValue)
                }
            }
            return out
        }

        val cloudExcludes = excludesIn(cloudBackupEl)
        val transferExcludes = excludesIn(deviceTransferEl)
        assertTrue(cloudExcludes.contains("database" to "."))
        assertTrue(cloudExcludes.contains("file" to "."))
        assertTrue(transferExcludes.contains("database" to "."))
        assertTrue(transferExcludes.contains("file" to "."))
        assertNull(
            "Default backup policy must not accidentally include sharedpref",
            backupDoc.getElementsByTagName("include").item(0)
        )
    }

    @Test
    fun `fetchElevenLabsVoices sends auth headers, retries once on 401 with forced refresh, and resolves preview urls safely`() = runBlocking {
        val seenTokens = mutableListOf<String?>()
        val seenAppCheck = mutableListOf<String?>()
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                seenTokens += req.header("Authorization")
                seenAppCheck += req.header("X-Firebase-AppCheck")
                if (seenTokens.size == 1) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(401)
                        .message("Unauthorized")
                        .body("""{"error":"expired"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """
                            {
                              "voices": [
                                {"voiceId": "v1", "name": "Asha", "category": "personal", "description": "Warm calm tone", "previewUrl": "/v1/voice/previews/v1.mp3"},
                                {"voice_id": "v2", "name": "Ravi", "preview_url": "http://insecure.example.com/v2.mp3"},
                                {"voiceId": "", "name": "Invalid"}
                              ]
                            }
                            """.trimIndent().toResponseBody("application/json".toMediaType())
                        )
                        .build()
                }
            })
            .build()

        var refreshCount = 0
        val client = VoiceGatewayClient(
            httpClient = okHttp,
            appCheckTokenProvider = { "appcheck-123" },
            idTokenProvider = { "initial-tok" },
            refreshIdTokenProvider = { force ->
                if (force) {
                    refreshCount++
                    "refreshed-tok"
                } else {
                    "initial-tok"
                }
            }
        )

        val result = client.fetchElevenLabsVoices("https://gw.example.com/")
        assertTrue(result is GatewayResult.Success)
        val voices = (result as GatewayResult.Success).value
        assertEquals(2, voices.size)
        assertEquals("v1", voices[0].voiceId)
        assertEquals("https://gw.example.com/v1/voice/previews/v1.mp3", voices[0].previewUrl)
        assertEquals("v2", voices[1].voiceId)
        assertEquals("", voices[1].previewUrl)
        assertEquals(1, refreshCount)
        assertEquals(listOf("Bearer initial-tok", "Bearer refreshed-tok"), seenTokens)
        assertEquals(listOf("appcheck-123", "appcheck-123"), seenAppCheck)
    }

    @Test
    fun `fetchElevenLabsVoices reports missing endpoint, auth errors, and requires sign-in cleanly`() = runBlocking {
        val noAuthClient = buildClient(idToken = null) { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(ByteArray(0).toResponseBody(null))
                .build()
        }
        val signedOutResult = noAuthClient.fetchElevenLabsVoices("https://gw.example.com")
        assertTrue(signedOutResult is GatewayResult.Unavailable)
        assertTrue((signedOutResult as GatewayResult.Unavailable).isAuthError)

        val notFoundClient = buildClient(idToken = "valid-tok") { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(404)
                .message("Not Found")
                .body("""{"error":"not_found"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val missingEndpoint = notFoundClient.fetchElevenLabsVoices("https://gw.example.com")
        assertTrue(missingEndpoint is GatewayResult.Unavailable)
        assertTrue((missingEndpoint as GatewayResult.Unavailable).endpointMissing)
        assertFalse(missingEndpoint.isAuthError)

        val expiredClient = buildClient(idToken = "stale-tok") { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(401)
                .message("Unauthorized")
                .body("""{"error":"unauthorized"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val expiredResult = expiredClient.fetchElevenLabsVoices("https://gw.example.com")
        assertTrue(expiredResult is GatewayResult.Unavailable)
        assertTrue((expiredResult as GatewayResult.Unavailable).isAuthError)
    }

    @Test
    fun `tts attaches voiceId only for ElevenLabs and preview download limits auth headers to same origin`() = runBlocking {
        val target = File(tempFolder.newFolder("tts_voiceid"), "voice.mp3")
        var capturedBody = ""
        var capturedPreviewAuthHeader: String? = "UNSET"
        var capturedSameOriginHeader: String? = null

        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.endsWith("/v1/voice/tts")) {
                    val buf = okio.Buffer()
                    req.body?.writeTo(buf)
                    capturedBody = buf.readUtf8()
                } else if (url.contains("cdn.elevenlabs.io")) {
                    capturedPreviewAuthHeader = req.header("Authorization")
                } else if (url.contains("gw.example.com/v1/voice/previews")) {
                    capturedSameOriginHeader = req.header("Authorization")
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "audio/mpeg")
                    .body(byteArrayOf(0x49, 0x44, 0x33, 0x05).toResponseBody("audio/mpeg".toMediaType()))
                    .build()
            })
            .build()

        val client = VoiceGatewayClient(
            httpClient = okHttp,
            appCheckTokenProvider = { "app-chk" },
            idTokenProvider = { "fb-id-token" }
        )

        val elevenResult = client.streamTtsAudioToFile(
            gatewayUrl = "https://gw.example.com",
            provider = TtsProviderMode.ELEVENLABS,
            text = "Hello",
            languageTag = "en-US",
            speechRate = 0.95f,
            targetFile = target,
            voiceId = "voice_personal_9"
        )
        assertTrue(elevenResult is GatewayResult.Success)
        assertTrue(capturedBody.contains(""""voiceId":"voice_personal_9""""))

        val fishResult = client.streamTtsAudioToFile(
            gatewayUrl = "https://gw.example.com",
            provider = TtsProviderMode.FISH_AUDIO,
            text = "Hello",
            languageTag = "en-US",
            speechRate = 0.95f,
            targetFile = target,
            voiceId = "voice_personal_9"
        )
        assertTrue(fishResult is GatewayResult.Success)
        assertFalse(capturedBody.contains("voiceId"))

        // External preview CDN must NOT receive Firebase ID token Authorization header
        val cdnPreview = client.downloadPreviewAudioToFile(
            gatewayUrl = "https://gw.example.com",
            previewUrl = "https://cdn.elevenlabs.io/preview.mp3",
            targetFile = target
        )
        assertTrue(cdnPreview is GatewayResult.Success)
        assertNull("Firebase token must never leak to third-party CDN", capturedPreviewAuthHeader)

        // Same-origin gateway preview receives Firebase ID token
        val gwPreview = client.downloadPreviewAudioToFile(
            gatewayUrl = "https://gw.example.com",
            previewUrl = "https://gw.example.com/v1/voice/previews/v1.mp3",
            targetFile = target
        )
        assertTrue(gwPreview is GatewayResult.Success)
        assertEquals("Bearer fb-id-token", capturedSameOriginHeader)
    }

    @Test
    fun `cloneElevenLabsVoice validates consent and size locally, uploads multipart with auth headers and 401 refresh, and handles 404`() = runBlocking {
        val dir = tempFolder.newFolder("clone_gw")
        val sampleFile = File(dir, "sample.m4a").apply { writeBytes(ByteArray(2048) { 0x42 }) }
        val tinyFile = File(dir, "tiny.m4a").apply { writeBytes(ByteArray(64)) }

        var requestCount = 0
        val seenAuthHeaders = mutableListOf<String?>()
        var capturedMultipartBody = ""
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                requestCount++
                seenAuthHeaders += req.header("Authorization")
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedMultipartBody = buf.readUtf8()
                if (requestCount == 1) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(401)
                        .message("Unauthorized")
                        .body("""{"error":"expired"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(201)
                        .message("Created")
                        .body(
                            """
                            {
                              "voice": {
                                "voiceId": "custom_v1",
                                "name": "Studio Kundan",
                                "category": "cloned",
                                "description": "Warm voice",
                                "previewUrl": "/v1/voice/previews/custom_v1.mp3",
                                "isCustom": true,
                                "ownerUid": "uid-1"
                              }
                            }
                            """.trimIndent().toResponseBody("application/json".toMediaType())
                        )
                        .build()
                }
            })
            .build()

        var refreshCalls = 0
        val client = VoiceGatewayClient(
            httpClient = okHttp,
            appCheckTokenProvider = { "appchk-clone" },
            idTokenProvider = { "tok-initial" },
            refreshIdTokenProvider = { force ->
                if (force) {
                    refreshCalls++
                    "tok-refreshed"
                } else {
                    "tok-initial"
                }
            }
        )

        // Reject missing speaker consent without network call
        val noConsent = client.cloneElevenLabsVoice(
            gatewayUrl = "https://gw.example.com",
            voiceName = "Studio Kundan",
            description = "Warm voice",
            sampleFile = sampleFile,
            mimeType = "audio/mp4",
            speakerConsentConfirmed = false
        )
        assertTrue(noConsent is GatewayResult.Unavailable)
        assertEquals(0, requestCount)

        // Reject tiny file without network call
        val tooTiny = client.cloneElevenLabsVoice(
            gatewayUrl = "https://gw.example.com",
            voiceName = "Studio Kundan",
            description = "",
            sampleFile = tinyFile,
            mimeType = "audio/mp4",
            speakerConsentConfirmed = true
        )
        assertTrue(tooTiny is GatewayResult.Unavailable)
        assertEquals(0, requestCount)

        // Valid upload succeeds after 401 refresh and parses custom VoiceProfile
        val success = client.cloneElevenLabsVoice(
            gatewayUrl = "https://gw.example.com",
            voiceName = "Studio Kundan",
            description = "Warm voice",
            sampleFile = sampleFile,
            mimeType = "audio/mp4",
            speakerConsentConfirmed = true
        )
        assertTrue(success is GatewayResult.Success)
        val created = (success as GatewayResult.Success).value
        assertEquals("custom_v1", created.voiceId)
        assertTrue(created.isCustom)
        assertEquals("uid-1", created.ownerUid)
        assertEquals("https://gw.example.com/v1/voice/previews/custom_v1.mp3", created.previewUrl)
        assertEquals(1, refreshCalls)
        assertEquals(listOf("Bearer tok-initial", "Bearer tok-refreshed"), seenAuthHeaders)
        assertTrue(capturedMultipartBody.contains("name=\"speakerConsentConfirmed\""))
        assertTrue(capturedMultipartBody.contains("Studio Kundan"))
        assertTrue(capturedMultipartBody.contains("filename=\"sample.m4a\""))

        // 404 reports endpointMissing cleanly
        val notImplementedClient = buildClient(idToken = "tok-ok") { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(404)
                .message("Not Found")
                .body("""{"error":"not_found"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val missing = notImplementedClient.cloneElevenLabsVoice(
            gatewayUrl = "https://gw.example.com",
            voiceName = "Studio Kundan",
            description = "",
            sampleFile = sampleFile,
            mimeType = "audio/mp4",
            speakerConsentConfirmed = true
        )
        assertTrue(missing is GatewayResult.Unavailable)
        assertTrue((missing as GatewayResult.Unavailable).endpointMissing)
    }

    @Test
    fun `deleteCustomVoice sends authenticated DELETE, handles 204, 404 endpointMissing, and 403 auth error`() = runBlocking {
        var lastMethod = ""
        var lastUrl = ""
        var lastAuth: String? = null
        var lastAppCheck: String? = null
        var nextCode = 204

        val client = buildClient(appCheckToken = "appchk-del", idToken = "del-tok") { req ->
            lastMethod = req.method
            lastUrl = req.url.toString()
            lastAuth = req.header("Authorization")
            lastAppCheck = req.header("X-Firebase-AppCheck")
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(nextCode)
                .message("Status")
                .body(ByteArray(0).toResponseBody(null))
                .build()
        }

        val ok = client.deleteCustomVoice("https://gw.example.com/", "voice id/1")
        assertTrue(ok is GatewayResult.Success)
        assertEquals("DELETE", lastMethod)
        assertEquals("https://gw.example.com/v1/voice/voice%20id%2F1", lastUrl)
        assertEquals("Bearer del-tok", lastAuth)
        assertEquals("appchk-del", lastAppCheck)

        nextCode = 404
        val missing = client.deleteCustomVoice("https://gw.example.com", "v1")
        assertTrue(missing is GatewayResult.Unavailable)
        assertTrue((missing as GatewayResult.Unavailable).endpointMissing)
        assertFalse(missing.isAuthError)

        nextCode = 403
        val forbidden = client.deleteCustomVoice("https://gw.example.com", "v1")
        assertTrue(forbidden is GatewayResult.Unavailable)
        assertTrue((forbidden as GatewayResult.Unavailable).isAuthError)
    }

    @Test
    fun `http 503 provider_not_configured and default_voice_not_configured return clear config messages instead of timeout`() = runBlocking {
        val sampleFile = tempFolder.newFile("sample_503.m4a").apply { writeBytes(ByteArray(4096) { 0x1A }) }
        val ttsTarget = tempFolder.newFile("tts_503.mp3")

        val providerNotConfiguredClient = buildClient(idToken = "tok-ok") { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(503)
                .message("Service Unavailable")
                .body(
                    """{"error":"provider_not_configured","message":"ELEVENLABS_API_KEY is not configured on the Voice Gateway server."}"""
                        .toResponseBody("application/json".toMediaType())
                )
                .build()
        }

        val sttUnavailable = providerNotConfiguredClient.fetchElevenLabsSttToken("https://gw.example.com", "en-US")
        assertTrue(sttUnavailable is GatewayResult.Unavailable)
        val sttMsg = (sttUnavailable as GatewayResult.Unavailable).message
        assertTrue("Expected configuration notice in STT error: $sttMsg", sttMsg.contains("ELEVENLABS_API_KEY"))
        assertFalse("HTTP 503 must not be mislabeled as timeout: $sttMsg", sttMsg.contains("timed out", ignoreCase = true))

        val voicesUnavailable = providerNotConfiguredClient.fetchElevenLabsVoices("https://gw.example.com")
        assertTrue(voicesUnavailable is GatewayResult.Unavailable)
        assertTrue((voicesUnavailable as GatewayResult.Unavailable).message.contains("ELEVENLABS_API_KEY"))

        val cloneUnavailable = providerNotConfiguredClient.cloneElevenLabsVoice(
            gatewayUrl = "https://gw.example.com",
            voiceName = "Test",
            description = "",
            sampleFile = sampleFile,
            mimeType = "audio/mp4",
            speakerConsentConfirmed = true
        )
        assertTrue(cloneUnavailable is GatewayResult.Unavailable)
        assertTrue((cloneUnavailable as GatewayResult.Unavailable).message.contains("ELEVENLABS_API_KEY"))

        val defaultVoiceMissingClient = buildClient(idToken = "tok-ok") { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(503)
                .message("Service Unavailable")
                .body(
                    """{"error":"default_voice_not_configured","message":"ElevenLabs default voice is not configured on the Voice Gateway server; using native Android TextToSpeech."}"""
                        .toResponseBody("application/json".toMediaType())
                )
                .build()
        }

        val ttsUnavailable = defaultVoiceMissingClient.streamTtsAudioToFile(
            gatewayUrl = "https://gw.example.com",
            provider = TtsProviderMode.ELEVENLABS,
            text = "Hello MOB",
            languageTag = "en-US",
            speechRate = 1.0f,
            targetFile = ttsTarget,
            voiceId = null
        )
        assertTrue(ttsUnavailable is GatewayResult.Unavailable)
        val ttsMsg = (ttsUnavailable as GatewayResult.Unavailable).message
        assertTrue("Expected default voice config notice: $ttsMsg", ttsMsg.contains("default voice", ignoreCase = true))
        assertFalse("HTTP 503 must not be mislabeled as timeout: $ttsMsg", ttsMsg.contains("timed out", ignoreCase = true))

        val healthUnavailable = providerNotConfiguredClient.checkGatewayHealth("https://gw.example.com")
        assertTrue(healthUnavailable is GatewayResult.Unavailable)
        assertTrue((healthUnavailable as GatewayResult.Unavailable).message.contains("ELEVENLABS_API_KEY"))
    }

    @Test
    fun `buildConfig never exposes server-side ElevenLabs or Fish Audio secrets`() {
        val fieldNames = BuildConfig::class.java.declaredFields.map { it.name }.toSet()
        assertFalse(fieldNames.contains("ELEVENLABS_API_KEY"))
        assertFalse(fieldNames.contains("ELEVENLABS_DEFAULT_VOICE"))
        assertFalse(fieldNames.contains("ELEVENLABS_DEFAULT_VOICE_ID"))
        assertFalse(fieldNames.contains("FISH_AUDIO_API_KEY"))
        assertFalse(fieldNames.contains("FISH_AUDIO_MODEL"))
    }

    private fun resolveAppMainDir(): File {
        val candidates = listOf(
            File("src/main"),
            File("app/src/main")
        )
        return candidates.first { it.exists() }
    }

    private fun buildClient(
        appCheckToken: String? = "debug-appcheck",
        idToken: String? = null,
        requireUserAuth: Boolean = false,
        handler: (okhttp3.Request) -> Response
    ): VoiceGatewayClient {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        return VoiceGatewayClient(
            httpClient = okHttp,
            appCheckTokenProvider = { appCheckToken },
            idTokenProvider = idToken?.let { { it } },
            requireUserAuth = requireUserAuth
        )
    }
}
