package com.cx.sign.data

import com.cx.sign.network.Course
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SharedRequestCache 账号隔离与失效语义测试：
 * - 空集合不覆盖且对课程调用方回退上次非空结果；
 * - clearAccount 会让在途请求的迟到响应失效，不能重新写回缓存。
 */
class SharedRequestCacheTest {

    private fun course(id: String) = Course(name = "课程$id", courseId = id, classId = "c$id")

    @Test
    fun courseLoaderPreservesNonEmptyCacheOnEmptyResult() = runBlocking {
        val phone = "test-preserve-phone"
        SharedRequestCache.clearAccount(phone)
        try {
            val first = SharedRequestCache.loadCourseList(phone, force = true) { listOf(course("1")) }
            assertEquals(listOf("1"), first.map { it.courseId })

            val second = SharedRequestCache.loadCourseList(phone, force = true) { emptyList() }
            assertEquals(listOf("1"), second.map { it.courseId })

            // 缓存仍保留非空结果，普通缓存命中不会再执行空 loader
            var loaderCalled = false
            val third = SharedRequestCache.loadCourseList(phone, force = false) {
                loaderCalled = true
                emptyList()
            }
            assertEquals(listOf("1"), third.map { it.courseId })
            assertTrue(!loaderCalled)
        } finally {
            SharedRequestCache.clearAccount(phone)
        }
    }

    @Test
    fun clearAccountInvalidatesInFlightLateResponse() = runBlocking {
        val phone = "test-inflight-phone"
        SharedRequestCache.clearAccount(phone)
        try {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val oldJob = launch(Dispatchers.Default) {
                runCatching {
                    SharedRequestCache.loadCourseList(phone, force = true) {
                        started.complete(Unit)
                        release.await()
                        listOf(course("old"))
                    }
                }
            }
            started.await()
            SharedRequestCache.clearAccount(phone)
            release.complete(Unit)
            delay(100)
            oldJob.join()

            var freshLoaderCalled = false
            val fresh = SharedRequestCache.loadCourseList(phone, force = false) {
                freshLoaderCalled = true
                listOf(course("new"))
            }
            assertTrue(freshLoaderCalled)
            assertEquals(listOf("new"), fresh.map { it.courseId })
        } finally {
            SharedRequestCache.clearAccount(phone)
        }
    }
}