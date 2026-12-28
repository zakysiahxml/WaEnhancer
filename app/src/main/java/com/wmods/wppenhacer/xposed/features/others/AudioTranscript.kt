package com.wmods.wppenhacer.xposed.features.others

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.widget.Toast
import com.highcapable.yukihookapi.hook.param.HookParam
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.features.general.PropsHook
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.Utils
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

class AudioTranscript(
    classLoader: ClassLoader,
    preferences: SharedPreferences
) : Feature(classLoader, preferences) {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private val queuedMessages = LruCache<String, Boolean>(MAX_QUEUED_MESSAGES)

    @Volatile
    private var transcriptionQueue: Any? = null

    @Throws(Throwable::class)
    override fun doHook() {
        if (!xprefs.getBoolean(PREF_AUDIO_TRANSCRIPTION, false)) {
            return
        }

        val provider = xprefs.getString(
            PREF_TRANSCRIPTION_PROVIDER,
            PROVIDER_ASSEMBLY_AI
        ) ?: PROVIDER_ASSEMBLY_AI

        val apiKey = getApiKey(provider)

        if (TextUtils.isEmpty(apiKey)) {
            return
        }

        val transcribeMethod = Unobfuscator.loadTranscribeMethod(classLoader)
        val transcriptionSegmentClass = Unobfuscator.loadTranscriptSegment(classLoader)

        transcribeMethod.hook {
            before {
                handleTranscriptionHook(
                    param = this,
                    provider = provider,
                    transcriptionSegmentClass = transcriptionSegmentClass
                )
            }
        }

        runCatching { skipModelDownload() }.onFailure { log(it) }

        if (xprefs.getBoolean(PREF_AUTO_TRANSCRIPTION, false)) {
            runCatching { transcribeAutomatically() }.onFailure { log(it) }
            runCatching { transcribeSentMessages() }.onFailure { log(it) }
        }
    }

    private fun skipModelDownload() {
        val needsModel = Unobfuscator.loadTranscriptionNeedsModelMethod(classLoader)
        val isEnabled = Unobfuscator.loadTranscriptionEnabledMethod(classLoader)
        val isEligible = Unobfuscator.loadTranscriptionEligibleMethod(classLoader)

        PropsHook.integers[TRANSCRIPTION_ENGINE_PROP] = TRANSCRIPTION_ENGINE_UNITY

        needsModel.hook {
            before { result = false }
        }
        isEnabled.hook {
            before { result = true }
        }
        isEligible.hook {
            before { args[1] = true }
        }
    }

    private fun transcribeAutomatically() {
        val isEligible = Unobfuscator.loadTranscriptionEligibleMethod(classLoader)
            .apply { isAccessible = true }

        Unobfuscator.loadShouldAutoTranscribeMethod(classLoader).hook {
            after {
                if (result == true) return@after
                val message = args[0] ?: return@after
                val fMessage = FMessageWpp(message)
                if (fMessage.isViewOnce) return@after
                val eligible = isEligible.invoke(instance, message, true) as? Boolean ?: return@after
                if (eligible) queuedMessages.put(fMessage.key.messageID, true)
                result = eligible
            }
        }
    }

    private fun transcribeSentMessages() {
        val isEligible = Unobfuscator.loadTranscriptionEligibleMethod(classLoader)
            .apply { isAccessible = true }
        val requestConstructor = Unobfuscator.loadTranscriptionRequestConstructor(classLoader)
            .apply { isAccessible = true }
        val enqueue = Unobfuscator.loadTranscriptionEnqueueMethod(classLoader)
            .apply { isAccessible = true }
        val statusField = Unobfuscator.loadFmessageStatusField(classLoader)
            .apply { isAccessible = true }
        val textField = Unobfuscator.loadTranscriptionTextField(classLoader)
            .apply { isAccessible = true }
        val messageType = requestConstructor.parameterTypes.first()
        val mediaDataField = ReflectionUtils.findFieldUsingFilter(messageType) {
            it.type == textField.declaringClass
        }.apply { isAccessible = true }
        val config by lazy { ReflectionUtils.newInstance(isEligible.declaringClass) }

        enqueue.declaringClass.declaredConstructors.toList().hookAll {
            after { transcriptionQueue = instance }
        }

        fun onMessageChanged(message: Any) {
            if (!messageType.isInstance(message)) return
            val fMessage = FMessageWpp(message)
            if (!isSentVoiceMessage(fMessage, statusField.getInt(message))) return
            val transcription = mediaDataField.get(message)?.let { textField.get(it) as? String }
            if (!transcription.isNullOrBlank()) return
            if (queuedMessages.put(fMessage.key.messageID, true) != null) return

            Utils.executor.execute {
                runCatching {
                    if (isEligible.invoke(config, message, true) != true) return@runCatching
                    val target = transcriptionQueue
                        ?: ReflectionUtils.newInstance(enqueue.declaringClass)
                    enqueue.invoke(target, createAutomaticRequest(requestConstructor, message))
                }.onFailure { logDebug(it) }
            }
        }

        Unobfuscator.loadMessageChangedNotifyMethods(classLoader).toList().hookAll {
            after {
                val changed = args[0] ?: return@after
                val messages = changed as? Collection<*> ?: listOf(changed)
                messages.filterNotNull().forEach { message ->
                    runCatching { onMessageChanged(message) }.onFailure { logDebug(it) }
                }
            }
        }
    }

    private fun isSentVoiceMessage(fMessage: FMessageWpp, status: Int): Boolean {
        if (fMessage.mediaType != MEDIA_TYPE_VOICE_NOTE) return false
        if (status !in SENT_STATUSES) return false
        if (System.currentTimeMillis() - fMessage.timeStamp > MAX_SENT_AGE_MS) return false
        val key = fMessage.key
        if (!key.isFromMe || key.remoteJid.isStatus) return false
        return fMessage.loadedMediaFile?.exists() == true
    }

    private fun createAutomaticRequest(constructor: Constructor<*>, message: Any): Any {
        val types = constructor.parameterTypes
        val args = Array<Any?>(types.size) { index ->
            when {
                index == 0 -> message
                types[index] == Boolean::class.javaPrimitiveType -> index == types.lastIndex
                types[index] == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        }
        return constructor.newInstance(*args)
    }

    @Throws(Throwable::class)
    private fun handleTranscriptionHook(
        param: HookParam,
        provider: String,
        transcriptionSegmentClass: Class<*>
    ) {
        val pttTranscriptionRequest = param.args[0]
        val fieldFMessage = ReflectionUtils.getFieldByExtendType(
            pttTranscriptionRequest!!.javaClass,
            FMessageWpp.TYPE
        ) ?: return

        val fmessageObj = fieldFMessage.get(pttTranscriptionRequest)
        val fmessage = FMessageWpp(fmessageObj)
        val file = fmessage.mediaFile

        if (file == null) {
            Utils.showToast(
                Utils.getString(R.string.download_not_available),
                Toast.LENGTH_LONG
            )
            return
        }

        if (!file.exists()) {
            return
        }

        val callback = param.args[1] ?: return
        val onComplete = ReflectionUtils.findMethodUsingFilterIfExists(callback.javaClass) { method ->
            method.parameterCount == ON_COMPLETE_PARAMETER_COUNT
        } ?: return
        val onFailure = ReflectionUtils.findMethodUsingFilterIfExists(callback.javaClass) { method ->
            method.parameterCount == ON_FAILURE_PARAMETER_COUNT &&
                method.parameterTypes[1] == Int::class.javaPrimitiveType
        }

        param.result = null

        Utils.executor.execute {
            try {
                val responseJson = transcribeAudio(file, provider)
                val transcript = responseJson.optString(JSON_TEXT).trim()
                if (transcript.isEmpty()) {
                    throw TranscriptionException("Empty transcript")
                }
                val segments = buildTranscriptionSegments(
                    responseJson = responseJson,
                    transcript = transcript,
                    provider = provider,
                    transcriptionSegmentClass = transcriptionSegmentClass
                )

                mainHandler.post {
                    try {
                        ReflectionUtils.callMethod(
                            onComplete,
                            callback,
                            fmessageObj,
                            transcript,
                            segments,
                            TRANSCRIPTION_STATUS_SUCCESS
                        )
                    } catch (t: Throwable) {
                        logDebug(t)
                    }
                }
            } catch (t: Throwable) {
                logDebug("Transcription failed ($provider)", t)
                Utils.showToast(getErrorMessage(t), Toast.LENGTH_LONG)
                notifyFailure(onFailure, callback, fmessageObj)
            }
        }
    }

    private fun notifyFailure(onFailure: Method?, callback: Any, fmessageObj: Any?) {
        if (onFailure == null) return
        mainHandler.post {
            try {
                ReflectionUtils.callMethod(
                    onFailure,
                    callback,
                    fmessageObj,
                    TRANSCRIPTION_ERROR_GENERIC
                )
            } catch (t: Throwable) {
                logDebug(t)
            }
        }
    }

    private fun getErrorMessage(t: Throwable): String {
        return when {
            t is TranscriptionException && t.isAuthError ->
                Utils.getString(R.string.transcription_invalid_api_key)

            t is SocketTimeoutException ->
                Utils.application.getString(
                    R.string.transcription_failed,
                    Utils.getString(R.string.transcription_timeout_error)
                )

            t is IOException ->
                Utils.application.getString(
                    R.string.transcription_failed,
                    Utils.getString(R.string.transcription_network_error)
                )

            else -> Utils.application.getString(R.string.transcription_failed, t.message ?: t.javaClass.simpleName)
        }
    }

    @Throws(Exception::class)
    private fun executeForJson(request: Request): JSONObject {
        httpClient.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                throw TranscriptionException(extractApiError(response.code, body), response.code)
            }
            return JSONObject(body)
        }
    }

    private fun extractApiError(code: Int, body: String): String {
        val message = runCatching {
            val json = JSONObject(body)
            val error = json.opt(JSON_ERROR)
            when (error) {
                is JSONObject -> error.optString(JSON_MESSAGE)
                is String -> error
                else -> json.optString(JSON_MESSAGE)
            }
        }.getOrNull()
        return if (message.isNullOrBlank()) "HTTP $code" else "HTTP $code - $message"
    }

    private fun getApiKey(provider: String): String {
        return when (provider) {
            PROVIDER_GROQ -> xprefs.getString(PREF_GROQ_API_KEY, "").orEmpty()
            else -> xprefs.getString(PREF_ASSEMBLY_AI_KEY, "").orEmpty()
        }
    }

    @Throws(Exception::class)
    private fun transcribeAudio(file: File, provider: String): JSONObject {
        return when (provider) {
            PROVIDER_GROQ -> transcriptionGroqAI(file)
            else -> transcriptionAssemblyAI(file)
        }
    }

    private fun buildTranscriptionSegments(
        responseJson: JSONObject,
        transcript: String,
        provider: String,
        transcriptionSegmentClass: Class<*>
    ): ArrayList<Any> {
        val segments = ArrayList<Any>()
        val wordsArray = responseJson.optJSONArray(JSON_WORDS) ?: return segments

        var currentPosition = 0

        for (index in 0 until wordsArray.length()) {
            val wordObject = wordsArray.getJSONObject(index)
            val wordText = wordObject.optString(JSON_TEXT, wordObject.optString(JSON_WORD))

            var startChar = transcript.indexOf(wordText, currentPosition)
            if (startChar == INDEX_NOT_FOUND) {
                startChar = currentPosition
            }

            val length = wordText.length
            val timing = getWordTiming(wordObject, provider)
            val duration = timing.endMs - timing.startMs
            val safeDuration = if (duration < 100) 100 else duration

            val segment = ReflectionUtils.newInstance(
                transcriptionSegmentClass,
                startChar,
                length,
                DEFAULT_CONFIDENCE,
                timing.startMs,
                safeDuration
            )

            segments.add(segment)
            currentPosition = startChar + length
        }

        return segments
    }

    private fun getWordTiming(wordObject: JSONObject, provider: String): WordTiming {
        return if (provider == PROVIDER_GROQ) {
            WordTiming(
                startMs = (wordObject.getDouble(JSON_START) * MILLISECONDS_IN_SECOND).toInt(),
                endMs = (wordObject.getDouble(JSON_END) * MILLISECONDS_IN_SECOND).toInt()
            )
        } else {
            WordTiming(
                startMs = wordObject.getLong(JSON_START).toInt(),
                endMs = wordObject.getLong(JSON_END).toInt()
            )
        }
    }

    @Throws(Exception::class)
    private fun transcriptionAssemblyAI(fileOpus: File): JSONObject {
        val apiKey = xprefs.getString(PREF_ASSEMBLY_AI_KEY, "").orEmpty()

        if (TextUtils.isEmpty(apiKey)) {
            throw TranscriptionException("API key not provided", HTTP_UNAUTHORIZED)
        }

        val uploadResult = uploadAudioToAssemblyAI(fileOpus, apiKey)
        val audioUrl = uploadResult.getString(JSON_UPLOAD_URL)

        val transcribeResult = startAssemblyAITranscription(audioUrl, apiKey)
        val transcriptId = transcribeResult.getString(JSON_ID)

        return waitForAssemblyAITranscription(transcriptId, apiKey)
    }

    @Throws(Exception::class)
    private fun uploadAudioToAssemblyAI(fileOpus: File, apiKey: String): JSONObject {
        val requestBody = fileOpus.asRequestBody(MEDIA_TYPE_OCTET_STREAM.toMediaType())

        val uploadRequest = Request.Builder()
            .url(ASSEMBLY_AI_UPLOAD_URL)
            .addHeader(HEADER_AUTHORIZATION, apiKey)
            .post(requestBody)
            .build()

        return executeForJson(uploadRequest)
    }

    @Throws(Exception::class)
    private fun startAssemblyAITranscription(audioUrl: String, apiKey: String): JSONObject {
        val transcriptionJson = JSONObject()
            .put(JSON_AUDIO_URL, audioUrl)
            .put(JSON_LANGUAGE_DETECTION, true)

        val requestBody =
            transcriptionJson.toString()
                .toRequestBody(MEDIA_TYPE_JSON.toMediaType())

        val transcribeRequest = Request.Builder()
            .url(ASSEMBLY_AI_TRANSCRIPT_URL)
            .addHeader(HEADER_AUTHORIZATION, apiKey)
            .addHeader(HEADER_CONTENT_TYPE, MEDIA_TYPE_JSON)
            .post(requestBody)
            .build()

        return executeForJson(transcribeRequest)
    }

    @Throws(Exception::class)
    private fun waitForAssemblyAITranscription(
        transcriptId: String,
        apiKey: String
    ): JSONObject {
        var status = STATUS_PROCESSING
        var attempts = 0

        while (status == STATUS_PROCESSING || status == STATUS_QUEUED) {
            if (++attempts > MAX_POLLING_ATTEMPTS) {
                throw TranscriptionException("Timed out waiting for AssemblyAI")
            }
            Thread.sleep(POLLING_DELAY_MS)

            val checkResult = checkAssemblyAITranscriptionStatus(transcriptId, apiKey)
            status = checkResult.getString(JSON_STATUS)

            when (status) {
                STATUS_COMPLETED -> return checkResult
                STATUS_ERROR -> {
                    val error = checkResult.optString(JSON_ERROR, "Unknown error")
                    throw TranscriptionException(error)
                }
            }
        }

        throw TranscriptionException("Unexpected status: $status")
    }

    @Throws(Exception::class)
    private fun checkAssemblyAITranscriptionStatus(
        transcriptId: String,
        apiKey: String
    ): JSONObject {
        val checkRequest = Request.Builder()
            .url("$ASSEMBLY_AI_TRANSCRIPT_URL/$transcriptId")
            .addHeader(HEADER_AUTHORIZATION, apiKey)
            .build()

        return executeForJson(checkRequest)
    }

    @Throws(Exception::class)
    private fun transcriptionGroqAI(fileAudio: File): JSONObject {
        val apiKey = xprefs.getString(PREF_GROQ_API_KEY, "").orEmpty()

        if (TextUtils.isEmpty(apiKey)) {
            throw TranscriptionException("Groq API key not provided", HTTP_UNAUTHORIZED)
        }

        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                FORM_FILE,
                fileAudio.name,
                fileAudio.asRequestBody(MEDIA_TYPE_AUDIO_OGG.toMediaType())
            )
            .addFormDataPart(FORM_MODEL, GROQ_MODEL)
            .addFormDataPart(FORM_RESPONSE_FORMAT, GROQ_RESPONSE_FORMAT_VERBOSE_JSON)
            .addFormDataPart(FORM_TIMESTAMP_GRANULARITIES, GROQ_TIMESTAMP_GRANULARITY_WORD)
            .addFormDataPart(FORM_TEMPERATURE, GROQ_TEMPERATURE)
            .build()

        val transcribeRequest = Request.Builder()
            .url(GROQ_TRANSCRIPTION_URL)
            .addHeader(HEADER_AUTHORIZATION, "Bearer $apiKey")
            .post(requestBody)
            .build()

        return executeForJson(transcribeRequest)
    }

    private class TranscriptionException(
        message: String,
        httpCode: Int = 0
    ) : Exception(message) {
        val isAuthError: Boolean = httpCode == HTTP_UNAUTHORIZED || httpCode == HTTP_FORBIDDEN
    }

    override fun getPluginName(): String {
        return "Audio Transcript"
    }

    private data class WordTiming(
        val startMs: Int,
        val endMs: Int
    )

    private companion object {
        private const val PREF_AUDIO_TRANSCRIPTION = "audio_transcription"
        private const val PREF_AUTO_TRANSCRIPTION = "auto_transcription"
        private const val PREF_TRANSCRIPTION_PROVIDER = "transcription_provider"
        private const val PREF_GROQ_API_KEY = "groq_api_key"
        private const val PREF_ASSEMBLY_AI_KEY = "assemblyai_key"

        private const val PROVIDER_GROQ = "groq"
        private const val PROVIDER_ASSEMBLY_AI = "assemblyai"

        private const val TRANSCRIPTION_ENGINE_PROP = 7027
        private const val TRANSCRIPTION_ENGINE_UNITY = 1

        private const val MEDIA_TYPE_VOICE_NOTE = 2
        private const val MAX_QUEUED_MESSAGES = 200
        private const val MAX_SENT_AGE_MS = 24 * 60 * 60 * 1000L

        private val SENT_STATUSES = setOf(4, 5, 8, 13)

        private const val ASSEMBLY_AI_UPLOAD_URL = "https://api.assemblyai.com/v2/upload"
        private const val ASSEMBLY_AI_TRANSCRIPT_URL = "https://api.assemblyai.com/v2/transcript"
        private const val GROQ_TRANSCRIPTION_URL =
            "https://api.groq.com/openai/v1/audio/transcriptions"

        private const val MEDIA_TYPE_OCTET_STREAM = "application/octet-stream"
        private const val MEDIA_TYPE_JSON = "application/json"
        private const val MEDIA_TYPE_AUDIO_OGG = "audio/ogg"

        private const val HEADER_AUTHORIZATION = "Authorization"
        private const val HEADER_CONTENT_TYPE = "Content-Type"

        private const val FORM_FILE = "file"
        private const val FORM_MODEL = "model"
        private const val FORM_RESPONSE_FORMAT = "response_format"
        private const val FORM_TIMESTAMP_GRANULARITIES = "timestamp_granularities[]"
        private const val FORM_TEMPERATURE = "temperature"

        private const val GROQ_MODEL = "whisper-large-v3-turbo"
        private const val GROQ_RESPONSE_FORMAT_VERBOSE_JSON = "verbose_json"
        private const val GROQ_TIMESTAMP_GRANULARITY_WORD = "word"
        private const val GROQ_TEMPERATURE = "0"

        private const val JSON_TEXT = "text"
        private const val JSON_WORD = "word"
        private const val JSON_WORDS = "words"
        private const val JSON_START = "start"
        private const val JSON_END = "end"
        private const val JSON_UPLOAD_URL = "upload_url"
        private const val JSON_AUDIO_URL = "audio_url"
        private const val JSON_LANGUAGE_DETECTION = "language_detection"
        private const val JSON_ID = "id"
        private const val JSON_STATUS = "status"
        private const val JSON_ERROR = "error"
        private const val JSON_MESSAGE = "message"

        private const val STATUS_PROCESSING = "processing"
        private const val STATUS_QUEUED = "queued"
        private const val STATUS_COMPLETED = "completed"
        private const val STATUS_ERROR = "error"

        private const val DEFAULT_CONFIDENCE = 100
        private const val INDEX_NOT_FOUND = -1
        private const val ON_COMPLETE_PARAMETER_COUNT = 4
        private const val TRANSCRIPTION_STATUS_SUCCESS = 1
        private const val MILLISECONDS_IN_SECOND = 1000
        private const val POLLING_DELAY_MS = 1000L
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val ON_FAILURE_PARAMETER_COUNT = 2
        private const val TRANSCRIPTION_ERROR_GENERIC = 1
        private const val MAX_POLLING_ATTEMPTS = 300
        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val READ_TIMEOUT_SECONDS = 120L
        private const val CALL_TIMEOUT_SECONDS = 300L
    }
}
