package com.zsz.studyassistant.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.encodeToStream
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Streaming
import retrofit2.http.Multipart
import retrofit2.http.Part
import retrofit2.http.Header
import retrofit2.http.Tag
import okhttp3.MultipartBody
import okhttp3.RequestBody
import java.util.concurrent.TimeUnit
import java.io.IOException
import java.io.OutputStream
import kotlin.time.TimeSource

interface DeepSeekService {
    @Multipart
    @POST("files")
    suspend fun uploadImage(@Part("purpose") purpose: RequestBody,
        @Part("expires_after[anchor]") anchor: RequestBody,
        @Part("expires_after[seconds]") seconds: RequestBody,
        @Part file: MultipartBody.Part,
        @Header("Authorization") authorization: String? = null): DeepSeekFile
    @POST("chat/completions")
    suspend fun chat(@Body request: DeepSeekRequest): DeepSeekResponse

    /**
     * 流式：@Streaming 让 Retrofit 不把响应整体缓冲，可以逐行读 SSE。
     * 返回 ResponseBody，调用方负责 close（用 use{}）。
     */
    @Streaming
    @POST("chat/completions")
    fun chatStream(@Body request: DeepSeekRequest,
        @Header("Authorization") authorization: String? = null,
        @Tag attempt: AiStreamAttempt? = null): retrofit2.Call<ResponseBody>
}

class AiStreamAttempt internal constructor(private val requestSent: () -> Unit) : EventListener() {
    private val started = TimeSource.Monotonic.markNow()
    @Volatile internal var headersStarted = false
        private set
    @Volatile internal var failed = false
        private set
    private var connected = false
    private var reused = false
    private var sentAt: Long? = null

    override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) {
        connected = true
    }
    override fun connectionAcquired(call: Call, connection: Connection) { reused = !connected }
    override fun requestHeadersStart(call: Call) { headersStarted = true }
    override fun requestBodyEnd(call: Call, byteCount: Long) {
        sentAt = elapsedMillis()
        requestSent()
    }
    override fun callFailed(call: Call, ioe: IOException) { failed = true }

    internal fun elapsedMillis() = started.elapsedNow().inWholeMilliseconds
    internal fun logStage(stage: String) {
        if (com.zsz.studyassistant.BuildConfig.DEBUG) android.util.Log.d("AiTransport",
            "$stage elapsedMs=${elapsedMillis()} sentMs=${sentAt ?: -1} reusedConnection=$reused")
    }
}

object ApiClient {
    private val json = Json { ignoreUnknownKeys = true }

    /** 运行时动态读取用户填写的 key（Keystore 解密） */
    private val authInterceptor = Interceptor { chain ->
        val original = chain.request()
        val req = if (original.header("Authorization") != null) original else original.newBuilder()
            .header("Authorization", "Bearer ${KeyManager.getApiKey()}").build()
        chain.proceed(req)
    }

    private val client by lazy {
        OkHttpClient.Builder().addInterceptor(authInterceptor)
            .connectTimeout(30, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS).callTimeout(180, TimeUnit.SECONDS).build()
    }
    private var lastNetwork: Network? = null
    private var networkSampled = false

    @Synchronized internal fun refreshStreamConnection(context: Context?, force: Boolean = false) {
        if (context == null) {
            if (force) evictIdleConnections()
            return
        }
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager?.activeNetwork
        if (force || (networkSampled && network != lastNetwork)) evictIdleConnections()
        lastNetwork = network
        networkSampled = true
    }

    @OptIn(ExperimentalSerializationApi::class)
    internal fun checkStreamRequestSize(request: DeepSeekRequest, limit: Long = 48L * 1024 * 1024) {
        json.encodeToStream(DeepSeekRequest.serializer(), request, object : OutputStream() {
            private var bytes = 0L
            override fun write(value: Int) = add(1)
            override fun write(buffer: ByteArray, offset: Int, length: Int) = add(length)
            private fun add(length: Int) {
                bytes += length
                if (bytes > limit) throw AiRequestTooLarge()
            }
        })
    }

    private fun service(client: OkHttpClient): DeepSeekService = Retrofit.Builder()
        .baseUrl("https://api.deepseek.com/")
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build().create(DeepSeekService::class.java)

    val deepSeek: DeepSeekService by lazy { service(client) }
    internal val imageUpload: DeepSeekService by lazy {
        service(client.newBuilder().retryOnConnectionFailure(false).build())
    }
    // Multipart parsing can outlive upload. Never transparently replay billable uploads.
    internal val files: DeepSeekFileService by lazy {
        Retrofit.Builder().baseUrl("https://api.deepseek.com/")
            .client(client.newBuilder().retryOnConnectionFailure(false)
                .readTimeout(250, TimeUnit.SECONDS).callTimeout(270, TimeUnit.SECONDS).build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(DeepSeekFileService::class.java)
    }
    internal val ocr: DeepSeekOcrService by lazy {
        Retrofit.Builder().baseUrl("https://api.deepseek.com/")
            .client(client.newBuilder().retryOnConnectionFailure(false)
                .writeTimeout(30, TimeUnit.SECONDS).callTimeout(200, TimeUnit.SECONDS).build())
            .build().create(DeepSeekOcrService::class.java)
    }
    // Only the explicitly unlimited crop request may wait indefinitely for a response.
    val unlimitedCrop: DeepSeekService by lazy {
        service(client.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build())
    }

    /** Keep the stream idle timeout. Notify StudyAssistant once the request body has been sent. */
    val deepSeekStream: DeepSeekService by lazy {
        // newBuilder shares the connection pool and dispatcher with ordinary requests.
        service(client.newBuilder().retryOnConnectionFailure(false)
            .connectTimeout(10, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
            .eventListenerFactory { it.request().tag(AiStreamAttempt::class.java) ?: EventListener.NONE }
            .callTimeout(0, TimeUnit.SECONDS).build())
    }

    internal fun evictIdleConnections() = client.connectionPool.evictAll()
}
