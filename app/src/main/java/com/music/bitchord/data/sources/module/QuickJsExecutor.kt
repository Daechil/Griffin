package com.music.bitchord.data.sources.module

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.readBounded
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.AsyncFunctionBinding
import com.dokar.quickjs.binding.FunctionBinding
import com.dokar.quickjs.binding.define
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import com.music.bitchord.data.proxy.ProxyRouter
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.Locale

/**
 * Sandboxed QuickJS engine pool for executing module JS.
 *
 * Modules commonly stash session/auth state in top-level variables set up
 * once at load time (e.g. an eager token pre-fetch). The old one-shot
 * executor re-evaluated the whole script on every function call, so that
 * state never survived from `searchTracks()` to `getStreamUrl()` — each
 * ran in its own throwaway VM. Keeping one engine alive per loaded module,
 * reused across calls, is what a normal module host does and what these
 * modules assume. LRU-capped at [MAX_MODULES]; least-recently-used is
 * evicted to make room rather than refusing to load past the cap.
 *
 * ### Why a module gets several engines and not one
 *
 * A QuickJS VM is a single-threaded interpreter and [callExport] drives it
 * across two `evaluate` calls with the answer parked in a global in between.
 * Both of those make one engine strictly one call at a time: two callers
 * sharing it would interleave their `evaluate`s inside the interpreter, and
 * even if they didn't, the second would overwrite `__spine_resolved_json`
 * before the first had read it — so one track's download would quietly receive
 * another track's stream URL. That was survivable while downloads drained one
 * at a time and playback asked for one track at a time; it is not survivable
 * with several downloads in flight.
 *
 * Serialising on a single engine would be correct and would also give all the
 * concurrency back, since a module's own HTTP fetches happen *inside* the VM
 * and hold it for their whole duration — measured at 7.7s for one module on
 * one query. So each module gets a small pool instead: [ENGINES_PER_MODULE]
 * independent VMs, each handed to one caller at a time, growing lazily so a
 * module nobody is hammering still costs exactly one.
 *
 * Ported from Convx's `QuickJsExecutor`, with the pool added.
 */
internal object QuickJsExecutor {

    private const val TAG = "BitChord"

    /**
     * How many modules stay resident.
     *
     * Has to cover a whole index, not a working set. A search fans out to
     * *every* module at once, so a cap below the index size means each search
     * evicts engines the same search is still using — and the eviction is
     * invisible to [ModuleManager], which caches the load separately and goes
     * on reporting a hit for an engine that is gone. What that produced was
     * `Module … is not loaded` on the stream call for whichever modules lost
     * the race, one wasted attempt per track, on every track. Four was the
     * ported default and is below the size of a real index.
     */
    private const val MAX_MODULES = 12

    /**
     * How many callers one module can serve at once.
     *
     * Each is a whole interpreter with the module's script evaluated into it,
     * so this is not free — and each costs whatever the module does at load
     * time, which for several of them is an eager token fetch. Three is sized
     * against the download queue's own width: enough that the workers are not
     * queueing behind each other on the one slow module in the index, few
     * enough that a three-module index is nine VMs and not thirty.
     */
    private const val ENGINES_PER_MODULE = 3

    /**
     * QuickJS 실행과 모듈 내부 동기 HTTP 요청(`fetchUrlSync`)을 CPU 공용 풀인
     * [Dispatchers.Default]와 격리해 장시간 네트워크 대기가 앱 전체 연산을 막지 않게 해요.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val quickJsDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(8)

    private val registry = ModuleEngineRegistry<QuickJs>(
        maxModules = MAX_MODULES,
        enginesPerModule = ENGINES_PER_MODULE,
        dispatcher = quickJsDispatcher,
        closeEngine = { it.close() },
        onLoadFailure = { moduleId, e ->
            TrackLog.e(TAG, "  ✗ loadModule FAILED for $moduleId: ${e.message}", e)
        },
        onLog = { message -> TrackLog.d(TAG, message) },
    )

    // Keep the engine's fetch route tied to the source, even for identical module IDs.
    private fun sourcePrefix(sourceId: String) = "${sourceId.length}:$sourceId:"
    private fun poolKey(sourceId: String, moduleId: String) = sourcePrefix(sourceId) + moduleId

    fun isLoaded(sourceId: String, moduleId: String) = registry.isLoaded(poolKey(sourceId, moduleId))

    /**
     * The module fetch client. Redirects are *not* followed here: OkHttp's
     * default would chase a public URL's 302 to `http://192.168.1.1/` (and
     * downgrade to plain HTTP on the way) before [fetchUrlSync]'s policy check
     * ever saw it. That loop follows them by hand instead.
     *
     * Shares [Http.transportClient]'s connection pool and dispatcher (without
     * ambient WebDAV credentials) instead of spawning a separate OkHttp stack.
     */
    private val syncHttpClient by lazy {
        Http.transportClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /** Remote modules: every resolved address is checked; private ones are refused. */
    private val remoteModuleClient by lazy {
        syncHttpClient.newBuilder().dns(SandboxDns(allowPrivate = false)).build()
    }

    /** Modules served from a private literal or localhost keep LAN access; link-local is still refused. */
    private val localModuleClient by lazy {
        syncHttpClient.newBuilder().dns(SandboxDns(allowPrivate = true)).build()
    }

    private fun clientFor(fetchBase: String): OkHttpClient =
        if (ModuleSandboxPolicy.baseAllowsPrivate(fetchBase)) localModuleClient else remoteModuleClient

    /**
     * Which modules may be closed to make room, oldest used first.
     *
     * A busy module is skipped rather than waited for: the caller asking for
     * room is itself a search, and blocking it until another module's request
     * comes back would turn parallel lookups into a queue — the exact latency
     * the pool exists to remove. [excess] is how many slots are wanted; fewer
     * are returned when fewer are idle, including none.
     */
    internal fun <K> evictionVictims(
        lruOrder: List<K>,
        inUse: (K) -> Int,
        excess: Int,
    ): List<K> {
        if (excess <= 0) return emptyList()
        return lruOrder.filter { inUse(it) == 0 }.take(excess)
    }

    // ── Load ─────────────────────────────────────────────────────────────

    suspend fun loadModule(sourceId: String, moduleId: String, jsCode: String, fetchBase: String = ""): Result<Unit> =
        registry.loadModule(poolKey(sourceId, moduleId), jsCode, fetchBase) { code, base ->
            newEngine(code, base, sourceId)
        }

    /** A fresh interpreter with [jsCode] evaluated into it, or a throw saying why not. */
    private suspend fun newEngine(jsCode: String, fetchBase: String, sourceId: String): QuickJs {
        val qjs = QuickJs.create(quickJsDispatcher)
        qjs.maxStackSize = 512 * 1024L
        // A module is untrusted code. Bound both the heap it can allocate and
        // the wall clock a single evaluation may consume; a coroutine timeout
        // alone cannot stop native JavaScript that ignores cancellation.
        qjs.memoryLimit = ModuleSandboxPolicy.MEMORY_LIMIT_BYTES
        qjs.evaluationTimeoutMillis = ModuleSandboxPolicy.EVALUATION_TIMEOUT_MS
        try {
            bindConsole(qjs)
            bindAsyncFetch(qjs, fetchBase, sourceId)

            qjs.evaluate<String>(POLYFILLS)
            val cleanCode = preprocessModuleCode(jsCode)

            qjs.evaluate<String>(
                """
                var __spine_iife_error = null;
                var __spine_mod = (function() {
                    try {
                        var module = { exports: {} };
                        var exports = module.exports;
                        var self = {};
                        $cleanCode
                        if (module.exports && (module.exports.searchTracks || module.exports.getTrackStreamUrl)) {
                            return module.exports;
                        }
                        return {};
                    } catch(e) {
                        __spine_iife_error = e && e.message ? e.message : String(e);
                        return {};
                    }
                })();
                'ok'
                """.trimIndent()
            )

            val iifeError = qjs.evaluate<String>("__spine_iife_error || 'none'")
            if (iifeError != "none") throw IllegalStateException("Module init error: $iifeError")

            val keys = qjs.evaluate<String>("Object.keys(__spine_mod).join(', ')")
            TrackLog.d(TAG, "  Module exports: [$keys]")
            return qjs
        } catch (e: Throwable) {
            qjs.close()
            throw e
        }
    }

    // ── Call ─────────────────────────────────────────────────────────────

    suspend fun callExport(
        sourceId: String,
        moduleId: String,
        functionName: String,
        args: List<String>,
    ): Result<String> {
        TrackLog.d(TAG, "QuickJsExecutor.callExport($moduleId, $functionName) args=$args")
        return registry.withEngine(
            moduleId = poolKey(sourceId, moduleId),
            onCancel = { qjs -> runCatching { qjs.interruptEvaluation() } },
        ) { qjs ->
            callOn(qjs, moduleId, functionName, args)
        }
    }

    private suspend fun callOn(
        qjs: QuickJs,
        moduleId: String,
        functionName: String,
        args: List<String>,
    ): Result<String> =
        run {
            runCatching {
                val hasFn = qjs.evaluate<String>("typeof __spine_mod['$functionName']")
                if (hasFn != "function") {
                    throw IllegalStateException("$functionName is not a function on module $moduleId")
                }

                val argsStr = args.joinToString(",")

                // evaluate() converts a Promise via toString() instead of awaiting it.
                // Workaround: store the resolved JSON in a global var inside the async
                // IIFE, then read it in a second evaluate() call.
                qjs.evaluate<String>(
                    """
                    var __spine_resolved_json = undefined;
                    (async function() {
                        var __fn = __spine_mod['$functionName'];
                        if (!__fn) {
                            __spine_resolved_json = JSON.stringify({ error: '$functionName not found' });
                            return;
                        }
                        try {
                            var r = await __fn($argsStr);
                            __spine_resolved_json = typeof r === 'string' ? r : JSON.stringify(r);
                        } catch(e) {
                            __spine_resolved_json = JSON.stringify({ error: e && e.message ? e.message : String(e) });
                        }
                    })();
                    """.trimIndent()
                )

                val rawResult = qjs.evaluate<String>("__spine_resolved_json")
                TrackLog.d(TAG, "  callExport result (${rawResult.length} chars): ${rawResult.take(500)}")
                rawResult
            }.onFailure { failure ->
                // runCatching also catches cancellation. Re-throw it so the
                // caller's deadline/coroutine cancellation actually stops the
                // evaluation instead of being reported as a module error.
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                TrackLog.e(TAG, "  ✗ callExport FAILED for $moduleId.$functionName: ${failure.message}", failure)
            }
        }

    // ── Unload ───────────────────────────────────────────────────────────

    fun unload(sourceId: String, moduleId: String) {
        registry.unload(poolKey(sourceId, moduleId))
        TrackLog.d(TAG, "QuickJsExecutor.unload($moduleId)")
    }

    /** Drops every engine belonging to one source, leaving other sources' engines alone. */
    fun unloadSource(sourceId: String) {
        registry.unloadPrefix(sourcePrefix(sourceId))
    }

    fun unloadAll() {
        registry.unloadAll()
        TrackLog.d(TAG, "QuickJsExecutor.unloadAll()")
    }

    // ── Code pre-processing ──────────────────────────────────────────────

    /**
     * Strips ES-module `export` keywords so the code runs inside an IIFE
     * that wraps it in a CommonJS-style `module.exports` object.
     *
     * Also handles the template-literal export format some Spine sources use:
     * `export const x = \`…actual JS…\``
     */
    private fun preprocessModuleCode(jsCode: String): String {
        val code = jsCode.trim()

        val exportPattern = Regex("""^export\s+const\s+\w+\s*=\s*`""")
        val exportMatch = exportPattern.find(code)
        if (exportMatch != null) {
            val contentStart = exportMatch.range.last + 1
            var i = contentStart
            while (i < code.length) {
                if (code[i] == '\\' && i + 1 < code.length) { i += 2; continue }
                if (code[i] == '`') {
                    return code.substring(contentStart, i).trim()
                }
                i++
            }
            TrackLog.w(TAG, "  Template literal not closed, falling through to regex preprocess")
        }

        var result = code
        result = result.replace(Regex("""\bexport\s+default\s+(?=function|class|const|let|var|async)"""), "")
        result = result.replace(Regex("""\bexport\s+(const|let|var|function|class|async)\b"""), "$1")
        result = result.replace(Regex("""\bexport\s*\{[^}]*\}\s*;?"""), "")
        return result
    }

    // ── Console binding ──────────────────────────────────────────────────

    private fun bindConsole(qjs: QuickJs) {
        qjs.define("console") {
            function("log", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    TrackLog.d(TAG, "[JS] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("error", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    TrackLog.e(TAG, "[JS-ERR] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("warn", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    TrackLog.w(TAG, "[JS-WARN] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("info", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    TrackLog.i(TAG, "[JS-INFO] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
        }
    }

    // ── Fetch binding ────────────────────────────────────────────────────

    private suspend fun bindAsyncFetch(qjs: QuickJs, fetchBase: String, sourceId: String) {
        qjs.define("__spine") {
            asyncFunction("fetch", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String {
                    val rawUrl = args[0]?.toString()
                        ?: throw IllegalArgumentException("fetch requires a URL")
                    val method = args[1]?.toString() ?: "GET"
                    val headersJson = args[2]?.toString() ?: "{}"
                    val body = args[3]?.toString()
                    val url = resolveUrl(rawUrl, fetchBase)

                    // Modules fetch their catalogue's API and CDNs directly, not
                    // just the index host the registry already knows. Register
                    // each host with this source before the request so a
                    // per-source proxy applies to the very first call, not the
                    // second one after the host has been seen.
                    ProxyRouter.rememberStreamHost(sourceId, url)

                    TrackLog.d(TAG, "  → fetch $method ${redactModuleUrl(url)}")
                    val (statusCode, responseBody) = ProxyRouter.withSource(sourceId) {
                        fetchUrlSync(url, method, headersJson, body, fetchBase)
                    }
                    TrackLog.d(TAG, "    HTTP $statusCode (${responseBody.length} bytes)")

                    val respObj = JSONObject().apply {
                        put("status", statusCode)
                        put("ok", statusCode in 200..299)
                        put("body", responseBody)
                    }
                    return respObj.toString()
                }
            })
            asyncFunction("setTimeout", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String {
                    val ms = args.getOrNull(1)?.toString()?.toLongOrNull() ?: 0L
                    kotlinx.coroutines.delay(ms)
                    return "0"
                }
            })
            asyncFunction("clearTimeout", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String = "ok"
            })
        }

        // Expose a web-compatible fetch() surface over the native binding.
        qjs.evaluate<Unit>(
            """
            var fetch = async function(url, options) {
                var method = 'GET';
                var headers = '{}';
                var body = null;
                if (options) {
                    method = options.method || 'GET';
                    if (options.headers) {
                        if (typeof options.headers === 'string') {
                            headers = options.headers;
                        } else {
                            try { headers = JSON.stringify(options.headers); } catch(e) { headers = '{}'; }
                        }
                    }
                    if (options.body !== undefined && options.body !== null) {
                        body = typeof options.body === 'string' ? options.body : JSON.stringify(options.body);
                    }
                    if (options.signal && options.signal.aborted) {
                        throw new Error('Aborted');
                    }
                }
                var raw = JSON.parse(await __spine.fetch(url, method, headers, body));
                var respBody = raw.body;
                return {
                    ok: raw.ok,
                    status: raw.status,
                    statusText: raw.ok ? 'OK' : 'Error',
                    json: function() { try { return JSON.parse(respBody); } catch(e) { throw new Error('Invalid JSON: ' + respBody.substring(0, 200)); } },
                    text: function() { return respBody; },
                    arrayBuffer: function() { throw new Error('Not implemented'); },
                    clone: function() { return this; },
                    headers: { get: function(k) { return null; } }
                };
            };

            var setTimeout = async function(fn, ms) {
                await __spine.setTimeout(null, ms || 0);
                if (typeof fn === 'function') fn();
                return 0;
            };
            var clearTimeout = function(id) {};
            """.trimIndent()
        )
    }

    // ── URL resolution ───────────────────────────────────────────────────

    private fun resolveUrl(url: String, base: String): String {
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        if (base.isEmpty()) return url
        return if (url.startsWith("/")) {
            val scheme = base.substringBefore("://")
            val host = base.substringAfter("://").substringBefore("/")
            "$scheme://$host$url"
        } else {
            "$base/$url"
        }
    }

    private fun fetchUrlSync(
        url: String,
        method: String,
        headersJson: String,
        body: String?,
        fetchBase: String,
    ): Pair<Int, String> {
        var currentUrl = url
        var currentHeaders = parseHeaders(headersJson)
        repeat(ModuleSandboxPolicy.MAX_REDIRECTS + 1) {
            if (!ModuleSandboxPolicy.allowsDestination(currentUrl, fetchBase)) {
                throw IllegalStateException("Module network destination is not permitted")
            }
            val builder = Request.Builder().url(currentUrl)
            var hasUserAgent = false
            for ((key, value) in currentHeaders) {
                builder.header(key, value)
                if (key.equals("user-agent", ignoreCase = true)) hasUserAgent = true
            }
            if (!hasUserAgent) builder.header("User-Agent", MODULE_USER_AGENT)

            when (method.uppercase(Locale.ROOT)) {
                "POST" -> builder.post((body ?: "").toRequestBody(JSON_MEDIA))
                "PUT" -> builder.put((body ?: "").toRequestBody(JSON_MEDIA))
                "DELETE" -> builder.delete()
                "HEAD" -> builder.head()
                else -> builder.get()
            }

            clientFor(fetchBase).newCall(builder.build()).execute().use { response ->
                if (response.code in 300..399) {
                    val next = response.header("Location")
                        ?.let { response.request.url.resolve(it)?.toString() }
                        ?: throw IllegalStateException("Module redirect without a usable Location")
                    currentHeaders = ModuleSandboxPolicy.headersForRedirect(currentUrl, next, currentHeaders)
                    currentUrl = next
                    return@repeat
                }
                val body = response.body
                if (body.contentLength() > ModuleSandboxPolicy.MAX_RESPONSE_BYTES) {
                    throw IllegalStateException("Module response exceeded the size limit")
                }
                val bytes = body.byteStream().use { readBounded(it, ModuleSandboxPolicy.MAX_RESPONSE_BYTES) }
                return response.code to bytes.toString(Charsets.UTF_8)
            }
        }
        throw IllegalStateException("Module request followed too many redirects")
    }

    private fun parseHeaders(headersJson: String): Map<String, String> = runCatching {
        val obj = JSONObject(headersJson)
        buildMap {
            for (key in obj.keys()) put(key, obj.optString(key, ""))
        }
    }.getOrDefault(emptyMap())

    private const val MODULE_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    // ── Polyfills ────────────────────────────────────────────────────────

    private const val POLYFILLS = """
        if (typeof AbortController === 'undefined') {
            var AbortController = function() { this.signal = { aborted: false }; };
            AbortController.prototype.abort = function() { this.signal.aborted = true; };
        }

        if (typeof Object.assign !== 'function') {
            Object.assign = function(target) {
                if (target == null) throw new TypeError('Cannot convert undefined or null to object');
                var to = Object(target);
                for (var i = 1; i < arguments.length; i++) {
                    var source = arguments[i];
                    if (source != null) {
                        for (var key in source) {
                            if (Object.prototype.hasOwnProperty.call(source, key)) {
                                to[key] = source[key];
                            }
                        }
                    }
                }
                return to;
            };
        }

        if (typeof Promise.any !== 'function') {
            Promise.any = function(promises) {
                return new Promise(function(resolve, reject) {
                    var errors = [];
                    var remaining = promises.length;
                    if (remaining === 0) { reject(new AggregateError([], 'All promises were rejected')); return; }
                    promises.forEach(function(p, i) {
                        Promise.resolve(p).then(resolve, function(e) {
                            errors[i] = e;
                            remaining--;
                            if (remaining === 0) reject(new AggregateError(errors, 'All promises were rejected'));
                        });
                    });
                });
            };
        }

        if (typeof Promise.allSettled !== 'function') {
            Promise.allSettled = function(promises) {
                return Promise.all(promises.map(function(p) {
                    return Promise.resolve(p).then(
                        function(value) { return { status: 'fulfilled', value: value }; },
                        function(reason) { return { status: 'rejected', reason: reason }; }
                    );
                }));
            };
        }

        if (typeof AggregateError === 'undefined') {
            var AggregateError = function(errors, message) {
                this.errors = errors;
                this.message = message || '';
                this.name = 'AggregateError';
            };
            AggregateError.prototype = Object.create(Error.prototype);
        }

        if (typeof atob === 'undefined') {
            var atob = function(input) {
                var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
                var str = String(input).replace(/=+${'$'}/, '');
                var output = '';
                for (var bc = 0, bs, buffer, idx = 0; buffer = str.charAt(idx++); ~buffer && (bs = bc % 4 ? bs * 64 + buffer : buffer, bc++ % 4) ? output += String.fromCharCode(255 & bs >> (-2 * bc & 6)) : 0) {
                    buffer = chars.indexOf(buffer);
                }
                return output;
            };
        }

        if (typeof setTimeout === 'undefined') {
            var __spine_timers = {};
            var __spine_timer_id = 0;
            var setTimeout = function(fn, ms) {
                var id = ++__spine_timer_id;
                __spine_timers[id] = { fn: fn, ms: ms || 0 };
                return id;
            };
            var clearTimeout = function(id) {
                if (__spine_timers[id]) delete __spine_timers[id];
            };
        }
        if (typeof clearTimeout === 'undefined') {
            var clearTimeout = function(id) {
                if (typeof __spine_timers !== 'undefined' && __spine_timers[id]) delete __spine_timers[id];
            };
        }

        if (typeof URL === 'undefined') {
            var URL = function(url, base) {
                this.href = url;
                try {
                    var a = url.replace(/^[^:]+:/, 'http:');
                    var match = a.match(/^\/\/([^/]+)(\/.*)?$/);
                    if (match) {
                        this.hostname = match[1];
                        this.pathname = match[2] || '/';
                    } else {
                        var m2 = a.match(/^https?:\/\/([^/]+)(\/.*)?$/);
                        if (m2) { this.hostname = m2[1]; this.pathname = m2[2] || '/'; }
                    }
                } catch(e) {}
            };
        }
    """
}

/**
 * 단일 락([engineLock]) 아래에서 모듈 엔진 풀의 생성·체크아웃·체크인·LRU 축출·지연 해제를
 * 원자적으로 관리하는 레지스트리에요.
 *
 * 모든 가변 상태([pools], `Pool.started`, `Pool.made`, `Pool.inUse`, `Pool.closed`)를
 * 하나의 락으로 보호해 `ArrayList` 동시 수정 경합과 실행 중 엔진이 닫히는 Use-After-Free를 막고,
 * 실제 엔진 `close()`는 항상 락 밖에서 실행해요.
 */
internal class ModuleEngineRegistry<E>(
    private val maxModules: Int,
    private val enginesPerModule: Int,
    private val dispatcher: CoroutineDispatcher,
    private val createEngine: (suspend (jsCode: String, fetchBase: String) -> E)? = null,
    private val closeEngine: (E) -> Unit,
    private val onLoadFailure: (moduleId: String, Throwable) -> Unit = { _, _ -> },
    private val onLog: (String) -> Unit = {},
) {
    private class Pool<E>(val jsCode: String, val fetchBase: String, val factory: suspend (String, String) -> E) {
        /**
         * 사용 가능한 엔진 대기열이에요. `receive()`가 요소 전달 직후 취소되더라도
         * `onUndeliveredElement`가 다시 큐에 되돌려 슬롯이 영구 유실되지 않게 해요.
         */
        val free: Channel<E>

        init {
            free = Channel(Channel.UNLIMITED) { undelivered ->
                this.free.trySend(undelivered)
            }
        }

        /** 생성되었거나 생성 중인 엔진 수. [engineLock]으로 보호해요. */
        var started = 0

        /** 실제로 생성되어 아직 닫히지 않은 엔진 목록. [engineLock]으로 보호해요. */
        val made = mutableListOf<E>()

        /** 현재 이 풀을 체크아웃해 사용/대기 중인 호출 수. [engineLock]으로 보호해요. */
        var inUse = 0

        /** 축출 또는 언로드되어 새 체크아웃을 거부해야 하는지 여부. [engineLock]으로 보호해요. */
        var closed = false
    }

    private val engineLock = Any()

    /** LRU 접근 순서를 유지하는 풀 맵이에요. [engineLock]으로 보호해요. */
    private val pools = LinkedHashMap<String, Pool<E>>(16, 0.75f, true)

    fun isLoaded(moduleId: String): Boolean =
        synchronized(engineLock) { pools[moduleId]?.closed == false }

    suspend fun loadModule(
        moduleId: String,
        jsCode: String,
        fetchBase: String = "",
        factory: suspend (String, String) -> E = requireNotNull(createEngine),
    ): Result<Unit> {
        val evicted = synchronized(engineLock) {
            if (pools.containsKey(moduleId)) {
                onLog("QuickJsExecutor.loadModule($moduleId) — ENGINE CACHE HIT")
                return Result.success(Unit)
            }
            evictIdleLocked(reserveSlot = true)
        }
        closeAll(evicted)

        onLog("QuickJsExecutor.loadModule($moduleId) fetchBase=$fetchBase jsCodeLength=${jsCode.length}")
        return withContext(dispatcher) {
            val created = runCatching { factory(jsCode, fetchBase) }
                .onFailure { failure ->
                    if (failure is CancellationException) throw failure
                    onLoadFailure(moduleId, failure)
                }
            val engine = created.getOrElse { return@withContext Result.failure(it) }

            val toClose = synchronized(engineLock) {
                if (pools.containsKey(moduleId)) {
                    // TOCTOU 경합으로 다른 코루틴이 먼저 삽입했다면 방금 만든 엔진을 즉시 정리해요.
                    listOf(engine)
                } else {
                    val extraEvicted = evictIdleLocked(reserveSlot = true)
                    val pool = Pool<E>(jsCode, fetchBase, factory).apply {
                        started = 1
                        made += engine
                        free.trySend(engine)
                    }
                    pools[moduleId] = pool
                    extraEvicted
                }
            }
            closeAll(toClose)
            Result.success(Unit)
        }
    }

    suspend fun <T> withEngine(
        moduleId: String,
        onCancel: (E) -> Unit = {},
        block: suspend (E) -> Result<T>,
    ): Result<T> = withContext(dispatcher) {
        val pool = checkout(moduleId)
            ?: return@withContext Result.failure(IllegalStateException("Module $moduleId is not loaded"))

        var engine: E? = null
        try {
            val acquired = try {
                acquire(pool)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                return@withContext Result.failure(e)
            }
            engine = acquired
            val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    onCancel(acquired)
                }
            }
            try {
                block(acquired)
            } finally {
                cancellation?.dispose()
            }
        } finally {
            checkin(pool, engine)
        }
    }

    fun unloadPrefix(prefix: String) {
        synchronized(engineLock) { pools.keys.filter { it.startsWith(prefix) } }.forEach(::unload)
    }

    fun unload(moduleId: String) {
        val toClose = synchronized(engineLock) {
            val pool = pools.remove(moduleId) ?: return@synchronized emptyList()
            pool.closed = true
            if (pool.inUse == 0) drainEnginesLocked(pool) else emptyList()
        }
        closeAll(toClose)
    }

    fun unloadAll() {
        val toClose = synchronized(engineLock) {
            val closing = buildList {
                pools.values.forEach { pool ->
                    pool.closed = true
                    if (pool.inUse == 0) addAll(drainEnginesLocked(pool))
                }
            }
            pools.clear()
            closing
        }
        closeAll(toClose)
    }

    /**
     * `acquire()` 전에 단일 락 아래에서 `!pool.closed`를 확인하고 `inUse`를 먼저 올려
     * 실행 중 LRU 축출이나 `unload()`로 네이티브 엔진이 닫히는 UAF를 원천 차단해요.
     */
    private fun checkout(moduleId: String): Pool<E>? = synchronized(engineLock) {
        val pool = pools[moduleId] ?: return null
        if (pool.closed) return null
        pool.inUse++
        pool
    }

    /**
     * 빌려온 엔진을 `free`에 먼저 되돌린 뒤 단일 락 안에서 `inUse`를 감소시켜요.
     * `pool.closed && pool.inUse == 0`이 되는 마지막 체크인 시점에 남은 엔진을 지연 정리해요.
     */
    private fun checkin(pool: Pool<E>, engine: E?) {
        if (engine != null) {
            pool.free.trySend(engine)
        }
        val toClose = synchronized(engineLock) {
            pool.inUse--
            if (pool.closed && pool.inUse == 0) {
                drainEnginesLocked(pool)
            } else {
                emptyList()
            }
        }
        closeAll(toClose)
    }

    private suspend fun acquire(pool: Pool<E>): E {
        pool.free.tryReceive().getOrNull()?.let { return it }

        val shouldCreate = synchronized(engineLock) {
            if (pool.started >= enginesPerModule) {
                false
            } else {
                pool.started++
                true
            }
        }
        if (!shouldCreate) return pool.free.receive()

        return try {
            val fresh = pool.factory(pool.jsCode, pool.fetchBase)
            synchronized(engineLock) {
                pool.made += fresh
            }
            fresh
        } catch (e: Throwable) {
            synchronized(engineLock) {
                pool.started--
            }
            throw e
        }
    }

    private fun evictIdleLocked(reserveSlot: Boolean): List<E> {
        val excess = pools.size - maxModules + if (reserveSlot) 1 else 0
        if (excess <= 0) return emptyList()
        val victims = QuickJsExecutor.evictionVictims(
            lruOrder = pools.keys.toList(),
            inUse = { id -> pools[id]?.inUse ?: 0 },
            excess = excess,
        )
        return buildList {
            victims.forEach { id ->
                onLog("  Evicting LRU module engine: $id")
                pools.remove(id)?.let { victim ->
                    victim.closed = true
                    addAll(drainEnginesLocked(victim))
                }
            }
        }
    }

    private fun drainEnginesLocked(pool: Pool<E>): List<E> {
        if (pool.made.isEmpty()) return emptyList()
        val engines = pool.made.toList()
        pool.made.clear()
        return engines
    }

    private fun closeAll(engines: List<E>) {
        engines.forEach { engine -> runCatching { closeEngine(engine) } }
    }
}
