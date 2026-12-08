package com.music.bitchord.data.sources.module

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * [ModuleEngineRegistry]의 동시 `loadModule` TOCTOU, LRU 축출, 실행 중 `unload`/`unloadAll`
 * 지연 해제, 취소 전파, 다중 스레드 경합 안전성을 검증해요.
 */
class QuickJsExecutorTest {

    private class FakeEngine(val id: Int, val moduleCode: String) {
        val closed = AtomicBoolean(false)
        val closeCount = AtomicInteger(0)
        val activeCalls = AtomicInteger(0)
        val usedAfterClose = AtomicBoolean(false)
        val concurrentUseDetected = AtomicBoolean(false)

        fun beginUse() {
            if (closed.get()) usedAfterClose.set(true)
            if (activeCalls.incrementAndGet() > 1) concurrentUseDetected.set(true)
        }

        fun endUse() {
            if (closed.get()) usedAfterClose.set(true)
            activeCalls.decrementAndGet()
        }

        fun close() {
            if (activeCalls.get() > 0) usedAfterClose.set(true)
            closed.set(true)
            closeCount.incrementAndGet()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val testDispatcher = Dispatchers.IO.limitedParallelism(8)

    @Test
    fun `concurrent loadModule for same id closes duplicate engine without leak`() = runBlocking {
        val created = Collections.synchronizedList(mutableListOf<FakeEngine>())
        val nextId = AtomicInteger(0)
        val bothCreating = AtomicInteger(0)
        val bothArrived = CompletableDeferred<Unit>()
        val releaseCreate = CompletableDeferred<Unit>()

        val registry = ModuleEngineRegistry(
            maxModules = 4,
            enginesPerModule = 2,
            dispatcher = testDispatcher,
            createEngine = { code, _ ->
                if (bothCreating.incrementAndGet() == 2) {
                    bothArrived.complete(Unit)
                }
                releaseCreate.await()
                FakeEngine(nextId.incrementAndGet(), code).also { created += it }
            },
            closeEngine = { it.close() },
        )

        val first = async { registry.loadModule("dup", "code") }
        val second = async { registry.loadModule("dup", "code") }
        bothArrived.await()
        releaseCreate.complete(Unit)

        assertTrue(first.await().isSuccess)
        assertTrue(second.await().isSuccess)
        assertEquals(2, created.size)
        // TOCTOU로 밀린 중복 엔진 1개는 즉시 닫히고, 살아남은 1개만 풀에 남아야 해요.
        assertEquals(1, created.count { it.closeCount.get() == 1 })
        assertEquals(1, created.count { it.closeCount.get() == 0 })

        registry.unload("dup")
        assertTrue(created.all { it.closeCount.get() == 1 })
    }

    @Test
    fun `lru eviction skips busy module and closes oldest idle module instead`() = runBlocking {
        val enginesByCode = Collections.synchronizedMap(mutableMapOf<String, FakeEngine>())
        val nextId = AtomicInteger(0)
        val callStarted = CompletableDeferred<Unit>()
        val releaseCall = CompletableDeferred<Unit>()

        val registry = ModuleEngineRegistry(
            maxModules = 2,
            enginesPerModule = 2,
            dispatcher = testDispatcher,
            createEngine = { code, _ ->
                FakeEngine(nextId.incrementAndGet(), code).also { enginesByCode[code] = it }
            },
            closeEngine = { it.close() },
        )

        assertTrue(registry.loadModule("m1", "m1").isSuccess)
        assertTrue(registry.loadModule("m2", "m2").isSuccess)

        val inFlight = async {
            registry.withEngine("m1") { engine ->
                engine.beginUse()
                callStarted.complete(Unit)
                releaseCall.await()
                engine.endUse()
                Result.success("ok")
            }
        }
        callStarted.await()

        // m1이 가장 오래되었지만 사용 중이므로 m2가 대신 축출되어야 해요.
        assertTrue(registry.loadModule("m3", "m3").isSuccess)
        assertTrue(registry.isLoaded("m1"))
        assertFalse(registry.isLoaded("m2"))
        assertTrue(registry.isLoaded("m3"))
        assertEquals(0, enginesByCode.getValue("m1").closeCount.get())
        assertEquals(1, enginesByCode.getValue("m2").closeCount.get())

        releaseCall.complete(Unit)
        assertEquals("ok", inFlight.await().getOrThrow())
        assertFalse(enginesByCode.getValue("m1").usedAfterClose.get())

        registry.unloadAll()
        assertTrue(enginesByCode.values.all { it.closeCount.get() == 1 })
    }

    @Test
    fun `unload while call is active defers close until last checkin`() = runBlocking {
        val created = Collections.synchronizedList(mutableListOf<FakeEngine>())
        val callStarted = CompletableDeferred<Unit>()
        val releaseCall = CompletableDeferred<Unit>()

        val registry = ModuleEngineRegistry(
            maxModules = 4,
            enginesPerModule = 2,
            dispatcher = testDispatcher,
            createEngine = { code, _ -> FakeEngine(1, code).also { created += it } },
            closeEngine = { it.close() },
        )

        assertTrue(registry.loadModule("m1", "code").isSuccess)
        val engine = created.single()

        val activeCall = async {
            registry.withEngine("m1") { e ->
                e.beginUse()
                callStarted.complete(Unit)
                releaseCall.await()
                e.endUse()
                Result.success("done")
            }
        }
        callStarted.await()

        registry.unload("m1")
        assertFalse(registry.isLoaded("m1"))
        // 새 호출은 즉시 거부되지만, 실행 중인 엔진은 아직 닫히면 안 돼요.
        assertTrue(registry.withEngine("m1") { Result.success("nope") }.isFailure)
        assertEquals(0, engine.closeCount.get())

        releaseCall.complete(Unit)
        assertEquals("done", activeCall.await().getOrThrow())
        assertFalse(engine.usedAfterClose.get())
        assertEquals(1, engine.closeCount.get())
    }

    @Test
    fun `unloadAll closes idle pools immediately and defers busy pools until checkin`() = runBlocking {
        val enginesByCode = Collections.synchronizedMap(mutableMapOf<String, FakeEngine>())
        val nextId = AtomicInteger(0)
        val callStarted = CompletableDeferred<Unit>()
        val releaseCall = CompletableDeferred<Unit>()

        val registry = ModuleEngineRegistry(
            maxModules = 4,
            enginesPerModule = 2,
            dispatcher = testDispatcher,
            createEngine = { code, _ ->
                FakeEngine(nextId.incrementAndGet(), code).also { enginesByCode[code] = it }
            },
            closeEngine = { it.close() },
        )

        assertTrue(registry.loadModule("idle", "idle").isSuccess)
        assertTrue(registry.loadModule("busy", "busy").isSuccess)

        val busyCall = async {
            registry.withEngine("busy") { e ->
                e.beginUse()
                callStarted.complete(Unit)
                releaseCall.await()
                e.endUse()
                Result.success("busy-done")
            }
        }
        callStarted.await()

        registry.unloadAll()
        assertFalse(registry.isLoaded("idle"))
        assertFalse(registry.isLoaded("busy"))
        assertEquals(1, enginesByCode.getValue("idle").closeCount.get())
        assertEquals(0, enginesByCode.getValue("busy").closeCount.get())

        releaseCall.complete(Unit)
        assertEquals("busy-done", busyCall.await().getOrThrow())
        assertFalse(enginesByCode.getValue("busy").usedAfterClose.get())
        assertEquals(1, enginesByCode.getValue("busy").closeCount.get())
    }

    @Test
    fun `unload during concurrent pool growth and waiters avoids deadlock uaf and leaks`() = runBlocking {
        val created = Collections.synchronizedList(mutableListOf<FakeEngine>())
        val nextId = AtomicInteger(0)
        val activeNow = AtomicInteger(0)
        val twoActive = CompletableDeferred<Unit>()
        val releaseFirstWave = CompletableDeferred<Unit>()

        val registry = ModuleEngineRegistry(
            maxModules = 4,
            enginesPerModule = 2,
            dispatcher = testDispatcher,
            createEngine = { code, _ ->
                FakeEngine(nextId.incrementAndGet(), code).also { created += it }
            },
            closeEngine = { it.close() },
        )

        assertTrue(registry.loadModule("m1", "code").isSuccess)

        val jobs = (1..6).map { index ->
            async {
                registry.withEngine("m1") { e ->
                    e.beginUse()
                    if (activeNow.incrementAndGet() == 2) {
                        twoActive.complete(Unit)
                    }
                    releaseFirstWave.await()
                    delay(5)
                    e.endUse()
                    Result.success("res-$index")
                }
            }
        }

        twoActive.await()
        // 2개 엔진이 실행 중이고 나머지 코루틴이 대기·체크아웃 경합 중일 때 언로드해요.
        registry.unload("m1")
        assertTrue(created.all { it.closeCount.get() == 0 })

        releaseFirstWave.complete(Unit)
        val results = jobs.awaitAll()
        // unload 전 체크아웃된 호출은 성공하고, 이후 도착한 호출은 깔끔히 실패해야 해요.
        assertTrue(results.count { it.isSuccess } >= 2)
        assertTrue(created.size in 1..2)
        assertTrue(created.none { it.usedAfterClose.get() })
        assertTrue(created.none { it.concurrentUseDetected.get() })
        assertTrue(created.all { it.closeCount.get() == 1 })
    }

    @Test
    fun `loadModule rethrows CancellationException instead of swallowing it`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var swallowedFailure = false

        val registry = ModuleEngineRegistry(
            maxModules = 4,
            enginesPerModule = 2,
            dispatcher = testDispatcher,
            createEngine = { _, _ ->
                entered.complete(Unit)
                CompletableDeferred<FakeEngine>().await()
            },
            closeEngine = { it.close() },
            onLoadFailure = { _, _ -> swallowedFailure = true },
        )

        var caughtCancellation = false
        val job = launch {
            try {
                registry.loadModule("cancel-me", "code")
            } catch (e: CancellationException) {
                caughtCancellation = true
                throw e
            }
        }
        entered.await()
        job.cancelAndJoin()

        assertTrue(caughtCancellation)
        assertFalse(swallowedFailure)
        assertFalse(registry.isLoaded("cancel-me"))
    }

    @Test
    fun `acquire failure still decrements inUse and triggers deferred close on unloaded pool`() = runBlocking {
        val created = Collections.synchronizedList(mutableListOf<FakeEngine>())
        val createCount = AtomicInteger(0)
        val firstHolding = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondCreating = CompletableDeferred<Unit>()
        val failSecond = CompletableDeferred<Unit>()

        val registry = ModuleEngineRegistry(
            maxModules = 4,
            enginesPerModule = 2,
            dispatcher = testDispatcher,
            createEngine = { code, _ ->
                val n = createCount.incrementAndGet()
                if (n == 1) {
                    FakeEngine(1, code).also { created += it }
                } else {
                    secondCreating.complete(Unit)
                    failSecond.await()
                    throw IllegalStateException("engine init boom")
                }
            },
            closeEngine = { it.close() },
        )

        assertTrue(registry.loadModule("m1", "code").isSuccess)
        val firstEngine = created.single()

        val firstCall = async {
            registry.withEngine("m1") { e ->
                e.beginUse()
                firstHolding.complete(Unit)
                releaseFirst.await()
                e.endUse()
                Result.success("first")
            }
        }
        firstHolding.await()

        val secondCall = async {
            registry.withEngine("m1") { Result.success("second") }
        }
        secondCreating.await()

        // 두 호출이 모두 체크아웃된 상태에서 unload를 호출해요.
        registry.unload("m1")
        assertEquals(0, firstEngine.closeCount.get())

        // 첫 번째 호출이 끝나도 두 번째 호출의 acquire가 남아 있어 아직 닫히지 않아요.
        releaseFirst.complete(Unit)
        assertEquals("first", firstCall.await().getOrThrow())
        assertEquals(0, firstEngine.closeCount.get())

        // 두 번째 호출의 acquire가 실패해도 finally의 checkin()이 inUse를 0으로 내리며 엔진을 닫아야 해요.
        failSecond.complete(Unit)
        assertTrue(secondCall.await().isFailure)
        assertFalse(firstEngine.usedAfterClose.get())
        assertEquals(1, firstEngine.closeCount.get())
    }

    @Test
    fun `high concurrency stress test has zero uaf double close or leaks`() = runBlocking {
        val created = Collections.synchronizedList(mutableListOf<FakeEngine>())
        val nextId = AtomicInteger(0)

        val registry = ModuleEngineRegistry(
            maxModules = 4,
            enginesPerModule = 3,
            dispatcher = testDispatcher,
            createEngine = { code, _ ->
                delay(Random.nextLong(0, 3))
                FakeEngine(nextId.incrementAndGet(), code).also { created += it }
            },
            closeEngine = { it.close() },
        )

        coroutineScope {
            val workers = (0 until 20).map { workerId ->
                launch(Dispatchers.IO) {
                    val rng = Random(workerId * 31 + 7)
                    repeat(100) { step ->
                        val moduleId = "mod-${rng.nextInt(10)}"
                        when (rng.nextInt(100)) {
                            in 0..34 -> registry.loadModule(moduleId, "code-$moduleId")
                            in 35..79 -> {
                                registry.withEngine(moduleId) { engine ->
                                    engine.beginUse()
                                    delay(rng.nextLong(0, 3))
                                    engine.endUse()
                                    Result.success(moduleId)
                                }
                            }
                            in 80..95 -> registry.unload(moduleId)
                            else -> if (step % 10 == 0) registry.unloadAll()
                        }
                    }
                }
            }
            workers.forEach { it.join() }
        }

        registry.unloadAll()

        assertTrue("엔진이 최소 1개 이상 생성되어야 해요", created.isNotEmpty())
        assertTrue("닫힌 뒤 사용(UAF)이 발생하면 안 돼요", created.none { it.usedAfterClose.get() })
        assertTrue("동일 엔진을 두 코루틴이 동시에 사용하면 안 돼요", created.none { it.concurrentUseDetected.get() })
        assertTrue(
            "모든 생성된 엔진은 정확히 1번 닫혀야 해요 (leaks=${created.count { it.closeCount.get() == 0 }}, doubleClose=${created.count { it.closeCount.get() > 1 }})",
            created.all { it.closeCount.get() == 1 },
        )
    }
}
