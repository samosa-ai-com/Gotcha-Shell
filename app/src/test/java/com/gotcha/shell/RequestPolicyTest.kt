package com.gotcha.shell

import com.gotcha.shell.runtime.RequestPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class RequestPolicyTest {
    @Test fun `plain env entries pass`() {
        val entries = arrayOf("A=1", "PIP_NO_CACHE=", "_x=a=b")
        assertEquals(entries.toList(), RequestPolicy.checkEnv(entries))
    }

    @Test fun `null env is empty`() = assertEquals(emptyList<String>(), RequestPolicy.checkEnv(null))

    @Test(expected = IllegalArgumentException::class)
    fun `PROOT variables are refused`() { RequestPolicy.checkEnv(arrayOf("PROOT_LOADER=/x")) }

    @Test(expected = IllegalArgumentException::class)
    fun `LD variables are refused`() { RequestPolicy.checkEnv(arrayOf("LD_PRELOAD=/x.so")) }

    @Test(expected = IllegalArgumentException::class)
    fun `entry without equals is refused`() { RequestPolicy.checkEnv(arrayOf("PATH")) }

    @Test(expected = IllegalArgumentException::class)
    fun `bad name is refused`() { RequestPolicy.checkEnv(arrayOf("A B=1")) }

    @Test(expected = IllegalArgumentException::class)
    fun `relative guest path is refused`() { RequestPolicy.checkGuestPath("root/x") }

    @Test(expected = IllegalArgumentException::class)
    fun `NUL in guest path is refused`() { RequestPolicy.checkGuestPath("/root/a\u0000b") }

    @Test fun `timeouts default and clamp`() {
        assertEquals(RequestPolicy.RUN_DEFAULT_TIMEOUT_S, RequestPolicy.runTimeout(0))
        assertEquals(RequestPolicy.RUN_MAX_TIMEOUT_S, RequestPolicy.runTimeout(Int.MAX_VALUE))
        assertEquals(5, RequestPolicy.runTimeout(5))
        assertEquals(RequestPolicy.JOB_MAX_TIMEOUT_S, RequestPolicy.jobTimeout(-1))
    }
}
